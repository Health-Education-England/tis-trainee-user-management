# Abandoned Cognito Accounts

Status: **WI-1 to WI-3 implemented** on `fix/abandonedDuplicated` (WI-3 without the optional
clean-up), not yet reviewed or released. The rest is proposed. See [Progress](#progress).

"PR 1" is #206 (`fix/displacedAccountEmail`), merged 21 December 2026. "PR 2" is #204
(`feat/handleAccountDelete`, soft delete), still open.

Related: [duplicate-cognito-emails.md](duplicate-cognito-emails.md). This document depends on its
WI-1 (`emailVerified`) and WI-4 (`listUsersByEmail`, owner resolution), which are both implemented on
the same branch.

## Progress

As of 24 December 2026.

| Item | Status | Remaining |
|------|--------|-----------|
| WI-1 Classifier | Implemented | Confirm the thresholds (§9). |
| WI-2 Contact details conflicts | Implemented | Alarm on `account.email.conflict` (see below). |
| WI-3 De-duplication | Implemented | Optional clean-up of abandoned holders not built. |
| WI-4 Trainee Support deletion | Not started | Service response and `tis-admins-ui`. |
| WI-5 Bulk clean-up job (optional) | Not started | All. The policy already supports the grace period. |
| WI-6 One-off remediation | Not confirmed | Operational, needs prod access. |
| WI-7 Sign-up prevention (optional) | Not started | `tis-lambda`. |

The problems in §4: P1, P2, P3 and P5 are fixed on the branch. P4 needs WI-4.

### Before this branch can be released

1. Open a PR. CI must run `./gradlew check` with the real TIS libraries. So far the full check has only
   passed locally with `-PstubTisLibs` (see the README), which replaces the TIS security and profile
   client libraries with stubs.
2. Add an alarm on the `account.email.conflict` metric. Genuine conflicts are now acknowledged and no
   longer reach the DLQ, so without an alarm nobody is told that the trainee's update was dropped.
3. Agree the merge order with #204. The two branches conflict in `UserAccountService`, the
   `AccountDetails` repository classes and their tests. Whichever merges second must:
   - keep both the email ownership rule and the soft delete rules when resolving
     `updateAccountDetails` and `reconcileAccountDetails`;
   - bump the version again, as both branches use `2.15.0`.

## 1. Summary

Self sign-up leaves Cognito accounts that were never confirmed or never linked to a trainee. These
**abandoned accounts** can hold a trainee's new email address. They then block contact details
updates for the trainee's real account, and the failed messages end in the DLQ. They also block
de-duplication and confuse Trainee Support. The service should recognise abandoned accounts and
delete them when they get in the way. Optionally, it can clean them up in bulk.

## 2. Definition

An account is **abandoned** only if **all** of these are true:

| # | Condition | Why |
|---|-----------|-----|
| 1 | No `custom:tisId`. | Linked accounts belong to a trainee and are handled by de-duplication. |
| 2 | `email_verified` is not `true`. | A verified account can sign in by email and owns it. |
| 3 | No successful sign-in within the inactivity period (default `P90D`). | Protects accounts still in use. Uses the existing `getLastSuccessfulSignIn`. |
| 4 | Created before the grace period (default `P7D`). Not applied to contact details conflicts (see §5 WI-2). | Protects sign-ups in progress. Confirmation codes expire after 24 hours. |

Both periods are configurable under `application.accounts.abandoned.*`. The environment variables that
override them are not in `.aws/task-definition-template.json`, so deployed environments use the
defaults until they are added there.

These are **never** abandoned:
- any account with `custom:tisId`, including admin-created `FORCE_CHANGE_PASSWORD` accounts;
- any account with a verified email.

Verified accounts without `custom:tisId` are out of scope. They arise when profile linking fails, for
example when several profiles share the email, and need a separate investigation.

## 3. How They Arise

- **Unconfirmed self sign-up.** The pre sign-up trigger accepts any email that matches a trainee
  profile. If the trainee never confirms, the account stays `UNCONFIRMED` and unverified, with no
  `custom:tisId`. The post confirmation trigger skips linking unverified emails.
- **Confirmed but unlinked, then unverified.** The sign-up is confirmed but linking finds no
  profile. Later the same email is verified on the trainee's real account, so Cognito marks this
  one unverified. These are the 2 known prod duplicate pairs.
- **Race with a TIS email change.** `tis-trainee-details` gets the new email before user management
  updates Cognito. During that window the trainee can sign up with the new email.

## 4. Problems Caused

| # | Problem | Where |
|---|---------|-------|
| P1 | Contact details email update throws `The email '<X>' is already in use by user '<B>'.`, retries and ends in the DLQ. The real account keeps the old email. | `UserAccountService.updateContactDetails` |
| P2 | The same check can wrongly fail when the real account **already** has `X`, if the email lookup happens to return B first. | `updateContactDetails` → `CognitoService.getUser` |
| P3 | De-duplication gives up if the current email lookup returns B, then throws "unable to update contact details", which also ends in the DLQ. | `identifyMainAccount` |
| P4 | Trainee Support can't remove B. The UI deletes by email, which resolves to the verified holder. | `tis-admins-ui` Person → Support |
| P5 | Under PR 1, any event for B can take the email from the real account in MongoDB. | See duplicate-cognito-emails.md §4 |

## 5. Work Required

### WI-1: Abandoned account classifier

**Implemented** in `AbandonedAccountPolicy` and `AbandonedAccountProperties`.

- Add a small component in `service/`, for example `AbandonedAccountPolicy`, that takes a
  `UserType` (or `UserAccountDetailsDto` with `emailVerified`) and returns a classification:
  `ABANDONED`, `ACTIVE`, or `LINKED`, with the reason for logging.
- Bind the configuration with `@ConfigurationProperties`. Make the grace period optional per call.
- Check the sign-in history last, because it costs extra Cognito calls (rate limited at 5 per
  second). Run it only for candidates that pass conditions 1 and 2.

### WI-2: Contact details conflict handling (`updateContactDetails`)

**Implemented.** Audit event types: `ABANDONED_ACCOUNT_DELETED` and `EMAIL_UPDATE_CONFLICT`. Metrics:
`account.abandoned.delete` and `account.email.conflict`.

Replace the single-account check with:

1. Call `cognitoService.listUsersByEmail(newEmail)`.
2. If the target account is in the list, take the "email unchanged" path and update names only.
   This fixes P2.
3. For each other holder:
   - **Abandoned** (grace period not applied): delete it with `deleteCognitoAccount(sub)`, record
     an audit `AccountEvent` (new type, for example `ABANDONED_ACCOUNT_DELETED`, with trainee ID,
     deleted sub and email), and increment a metric.
   - **Not abandoned**: a genuine conflict.
4. No genuine conflicts: continue with the current update path, which sets the email and
   `email_verified=true`, audits, and publishes the email update event.
5. Genuine conflict: log a WARN with both subs and the trainee ID, increment a metric, record an
   audit event, and **return without throwing**. The data in TIS needs fixing, and retrying can't
   help. Alerting replaces the DLQ for this case.

Notes:
- **Implemented decision, mixed holders:** every holder is classified before anything is deleted. If
  any holder is a genuine conflict then no holder is deleted, even the abandoned ones, so the update
  makes no changes at all.
- **Implemented decision, inactivity period:** the inactivity period still applies on this path. An
  unlinked, unverified account that signed in recently is treated as a genuine conflict.
- **Implemented decision, sign-up in progress:** the grace period is not applied here, so an
  in-progress sign-up holding the email can be deleted. The trainee keeps their real account, which
  now has the new email.
- Sign-in history requests that are rate limited are retried a limited number of times. If they
  are still rate limited, the update fails and is retried as a whole, rather than treating the
  account as never signed in.
- Abandoned holders are deleted using the details already returned by `listUsersByEmail`, so they
  are not looked up again (no extra `ListUsers` or `AdminGetUser` call).
- `deleteCognitoAccount(sub)` relies on `AdminDeleteUser` accepting the sub as username. It already
  does this for de-duplication.
- Nothing is written to B before it is deleted. Deletes by username use the read-only MFA lookup
  from duplicate-cognito-emails.md WI-5, and abandoned holders are not looked up at all.
- MongoDB and downstream services are updated through the normal events: `AdminDeleteUser` for B
  (a permanent delete until PR 2 makes it a soft delete) and `AdminUpdateUserAttributes` for the
  target. With PR 1 these can arrive in either order safely.

### WI-3: De-duplication

- `identifyMainAccount`: find the current email's holders with `listUsersByEmail` and keep only the
  duplicates in `accountIds`. Abandoned holders of the current email are never in `accountIds`,
  because they have no tisId, so they no longer get in the way (P3). **Implemented.**
  - One duplicate holds the email: it is the main account.
  - Several duplicates hold it: the verified one is the main account. If none is verified, the
    main account is uncertain and nothing is deleted.
  - This avoids the `AdminGetUser` fallback (MAU) that `getUserDetails(email)` could trigger.
  - If no duplicate holds the current email, nothing is deleted and the message still ends in the
    DLQ, as before.
- Optional, **not implemented**: also delete abandoned holders of the current email, using the WI-2
  step 3 logic.

### WI-4: Trainee Support deletion by sub

- The service endpoint `DELETE /api/user-account/{username}` already accepts a sub.
- `tis-admins-ui` needs a way to target a specific account. Build on duplicate-cognito-emails.md
  WI-8 (other holders on the details response) and add a "Delete" action per holder that calls the
  endpoint with the sub.
- Show the WI-1 classification so support staff can see why an account is safe to delete.

### WI-5 (optional, phase 2): Bulk clean-up job

- Add `POST /api/internal/account-details/jobs/delete-abandoned?dryRun=true`, following the
  reconcile and publish-refresh jobs.
- Page through `ListUsers`. Apply WI-1 **with** the grace period. Delete candidates with
  throttling, unless `dryRun`.
- Log and return the counts: scanned, candidates, deleted, skipped (with reason).
- Run with `dryRun=true` in prod first to size the problem. Schedule it only after reviewing the
  dry-run output.

### WI-6: One-off remediation

1. Delete the 2 known B accounts from the prod duplicate pairs. Releasing WI-2 does not do this: A
   already holds the email, so a contact details update never looks at B.
   `aws cognito-idp admin-delete-user --user-pool-id <pool> --username <B sub/username>`.
2. Find the contact details DLQ messages containing `is already in use by user`. For each one,
   confirm the blocking account matches §2, delete it, then redrive the message. Once WI-2 is
   released, redriving is enough, because abandoned holders are deleted automatically.
3. Once PR 2 is released, run reconcile to tidy MongoDB and publish deletes.

### WI-7 (optional): Prevention in `tis-lambda`

In the pre sign-up trigger, reject a sign-up when a linked account already exists for the matched
trainee ID. Show a message such as "You already have an account, sign in with your previous email or
contact support". This needs a lookup by trainee ID, either through a user management internal
endpoint or `ListUsers` on `custom:tisId`. Check that this attribute can be filtered on first,
because custom attributes usually can't be.

## 6. Acceptance Criteria

| Criterion | Status |
|-----------|--------|
| 1, 2, 3, 4, 7 | Met, with unit and integration tests. |
| 5 | The grace period is unit tested in the policy. The job (WI-5) is not built. |
| 6 | Not started (WI-5). |
| 8 | Partly met. A delete event is published, but the row is permanently deleted until PR 2. |
| 9 | Met locally with stubbed TIS libraries, to be confirmed in CI. |

1. **Given** trainee account A (tisId, verified) has email `Y`, and abandoned account B has `X`,
   **when** a contact details update sets the trainee's email to `X`,
   **then** B is deleted, A's email becomes `X` (verified), an `ABANDONED_ACCOUNT_DELETED` audit
   event and the email update event are recorded, and the message is acknowledged.
2. **Given** A already has verified `X` and abandoned B also has `X`,
   **when** a contact details update with `X` and new names is processed,
   **then** only A's names are updated and no "already in use" error occurs.
3. **Given** another trainee's linked account C holds `X`,
   **when** the contact details update sets the trainee's email to `X`,
   **then** nothing is deleted or updated, a WARN and a metric record the conflict, and the
   message is **not** retried.
4. **Given** B has no tisId and is unverified, but signed in successfully within the inactivity
   period,
   **when** a contact details update targets `X`,
   **then** B is treated as a genuine conflict and is not deleted.
5. **Given** B has no tisId and is unverified, and was created 1 hour ago,
   **when** the bulk clean-up job runs,
   **then** B is skipped (grace period).
6. **Given** the bulk clean-up job is run with `dryRun=true`,
   **when** it completes,
   **then** no accounts are deleted and the counts are logged and returned.
7. **Given** a trainee with two linked accounts, whose current email is also held by abandoned B,
   **when** a contact details update is processed,
   **then** de-duplication keeps the account that owns the current email and does not throw.
8. **Given** any deletion made by this work,
   **when** the `AdminDeleteUser` event is processed,
   **then** the MongoDB row is soft deleted and a delete event is published (PR 2 behaviour).
9. **Given** none of the above conditions,
   **when** `./gradlew check` runs,
   **then** all existing tests pass.

## 7. Testing Notes

- **Unit tests:**
  - `AbandonedAccountPolicyTest`: every condition, both periods, and the grace period toggle.
  - `UserAccountServiceTest`: WI-2 branches (abandoned, genuine conflict, mixed holders, target
    already holding the email) and WI-3.
- **Integration tests:**
  - `ContactDetailsListenerIntegrationTest`: genuine conflict doesn't redeliver; abandoned holder
    deleted then target updated.
  - Internal resource test for the clean-up job, including `dryRun`.
- **Metrics:** check the new counters in `MetricsServiceTest`.

## 8. Sequencing

1. ~~duplicate-cognito-emails.md WI-1 and WI-4, WI-1 to WI-3 here~~: implemented on
   `fix/abandonedDuplicated`. Release it after the steps in [Progress](#progress).
2. WI-6 steps 1 and 2: operational, can be done now.
3. WI-6 step 3, once PR 2 is released.
4. WI-4 (service + `tis-admins-ui`).
5. WI-5 dry-run, then scheduling.
6. WI-7.

Version bumps follow CLAUDE.md: new behaviour gives a minor bump, fix-only PRs a patch bump.

## 9. Open Questions

- Thresholds: are `P90D` inactivity and `P7D` grace right? They can be overridden with the
  `ABANDONED_ACCOUNT_INACTIVITY_PERIOD` and `ABANDONED_ACCOUNT_GRACE_PERIOD` environment variables.
  Should conflict deletion ignore the inactivity period too, given the account has no tisId and is
  unverified? Currently it does not (see WI-2 notes).
- Is deleting an in-progress sign-up during a contact details update acceptable? The trainee keeps
  their real account, which now has the new email. Currently it is deleted (see WI-2 notes).
- What should happen when the trainee's own account already holds the new email but it is unverified?
  Currently only the names are updated, so the email stays unverified and no conflict is recorded,
  even if another account holds the same email verified.
- Audit: does Trainee Support need to see `ABANDONED_ACCOUNT_DELETED` events in the admin UI?
- Cognito quotas for `AdminDeleteUser` and `AdminListUserAuthEvents` at bulk clean-up volume.

