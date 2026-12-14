/*
 * The MIT License (MIT)
 *
 * Copyright 2022 Crown Copyright (Health Education England)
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

package uk.nhs.tis.trainee.usermanagement.service;

import static uk.nhs.tis.trainee.usermanagement.enumeration.MfaType.NO_MFA;

import com.mongodb.bulk.BulkWriteResult;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminAddUserToGroupRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminDeleteUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminListUserAuthEventsRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminListUserAuthEventsResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminRemoveUserFromGroupRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminSetUserMfaPreferenceRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AuthEventType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventResponseType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ListUsersRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ListUsersResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.TooManyRequestsException;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserNotFoundException;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserStatusType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserType;
import uk.nhs.tis.trainee.usermanagement.dto.CognitoEventDto;
import uk.nhs.tis.trainee.usermanagement.dto.EmailUpdateEventDto;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;
import uk.nhs.tis.trainee.usermanagement.dto.UserLoginDetailsDto;
import uk.nhs.tis.trainee.usermanagement.enumeration.MfaType;
import uk.nhs.tis.trainee.usermanagement.mapper.AccountEventMapper;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;
import uk.nhs.tis.trainee.usermanagement.model.AccountEventType;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepository;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertRequest;
import uk.nhs.tis.trainee.usermanagement.repository.AccountEventRepository;

/**
 * A service for accessing user account data.
 */
@Slf4j
@Service
public class UserAccountService {

  private static final String NO_ACCOUNT = "NO_ACCOUNT";
  private static final Integer MAX_LOGIN_EVENTS = 10;

  private static final String ATTRIBUTE_EMAIL = "email";
  private static final String ATTRIBUTE_EMAIL_VERIFIED = "email_verified";
  private static final String ATTRIBUTE_FAMILY_NAME = "family_name";
  private static final String ATTRIBUTE_GIVEN_NAME = "given_name";
  private static final String ATTRIBUTE_MFA_TYPE = "custom:mfaType";
  private static final String ATTRIBUTE_SUB = "sub";
  private static final String ATTRIBUTE_TIS_ID = "custom:tisId";

  private static final Duration RECONCILE_BUFFER = Duration.ofMinutes(5);
  private static final Period DELETED_RETENTION = Period.ofMonths(6);

  private final MetricsService metricsService;

  private final CognitoService cognitoService;
  private final String userPoolId;

  private final AuditService auditService;
  private final EventPublishService eventPublishService;
  private final AccountEventRepository accountEventRepository;
  private final AccountDetailsRepository accountDetailsRepository;
  private final AccountEventMapper accountEventMapper;

  UserAccountService(CognitoService cognitoService,
      @Value("${application.aws.cognito.user-pool-id}") String userPoolId,
      EventPublishService eventPublishService, MetricsService metricsService,
      AuditService auditService, AccountEventRepository accountEventRepository,
      AccountDetailsRepository accountDetailsRepository, AccountEventMapper accountEventMapper) {
    this.cognitoService = cognitoService;
    this.userPoolId = userPoolId;
    this.eventPublishService = eventPublishService;
    this.metricsService = metricsService;
    this.auditService = auditService;
    this.accountEventRepository = accountEventRepository;
    this.accountDetailsRepository = accountDetailsRepository;
    this.accountEventMapper = accountEventMapper;
  }

  /**
   * Get the user account details for the account associated with the given username.
   *
   * <p><b>Warning</b>: this will contribute to monthly active user (MAU) count for the purposes of
   * billing.
   *
   * @param username The username for the account.
   * @return The user account details.
   */
  public UserAccountDetailsDto getUserAccountDetails(String username) {
    log.info("Retrieving user with username '{}'.", username);

    try {
      return cognitoService.getUserDetails(username);
    } catch (UserNotFoundException e) {
      log.info("User '{}' not found.", username);
      return UserAccountDetailsDto.builder()
          .mfaStatus(NO_ACCOUNT)
          .userStatus(NO_ACCOUNT)
          .build();
    }
  }

  /**
   * Update the Contact Details for the given user account.
   *
   * @param userId    The ID of the user account.
   * @param newEmail  The new email to be used.
   * @param forenames The new forenames to be used.
   * @param surname   The new surname to be used.
   */
  public void updateContactDetails(String userId, String newEmail, String forenames,
      String surname) {
    log.info("Updating email to '{}' for user '{}'.", newEmail, userId);

    try {
      // Verify that the new email is not already used.
      UserAccountDetailsDto existingUser = cognitoService.getUserDetails(newEmail);
      String existingUserId = existingUser.getId();

      if (existingUserId.equals(userId)) {
        log.info("The email for this user has not changed, skipping email update.");
        List<AttributeType> attributeTypes = getModifiedAttributes(existingUser, forenames,
            surname);

        if (attributeTypes.isEmpty()) {
          log.info("The attributes for user '{}' have not changed, skipping attribute update.",
              userId);
        } else {
          cognitoService.updateAttributes(userId, attributeTypes);
        }
      } else {
        String message = String.format("The email '%s' is already in use by user '%s'.", newEmail,
            existingUserId);
        throw new IllegalArgumentException(message);
      }
    } catch (UserNotFoundException e) {
      UserAccountDetailsDto existingUser = getUserAccountDetails(userId);
      List<AttributeType> attributeTypes = getModifiedAttributes(existingUser, forenames, surname);

      // If an existing user was not found then the new email address can be used.
      attributeTypes.add(AttributeType.builder().name(ATTRIBUTE_EMAIL).value(newEmail).build());
      attributeTypes.add(
          AttributeType.builder().name(ATTRIBUTE_EMAIL_VERIFIED).value("true").build());
      cognitoService.updateAttributes(userId, attributeTypes);

      String traineeId = existingUser.getTraineeId();
      String existingEmail = existingUser.getEmail();

      auditService.accountEmailUpdated(userId, traineeId, existingEmail, newEmail);
      eventPublishService.publishEmailUpdateEvent(userId, traineeId, existingEmail, newEmail);
      log.info("Successfully updated email to '{}' for user '{}'.", newEmail, userId);
    }
  }

  /**
   * Get the list of name attributes to update for a user, based on the provided existing and new
   * user details.
   *
   * @param existingUser The existing user details.
   * @param forenames    The new forenames to be used.
   * @param surname      The new surname to be used.
   * @return The list of attributes to be updated.
   */
  private List<AttributeType> getModifiedAttributes(UserAccountDetailsDto existingUser,
      String forenames, String surname) {
    List<AttributeType> attributeTypes = new ArrayList<>();

    if (!Objects.equals(existingUser.getSurname(), surname)) {
      attributeTypes.add(AttributeType.builder()
          .name(ATTRIBUTE_FAMILY_NAME).value(surname)
          .build());
    }

    if (!Objects.equals(existingUser.getForenames(), forenames)) {
      attributeTypes.add(AttributeType.builder()
          .name(ATTRIBUTE_GIVEN_NAME).value(forenames)
          .build());
    }

    return attributeTypes;
  }

  /**
   * Get the list of user login event details for the account associated with the given username.
   *
   * @param username The username for the account.
   * @return The list of user login event details.
   */
  public List<UserLoginDetailsDto> getUserLoginDetails(String username) {
    log.info("Retrieving login events for user with username '{}'.", username);
    AdminListUserAuthEventsRequest request = AdminListUserAuthEventsRequest.builder()
        .userPoolId(userPoolId)
        .username(username)
        .maxResults(MAX_LOGIN_EVENTS) //results are sorted in descending CreationDate order
        .build();

    List<UserLoginDetailsDto> userLoginDetailsList;

    try {
      AdminListUserAuthEventsResponse result = cognitoService.adminListUserAuthEvents(request);
      userLoginDetailsList = getLoginDetailsListFromAuthEvents(result);

    } catch (UserNotFoundException e) {
      log.info("User '{}' not found.", username);
      return List.of();
    }

    return userLoginDetailsList;
  }

  /**
   * Retrieve the list of UserLoginDetailsDtos from the user auth events list.
   *
   * @param authEventsResult the result of the auth events call.
   * @return the list of UserLoginDetailsDtos, or an empty list if no auth events exist.
   */
  private List<UserLoginDetailsDto> getLoginDetailsListFromAuthEvents(
      AdminListUserAuthEventsResponse authEventsResult) {
    List<UserLoginDetailsDto> userLoginDetailsList = new ArrayList<>();
    List<AuthEventType> authEvents = authEventsResult.authEvents();

    authEvents.forEach(authEvent -> {
      String eventId = authEvent.eventId();
      Instant eventDate = authEvent.creationDate();
      String event = authEvent.eventTypeAsString();
      String eventResult = authEvent.eventResponseAsString();
      String device = authEvent.eventContextData().deviceName();
      String challenges = authEvent.challengeResponses().stream()
          .map(it -> it.challengeName() + ":" + it.challengeResponse())
          .collect(Collectors.joining(", "));

      UserLoginDetailsDto eventDto
          = new UserLoginDetailsDto(eventId, eventDate, event, eventResult, challenges, device);
      userLoginDetailsList.add(eventDto);
    });
    return userLoginDetailsList;
  }

  /**
   * Reset the MFA for the given user.
   *
   * @param username The username of the user.
   */
  public void resetUserAccountMfa(String username) {
    log.info("Resetting MFA for user '{}'.", username);

    UserAccountDetailsDto user = cognitoService.getUserDetails(username);
    MfaType mfaType = MfaType.valueOf(user.getMfaStatus());
    metricsService.incrementMfaResetCounter(mfaType);

    AdminSetUserMfaPreferenceRequest request = AdminSetUserMfaPreferenceRequest.builder()
        .userPoolId(userPoolId)
        .username(username)
        .smsMfaSettings(sms -> sms.enabled(false).build())
        .softwareTokenMfaSettings(totp -> totp.enabled(false).build())
        .build();
    cognitoService.adminSetUserMfaPreference(request);

    cognitoService.updateAttributes(username,
        List.of(AttributeType.builder().name(ATTRIBUTE_MFA_TYPE).value(NO_MFA.toString()).build()));
    log.info("MFA reset for user '{}'.", username);
  }

  /**
   * Delete duplicate accounts for a trainee, leaving a single account. Deletion will only be
   * performed if there is enough certainty about which account to keep.
   *
   * @param traineeId    The ID of the trainee.
   * @param accountIds   The list of identified duplicates.
   * @param currentEmail The current email of the trainee.
   * @return The remaining account ID, empty if duplicates could not be deleted.
   */
  public Optional<String> deleteDuplicateAccounts(String traineeId, Set<String> accountIds,
      String currentEmail) {
    log.info("{} accounts found for trainee {}, deleting duplicates. Found: [{}]",
        accountIds.size(), traineeId, String.join(",", accountIds));
    String mainAccount = identifyMainAccount(traineeId, accountIds, currentEmail);

    if (mainAccount == null) {
      log.info("Could not determine the main account for trainee {}, skipping de-duplication.",
          traineeId);
      return Optional.empty();
    }

    accountIds.stream()
        .filter(accountId -> !accountId.equals(mainAccount))
        .forEach(this::deleteCognitoAccount);
    return Optional.of(mainAccount);
  }

  /**
   * Identifies the main account out of multiple duplicates.
   *
   * @param traineeId    The ID of the trainee.
   * @param accountIds   The list of identified duplicates.
   * @param currentEmail The current email of the trainee.
   * @return The main account, based on a set of rules. Null if it could not be determined.
   */
  private String identifyMainAccount(String traineeId, Set<String> accountIds,
      String currentEmail) {
    String currentEmailId = null;

    try {
      UserAccountDetailsDto currentEmailAccount = cognitoService.getUserDetails(currentEmail);
      currentEmailId = currentEmailAccount.getId();
    } catch (UserNotFoundException e) {
      log.info("No existing account found for trainee {} matching current TIS email '{}'.",
          traineeId, currentEmail);
    }

    if (currentEmailId != null && accountIds.contains(currentEmailId)) {
      log.info("Found existing account {} for trainee {} matching current TIS email '{}'.",
          currentEmailId, traineeId, currentEmail);
      return currentEmailId;
    }

    for (String accountId : accountIds) {
      Instant lastSignIn = getLastSuccessfulSignIn(accountId);

      if (lastSignIn == null) {
        log.info("Found successless account {} for trainee {}.", accountId, traineeId);
      }
    }

    return null;
  }

  /**
   * Get the last successful sign-in timestamp for a particular user.
   *
   * @param username The username for the account.
   * @return The timestamp of the last successful sign-in, or null if no success found.
   */
  private Instant getLastSuccessfulSignIn(String username) {
    String paginationToken = null;

    do {
      AdminListUserAuthEventsRequest listAuthRequest = AdminListUserAuthEventsRequest.builder()
          .userPoolId(userPoolId)
          .username(username)
          .nextToken(paginationToken)
          .build();

      try {
        AdminListUserAuthEventsResponse result = cognitoService.adminListUserAuthEvents(
            listAuthRequest);

        Optional<Instant> lastSignIn = result.authEvents().stream()
            .filter(event -> event.eventType().equals(EventType.SIGN_IN))
            .filter(event -> event.eventResponse().equals(EventResponseType.PASS))
            .map(AuthEventType::creationDate)
            .findFirst();

        if (lastSignIn.isPresent()) {
          return lastSignIn.get();
        } else {
          paginationToken = result.nextToken();
        }
      } catch (TooManyRequestsException tmre) {
        try {
          // Cognito requests are limited to 5 per second.
          log.warn("Cognito requests have exceed the limit.", tmre);
          Thread.sleep(200);
        } catch (InterruptedException ie) {
          log.warn("Unable to sleep thread.", ie);
          Thread.currentThread().interrupt();
        }
      }
    } while (paginationToken != null);

    return null;
  }

  /**
   * Delete the account for the given user.
   *
   * @param username The username of the user.
   */
  public void deleteCognitoAccount(String username) {
    log.info("Deleting the Cognito account for user '{}'.", username);
    AdminDeleteUserRequest request = AdminDeleteUserRequest.builder()
        .userPoolId(userPoolId)
        .username(username)
        .build();

    UserAccountDetailsDto user = cognitoService.getUserDetails(username);
    MfaType oldMfaType = MfaType.valueOf(user.getMfaStatus());
    UserStatusType userStatusType = UserStatusType.valueOf(user.getUserStatus());
    metricsService.incrementDeleteAccountCounter(oldMfaType, userStatusType);

    cognitoService.adminDeleteUser(request);
    log.info("Deleted Cognito account for user '{}'.", username);
  }

  /**
   * Add the user to a user group.
   *
   * @param username  The username of the user.
   * @param groupName The group name to add the user to.
   */
  public void enrollToUserGroup(String username, String groupName) {
    log.info("Enrolling user '{}' to the '{}' group.", username, groupName);
    AdminAddUserToGroupRequest request = AdminAddUserToGroupRequest.builder()
        .userPoolId(userPoolId)
        .groupName(groupName)
        .username(username)
        .build();

    cognitoService.adminAddUserToGroup(request);
    log.info("User '{}' has been enrolled to the {} group.", username, groupName);
  }

  /**
   * Remove the user from a user group.
   *
   * @param username  The username of the user.
   * @param groupName The group name to remove the user from.
   */
  public void withdrawFromUserGroup(String username, String groupName) {
    log.info("Withdrawing user '{}' from the '{}' group.", username, groupName);
    AdminRemoveUserFromGroupRequest request = AdminRemoveUserFromGroupRequest.builder()
        .userPoolId(userPoolId)
        .groupName(groupName)
        .username(username)
        .build();

    cognitoService.adminRemoveUserFromGroup(request);
    log.info("User '{}' has been withdrawn from the {} group.", username, groupName);
  }

  /**
   * Get all active user account IDs associated with the given person ID, deleted accounts are
   * excluded.
   *
   * @param personId The person ID to get the user IDs for.
   * @return The found user IDs, or empty if not found.
   */
  public Set<String> getUserAccountIds(String personId) {
    return accountDetailsRepository.findAllActiveByTraineeId(personId).stream()
        .map(AccountDetails::sub)
        .collect(Collectors.toSet());
  }

  /**
   * Get the latest EMAIL_UPDATED account event for the given trainee.
   *
   * @param traineeId The ID of the trainee.
   * @return The latest EMAIL_UPDATED event as a DTO, if any.
   */
  public Optional<EmailUpdateEventDto> getLatestEmailUpdateEvent(String traineeId) {
    return accountEventRepository.findFirstByTraineeIdAndTypeOrderByCreatedDesc(
            traineeId, AccountEventType.EMAIL_UPDATED)
        .map(accountEventMapper::toEmailUpdateEventDto);
  }

  /**
   * Reconcile the account details in the database with the current state of Cognito. This will get
   * all Cognito users and update the database with their details, creating new records for any
   * users that do not already exist in the database. Any active accounts in the database that do
   * not exist in Cognito will be soft deleted, and any personal details on soft deleted accounts
   * (e.g. restored by an upsert racing a deletion) are removed.
   *
   * <p>Once reconciliation completes successfully, all accounts are published to downstream
   * services, including deletions. Soft deleted accounts which were last modified more than six
   * months ago are then permanently deleted. If reconciliation fails then publishing and permanent
   * deletion are skipped.
   */
  public void reconcileAccountDetails() {
    log.info("Reconciling account details with Cognito.");

    Instant startTime = Instant.now();
    String paginationToken = null;

    int modified = 0;
    int inserted = 0;

    do {
      ListUsersRequest request = ListUsersRequest.builder()
          .userPoolId(userPoolId)
          .paginationToken(paginationToken)
          .build();

      ListUsersResponse cognitoResult = cognitoService.listUsers(request);
      List<UserType> users = cognitoResult.users();
      if (users == null || users.isEmpty()) {
        paginationToken = cognitoResult.paginationToken();
        continue;
      }

      List<AccountDetailsUpsertRequest> upsertRequests = users.stream()
          .map(user -> user.attributes().stream()
              .collect(Collectors.toMap(AttributeType::name, AttributeType::value)))
          .map(attributes -> AccountDetailsUpsertRequest.builder()
              .sub(attributes.get(ATTRIBUTE_SUB))
              .email(attributes.get(ATTRIBUTE_EMAIL))
              .traineeId(attributes.get(ATTRIBUTE_TIS_ID))
              .forename(attributes.get(ATTRIBUTE_GIVEN_NAME))
              .surname(attributes.get(ATTRIBUTE_FAMILY_NAME))
              .build())
          .toList();
      BulkWriteResult upsertResult = accountDetailsRepository.bulkUpsertBySub(upsertRequests);
      modified += upsertResult.getModifiedCount();
      inserted += upsertResult.getUpserts().size();
      paginationToken = cognitoResult.paginationToken();
    } while (paginationToken != null);

    // Any accounts which were not updated do not exist, small buffer used for any timing issues.
    long softDeleted = accountDetailsRepository.softDeleteByLastModifiedBefore(
        startTime.minus(RECONCILE_BUFFER));

    // Accounts deleted while reconciling may have had personal details restored by the upsert.
    long cleaned = accountDetailsRepository.removeDeletedPersonalDetails();

    log.info(
        "Reconciliation of account details completed,"
            + "total time taken: {}s, modified: {}, inserted: {}, soft deleted: {}, "
            + "deleted accounts cleaned: {}",
        Duration.between(startTime, Instant.now()).toSeconds(), modified, inserted, softDeleted,
        cleaned);

    publishAccountRefresh(null);

    long purged = accountDetailsRepository.deleteByDeletedIsTrueAndLastModifiedBefore(
        getDeletedRetentionCutoff());
    log.info("Permanently deleted {} accounts deleted more than {} months ago.", purged,
        DELETED_RETENTION.toTotalMonths());
  }

  /**
   * Update the account details based on a Cognito event.
   *
   * @param event The Cognito event containing the account details to update.
   */
  public void updateAccountDetails(CognitoEventDto event) {
    String sub = event.additionalEventData().sub();
    String eventName = event.eventName();
    log.info("Handling {} event for user '{}'.", eventName, sub);

    switch (eventName) {
      case "AdminDeleteUser", "DeleteUser" -> {
        log.info("Soft deleting account details for user '{}'.", sub);
        // Fall back to an existing soft deleted account so redelivered events are re-published.
        accountDetailsRepository.softDeleteBySub(sub)
            .or(() -> accountDetailsRepository.findBySub(sub))
            .ifPresentOrElse(
                account -> eventPublishService.publishAccountDeleteEvent(account.id()),
                () -> log.info("No account details found for user '{}', skipping delete.", sub));
      }
      case "AdminCreateUser", "SignUp", "AdminUpdateUserAttributes", "UpdateUserAttributes" -> {
        UserAccountDetailsDto userDetails = cognitoService.getUserDetails(sub, false, false);
        String email = userDetails.getEmail();
        String traineeId = userDetails.getTraineeId();

        // handle affected account from email update
        // unset email of stale account if email is the same (email should be unique)
        if (email != null && !email.isEmpty()) {
          for (AccountDetails staledAccount : accountDetailsRepository.findByEmailAndSubNot(
              email, sub)) {
            eventPublishService.publishAccountUpdateEvent(staledAccount.id(), staledAccount.sub(),
                null, staledAccount.traineeId(), staledAccount.forename(),
                staledAccount.surname());
          }
        }

        AccountDetails account = accountDetailsRepository.upsertBySub(
            AccountDetailsUpsertRequest.builder()
                .sub(sub)
                .email(email)
                .traineeId(traineeId)
                .forename(userDetails.getForenames())
                .surname(userDetails.getSurname())
                .build());

        eventPublishService.publishAccountUpdateEvent(account.id(), account.sub(),
            account.email(), account.traineeId(), account.forename(), account.surname());
      }
      default -> log.warn("Received unexpected Cognito event '{}', ignoring.", eventName);
    }
  }

  /**
   * Publish the current state of all known accounts to the SNS topic, so the downstream services
   * can refresh their account data. Active accounts are published as updates and soft deleted
   * accounts are published as deletions, no account details are modified or deleted.
   *
   * @param since The earliest lastModified timestamp include in the refresh job;
   *                  if null then refresh all account
   */
  public void publishAccountRefresh(Instant since) {
    log.info("Publish account refresh with startDate '{}'.", since);

    Instant retentionCutoff = getDeletedRetentionCutoff();
    long updatesPublished = 0;
    long deletesPublished = 0;
    long expiredDeletesPublished = 0;

    try (Stream<AccountDetails> accounts = since == null
        ? accountDetailsRepository.findAllBy()
        : accountDetailsRepository.findAllByLastModifiedGreaterThanEqual(since)) {

      Iterator<AccountDetails> it = accounts.iterator();
      while (it.hasNext()) {
        AccountDetails account = it.next();

        if (account.deleted()) {
          eventPublishService.publishAccountDeleteEvent(account.id());
          deletesPublished++;

          Instant lastModified = account.lastModified();
          if (lastModified != null && lastModified.isBefore(retentionCutoff)) {
            expiredDeletesPublished++;
          }
        } else {
          eventPublishService.publishAccountUpdateEvent(account.id(), account.sub(),
              account.email(), account.traineeId(), account.forename(), account.surname());
          updatesPublished++;
        }
      }
    }

    log.info("Publish account refresh completed. {} account updates and {} account deletions "
            + "published, {} of the deletions were more than {} months ago.", updatesPublished,
        deletesPublished, expiredDeletesPublished, DELETED_RETENTION.toTotalMonths());
  }

  /**
   * Get the cutoff timestamp for retaining soft deleted accounts, soft deleted accounts last
   * modified before this timestamp are eligible for permanent deletion.
   *
   * @return The retention cutoff timestamp.
   */
  private Instant getDeletedRetentionCutoff() {
    return ZonedDateTime.now(ZoneOffset.UTC).minus(DELETED_RETENTION).toInstant();
  }
}
