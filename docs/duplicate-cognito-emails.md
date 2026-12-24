# Duplicate Cognito Email Addresses

Status: **WI-1 to WI-5, WI-7 and the service part of WI-6 implemented**, the rest is proposed. This
is the reference for follow-up PRs after PR 1 (`fix/displacedAccountEmail`).

Implementation note for WI-1 to WI-3: ownership is decided in `UserAccountService` from Cognito
data, not in the repository from MongoDB rows, which don't record who is verified or linked and may
be stale. Non-owners are upserted with no email, so the repository and `AccountDetailsUpsertRequest`
are unchanged.

Related: [abandoned-accounts.md](abandoned-accounts.md), which covers deleting the unused accounts
that cause most duplicates.

## 1. Summary

The trainee Cognito user pool can hold several user accounts with the same email address. At most
one of them has a verified email. `AccountDetails` in MongoDB can only store an email on one row
(unique sparse index), and several code paths resolve an email to "the first match" in Cognito.
The service therefore needs a single, deterministic rule for which account owns an email, and every
read and write path must apply it.

## 2. Background

### 2.1 How duplicates arise

| Fact | Source |
|------|--------|
| Self sign-up is enabled in the prod trainee pool (no `allow_admin_create_user_only`). | `tis-ops/terraform/environments/prod/trainee/cognito/main-v4.tf` |
| The pre sign-up trigger only allows sign-up if the email matches a trainee profile. | `tis-lambda/tis-trainee-pre-sign-up-trigger` |
| The post confirmation/authentication trigger sets `custom:tisId` and `custom:mfaType` **only when `email_verified` is true**. | `tis-lambda/tis-trainee-post-confirmation-trigger` |
| Cognito only enforces uniqueness for **verified** emails. When a verified email is assigned to one account, other holders keep the email but become unverified. | Cognito behaviour. **Confirm** against the pool's `username_attributes`/`alias_attributes` (module `TIS-TERRAFORM-MODULE-COGNITO` v2.19.0, not cloned). |

Typical sequence:

1. A trainee has account **A** (`custom:tisId` set, verified, MFA set up) with email `Y`.
2. TIS changes their email to `X`. `tis-trainee-details` is updated first.
3. The trainee self signs up with `X`, which creates account **B**. The pre sign-up check passes
   because the profile now has `X`. B is never confirmed, or is confirmed but not linked, so it
   has no `custom:tisId`.
4. The contact details update for A then hits B (see abandoned-accounts.md). Alternatively, A is
   later given `X` as a verified email, which leaves B holding `X` unverified.

### 2.2 Production evidence (December 2026)

- 105,385 `AccountDetails` rows, 3 with no email:
  - 1 orphan: the sub no longer exists in Cognito (missed delete event, fixed by the PR 2 reconcile).
  - 2 duplicate pairs: A (tisId, verified, recent logins) holds the email in MongoDB, and B (no
    tisId, unverified, last login June 2026) has no email in MongoDB.
- Several `The email '<X>' is already in use by user '<B>'.` errors from contact details updates.

## 3. Ownership Rule

An email is **owned** by exactly one account, chosen in this order:

1. The holder with `email_verified = true`. Cognito allows at most one.
2. Otherwise, the holder with `custom:tisId`.
3. Otherwise, the most recently modified holder (`UserLastModifiedDate`).

Non-owners are stored in `AccountDetails` with `email = null` and published downstream with no email.
Every Cognito lookup by email returns the owner.

## 4. Current Behaviour

| Location | Behaviour with duplicates | Impact |
|----------|---------------------------|--------|
| `CognitoService.getUser(email)` | `ListUsers` with filter `email="X"`, returns `users.get(0)`, order undefined. | Any caller may receive B. |
| `CognitoService.getUserDetails(email)` callers: `getUserAccountDetails`, `updateContactDetails`, `identifyMainAccount`, `resetUserAccountMfa`, `deleteCognitoAccount` | Act on whichever account `getUser` returned. | Admin UI details may show B. Contact details updates fail. De-duplication gives up. Metrics are recorded against the wrong account. |
| `Admin*` APIs with `username = email` (delete, MFA reset, groups, logins, fallback) | Resolve to the verified holder (A). | Reads and writes can target different accounts within one request. |
| `getUserDetails` MFA fallback | Calls `AdminGetUser`, then `updateAttributes(username, custom:mfaType)`. If called with B's **sub**, this writes to B. | Produces an `AdminUpdateUserAttributes` event for B (see next row). |
| `updateAccountDetails` event upsert, **PR 1** | Any event for B upserts `email = X` and displaces A (A's email set to null and published). | **MongoDB and downstream services lose A's email.** On `main` this fails with `E11000`, retries and ends in the DLQ instead. |
| `reconcileAccountDetails`, **PR 1**, A and B on the same page | `unsetStaleEmails` clears both rows, then both upserts set `X`, giving `E11000` in the unordered bulk write. | `BulkOperationException` aborts the reconcile before soft delete and publish. |
| `reconcileAccountDetails`, **PR 1**, A and B on different pages | The later page displaces the earlier one. | If B comes later, A's email is removed and then published as null. |
| EventBridge rule and `updateAccountDetails` | The rule forwards `ConfirmSignUp`, but the handler matches `SignUp`. `VerifyUserAttribute` is not forwarded. | Changes in verification, which change ownership, are not seen until the next reconcile. |

## 5. Work Required

### WI-1: Expose verification state

- Add `emailVerified` (boolean) to `UserAccountDetailsDto` and both `UserAccountDetailsMapper` methods.
- Add `emailVerified` to `AccountDetailsUpsertRequest`. It is used only to make the decision and
  is not persisted unless a later need appears (YAGNI).
- Map `email_verified` in `reconcileAccountDetails` and `updateAccountDetails`.

### WI-2: Ownership-aware single upsert (`upsertBySub`)

- `emailVerified = true`: keep PR 1 behaviour and displace any other holder.
- `emailVerified = false`:
  - If no other active row holds the email, set it.
  - If another active row holds it, store this account with `email = null`, don't displace anyone,
    and log at INFO with both subs.
- Soft deleted rows (PR 2) are never displaced or modified.

### WI-3: Ownership-aware bulk upsert (`bulkUpsertBySub`)

- Within a page, group requests by email. Apply the ownership rule and set `email = null` on
  non-owners **before** building the bulk operations, so `E11000` cannot occur between them.
- Across pages, apply the WI-2 rules: verified requests displace, unverified requests only take
  free emails. Process the verified requests in a page before the unverified ones.
- Count and log the emails with more than one holder. This becomes the WI-7 metric.

### WI-4: Deterministic email lookup in `CognitoService`

- Add `listUsersByEmail(String email)`, which returns all matches and pages if needed.
- `getUser(email)` returns the owner under the ownership rule. Log a WARN with all subs when there
  is more than one holder. Lookups by sub are unchanged.
- This makes the admin UI details page consistent with the `Admin*` actions, which already resolve
  to the verified holder.
- The callers listed in section 4 then get the owner with no further change. abandoned-accounts.md
  uses `listUsersByEmail` to find blocking accounts.

### WI-5: Avoid side-effect writes to non-owners

- `deleteCognitoAccount` reads the MFA type only for metrics. If `custom:mfaType` is missing, the
  `getUserDetails` fallback writes it to the account just before deleting it. This emits a pointless
  `AdminUpdateUserAttributes` event and adds to MAU.
- Add a read-only option to the fallback (no `custom:mfaType` backfill) and use it in
  `deleteCognitoAccount`.

### WI-6: Event coverage

- `updateAccountDetails`: also handle `ConfirmSignUp` (keep `SignUp` for safety).
- `tis-ops` EventBridge rule (`modules/tis-trainee/modules/messaging/eventbridge.tf`): add
  `VerifyUserAttribute`, plus `AdminConfirmSignUp` if it is used. Confirm the exact event names in
  CloudTrail first.

### WI-7: Observability

- Add a reconcile metric/log for the number of emails with more than one holder, listing the subs
  at INFO.
- Add a counter for WI-2 "unverified holder kept without email" decisions.

### WI-8 (optional): Admin UI visibility

- `GET /api/user-account/details/{email}` returns the other holders' subs, statuses and
  verification flags, so Trainee Support can see duplicates.
- `tis-admins-ui` shows them on Person → Support, with delete by sub (see abandoned-accounts.md WI-4).

## 6. Acceptance Criteria

1. **Given** A (verified) holds `X` in MongoDB and B (unverified) also has `X` in Cognito,
   **when** an `AdminUpdateUserAttributes` event for B is processed,
   **then** A keeps `X`, B is stored with no email, and no event is published for A.
2. **Given** B (unverified) holds `X` in MongoDB,
   **when** an event for A (verified, email `X`) is processed,
   **then** A gets `X`, B's email is removed, and B is published with no email before A is published.
3. **Given** A (verified) and B (unverified) share `X` on the **same** ListUsers page,
   **when** reconcile runs,
   **then** it completes without `E11000`, A has `X`, and B has no email.
4. **Given** A (verified) and B (unverified) share `X` on **different** pages, in either order,
   **when** reconcile runs,
   **then** A has `X` and B has no email.
5. **Given** two unverified holders and no verified one, one with `custom:tisId`,
   **when** reconcile runs,
   **then** the holder with `custom:tisId` has `X`.
6. **Given** A and B share `X`,
   **when** `CognitoService.getUser("X")` is called repeatedly,
   **then** A is always returned and a WARN lists both subs.
7. **Given** A and B share `X`,
   **when** the admin UI loads details for `X`,
   **then** the details (including trainee ID and MFA) are A's.
8. **Given** an account without `custom:mfaType`,
   **when** it is deleted via `deleteCognitoAccount`,
   **then** no `AdminUpdateUserAttributes` is issued before the delete.
9. **Given** a `ConfirmSignUp` event,
   **when** it is processed,
   **then** account details are upserted rather than logged as unexpected.
10. **Given** no duplicates,
    **when** `./gradlew check` runs,
    **then** all existing tests pass, with no behaviour change beyond the above.

## 7. Testing Notes

- **Unit tests:**
  - `CognitoServiceTest`: owner selection for every rule branch, plus the WARN when there are
    several holders.
  - `UserAccountDetailsMapperTest`: `emailVerified`.
  - `UserAccountServiceTest`: event and reconcile mapping of `emailVerified`; the WI-5 lookups.
- **Integration tests (Testcontainers MongoDB):** `AccountDetailsRepositoryImplTest` for
  `upsertBySub` and `bulkUpsertBySub`, covering verified/unverified in both arrival orders, the
  same page, and different pages.
- **Integration tests (LocalStack):** `CognitoEventListenerIntegrationTest` for scenario 1.

## 8. Sequencing

The silent overwrite (A loses its email when B is upserted) already exists on `main`; PR 1 does not
introduce it (see section 4). The `E11000`/DLQ failures seen in prod come from contact details
updates in Cognito, not from the `AccountDetails` upsert. The only PR 1 difference is the
same-page reconcile row, which aborts on both branches.

Recommendation: release PR 1 as is and do WI-1 to WI-3 as the next PR. Deleting the 2 known B accounts
(abandoned-accounts.md §5 WI-6) removes the current exposure whichever PR ships first.

Then WI-4 and WI-5 in one PR, followed by WI-6 (service plus `tis-ops`), WI-7, and optionally WI-8.

## 9. Open Questions

- ~~Pool sign-in configuration~~: preprod uses `username_attributes = email` (no aliases). Confirm
  prod matches, and confirm that a verified assignment succeeds while an unverified holder exists.
- Is the `ListUsers` filter order stable? This doesn't matter once WI-4 is done.
- Exact CloudTrail event names for confirmation and attribute verification.





