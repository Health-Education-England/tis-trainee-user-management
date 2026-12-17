/*
 * The MIT License (MIT)
 *
 * Copyright 2026 Crown Copyright (Health Education England)
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
 * associated documentation files (the "Software"), to deal in the Software without restriction,
 * including without limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
 * NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

package uk.nhs.tis.trainee.usermanagement.event;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.SQS;

import io.awspring.cloud.sqs.operations.SqsTemplate;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.nhs.tis.trainee.usermanagement.DockerImageNames;
import uk.nhs.tis.trainee.usermanagement.dto.CognitoEventDto;
import uk.nhs.tis.trainee.usermanagement.dto.CognitoEventDto.AdditionalEventData;
import uk.nhs.tis.trainee.usermanagement.dto.EventBridgeEventDto;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;
import uk.nhs.tis.trainee.usermanagement.service.CognitoService;
import uk.nhs.tis.trainee.usermanagement.service.EventPublishService;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class CognitoEventListenerIntegrationTest {

  private static final String COGNITO_EVENTS_QUEUE = UUID.randomUUID().toString();

  private static final String SUB = UUID.randomUUID().toString();
  private static final String TRAINEE_ID = UUID.randomUUID().toString();
  private static final String EMAIL = "deleted@example.com";
  private static final String OTHER_SUB = UUID.randomUUID().toString();
  private static final String OTHER_TRAINEE_ID = UUID.randomUUID().toString();

  @Container
  @ServiceConnection
  private static final MongoDBContainer mongoDBContainer = new MongoDBContainer(
      DockerImageNames.MONGO);

  @Container
  private static final LocalStackContainer localstack = new LocalStackContainer(
      DockerImageNames.LOCALSTACK)
      .withServices(SQS);

  @DynamicPropertySource
  private static void overrideProperties(DynamicPropertyRegistry registry) {
    registry.add("application.aws.sqs.cognito-events", () -> COGNITO_EVENTS_QUEUE);

    registry.add("spring.cloud.aws.region.static", localstack::getRegion);
    registry.add("spring.cloud.aws.credentials.access-key", localstack::getAccessKey);
    registry.add("spring.cloud.aws.credentials.secret-key", localstack::getSecretKey);
    registry.add("spring.cloud.aws.sqs.endpoint",
        () -> localstack.getEndpointOverride(SQS).toString());
    registry.add("spring.cloud.aws.sqs.enabled", () -> true);
  }

  @BeforeAll
  static void setUpBeforeAll() throws IOException, InterruptedException {
    ExecResult result = localstack.execInContainer("awslocal", "sqs", "create-queue",
        "--queue-name", COGNITO_EVENTS_QUEUE);
    assertThat("Failed to create queue: " + result.getStderr(), result.getExitCode(), is(0));
  }

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private SqsTemplate sqsTemplate;

  @Autowired
  private CognitoEventListener cognitoEventListener;

  @MockitoBean
  private CognitoService cognitoService;

  @MockitoBean
  private EventPublishService eventPublishService;

  @AfterEach
  void cleanUp() {
    mongoTemplate.findAllAndRemove(new Query(), AccountDetails.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminDeleteUser", "DeleteUser"})
  void shouldSoftDeleteAccountAndPublishDeleteWhenDeleteEventReceived(String eventName) {
    AccountDetails account = mongoTemplate.insert(AccountDetails.builder()
        .sub(SUB)
        .email(EMAIL)
        .traineeId(TRAINEE_ID)
        .forename("Anthony")
        .surname("Gilliam")
        .build());
    Instant past = Instant.now().minus(Duration.ofMinutes(1)).truncatedTo(ChronoUnit.MILLIS);
    mongoTemplate.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
        Update.update("lastModified", past), AccountDetails.class);

    String message = """
        {
          "id": "%s",
          "detail": {
            "eventName": "%s",
            "eventTime": "%s",
            "additionalEventData": {
              "sub": "%s"
            }
          }
        }
        """.formatted(UUID.randomUUID(), eventName, Instant.now(), SUB);

    sqsTemplate.send(COGNITO_EVENTS_QUEUE, message);

    Query query = Query.query(Criteria.where("sub").is(SUB));

    await()
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(10))
        .ignoreExceptions()
        .untilAsserted(() -> {
          AccountDetails found = mongoTemplate.findOne(query, AccountDetails.class);
          assertThat("Expected account details to be retained.", found, notNullValue());
          assertThat("Unexpected id.", found.id(), is(account.id()));
          assertThat("Unexpected deleted flag.", found.deleted(), is(true));
          assertThat("Unexpected sub.", found.sub(), is(SUB));
          assertThat("Unexpected trainee ID.", found.traineeId(), is(TRAINEE_ID));
          assertThat("Unexpected email.", found.email(), nullValue());
          assertThat("Unexpected forename.", found.forename(), nullValue());
          assertThat("Unexpected surname.", found.surname(), nullValue());
          assertThat("lastModified should be updated.", found.lastModified().isAfter(past),
              is(true));

          verify(eventPublishService).publishAccountDeleteEvent(account.id());
        });
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminUpdateUserAttributes", "UpdateUserAttributes"})
  void shouldNotRestoreOrPublishUpdateWhenAccountDeletedDuringUpdateEvent(String eventName) {
    final AccountDetails account = mongoTemplate.insert(AccountDetails.builder()
        .sub(SUB)
        .email(EMAIL)
        .traineeId(TRAINEE_ID)
        .forename("Anthony")
        .surname("Gilliam")
        .build());

    // Simulate the delete event being handled while the update event is getting the user details.
    when(cognitoService.getUserDetails(SUB, false, false)).thenAnswer(invocation -> {
      cognitoEventListener.handleCognitoEvent(buildEvent("AdminDeleteUser"));
      return UserAccountDetailsDto.builder()
          .id(SUB)
          .email("updated@example.com")
          .traineeId(TRAINEE_ID)
          .forenames("Updated")
          .surname("Name")
          .build();
    });

    cognitoEventListener.handleCognitoEvent(buildEvent(eventName));

    AccountDetails found = mongoTemplate.findOne(Query.query(Criteria.where("sub").is(SUB)),
        AccountDetails.class);
    assertThat("Expected account details to be retained.", found, notNullValue());
    assertThat("Unexpected deleted flag.", found.deleted(), is(true));
    assertThat("Unexpected trainee ID.", found.traineeId(), is(TRAINEE_ID));
    assertThat("Unexpected email.", found.email(), nullValue());
    assertThat("Unexpected forename.", found.forename(), nullValue());
    assertThat("Unexpected surname.", found.surname(), nullValue());

    verify(eventPublishService).publishAccountDeleteEvent(account.id());
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminUpdateUserAttributes", "UpdateUserAttributes"})
  void shouldNotClearOrPublishReusedEmailWhenStaleUpdateEventForDeletedAccount(String eventName) {
    final AccountDetails deleted = mongoTemplate.insert(AccountDetails.builder()
        .sub(SUB)
        .traineeId(TRAINEE_ID)
        .deleted(true)
        .build());
    mongoTemplate.insert(AccountDetails.builder()
        .sub(OTHER_SUB)
        .email(EMAIL)
        .traineeId(OTHER_TRAINEE_ID)
        .build());
    final AccountDetails active = mongoTemplate.findOne(
        Query.query(Criteria.where("sub").is(OTHER_SUB)), AccountDetails.class);

    // The stale user details still contain the email which has since been reused.
    when(cognitoService.getUserDetails(SUB, false, false)).thenReturn(
        UserAccountDetailsDto.builder()
            .id(SUB)
            .email(EMAIL)
            .traineeId(TRAINEE_ID)
            .build());

    cognitoEventListener.handleCognitoEvent(buildEvent(eventName));

    AccountDetails foundActive = mongoTemplate.findOne(
        Query.query(Criteria.where("sub").is(OTHER_SUB)), AccountDetails.class);
    assertThat("Expected active account to be unchanged.", foundActive, is(active));
    AccountDetails foundDeleted = mongoTemplate.findOne(
        Query.query(Criteria.where("sub").is(SUB)), AccountDetails.class);
    assertThat("Expected deleted account to be unchanged.", foundDeleted.deleted(), is(true));
    assertThat("Unexpected deleted account email.", foundDeleted.email(), nullValue());
    assertThat("Unexpected deleted account id.", foundDeleted.id(), is(deleted.id()));

    verifyNoInteractions(eventPublishService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminUpdateUserAttributes", "UpdateUserAttributes"})
  void shouldClearAndPublishDisplacedAccountWhenUpdateEventForActiveAccount(String eventName) {
    final AccountDetails account = mongoTemplate.insert(AccountDetails.builder()
        .sub(SUB)
        .traineeId(TRAINEE_ID)
        .build());
    final AccountDetails displaced = mongoTemplate.insert(AccountDetails.builder()
        .sub(OTHER_SUB)
        .email(EMAIL)
        .traineeId(OTHER_TRAINEE_ID)
        .forename("Other")
        .surname("Trainee")
        .build());

    when(cognitoService.getUserDetails(SUB, false, false)).thenReturn(
        UserAccountDetailsDto.builder()
            .id(SUB)
            .email(EMAIL)
            .traineeId(TRAINEE_ID)
            .build());

    cognitoEventListener.handleCognitoEvent(buildEvent(eventName));

    AccountDetails foundDisplaced = mongoTemplate.findOne(
        Query.query(Criteria.where("sub").is(OTHER_SUB)), AccountDetails.class);
    assertThat("Unexpected displaced account email.", foundDisplaced.email(), nullValue());
    AccountDetails foundAccount = mongoTemplate.findOne(
        Query.query(Criteria.where("sub").is(SUB)), AccountDetails.class);
    assertThat("Unexpected account email.", foundAccount.email(), is(EMAIL));

    InOrder inOrder = inOrder(eventPublishService);
    inOrder.verify(eventPublishService).publishAccountUpdateEvent(displaced.id(), OTHER_SUB, null,
        OTHER_TRAINEE_ID, "Other", "Trainee");
    inOrder.verify(eventPublishService).publishAccountUpdateEvent(account.id(), SUB, EMAIL,
        TRAINEE_ID, null, null);
    verifyNoMoreInteractions(eventPublishService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminCreateUser", "SignUp", "AdminUpdateUserAttributes",
      "UpdateUserAttributes"})
  void shouldNotInsertOrPublishUpdateWhenDeletedBeforeFirstUpsert(String eventName) {
    // Simulate the delete event being handled, before the account details were ever stored, while
    // the create/update event is getting the user details.
    when(cognitoService.getUserDetails(SUB, false, false)).thenAnswer(invocation -> {
      cognitoEventListener.handleCognitoEvent(buildEvent("AdminDeleteUser"));
      return UserAccountDetailsDto.builder()
          .id(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .forenames("Stale")
          .surname("Name")
          .build();
    });

    cognitoEventListener.handleCognitoEvent(buildEvent(eventName));

    assertThat("Unexpected account count.", mongoTemplate.count(new Query(), AccountDetails.class),
        is(1L));
    AccountDetails found = mongoTemplate.findOne(Query.query(Criteria.where("sub").is(SUB)),
        AccountDetails.class);
    assertThat("Expected deleted tombstone to be retained.", found, notNullValue());
    assertThat("Unexpected deleted flag.", found.deleted(), is(true));
    assertThat("Unexpected trainee ID.", found.traineeId(), nullValue());
    assertThat("Unexpected email.", found.email(), nullValue());
    assertThat("Unexpected forename.", found.forename(), nullValue());
    assertThat("Unexpected surname.", found.surname(), nullValue());

    verify(eventPublishService).publishAccountDeleteEvent(found.id());
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminDeleteUser", "DeleteUser"})
  void shouldNotResetTombstoneWhenDeleteEventRedelivered(String eventName) {
    cognitoEventListener.handleCognitoEvent(buildEvent(eventName));
    Instant past = Instant.now().minus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);
    mongoTemplate.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
        Update.update("lastModified", past), AccountDetails.class);

    cognitoEventListener.handleCognitoEvent(buildEvent(eventName));

    AccountDetails found = mongoTemplate.findOne(Query.query(Criteria.where("sub").is(SUB)),
        AccountDetails.class);
    assertThat("Unexpected deleted flag.", found.deleted(), is(true));
    assertThat("lastModified should not be updated.", found.lastModified(), is(past));
    verify(eventPublishService, times(2)).publishAccountDeleteEvent(found.id());
  }

  /**
   * Build a Cognito event for the test sub with the given event name.
   *
   * @param eventName The name of the Cognito event.
   * @return The built event.
   */
  private static EventBridgeEventDto<CognitoEventDto> buildEvent(String eventName) {
    return new EventBridgeEventDto<>(UUID.randomUUID(),
        new CognitoEventDto(eventName, Instant.now(), new AdditionalEventData(SUB)));
  }
}

