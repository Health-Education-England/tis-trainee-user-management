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
import static uk.nhs.tis.trainee.usermanagement.service.AbandonedAccountPolicy.Classification.ABANDONED;

import com.mongodb.bulk.BulkWriteResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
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
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertResult;
import uk.nhs.tis.trainee.usermanagement.repository.AccountEventRepository;

/**
 * A service for accessing user account data.
 */
@Slf4j
@Service
public class UserAccountService {

  private static final String NO_ACCOUNT = "NO_ACCOUNT";
  private static final Integer MAX_LOGIN_EVENTS = 10;
  private static final int MAX_RATE_LIMIT_RETRIES = 5;

  private static final String ATTRIBUTE_EMAIL = "email";
  private static final String ATTRIBUTE_EMAIL_VERIFIED = "email_verified";
  private static final String ATTRIBUTE_FAMILY_NAME = "family_name";
  private static final String ATTRIBUTE_GIVEN_NAME = "given_name";
  private static final String ATTRIBUTE_MFA_TYPE = "custom:mfaType";
  private static final String ATTRIBUTE_SUB = "sub";
  private static final String ATTRIBUTE_TIS_ID = "custom:tisId";

  private final MetricsService metricsService;

  private final CognitoService cognitoService;
  private final String userPoolId;

  private final AuditService auditService;
  private final EventPublishService eventPublishService;
  private final AccountEventRepository accountEventRepository;
  private final AccountDetailsRepository accountDetailsRepository;
  private final AccountEventMapper accountEventMapper;
  private final AbandonedAccountPolicy abandonedAccountPolicy;

  UserAccountService(CognitoService cognitoService,
      @Value("${application.aws.cognito.user-pool-id}") String userPoolId,
      EventPublishService eventPublishService, MetricsService metricsService,
      AuditService auditService, AccountEventRepository accountEventRepository,
      AccountDetailsRepository accountDetailsRepository, AccountEventMapper accountEventMapper,
      AbandonedAccountPolicy abandonedAccountPolicy) {
    this.cognitoService = cognitoService;
    this.userPoolId = userPoolId;
    this.eventPublishService = eventPublishService;
    this.metricsService = metricsService;
    this.auditService = auditService;
    this.accountEventRepository = accountEventRepository;
    this.accountDetailsRepository = accountDetailsRepository;
    this.accountEventMapper = accountEventMapper;
    this.abandonedAccountPolicy = abandonedAccountPolicy;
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
   * <p>Abandoned accounts holding the new email are deleted. If any other account holds the new
   * email then the conflict is recorded and no changes are made, as retrying would not help.
   *
   * @param userId    The ID of the user account.
   * @param newEmail  The new email to be used.
   * @param forenames The new forenames to be used.
   * @param surname   The new surname to be used.
   */
  public void updateContactDetails(String userId, String newEmail, String forenames,
      String surname) {
    log.info("Updating email to '{}' for user '{}'.", newEmail, userId);

    List<UserAccountDetailsDto> emailHolders = cognitoService.listUsersByEmail(newEmail);
    Optional<UserAccountDetailsDto> currentHolder = emailHolders.stream()
        .filter(holder -> userId.equals(holder.getId()))
        .findFirst();

    if (currentHolder.isPresent()) {
      log.info("The email for this user has not changed, skipping email update.");
      List<AttributeType> attributeTypes = getModifiedAttributes(currentHolder.get(), forenames,
          surname);

      if (attributeTypes.isEmpty()) {
        log.info("The attributes for user '{}' have not changed, skipping attribute update.",
            userId);
      } else {
        cognitoService.updateAttributes(userId, attributeTypes);
      }
      return;
    }

    // Throws if the user does not exist, so no other accounts are deleted on their behalf.
    UserAccountDetailsDto existingUser = cognitoService.getUserDetails(userId);
    String traineeId = existingUser.getTraineeId();

    if (!releaseEmail(userId, traineeId, newEmail, emailHolders)) {
      return;
    }

    List<AttributeType> attributeTypes = getModifiedAttributes(existingUser, forenames, surname);
    attributeTypes.add(AttributeType.builder().name(ATTRIBUTE_EMAIL).value(newEmail).build());
    attributeTypes.add(
        AttributeType.builder().name(ATTRIBUTE_EMAIL_VERIFIED).value("true").build());
    cognitoService.updateAttributes(userId, attributeTypes);

    String existingEmail = existingUser.getEmail();

    auditService.accountEmailUpdated(userId, traineeId, existingEmail, newEmail);
    eventPublishService.publishEmailUpdateEvent(userId, traineeId, existingEmail, newEmail);
    log.info("Successfully updated email to '{}' for user '{}'.", newEmail, userId);
  }

  /**
   * Release an email for use by the given user, by deleting any abandoned accounts holding it. No
   * accounts are deleted unless all holders are abandoned.
   *
   * @param userId       The ID of the user the email is needed for.
   * @param traineeId    The ID of the trainee associated with the user.
   * @param email        The email to release.
   * @param emailHolders The other accounts holding the email.
   * @return Whether the email is available for use.
   */
  private boolean releaseEmail(String userId, String traineeId, String email,
      List<UserAccountDetailsDto> emailHolders) {
    List<String> conflictingIds = emailHolders.stream()
        .filter(holder -> abandonedAccountPolicy.classify(holder, false,
            () -> getLastSuccessfulSignIn(holder.getId())) != ABANDONED)
        .map(UserAccountDetailsDto::getId)
        .toList();

    if (!conflictingIds.isEmpty()) {
      log.warn("Unable to update email for user '{}' with trainee ID '{}', the email '{}' is "
          + "already in use by {}.", userId, traineeId, email, conflictingIds);
      metricsService.incrementEmailConflictCounter();
      conflictingIds.forEach(
          id -> auditService.emailUpdateConflicted(userId, traineeId, id, email));
      return false;
    }

    for (UserAccountDetailsDto holder : emailHolders) {
      // The holder's details are already known, so avoid fetching them again before deleting.
      deleteCognitoAccount(holder.getId(), holder);
      metricsService.incrementAbandonedDeleteCounter();
      auditService.abandonedAccountDeleted(userId, traineeId, holder.getId(), email);
    }
    return true;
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
   * <p>The main account is the duplicate holding the current email. If several duplicates hold it
   * then only the verified holder is certain. Other accounts holding the current email, such as
   * abandoned sign-ups, are ignored as they are not linked to the trainee.
   *
   * @param traineeId    The ID of the trainee.
   * @param accountIds   The list of identified duplicates.
   * @param currentEmail The current email of the trainee.
   * @return The main account, based on a set of rules. Null if it could not be determined.
   */
  private String identifyMainAccount(String traineeId, Set<String> accountIds,
      String currentEmail) {
    List<UserAccountDetailsDto> currentEmailAccounts = cognitoService
        .listUsersByEmail(currentEmail).stream()
        .filter(holder -> accountIds.contains(holder.getId()))
        .toList();

    Optional<String> currentEmailId = currentEmailAccounts.stream()
        .filter(holder -> currentEmailAccounts.size() == 1 || holder.isEmailVerified())
        .map(UserAccountDetailsDto::getId)
        .findFirst();

    if (currentEmailId.isPresent()) {
      log.info("Found existing account {} for trainee {} matching current TIS email '{}'.",
          currentEmailId.get(), traineeId, currentEmail);
      return currentEmailId.get();
    }

    log.info("No single existing account found for trainee {} matching current TIS email '{}'.",
        traineeId, currentEmail);

    for (String accountId : accountIds) {
      Instant lastSignIn = getLastSuccessfulSignIn(accountId);

      if (lastSignIn == null) {
        log.info("Found successless account {} for trainee {}.", accountId, traineeId);
      }
    }

    return null;
  }

  /**
   * Get the last successful sign-in timestamp for a particular user. Rate limited requests are
   * retried, up to a limit.
   *
   * @param username The username for the account.
   * @return The timestamp of the last successful sign-in, or null if no success found.
   * @throws TooManyRequestsException If requests are still rate limited after retrying.
   */
  private Instant getLastSuccessfulSignIn(String username) {
    String paginationToken = null;
    int retries = 0;
    boolean retry;

    do {
      retry = false;
      AdminListUserAuthEventsRequest listAuthRequest = AdminListUserAuthEventsRequest.builder()
          .userPoolId(userPoolId)
          .username(username)
          .nextToken(paginationToken)
          .build();

      try {
        AdminListUserAuthEventsResponse result = cognitoService.adminListUserAuthEvents(
            listAuthRequest);
        retries = 0;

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
        if (++retries > MAX_RATE_LIMIT_RETRIES) {
          log.warn("Cognito requests are still rate limited after {} retries, giving up.",
              MAX_RATE_LIMIT_RETRIES);
          throw tmre;
        }

        // The first page has no token, so must be explicitly retried to avoid reporting no sign-in.
        retry = true;
        try {
          // Cognito requests are limited to 5 per second.
          log.warn("Cognito requests have exceed the limit.", tmre);
          Thread.sleep(200);
        } catch (InterruptedException ie) {
          log.warn("Unable to sleep thread.", ie);
          Thread.currentThread().interrupt();
          throw tmre;
        }
      }
    } while (retry || paginationToken != null);

    return null;
  }

  /**
   * Delete the account for the given user.
   *
   * @param username The username of the user.
   */
  public void deleteCognitoAccount(String username) {
    UserAccountDetailsDto user = cognitoService.getUserDetails(username, false, true, false);
    deleteCognitoAccount(username, user);
  }

  /**
   * Delete the account for the given user, using already retrieved details for the metrics.
   *
   * @param username The username of the user.
   * @param user     The details of the user.
   */
  private void deleteCognitoAccount(String username, UserAccountDetailsDto user) {
    log.info("Deleting the Cognito account for user '{}'.", username);
    AdminDeleteUserRequest request = AdminDeleteUserRequest.builder()
        .userPoolId(userPoolId)
        .username(username)
        .build();

    // The MFA type attribute is not set until the email is verified, e.g. unconfirmed sign-ups.
    String mfaStatus = user.getMfaStatus();
    MfaType oldMfaType = mfaStatus == null ? NO_MFA : MfaType.valueOf(mfaStatus);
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
   * Get all user account IDs associated with the given person ID.
   *
   * @param personId The person ID to get the user IDs for.
   * @return The found user IDs, or empty if not found.
   */
  public Set<String> getUserAccountIds(String personId) {
    return accountDetailsRepository.findAllByTraineeId(personId).stream()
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
   * users that do not already exist in the database. Any accounts in the database that do not exist
   * in Cognito will be deleted. Where multiple users hold the same email, only the owner's account
   * will have the email.
   *
   * <p>Once reconciliation completes successfully, all accounts are published to downstream
   * services. If reconciliation fails then publishing is skipped.
   */
  public void reconcileAccountDetails() {
    log.info("Reconciling account details with Cognito.");

    Instant startTime = Instant.now();
    String paginationToken = null;

    int modified = 0;
    int inserted = 0;

    // Tracked across all pages, as the holders of an email may not be on the same page.
    Map<String, EmailHolder> emailOwners = new HashMap<>();
    Map<String, Set<String>> duplicateHolders = new HashMap<>();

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

      for (int i = 0; i < users.size(); i++) {
        trackEmailHolder(upsertRequests.get(i).email(), EmailHolder.from(users.get(i)),
            emailOwners, duplicateHolders);
      }

      // An owner found on a later page will displace the email from the previous owner's account.
      upsertRequests = upsertRequests.stream()
          .map(upsert -> isEmpty(upsert.email())
              || emailOwners.get(upsert.email()).sub().equals(upsert.sub())
              ? upsert : withoutEmail(upsert))
          .toList();

      BulkWriteResult upsertResult = accountDetailsRepository.bulkUpsertBySub(upsertRequests);
      modified += upsertResult.getModifiedCount();
      inserted += upsertResult.getUpserts().size();
      paginationToken = cognitoResult.paginationToken();
    } while (paginationToken != null);

    // Any accounts which were not updated do not exist, small buffer used for any timing issues.
    long deleted = accountDetailsRepository.deleteByLastModifiedBefore(
        startTime.minus(Duration.ofMinutes(5)));

    log.info(
        "Reconciliation of account details completed,"
            + "total time taken: {}s, modified: {}, inserted: {}, deleted: {}",
        Duration.between(startTime, Instant.now()).toSeconds(), modified, inserted, deleted);

    metricsService.setDuplicateEmails(duplicateHolders.size());
    log.info("{} emails are held by multiple users: {}", duplicateHolders.size(),
        duplicateHolders.values());

    publishAccountRefresh(null);
  }

  /**
   * Track a holder of an email, updating the owner if the holder takes precedence.
   *
   * @param email            The email, ignored if null or empty.
   * @param holder           The user holding the email.
   * @param emailOwners      The current owner of each email.
   * @param duplicateHolders The subs of all holders, for each email with multiple holders.
   */
  private void trackEmailHolder(String email, EmailHolder holder,
      Map<String, EmailHolder> emailOwners, Map<String, Set<String>> duplicateHolders) {
    if (isEmpty(email)) {
      return;
    }

    EmailHolder previous = emailOwners.get(email);

    if (previous != null && !previous.sub().equals(holder.sub())) {
      Set<String> subs = duplicateHolders.computeIfAbsent(email, key -> new TreeSet<>());
      subs.add(previous.sub());
      subs.add(holder.sub());
    }

    if (previous == null || EmailHolder.OWNERSHIP.compare(holder, previous) > 0) {
      emailOwners.put(email, holder);
    }
  }

  /**
   * Copy an upsert request without the email.
   *
   * @param request The request to copy.
   * @return The request without an email.
   */
  private AccountDetailsUpsertRequest withoutEmail(AccountDetailsUpsertRequest request) {
    return new AccountDetailsUpsertRequest(request.sub(), null, request.traineeId(),
        request.forename(), request.surname());
  }

  /**
   * Check whether an email is null or empty.
   *
   * @param email The email to check.
   * @return Whether the email is null or empty.
   */
  private boolean isEmpty(String email) {
    return email == null || email.isEmpty();
  }

  /**
   * Get the email to store for the given user, which is only populated if they own the email.
   *
   * @param sub         The sub of the user.
   * @param userDetails The details of the user.
   * @return The email, or null if it is owned by another user.
   */
  private String getOwnedEmail(String sub, UserAccountDetailsDto userDetails) {
    String email = userDetails.getEmail();

    // Cognito only allows a single verified holder, so no lookup is needed when verified.
    if (isEmpty(email) || userDetails.isEmailVerified()) {
      return email;
    }

    String ownerSub = EmailHolder.from(cognitoService.getUser(email)).sub();

    if (sub.equals(ownerSub)) {
      return email;
    }

    log.info("Email held by user '{}' is owned by user '{}', storing without an email.", sub,
        ownerSub);
    metricsService.incrementEmailWithheldCounter();
    return null;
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
        log.info("Deleting account details for user '{}'.", sub);
        accountDetailsRepository.findBySub(sub).ifPresent(account -> {
          eventPublishService.publishAccountDeleteEvent(account.id());
        });
        accountDetailsRepository.deleteBySub(sub);
      }
      case "AdminCreateUser", "SignUp", "ConfirmSignUp", "AdminUpdateUserAttributes",
          "UpdateUserAttributes" -> {
        UserAccountDetailsDto userDetails = cognitoService.getUserDetails(sub, false, false);

        // Accounts which had their email reassigned are only published once the upsert has been
        // applied, so the published state matches the stored state.
        AccountDetailsUpsertResult result = accountDetailsRepository.upsertBySub(
            AccountDetailsUpsertRequest.builder()
                .sub(sub)
                .email(getOwnedEmail(sub, userDetails))
                .traineeId(userDetails.getTraineeId())
                .forename(userDetails.getForenames())
                .surname(userDetails.getSurname())
                .build());

        publishDisplacedAccounts(sub, result.displacedAccounts());
        publishAccountUpdateEvent(result.account());
      }
      default -> log.warn("Received unexpected Cognito event '{}', ignoring.", eventName);
    }
  }

  /**
   * Publish account update events for accounts which had their email reassigned to another user.
   *
   * <p>The email has already been removed from the displaced accounts, so a redelivered event will
   * not find them again. Every displaced account is attempted and any that fail are logged, so
   * they can be corrected with an account refresh, before the first failure is rethrown.
   *
   * @param sub               The sub of the user the email was reassigned to.
   * @param displacedAccounts The accounts which had their email removed.
   */
  private void publishDisplacedAccounts(String sub, List<AccountDetails> displacedAccounts) {
    if (displacedAccounts.isEmpty()) {
      return;
    }

    log.info("Email for user '{}' was reassigned from accounts {}, publishing updates.",
        sub, displacedAccounts.stream().map(AccountDetails::id).toList());

    List<UUID> failedIds = new ArrayList<>();
    RuntimeException failure = null;

    for (AccountDetails displaced : displacedAccounts) {
      try {
        publishAccountUpdateEvent(displaced);
      } catch (RuntimeException e) {
        failedIds.add(displaced.id());

        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }

    if (failure != null) {
      log.error("Failed to publish email removal for displaced accounts {} after reassigning the "
              + "email to user '{}'. Event redelivery will not retry these accounts, publish an "
              + "account refresh to correct downstream services.",
          failedIds, sub, failure);
      throw failure;
    }
  }

  /**
   * Publish an account update event for the given account details.
   *
   * @param account The account details to publish.
   */
  private void publishAccountUpdateEvent(AccountDetails account) {
    eventPublishService.publishAccountUpdateEvent(account.id(), account.sub(), account.email(),
        account.traineeId(), account.forename(), account.surname());
  }

  /**
   * Publish the current state of all known accounts to the SNS topic, so the downstream services
   * can refresh their account data.
   *
   * @param since The earliest lastModified timestamp include in the refresh job;
   *                  if null then refresh all account
   */
  public void publishAccountRefresh(Instant since) {
    log.info("Publish account refresh with startDate '{}'.", since);

    long published = 0;
    try (Stream<AccountDetails> accounts = since == null
        ? accountDetailsRepository.findAllBy()
        : accountDetailsRepository.findAllByLastModifiedGreaterThanEqual(since)) {

      Iterator<AccountDetails> it = accounts.iterator();
      while (it.hasNext()) {
        AccountDetails account = it.next();
        publishAccountUpdateEvent(account);
        published++;
      }
    }

    log.info("Publish account refresh completed. {} accounts published.", published);
  }
}
