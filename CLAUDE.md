# CLAUDE.md — AI Agent Instructions

This file provides context and rules for AI agents working on this codebase.

## Project Overview

**tis-trainee-user-management** is a Spring Boot 3.x service (Java 17) that provides user
management and support functionality for TIS Self-Service. It wraps the AWS Cognito user pool
(account details, login events, MFA reset, account deletion, user groups), maintains a MongoDB
copy of account details (`AccountDetails`) and an audit trail of account events
(`AccountEvent`), publishes account/profile events to AWS SNS and SQS, and consumes Cognito
(via EventBridge) and contact-details events from AWS SQS. REST APIs are secured with TIS
Security JWTs (`tis-security-jwt`) and are used by TIS admin tooling. Metrics are published to
CloudWatch via Micrometer.

## Architecture — Respect It

All changes must follow the established layered architecture. Do not introduce new
patterns, frameworks, or structural deviations without explicit instruction.

### Package Structure

```
uk.nhs.tis.trainee.usermanagement
├── api/            → REST controllers (*Resource); thin, delegate to services
│   └── internal/   → Internal/job endpoints (e.g. reconcile, publish-refresh)
├── config/         → Spring @Configuration beans (Cognito, Mongo, Security, Profile client, CloudWatch)
├── dto/            → Data Transfer Objects (records for new DTOs; some legacy Lombok @Value classes)
├── enumeration/    → Shared enums (MfaType)
├── event/          → SQS listeners (@SqsListener) and published/consumed event records; thin
├── mapper/         → MapStruct interfaces for DTO ↔ model / Cognito ↔ DTO mapping
├── model/          → MongoDB documents (records implementing UuidIdentifiedEntity)
├── repository/     → Spring Data MongoDB repositories (+ *Custom / *Impl for bulk/upsert ops)
└── service/        → Business logic; orchestration lives here (Cognito, audit, events, metrics)
```

### Key Conventions

| Concern               | Convention                                                                                                       |
|-----------------------|------------------------------------------------------------------------------------------------------------------|
| Dependency injection  | Explicit constructor injection with `final` fields (no `@Autowired`, no field injection)                         |
| Boilerplate reduction | Lombok (`@Slf4j`, `@Builder`, `@With`, `@Value`) consistent with neighbouring classes                            |
| Object mapping        | MapStruct `@Mapper(componentModel = SPRING)`; do not hand-map where a mapper exists                              |
| Model documents       | Immutable records with `@Document`, `@Builder`, `@With`; implement `UuidIdentifiedEntity` for UUID IDs           |
| ID generation         | UUIDs assigned by the `BeforeConvertCallback` in `MongoConfiguration`; do not set IDs manually                   |
| Auditing timestamps   | `@CreatedDate` / `@LastModifiedDate` via `@EnableMongoAuditing`; never set them by hand                          |
| Cognito access        | Always go through `CognitoService`; never call `CognitoIdentityProviderClient` directly elsewhere                |
| Cognito MAU cost      | Prefer `CognitoService` paths that avoid `adminGetUser()` (it counts toward Monthly Active Users billing)       |
| Account audit trail   | Record account events via `AuditService` (persists `AccountEvent` with typed `AccountEventDetail`)              |
| Event publishing      | SNS/SQS via `EventPublishService`; topics under `application.aws.sns.*`, include `producer` + message group ID  |
| Event consumption     | `@SqsListener` in `event/`; queues configured under `application.aws.sqs.*` (FIFO queues)                        |
| Metrics               | Micrometer counters defined and incremented in `MetricsService` only                                             |
| Security              | Authority-based rules in `SecurityConfig` (`trainee-support:view` / `:modify` / `:move`); update for new paths   |
| Configuration         | Externalised in `application.yml` with env-var placeholders; injected via `@Value`, or a `@ConfigurationProperties` record for a group of related settings |
| Observability         | Errors reported to Sentry; structured logging via `@Slf4j`                                                       |

### What NOT to do

- Do not add new Spring profiles unless explicitly asked (existing: `test`).
- Do not replace MongoDB or Cognito with another datastore / identity provider.
- Do not call repositories or `CognitoService` directly from controllers or listeners where a
  service method exists (`UserAccountService` is the orchestration point).
- Do not bypass the mapper layer by manually mapping DTOs to models.
- Do not add business logic to controllers or event listeners — keep them thin.
- Do not expose `model/` documents from controllers; return DTOs.
- Do not add API endpoints without updating the authorisation rules in `SecurityConfig`.
- Do not introduce Cognito calls in bulk loops without considering rate limits
  (`TooManyRequestsException`) and MAU billing.
- Do not add new dependencies without justification; prefer what's already on the classpath
  (versions come from the shared `uk.nhs.tis.trainee:version-catalog`).
- Do not modify test infrastructure (Testcontainers setup, `DockerImageNames`,
  `application-test.yml`) without good reason.
- Do not guess. If you are unsure about the correct approach or the requirements, ask.

## Testing Requirements

**Every change must be accompanied by unit tests AND integration tests.** No exceptions.

### Unit Tests

- Located in `src/test/java/`, mirroring the main source structure; class names end with `Test`.
- Use **JUnit 5** (Jupiter), **Mockito** and **Hamcrest** (`assertThat(reason, actual, matcher)`).
- Follow the existing style: create mocks with `Mockito.mock()` in `@BeforeEach` and construct
  the class under test via its constructor. Do not use `@SpringBootTest` for unit tests.
- Controller tests use `MockMvcBuilders.standaloneSetup(resource)`.
- Mock all collaborators; test one class in isolation. Use `ArgumentCaptor` to assert on
  persisted documents and published events.
- Use `@ParameterizedTest` (`@EnumSource`, `@ValueSource`, `@MethodSource`) for input variants,
  e.g. across `MfaType` or Cognito event names.
- Name tests descriptively (e.g. `shouldThrowExceptionWhenEmailAlreadyInUse`) and follow
  Arrange-Act-Assert.
- Assert behaviour, not implementation details.

### Integration Tests

- Located in `src/test/java/` alongside unit tests; class names end with `IntegrationTest`.
- Use `@SpringBootTest`, `@ActiveProfiles("test")` and `@Testcontainers`:
  `MongoDBContainer` with `@ServiceConnection`, and `LocalStackContainer` where SQS/SNS
  behaviour is needed (configure endpoints via `@DynamicPropertySource`). Use image names from
  `DockerImageNames`.
- For API tests use `@AutoConfigureMockMvc(addFilters = false)` and an autowired `MockMvc`.
- Use `@MockitoBean` only for external boundaries (e.g. `CognitoService` /
  `CognitoIdentityProviderClient`, `SnsTemplate`, `EventPublishService`).
- Verify end-to-end flows: request/message in → processing → side effects (MongoDB writes via
  `MongoTemplate`, SNS publishes).
- Use **Awaitility** for asserting asynchronous outcomes (e.g. SQS listeners).
- Clean up MongoDB state in `@AfterEach` / `@BeforeEach` to keep tests independent.

### Coverage

- JaCoCo is configured; aim for ≥80% line coverage on new/changed code.
- SonarCloud quality gates must pass.
- All public service methods must have both unit and integration test coverage.

## Software Development Principles

Follow these principles in all code changes:

### DRY (Don't Repeat Yourself)

- Extract shared logic into private helper methods or existing abstractions
  (`CognitoService`, `EventPublishService`, `AccountDetailsRepositoryCustom`).
- Reuse existing MapStruct mappers and Cognito attribute handling — do not duplicate mapping
  logic or attribute-name constants.

### YAGNI (You Aren't Gonna Need It)

- Do not add methods, fields, parameters, or configuration "just in case."
- Implement only what is required to satisfy the current requirement.
- Do not create abstractions (interfaces, base classes) unless there are at least two concrete
  implementations today.

### Encapsulation over Coupling

- Keep fields private. Expose behaviour through methods, not data.
- Services should depend on narrowly-scoped collaborators, not on the internals of other services.
- DTOs are the API contract; never expose `model/` documents from controllers.
- New DTOs, models and events should be immutable records.
- Avoid circular dependencies between packages.

### Additional Principles

- **Single Responsibility**: each class has one reason to change.
- **Fail Fast**: validate inputs at the boundary (controllers, listeners) and throw meaningful
  exceptions early.
- **Favour composition over inheritance**.
- **Idempotency**: SQS messages may be delivered more than once and reconcile/refresh jobs may
  be re-run; design handlers and upserts to be safe on replay.

## Code Style

- **Google Java Style** enforced via Checkstyle (`google_checks.xml`, configured in
  `build.gradle.kts`).
- 2-space indentation, 4-space continuation indent (see `.editorconfig`).
- UTF-8 encoding, LF line endings, final newline required, trailing whitespace trimmed.
- Maximum line length 100 characters.
- Every source file starts with the MIT licence header; public classes and methods have Javadoc.

## Build & Verification

Before considering any change complete, ensure:

```shell
./gradlew check
```

This runs Checkstyle, all unit and integration tests, and JaCoCo coverage.

## Versioning

The version is set by `version = "x.y.z"` in `build.gradle.kts` and is bumped **once per
branch**, relative to the version on `main` (`git show origin/main:build.gradle.kts`).

| Change type                                | Commit prefix | Increment |
|--------------------------------------------|---------------|-----------|
| New functionality / API or model additions | `feat:`       | Minor     |
| Bug fix or behaviour-neutral change        | `fix:`        | Patch     |
| Breaking change                            | `feat!:`      | Ask user  |

- Bump as soon as the scale of the change is clear; ask if ambiguous.
- If the scale grows, recalculate from `main` rather than bumping twice.
- Docs, tests, CI or local tooling only → no bump.

## Domain Vocabulary

Use these terms consistently in code, comments, and documentation:

| Term                    | Meaning                                                                                          |
|-------------------------|--------------------------------------------------------------------------------------------------|
| Trainee                 | An NHS postgraduate doctor in training, identified by their TIS ID (`traineeId` / `custom:tisId`) |
| User Account            | A trainee's Cognito account in the TIS Self-Service user pool                                    |
| Sub                     | The Cognito subject identifier — the immutable unique ID of a user account                       |
| Username                | The Cognito username used in API paths; may be the email or the sub                             |
| Account Details         | MongoDB copy of Cognito account data (sub, email, trainee ID, names), kept in sync; deleted accounts are soft deleted (`deleted=true`, email/names removed) |
| Account Event           | Audit record of a change to an account (e.g. `EMAIL_UPDATED`), stored in `AccountEvent`          |
| Contact Details         | Trainee email and names from TIS; updates are propagated to the Cognito account                  |
| Duplicate Accounts      | Multiple Cognito accounts linked to one trainee; de-duplicated when the main account is clear    |
| MFA Type                | `EMAIL_OTP`, `NO_MFA`, `SMS_MFA`, `SOFTWARE_TOKEN_MFA`; stored in `custom:mfaType`               |
| MAU                     | Monthly Active Users — Cognito billing metric; `adminGetUser()` calls contribute to it           |
| User Status             | Cognito account status (e.g. `CONFIRMED`, `FORCE_CHANGE_PASSWORD`), or `NO_ACCOUNT`              |
| Beta Participant Group  | Cognito user group for trainees enrolled in beta features                                        |
| Reconcile               | Job that syncs all Cognito users into `AccountDetails`, soft deletes orphaned records, publishes a refresh, then permanently deletes soft deleted records last modified 6+ months ago |
| Publish Refresh         | Job that republishes account update events (and delete events for soft deleted accounts) so downstream services can refresh their data; never modifies records |
| Profile Sync            | Request to re-sync a trainee's TIS `Person` data into TIS Self-Service                           |
| Profile Move            | Relocation of a trainee's TSS data from one TIS ID to another                                    |
| Trainee Support         | Admin users with `trainee-support:*` authorities who manage trainee accounts                     |

## Summary

1. Respect the existing architecture and package structure.
2. Back every change with unit tests AND integration tests.
3. Follow DRY, YAGNI, and encapsulation principles.
4. Keep controllers and listeners thin, services focused, Cognito access in `CognitoService`, and
   mapping in MapStruct.
5. Run `./gradlew check` to validate before finishing.
