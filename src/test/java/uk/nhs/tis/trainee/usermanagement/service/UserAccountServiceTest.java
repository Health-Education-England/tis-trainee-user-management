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

import static org.hamcrest.CoreMatchers.hasItems;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static software.amazon.awssdk.services.cognitoidentityprovider.model.UserStatusType.CONFIRMED;
import static uk.nhs.tis.trainee.usermanagement.enumeration.MfaType.NO_MFA;
import static uk.nhs.tis.trainee.usermanagement.enumeration.MfaType.SOFTWARE_TOKEN_MFA;

import com.mongodb.bulk.BulkWriteResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminAddUserToGroupRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminAddUserToGroupResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminDeleteUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminDeleteUserResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminListUserAuthEventsRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminListUserAuthEventsResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminRemoveUserFromGroupRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminRemoveUserFromGroupResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminSetUserMfaPreferenceRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminSetUserMfaPreferenceResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AuthEventType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ChallengeResponseType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventContextDataType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventResponseType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ListUsersRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ListUsersResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.TooManyRequestsException;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserNotFoundException;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserStatusType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserType;
import uk.nhs.tis.trainee.usermanagement.config.AbandonedAccountProperties;
import uk.nhs.tis.trainee.usermanagement.dto.CognitoEventDto;
import uk.nhs.tis.trainee.usermanagement.dto.CognitoEventDto.AdditionalEventData;
import uk.nhs.tis.trainee.usermanagement.dto.EmailUpdateEventDto;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;
import uk.nhs.tis.trainee.usermanagement.dto.UserLoginDetailsDto;
import uk.nhs.tis.trainee.usermanagement.enumeration.MfaType;
import uk.nhs.tis.trainee.usermanagement.mapper.AccountEventMapper;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;
import uk.nhs.tis.trainee.usermanagement.model.AccountEvent;
import uk.nhs.tis.trainee.usermanagement.model.AccountEventType;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepository;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertRequest;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertResult;
import uk.nhs.tis.trainee.usermanagement.repository.AccountEventRepository;

class UserAccountServiceTest {

  private static final String USER_POOL_ID = "region_abc213";
  private static final String EMAIL = "joe.bloggs@fake.email";
  private static final String GROUP_1 = "user-group-one";

  private static final String TRAINEE_ID_1 = UUID.randomUUID().toString();
  private static final String TRAINEE_ID_2 = UUID.randomUUID().toString();
  private static final String USER_ID_1 = UUID.randomUUID().toString();
  private static final String USER_ID_2 = UUID.randomUUID().toString();
  private static final String USER_ID_3 = UUID.randomUUID().toString();

  private static final String FORENAMES_1 = "forenames-one";
  private static final String FORENAMES_2 = "forenames-two";
  private static final String SURNAME_1 = "surname-one";
  private static final String SURNAME_2 = "surname-two";

  private static final String ATTRIBUTE_TRAINEE_ID = "custom:tisId";
  private static final String ATTRIBUTE_USER_ID = "sub";
  private static final String ATTRIBUTE_EMAIL = "email";
  private static final String ATTRIBUTE_FAMILY_NAME = "family_name";
  private static final String ATTRIBUTE_GIVEN_NAME = "given_name";
  private static final String ATTRIBUTE_EMAIL_VERIFIED = "email_verified";

  private UserAccountService service;
  private CognitoService cognitoService;
  private AuditService auditService;
  private EventPublishService eventPublishService;
  private MetricsService metricsService;
  private AccountEventRepository accountEventRepository;
  private AccountDetailsRepository accountDetailsRepository;
  private AccountEventMapper accountEventMapper;

  @BeforeEach
  void setUp() {
    cognitoService = mock(CognitoService.class);
    auditService = mock(AuditService.class);
    eventPublishService = mock(EventPublishService.class);
    metricsService = mock(MetricsService.class);
    accountDetailsRepository = mock(AccountDetailsRepository.class);
    accountEventRepository = mock(AccountEventRepository.class);
    accountEventMapper = mock(AccountEventMapper.class);

    AbandonedAccountPolicy abandonedAccountPolicy = new AbandonedAccountPolicy(
        new AbandonedAccountProperties(Duration.ofDays(90), Duration.ofDays(7)));

    service = spy(new UserAccountService(cognitoService, USER_POOL_ID, eventPublishService,
        metricsService, auditService, accountEventRepository, accountDetailsRepository,
        accountEventMapper, abandonedAccountPolicy));

    when(cognitoService.getUser(any())).thenReturn(buildHolder(USER_ID_1, false, null));
  }

  /**
   * Stub the sign-in history so that no account has ever signed in successfully.
   */
  private void stubNoSignIns() {
    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(
        AdminListUserAuthEventsResponse.builder().authEvents(List.of()).build());
  }

  /**
   * Stub the user details looked up when deleting an account by username.
   */
  private void stubUserDetailsForDelete() {
    when(cognitoService.getUserDetails(any(), eq(false), eq(true), eq(false))).thenReturn(
        UserAccountDetailsDto.builder()
            .userStatus(CONFIRMED.toString())
            .mfaStatus(NO_MFA.toString())
            .build());
  }

  @Test
  void shouldReturnNoAccountDetailsWhenUserNotFoundGettingUser() {
    when(cognitoService.getUserDetails(any())).thenThrow(UserNotFoundException.class);

    UserAccountDetailsDto userAccountDetails = service.getUserAccountDetails(EMAIL);
    assertThat("Unexpected MFA status.", userAccountDetails.getMfaStatus(), is("NO_ACCOUNT"));
    assertThat("Unexpected user status.", userAccountDetails.getUserStatus(), is("NO_ACCOUNT"));
    assertThat("Unexpected user groups size.", userAccountDetails.getGroups().size(), is(0));
    assertThat("Unexpected account created", userAccountDetails.getAccountCreated(), nullValue());
  }

  @Test
  void shouldReturnAccountDetailsWhenUserFoundGettingUser() {
    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder().id(USER_ID_1).build();

    when(cognitoService.getUserDetails(any())).thenReturn(userDetails);

    UserAccountDetailsDto userAccountDetails = service.getUserAccountDetails(EMAIL);
    assertThat("Unexpected user details.", userAccountDetails, sameInstance(userDetails));
  }

  @Test
  void shouldRecordConflictWithoutUpdatingWhenAnyEmailHolderIsLinked() {
    String newEmail = "new.email@example.com";

    stubNoSignIns();
    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(USER_ID_2).build(),
        UserAccountDetailsDto.builder().id(USER_ID_3).traineeId(TRAINEE_ID_2).build()));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    verify(auditService).emailUpdateConflicted(USER_ID_1, TRAINEE_ID_1, USER_ID_3, newEmail);
    verifyNoMoreInteractions(auditService);
    verify(metricsService).incrementEmailConflictCounter();
    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
    verifyNoInteractions(eventPublishService);
  }

  @Test
  void shouldNotDeleteUnlinkedEmailHolderWhenRecentlySignedIn() {
    String newEmail = "new.email@example.com";

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(
        List.of(UserAccountDetailsDto.builder().id(USER_ID_2).build()));

    // The first page being rate limited must not be mistaken for there being no sign-ins.
    when(cognitoService.adminListUserAuthEvents(any()))
        .thenThrow(TooManyRequestsException.class)
        .thenReturn(AdminListUserAuthEventsResponse.builder()
            .authEvents(AuthEventType.builder()
                .creationDate(Instant.now())
                .eventType(EventType.SIGN_IN)
                .eventResponse(EventResponseType.PASS)
                .build())
            .build());

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    verify(auditService).emailUpdateConflicted(USER_ID_1, TRAINEE_ID_1, USER_ID_2, newEmail);
    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  @Test
  void shouldDeleteAbandonedEmailHoldersBeforeUpdatingEmail() {
    String newEmail = "new.email@example.com";

    stubNoSignIns();
    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(UserAccountDetailsDto.builder()
        .id(USER_ID_1).email(EMAIL).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(List.of(
        UserAccountDetailsDto.builder()
            .id(USER_ID_2)
            .userStatus(UserStatusType.UNCONFIRMED.toString())
            .accountCreated(Instant.now())
            .build()));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    ArgumentCaptor<AdminDeleteUserRequest> deleteCaptor = ArgumentCaptor.captor();
    InOrder inOrder = inOrder(cognitoService);
    inOrder.verify(cognitoService).adminDeleteUser(deleteCaptor.capture());
    inOrder.verify(cognitoService).updateAttributes(eq(USER_ID_1), any());
    assertThat("Unexpected deleted user.", deleteCaptor.getValue().username(), is(USER_ID_2));

    verify(metricsService).incrementAbandonedDeleteCounter();
    verify(metricsService).incrementDeleteAccountCounter(NO_MFA, UserStatusType.UNCONFIRMED);
    verify(auditService).abandonedAccountDeleted(USER_ID_1, TRAINEE_ID_1, USER_ID_2, newEmail);
    verify(auditService).accountEmailUpdated(USER_ID_1, TRAINEE_ID_1, EMAIL, newEmail);
    verify(eventPublishService).publishEmailUpdateEvent(USER_ID_1, TRAINEE_ID_1, EMAIL, newEmail);
  }

  @ParameterizedTest
  @CsvSource({"SIGN_IN, FAIL", "SIGN_UP, PASS"})
  void shouldDeleteEmailHolderWhenRecentAuthEventIsNotSuccessfulSignIn(EventType eventType,
      EventResponseType eventResponse) {
    String newEmail = "new.email@example.com";

    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(
        AdminListUserAuthEventsResponse.builder()
            .authEvents(AuthEventType.builder()
                .creationDate(Instant.now())
                .eventType(eventType)
                .eventResponse(eventResponse)
                .build())
            .build());
    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(USER_ID_2).userStatus(CONFIRMED.toString()).build()));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    ArgumentCaptor<AdminDeleteUserRequest> deleteCaptor = ArgumentCaptor.captor();
    verify(cognitoService).adminDeleteUser(deleteCaptor.capture());
    assertThat("Unexpected deleted user.", deleteCaptor.getValue().username(), is(USER_ID_2));
    verify(cognitoService).updateAttributes(eq(USER_ID_1), any());
  }

  @Test
  void shouldNotLookUpAbandonedEmailHoldersAgainWhenDeleting() {
    String newEmail = "new.email@example.com";

    stubNoSignIns();
    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(List.of(
        UserAccountDetailsDto.builder()
            .id(USER_ID_2)
            .userStatus(UserStatusType.CONFIRMED.toString())
            .mfaStatus(SOFTWARE_TOKEN_MFA.toString())
            .build()));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    verify(cognitoService, never()).getUserDetails(eq(USER_ID_2), anyBoolean(), anyBoolean(),
        anyBoolean());
    verify(metricsService).incrementDeleteAccountCounter(SOFTWARE_TOKEN_MFA, CONFIRMED);
  }

  @Test
  void shouldDeleteAllAbandonedEmailHolders() {
    String newEmail = "new.email@example.com";

    stubNoSignIns();
    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(USER_ID_2).userStatus(CONFIRMED.toString()).build(),
        UserAccountDetailsDto.builder().id(USER_ID_3).userStatus(CONFIRMED.toString()).build()));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    ArgumentCaptor<AdminDeleteUserRequest> deleteCaptor = ArgumentCaptor.captor();
    verify(cognitoService, times(2)).adminDeleteUser(deleteCaptor.capture());
    List<String> deletedIds = deleteCaptor.getAllValues().stream()
        .map(AdminDeleteUserRequest::username)
        .toList();
    assertThat("Unexpected deleted users.", deletedIds, containsInAnyOrder(USER_ID_2, USER_ID_3));

    verify(metricsService, times(2)).incrementAbandonedDeleteCounter();
    verify(auditService).abandonedAccountDeleted(USER_ID_1, TRAINEE_ID_1, USER_ID_2, newEmail);
    verify(auditService).abandonedAccountDeleted(USER_ID_1, TRAINEE_ID_1, USER_ID_3, newEmail);
    verify(cognitoService).updateAttributes(eq(USER_ID_1), any());
  }

  @Test
  void shouldRecordConflictWhenEmailHolderIsVerifiedButNotLinked() {
    String newEmail = "new.email@example.com";

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(USER_ID_2).emailVerified(true).build()));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    verify(auditService).emailUpdateConflicted(USER_ID_1, TRAINEE_ID_1, USER_ID_2, newEmail);
    verify(metricsService).incrementEmailConflictCounter();
    verify(cognitoService, never()).adminListUserAuthEvents(any());
    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  @Test
  void shouldThrowWithoutDeletingWhenSignInHistoryStillRateLimited() {
    String newEmail = "new.email@example.com";

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).traineeId(TRAINEE_ID_1).build());
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(
        List.of(UserAccountDetailsDto.builder().id(USER_ID_2).build()));
    when(cognitoService.adminListUserAuthEvents(any())).thenThrow(TooManyRequestsException.class);

    assertThrows(TooManyRequestsException.class,
        () -> service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1));

    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
    verifyNoInteractions(auditService);
  }

  @Test
  void shouldNotDeleteAbandonedEmailHoldersWhenUserNotFound() {
    String newEmail = "new.email@example.com";

    when(cognitoService.getUserDetails(USER_ID_1)).thenThrow(UserNotFoundException.class);
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(
        List.of(UserAccountDetailsDto.builder().id(USER_ID_2).build()));

    assertThrows(UserNotFoundException.class,
        () -> service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1));

    verify(cognitoService, never()).adminDeleteUser(any());
  }

  @Test
  void shouldOnlyUpdateNamesWhenTheEmailHasNotChanged() {
    String newEmail = "new.email@example.com";

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .build();

    // Another holder of the same email should have no effect.
    when(cognitoService.listUsersByEmail(newEmail)).thenReturn(
        List.of(UserAccountDetailsDto.builder().id(USER_ID_2).build(), userDetails));

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_2, SURNAME_2);

    verify(cognitoService, never()).adminDeleteUser(any());

    ArgumentCaptor<List<AttributeType>> attributesCaptor = ArgumentCaptor.captor();
    verify(cognitoService).updateAttributes(eq(USER_ID_1), attributesCaptor.capture());

    List<AttributeType> userAttributes = attributesCaptor.getValue();
    assertThat("Unexpected attribute count.", userAttributes.size(), is(2));

    AttributeType userAttribute = userAttributes.get(0);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_FAMILY_NAME));
    assertThat("Unexpected attribute value.", userAttribute.value(), is(SURNAME_2));

    userAttribute = userAttributes.get(1);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_GIVEN_NAME));
    assertThat("Unexpected attribute value.", userAttribute.value(), is(FORENAMES_2));
  }

  @Test
  void shouldNotUpdateAttributesWhenEmailAndNamesHaveNotChanged() {
    String email = "unchanged.email@example.com";

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .forenames(FORENAMES_1)
        .surname(SURNAME_1)
        .build();

    when(cognitoService.listUsersByEmail(email)).thenReturn(List.of(userDetails));

    service.updateContactDetails(USER_ID_1, email, FORENAMES_1, SURNAME_1);

    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  @Test
  void shouldUpdateEmailAndNamesWhenNewEmailNotExistsInUserPool() {
    String newEmail = "new.email@example.com";

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).build());

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_2, SURNAME_2);

    verify(cognitoService).listUsersByEmail(newEmail);

    ArgumentCaptor<List<AttributeType>> attributesCaptor = ArgumentCaptor.captor();
    verify(cognitoService).updateAttributes(eq(USER_ID_1), attributesCaptor.capture());

    List<AttributeType> userAttributes = attributesCaptor.getValue();
    assertThat("Unexpected attribute count.", userAttributes.size(), is(4));

    AttributeType userAttribute = userAttributes.get(0);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_FAMILY_NAME));
    assertThat("Unexpected attribute value.", userAttribute.value(), is(SURNAME_2));

    userAttribute = userAttributes.get(1);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_GIVEN_NAME));
    assertThat("Unexpected attribute value.", userAttribute.value(), is(FORENAMES_2));

    userAttribute = userAttributes.get(2);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_EMAIL));
    assertThat("Unexpected attribute value.", userAttribute.value(), is(newEmail));

    userAttribute = userAttributes.get(3);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_EMAIL_VERIFIED));
    assertThat("Unexpected attribute value.", userAttribute.value(), is("true"));
  }

  @Test
  void shouldUpdateEmailWhenNamesHaveNotChanged() {
    String previousEmail = "previous.email@example.com";
    String newEmail = "new.email@example.com";

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(previousEmail)
        .forenames(FORENAMES_1)
        .surname(SURNAME_1)
        .traineeId(TRAINEE_ID_1)
        .build();

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(userDetails);

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    ArgumentCaptor<List<AttributeType>> attributesCaptor = ArgumentCaptor.captor();
    verify(cognitoService).updateAttributes(eq(USER_ID_1), attributesCaptor.capture());

    List<AttributeType> userAttributes = attributesCaptor.getValue();
    assertThat("Unexpected attribute count.", userAttributes.size(), is(2));

    AttributeType userAttribute = userAttributes.get(0);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_EMAIL));
    assertThat("Unexpected attribute value.", userAttribute.value(), is(newEmail));

    userAttribute = userAttributes.get(1);
    assertThat("Unexpected attribute name.", userAttribute.name(), is(ATTRIBUTE_EMAIL_VERIFIED));
    assertThat("Unexpected attribute value.", userAttribute.value(), is("true"));
  }

  @Test
  void shouldPublishEventAfterUpdatingEmail() {
    String previousEmail = "previous.email@example.com";
    String newEmail = "new.email@example.com";

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(previousEmail)
        .traineeId(TRAINEE_ID_1)
        .build();

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(userDetails);

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    verify(eventPublishService).publishEmailUpdateEvent(USER_ID_1, TRAINEE_ID_1, previousEmail,
        newEmail);
  }

  @Test
  void shouldGetExistingDetailsBeforeUpdatingEmail() {
    String previousEmail = "previous.email@example.com";
    String newEmail = "new.email@example.com";

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(previousEmail)
        .traineeId(TRAINEE_ID_1)
        .build();

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(userDetails);

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    InOrder inOrder = inOrder(cognitoService);
    inOrder.verify(cognitoService).listUsersByEmail("new.email@example.com");
    inOrder.verify(cognitoService).getUserDetails(USER_ID_1);
    inOrder.verify(cognitoService).updateAttributes(eq(USER_ID_1), any());
  }

  @Test
  void shouldSaveEventAfterUpdatingEmail() {
    String previousEmail = "previous.email@example.com";
    String newEmail = "new.email@example.com";

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(previousEmail)
        .traineeId(TRAINEE_ID_1)
        .build();

    when(cognitoService.getUserDetails(USER_ID_1)).thenReturn(userDetails);

    service.updateContactDetails(USER_ID_1, newEmail, FORENAMES_1, SURNAME_1);

    verify(auditService).accountEmailUpdated(USER_ID_1, TRAINEE_ID_1, previousEmail, newEmail);
  }

  @ParameterizedTest
  @EnumSource(MfaType.class)
  void shouldResetMfa(MfaType mfaType) {
    ArgumentCaptor<AdminSetUserMfaPreferenceRequest> requestCaptor = ArgumentCaptor.captor();

    when(cognitoService.adminSetUserMfaPreference(requestCaptor.capture())).thenReturn(
        AdminSetUserMfaPreferenceResponse.builder().build());

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .mfaStatus(mfaType.toString())
        .build();
    when(cognitoService.getUserDetails(EMAIL)).thenReturn(userDetails);

    service.resetUserAccountMfa(EMAIL);

    AdminSetUserMfaPreferenceRequest request = requestCaptor.getValue();
    assertThat("Unexpected userDetails pool.", request.userPoolId(), is(USER_POOL_ID));
    assertThat("Unexpected username.", request.username(), is(EMAIL));
    assertThat("Unexpected SMS enabled flag.", request.smsMfaSettings().enabled(), is(false));
    assertThat("Unexpected TOTP enabled flag.", request.softwareTokenMfaSettings().enabled(),
        is(false));
  }

  @ParameterizedTest
  @EnumSource(MfaType.class)
  void shouldUpdateUserAttributeWhenMfaReset(MfaType mfaType) {
    when(cognitoService.adminSetUserMfaPreference(any())).thenReturn(
        AdminSetUserMfaPreferenceResponse.builder().build());

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .mfaStatus(mfaType.toString())
        .build();
    when(cognitoService.getUserDetails(EMAIL)).thenReturn(userDetails);

    service.resetUserAccountMfa(EMAIL);

    ArgumentCaptor<List<AttributeType>> attributesCaptor = ArgumentCaptor.captor();
    verify(cognitoService).updateAttributes(eq(EMAIL), attributesCaptor.capture());

    List<AttributeType> userAttributes = attributesCaptor.getValue();
    assertThat("Unexpected attribute count.", userAttributes, hasSize(1));

    AttributeType userAttribute = userAttributes.get(0);
    assertThat("Unexpected attribute name.", userAttribute.name(), is("custom:mfaType"));
    assertThat("Unexpected attribute value.", userAttribute.value(), is("NO_MFA"));
  }

  @ParameterizedTest
  @EnumSource(MfaType.class)
  void shouldPublishMetricWhenMfaReset(MfaType mfaType) {
    when(cognitoService.adminSetUserMfaPreference(any())).thenReturn(
        AdminSetUserMfaPreferenceResponse.builder().build());

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .mfaStatus(mfaType.toString())
        .build();
    when(cognitoService.getUserDetails(EMAIL)).thenReturn(userDetails);

    service.resetUserAccountMfa(EMAIL);

    verify(metricsService).incrementMfaResetCounter(mfaType);
  }

  @Test
  void shouldDeleteCognitoAccount() {
    ArgumentCaptor<AdminDeleteUserRequest> requestCaptor = ArgumentCaptor.captor();

    when(cognitoService.adminDeleteUser(requestCaptor.capture())).thenReturn(
        AdminDeleteUserResponse.builder().build());

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .userStatus(CONFIRMED.toString())
        .mfaStatus(SOFTWARE_TOKEN_MFA.toString())
        .build();
    when(cognitoService.getUserDetails(EMAIL, false, true, false)).thenReturn(userDetails);

    service.deleteCognitoAccount(EMAIL);

    AdminDeleteUserRequest request = requestCaptor.getValue();
    assertThat("Unexpected user pool.", request.userPoolId(), is(USER_POOL_ID));
    assertThat("Unexpected delete account username.", request.username(), is(EMAIL));
    verify(metricsService).incrementDeleteAccountCounter(SOFTWARE_TOKEN_MFA, CONFIRMED);
  }

  @Test
  void shouldGetAccountByCurrentEmailWhenDeletingDuplicates() {
    stubNoSignIns();

    service.deleteDuplicateAccounts(TRAINEE_ID_1, Set.of(USER_ID_1, USER_ID_2, USER_ID_3), EMAIL);

    verify(cognitoService).listUsersByEmail(EMAIL);
    verify(cognitoService, never()).getUserDetails(EMAIL);
  }

  @Test
  void shouldDeleteDuplicatesWhenTisEmailMatches() {
    stubUserDetailsForDelete();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(
        List.of(emailHolder(USER_ID_1, false)));

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2, USER_ID_3), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.of(USER_ID_1)));

    ArgumentCaptor<AdminDeleteUserRequest> deleteUserCaptor = ArgumentCaptor.captor();
    verify(cognitoService, times(2)).adminDeleteUser(deleteUserCaptor.capture());

    List<AdminDeleteUserRequest> deleteUserRequests = deleteUserCaptor.getAllValues();
    assertThat("Unexpected request count.", deleteUserRequests, hasSize(2));

    Set<String> deletedIds = deleteUserRequests.stream()
        .peek(request -> assertThat("Unexpected user pool.", request.userPoolId(),
            is(USER_POOL_ID)))
        .map(AdminDeleteUserRequest::username)
        .collect(Collectors.toSet());
    assertThat("Unexpected deleted account count.", deletedIds, hasSize(2));
    assertThat("Unexpected deleted account.", deletedIds, hasItems(USER_ID_2, USER_ID_3));

    verify(metricsService, times(2)).incrementDeleteAccountCounter(any(), any());
  }

  @Test
  void shouldKeepDuplicateHoldingCurrentEmailWhenAbandonedAccountAlsoHoldsIt() {
    stubUserDetailsForDelete();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(USER_ID_3).email(EMAIL).build(),
        emailHolder(USER_ID_1, true)));

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.of(USER_ID_1)));

    ArgumentCaptor<AdminDeleteUserRequest> deleteUserCaptor = ArgumentCaptor.captor();
    verify(cognitoService).adminDeleteUser(deleteUserCaptor.capture());
    assertThat("Unexpected deleted account.", deleteUserCaptor.getValue().username(),
        is(USER_ID_2));
  }

  @Test
  void shouldKeepVerifiedDuplicateWhenSeveralDuplicatesHoldCurrentEmail() {
    stubUserDetailsForDelete();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(List.of(
        emailHolder(USER_ID_1, false),
        emailHolder(USER_ID_2, true)));

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.of(USER_ID_2)));

    ArgumentCaptor<AdminDeleteUserRequest> deleteUserCaptor = ArgumentCaptor.captor();
    verify(cognitoService).adminDeleteUser(deleteUserCaptor.capture());
    assertThat("Unexpected deleted account.", deleteUserCaptor.getValue().username(),
        is(USER_ID_1));
  }

  @Test
  void shouldNotDeleteDuplicatesWhenSeveralUnverifiedDuplicatesHoldCurrentEmail() {
    stubNoSignIns();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(List.of(
        emailHolder(USER_ID_1, false),
        emailHolder(USER_ID_2, false)));

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.empty()));
    verify(cognitoService, never()).adminDeleteUser(any());
  }

  @Test
  void shouldNotDeleteDuplicatesWhenTisEmailNotMatchesAndNoSuccessfulAuth() {
    stubNoSignIns();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(
        List.of(emailHolder(UUID.randomUUID().toString(), true)));

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2, USER_ID_3), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.empty()));

    verify(cognitoService, times(0)).adminDeleteUser(any());
    verify(metricsService, times(0)).incrementDeleteAccountCounter(any(), any());
  }

  @Test
  void shouldNotDeleteDuplicatesWhenTisEmailNotMatchesAndSuccessfulAuth() {
    stubRecentSignIn();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(
        List.of(emailHolder(UUID.randomUUID().toString(), true)));

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2, USER_ID_3), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.empty()));

    verify(cognitoService, times(0)).adminDeleteUser(any());
    verify(metricsService, times(0)).incrementDeleteAccountCounter(any(), any());
  }

  @Test
  void shouldNotDeleteDuplicatesWhenTisEmailNotFoundAndNoSuccessfulAuth() {
    stubNoSignIns();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(List.of());

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2, USER_ID_3), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.empty()));

    verify(cognitoService, times(0)).adminDeleteUser(any());
    verify(metricsService, times(0)).incrementDeleteAccountCounter(any(), any());
  }

  @Test
  void shouldNotDeleteDuplicatesWhenTisEmailNotFoundAndSuccessfulAuth() {
    stubRecentSignIn();
    when(cognitoService.listUsersByEmail(EMAIL)).thenReturn(List.of());

    Optional<String> accountId = service.deleteDuplicateAccounts(TRAINEE_ID_1,
        Set.of(USER_ID_1, USER_ID_2, USER_ID_3), EMAIL);

    assertThat("Unexpected remaining account.", accountId, is(Optional.empty()));

    verify(cognitoService, times(0)).adminDeleteUser(any());
    verify(metricsService, times(0)).incrementDeleteAccountCounter(any(), any());
  }

  @Test
  void shouldRetryPaginatingThroughAuthEventsWhenRateLimitedGettingAuthEvents() {
    ArgumentCaptor<AdminListUserAuthEventsRequest> authEventCaptor = ArgumentCaptor.captor();
    when(cognitoService.adminListUserAuthEvents(authEventCaptor.capture()))
        .thenReturn(AdminListUserAuthEventsResponse.builder()
            .authEvents(List.of())
            .nextToken("tokenforpage2")
            .build())
        .thenThrow(TooManyRequestsException.class)
        .thenReturn(AdminListUserAuthEventsResponse.builder().authEvents(List.of()).build());

    service.deleteDuplicateAccounts(TRAINEE_ID_1, Set.of(USER_ID_1), EMAIL);

    List<AdminListUserAuthEventsRequest> requests = authEventCaptor.getAllValues();
    assertThat("Unexpected request count.", requests, hasSize(3));
    AdminListUserAuthEventsRequest request1 = requests.get(0);
    assertThat("Unexpected pagination token.", request1.nextToken(), nullValue());
    AdminListUserAuthEventsRequest request2 = requests.get(1);
    assertThat("Unexpected pagination token.", request2.nextToken(), is("tokenforpage2"));
    AdminListUserAuthEventsRequest request3 = requests.get(2);
    assertThat("Unexpected pagination token.", request3.nextToken(), is("tokenforpage2"));
  }

  @Test
  void shouldThrowWhenStillRateLimitedAfterRetryingAuthEvents() {
    when(cognitoService.adminListUserAuthEvents(any())).thenThrow(TooManyRequestsException.class);

    assertThrows(TooManyRequestsException.class,
        () -> service.deleteDuplicateAccounts(TRAINEE_ID_1, Set.of(USER_ID_1), EMAIL));

    // The initial request, plus five retries.
    verify(cognitoService, times(6)).adminListUserAuthEvents(any());
  }

  @Test
  void shouldThrowAndPreserveInterruptWhenInterruptedWhileRateLimited() {
    when(cognitoService.adminListUserAuthEvents(any())).thenThrow(TooManyRequestsException.class);

    boolean interrupted;
    Thread.currentThread().interrupt();
    try {
      assertThrows(TooManyRequestsException.class,
          () -> service.deleteDuplicateAccounts(TRAINEE_ID_1, Set.of(USER_ID_1), EMAIL));
    } finally {
      // Clear the interrupt so it does not affect other tests.
      interrupted = Thread.interrupted();
    }

    assertThat("Unexpected interrupt status.", interrupted, is(true));
    verify(cognitoService, times(1)).adminListUserAuthEvents(any());
  }

  /**
   * Stub the sign-in history so that every account has recently signed in successfully.
   */
  private void stubRecentSignIn() {
    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(
        AdminListUserAuthEventsResponse.builder()
            .authEvents(AuthEventType.builder()
                .creationDate(Instant.now())
                .eventType(EventType.SIGN_IN)
                .eventResponse(EventResponseType.PASS)
                .build())
            .build());
  }

  /**
   * Create the details of an account holding the {@link #EMAIL}.
   *
   * @param id            The ID of the account.
   * @param emailVerified Whether the account's email is verified.
   * @return The account details.
   */
  private UserAccountDetailsDto emailHolder(String id, boolean emailVerified) {
    return UserAccountDetailsDto.builder()
        .id(id)
        .email(EMAIL)
        .emailVerified(emailVerified)
        .traineeId(TRAINEE_ID_1)
        .build();
  }


  @Test
  void shouldEnrollToUserGroup() {
    ArgumentCaptor<AdminAddUserToGroupRequest> requestCaptor = ArgumentCaptor.captor();

    when(cognitoService.adminAddUserToGroup(requestCaptor.capture())).thenReturn(
        AdminAddUserToGroupResponse.builder().build());

    service.enrollToUserGroup(EMAIL, GROUP_1);

    AdminAddUserToGroupRequest request = requestCaptor.getValue();
    assertThat("Unexpected user pool.", request.userPoolId(), is(USER_POOL_ID));
    assertThat("Unexpected username.", request.username(), is(EMAIL));
    assertThat("Unexpected user group.", request.groupName(), is(GROUP_1));
  }

  @Test
  void shouldWithdrawFromUserGroup() {
    ArgumentCaptor<AdminRemoveUserFromGroupRequest> requestCaptor = ArgumentCaptor.captor();

    when(cognitoService.adminRemoveUserFromGroup(requestCaptor.capture())).thenReturn(
        AdminRemoveUserFromGroupResponse.builder().build());

    service.withdrawFromUserGroup(EMAIL, GROUP_1);

    AdminRemoveUserFromGroupRequest request = requestCaptor.getValue();
    assertThat("Unexpected user pool.", request.userPoolId(), is(USER_POOL_ID));
    assertThat("Unexpected username.", request.username(), is(EMAIL));
    assertThat("Unexpected user group.", request.groupName(), is(GROUP_1));
  }

  @Test
  void shouldReturnNoLoginsWhenUserNotFoundGettingUserLogins() {
    when(cognitoService.adminListUserAuthEvents(any())).thenThrow(UserNotFoundException.class);

    List<UserLoginDetailsDto> userLoginDetails = service.getUserLoginDetails(EMAIL);
    assertThat("Unexpected logins.", userLoginDetails.size(), is(0));
  }

  @Test
  void shouldGetUserLoginsWhenUserFoundGettingUserLogins() {
    Instant eventInstant = Instant.EPOCH;

    ChallengeResponseType challenge1 = ChallengeResponseType.builder()
        .challengeName("Password")
        .challengeResponse("Success")
        .build();
    ChallengeResponseType challenge2 = ChallengeResponseType.builder()
        .challengeName("Mfa")
        .challengeResponse("Failure")
        .build();

    EventContextDataType eventContextDataType = EventContextDataType.builder()
        .deviceName("DEVICE")
        .build();

    AuthEventType authEventTypeOne = AuthEventType.builder()
        .creationDate(eventInstant)
        .eventId("EVENT_ID")
        .eventType("EVENT_TYPE")
        .eventResponse("RESPONSE")
        .challengeResponses(List.of(challenge1, challenge2))
        .eventContextData(eventContextDataType)
        .build();

    Instant eventInstantTwo = Instant.now();

    ChallengeResponseType challenge3 = ChallengeResponseType.builder()
        .challengeName("Password")
        .challengeResponse("Failure")
        .build();

    EventContextDataType eventContextDataTypeTwo = EventContextDataType.builder()
        .deviceName("DEVICE_2")
        .build();

    AuthEventType authEventTypeTwo = AuthEventType.builder()
        .creationDate(eventInstantTwo)
        .eventId("EVENT_ID_2")
        .eventType("EVENT_TYPE_2")
        .eventResponse("RESPONSE_2")
        .challengeResponses(List.of(challenge3))
        .eventContextData(eventContextDataTypeTwo)
        .build();

    AdminListUserAuthEventsResponse result = AdminListUserAuthEventsResponse.builder()
        .authEvents(List.of(authEventTypeOne, authEventTypeTwo))
        .build();

    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(result);

    List<UserLoginDetailsDto> userLogins = service.getUserLoginDetails(EMAIL);

    assertThat("Unexpected logins count.", userLogins.size(), is(2));

    UserLoginDetailsDto loginOne = userLogins.get(0);
    assertThat("Unexpected login id.", loginOne.getEventId(), is("EVENT_ID"));
    assertThat("Unexpected login event.", loginOne.getEvent(), is("EVENT_TYPE"));
    assertThat("Unexpected login date.", loginOne.getEventDate(), is(eventInstant));
    assertThat("Unexpected login result.", loginOne.getResult(), is("RESPONSE"));
    assertThat("Unexpected login device.", loginOne.getDevice(), is("DEVICE"));
    assertThat("Unexpected login challenge.", loginOne.getChallenges(),
        is("Password:Success, Mfa:Failure"));

    UserLoginDetailsDto loginTwo = userLogins.get(1);
    assertThat("Unexpected login id.", loginTwo.getEventId(), is("EVENT_ID_2"));
    assertThat("Unexpected login event.", loginTwo.getEvent(), is("EVENT_TYPE_2"));
    assertThat("Unexpected login date.", loginTwo.getEventDate(), is(eventInstantTwo));
    assertThat("Unexpected login result.", loginTwo.getResult(), is("RESPONSE_2"));
    assertThat("Unexpected login device.", loginTwo.getDevice(), is("DEVICE_2"));
    assertThat("Unexpected login challenge.", loginTwo.getChallenges(),
        is("Password:Failure"));
  }

  @Test
  void shouldGetUserAccountIdsWhenAccountsFound() {
    when(accountDetailsRepository.findAllByTraineeId(TRAINEE_ID_1)).thenReturn(Set.of(
        AccountDetails.builder().sub(USER_ID_1).build(),
        AccountDetails.builder().sub(USER_ID_2).build()
    ));

    Set<String> userAccountIds = service.getUserAccountIds(TRAINEE_ID_1);

    assertThat("Unexpected user IDs.", userAccountIds, containsInAnyOrder(USER_ID_1, USER_ID_2));
  }

  @Test
  void shouldGetEmptyUserAccountIdsWhenAccountsNotFound() {
    when(accountDetailsRepository.findAllByTraineeId(TRAINEE_ID_1)).thenReturn(Set.of());

    Set<String> userAccountIds = service.getUserAccountIds(TRAINEE_ID_1);

    assertThat("Unexpected user IDs count.", userAccountIds.size(), is(0));
  }

  @Test
  void shouldReturnEmptyWhenNoLatestEmailUpdateEventFound() {
    when(accountEventRepository.findFirstByTraineeIdAndTypeOrderByCreatedDesc(
        TRAINEE_ID_1, AccountEventType.EMAIL_UPDATED))
        .thenReturn(Optional.empty());

    Optional<EmailUpdateEventDto> result = service.getLatestEmailUpdateEvent(TRAINEE_ID_1);

    assertThat("Unexpected result.", result.isPresent(), is(false));
  }

  @Test
  void shouldReturnMappedDtoWhenLatestEmailUpdateEventFound() {
    AccountEvent event = AccountEvent.builder()
        .traineeId(TRAINEE_ID_1)
        .type(AccountEventType.EMAIL_UPDATED)
        .build();
    EmailUpdateEventDto dto = EmailUpdateEventDto.builder()
        .traineeId(TRAINEE_ID_1)
        .previousEmail("old@example.com")
        .newEmail("new@example.com")
        .build();

    when(accountEventRepository.findFirstByTraineeIdAndTypeOrderByCreatedDesc(
        TRAINEE_ID_1, AccountEventType.EMAIL_UPDATED))
        .thenReturn(Optional.of(event));
    when(accountEventMapper.toEmailUpdateEventDto(event)).thenReturn(dto);

    Optional<EmailUpdateEventDto> result = service.getLatestEmailUpdateEvent(TRAINEE_ID_1);

    assertThat("Unexpected result.", result.isPresent(), is(true));
    assertThat("Unexpected dto.", result.get(), is(dto));
    verify(accountEventMapper).toEmailUpdateEventDto(event);
  }

  @Test
  void shouldReconcileAccountDetails() {
    UserType user1 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_1).build(),
            AttributeType.builder().name(ATTRIBUTE_EMAIL).value(EMAIL).build(),
            AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(TRAINEE_ID_1).build(),
            AttributeType.builder().name(ATTRIBUTE_GIVEN_NAME).value(FORENAMES_1).build(),
            AttributeType.builder().name(ATTRIBUTE_FAMILY_NAME).value(SURNAME_1).build())
        .build();
    UserType user2 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_2).build(),
            AttributeType.builder().name(ATTRIBUTE_EMAIL).value("second@example.com").build(),
            AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(TRAINEE_ID_2).build(),
            AttributeType.builder().name(ATTRIBUTE_GIVEN_NAME).value(FORENAMES_2).build(),
            AttributeType.builder().name(ATTRIBUTE_FAMILY_NAME).value(SURNAME_2).build())
        .build();

    when(cognitoService.listUsers(any())).thenReturn(ListUsersResponse.builder()
        .users(user1, user2)
        .build());

    BulkWriteResult bulkWriteResult = mock(BulkWriteResult.class);
    when(accountDetailsRepository.bulkUpsertBySub(any())).thenReturn(bulkWriteResult);
    when(accountDetailsRepository.deleteByLastModifiedBefore(any())).thenReturn(1L);

    final Instant startTime = Instant.now();

    service.reconcileAccountDetails();

    ArgumentCaptor<ListUsersRequest> listUsersCaptor = ArgumentCaptor.captor();
    verify(cognitoService).listUsers(listUsersCaptor.capture());

    ListUsersRequest listUsersRequest = listUsersCaptor.getValue();
    assertThat("Unexpected user pool.", listUsersRequest.userPoolId(), is(USER_POOL_ID));
    assertThat("Unexpected pagination token.", listUsersRequest.paginationToken(), nullValue());

    ArgumentCaptor<List<AccountDetailsUpsertRequest>> upsertCaptor = ArgumentCaptor.captor();
    verify(accountDetailsRepository).bulkUpsertBySub(upsertCaptor.capture());

    List<AccountDetailsUpsertRequest> upsertRequests = upsertCaptor.getValue();
    assertThat("Unexpected request count.", upsertRequests, hasSize(2));

    AccountDetailsUpsertRequest request1 = upsertRequests.get(0);
    assertThat("Unexpected request sub.", request1.sub(), is(USER_ID_1));
    assertThat("Unexpected request email.", request1.email(), is(EMAIL));
    assertThat("Unexpected request trainee ID.", request1.traineeId(), is(TRAINEE_ID_1));
    assertThat("Unexpected request forename.", request1.forename(), is(FORENAMES_1));
    assertThat("Unexpected request surname.", request1.surname(), is(SURNAME_1));

    AccountDetailsUpsertRequest request2 = upsertRequests.get(1);
    assertThat("Unexpected request sub.", request2.sub(), is(USER_ID_2));
    assertThat("Unexpected request email.", request2.email(), is("second@example.com"));
    assertThat("Unexpected request trainee ID.", request2.traineeId(), is(TRAINEE_ID_2));
    assertThat("Unexpected request forename.", request2.forename(), is(FORENAMES_2));
    assertThat("Unexpected request surname.", request2.surname(), is(SURNAME_2));

    ArgumentCaptor<Instant> deleteCaptor = ArgumentCaptor.captor();
    verify(accountDetailsRepository).deleteByLastModifiedBefore(deleteCaptor.capture());

    Instant deleteTimestamp = deleteCaptor.getValue();
    long deleteBufferSeconds = Duration.between(deleteTimestamp, startTime).toSeconds();
    assertThat("Unexpected delete timestamp buffer.", (double) deleteBufferSeconds,
        closeTo(300, 1L));
  }

  @Test
  void shouldPaginateThroughAllUsersWhenReconcilingAccountDetails() {
    UserType user1 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_1).build(),
            AttributeType.builder().name(ATTRIBUTE_EMAIL).value(EMAIL).build(),
            AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(TRAINEE_ID_1).build())
        .build();
    UserType user2 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_2).build(),
            AttributeType.builder().name(ATTRIBUTE_EMAIL).value("second@example.com").build(),
            AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(TRAINEE_ID_2).build())
        .build();

    ListUsersResponse result1 = ListUsersResponse.builder()
        .users(user1)
        .paginationToken("tokenforpage2")
        .build();
    ListUsersResponse result2 = ListUsersResponse.builder()
        .users(user2)
        .build();

    ArgumentCaptor<ListUsersRequest> listUsersCaptor = ArgumentCaptor.captor();
    when(cognitoService.listUsers(listUsersCaptor.capture())).thenReturn(result1, result2);

    BulkWriteResult bulkWriteResult1 = mock(BulkWriteResult.class);
    BulkWriteResult bulkWriteResult2 = mock(BulkWriteResult.class);
    when(accountDetailsRepository.bulkUpsertBySub(any())).thenReturn(bulkWriteResult1,
        bulkWriteResult2);
    when(accountDetailsRepository.deleteByLastModifiedBefore(any())).thenReturn(1L);

    service.reconcileAccountDetails();

    List<ListUsersRequest> listUsersRequests = listUsersCaptor.getAllValues();
    assertThat("Unexpected request count.", listUsersRequests, hasSize(2));
    assertThat("Unexpected pagination token.", listUsersRequests.get(0).paginationToken(),
        nullValue());
    assertThat("Unexpected pagination token.", listUsersRequests.get(1).paginationToken(),
        is("tokenforpage2"));

    ArgumentCaptor<List<AccountDetailsUpsertRequest>> upsertCaptor = ArgumentCaptor.captor();
    verify(accountDetailsRepository, times(2)).bulkUpsertBySub(upsertCaptor.capture());

    List<List<AccountDetailsUpsertRequest>> upsertBatches = upsertCaptor.getAllValues();
    assertThat("Unexpected upsert batch count.", upsertBatches, hasSize(2));
    assertThat("Unexpected batch request count.", upsertBatches.get(0), hasSize(1));
    assertThat("Unexpected batch sub.", upsertBatches.get(0).get(0).sub(), is(USER_ID_1));
    assertThat("Unexpected batch request count.", upsertBatches.get(1), hasSize(1));
    assertThat("Unexpected batch sub.", upsertBatches.get(1).get(0).sub(), is(USER_ID_2));

    InOrder inOrder = inOrder(cognitoService, accountDetailsRepository);
    inOrder.verify(cognitoService).listUsers(any());
    inOrder.verify(accountDetailsRepository).bulkUpsertBySub(any());
    inOrder.verify(cognitoService).listUsers(any());
    inOrder.verify(accountDetailsRepository).bulkUpsertBySub(any());
    inOrder.verify(accountDetailsRepository).deleteByLastModifiedBefore(any());
  }

  @ParameterizedTest
  @NullAndEmptySource
  void shouldSkipBulkUpsertWhenNoUsersReturnedFromCognito(List<UserType> users) {
    when(cognitoService.listUsers(any())).thenReturn(ListUsersResponse.builder()
        .users(users)
        .build());
    when(accountDetailsRepository.deleteByLastModifiedBefore(any())).thenReturn(0L);

    service.reconcileAccountDetails();

    verify(cognitoService).listUsers(any());
    verify(accountDetailsRepository, never()).bulkUpsertBySub(any());
    verify(accountDetailsRepository).deleteByLastModifiedBefore(any());
  }

  @Test
  void shouldNotDeleteOrphansWhenErrorReconcilingAccountDetails() {
    UserType user1 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_1).build(),
            AttributeType.builder().name(ATTRIBUTE_EMAIL).value(EMAIL).build(),
            AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(TRAINEE_ID_1).build())
        .build();

    ListUsersResponse result1 = ListUsersResponse.builder()
        .users(user1)
        .paginationToken("tokenforpage2")
        .build();

    when(cognitoService.listUsers(any(ListUsersRequest.class)))
        .thenReturn(result1)
        .thenThrow(TooManyRequestsException.class);

    BulkWriteResult bulkWriteResult1 = mock(BulkWriteResult.class);
    when(accountDetailsRepository.bulkUpsertBySub(any())).thenReturn(bulkWriteResult1);

    assertThrows(TooManyRequestsException.class, () -> service.reconcileAccountDetails());

    verify(cognitoService, times(2)).listUsers(any());
    verify(accountDetailsRepository, times(1)).bulkUpsertBySub(any());
    verify(accountDetailsRepository, never()).deleteByLastModifiedBefore(any());
  }

  @Test
  void shouldPublishAllAccountsAfterReconcilingAccountDetails() {
    UserType user1 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_1).build(),
            AttributeType.builder().name(ATTRIBUTE_EMAIL).value(EMAIL).build(),
            AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(TRAINEE_ID_1).build())
        .build();
    when(cognitoService.listUsers(any())).thenReturn(ListUsersResponse.builder()
        .users(user1)
        .build());

    BulkWriteResult bulkWriteResult = mock(BulkWriteResult.class);
    when(accountDetailsRepository.bulkUpsertBySub(any())).thenReturn(bulkWriteResult);
    when(accountDetailsRepository.deleteByLastModifiedBefore(any())).thenReturn(0L);

    AccountDetails account1 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_1)
        .email(EMAIL)
        .traineeId(TRAINEE_ID_1)
        .forename(FORENAMES_1)
        .surname(SURNAME_1)
        .build();
    AccountDetails account2 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_2)
        .email("other@example.com")
        .traineeId(TRAINEE_ID_2)
        .forename(FORENAMES_2)
        .surname(SURNAME_2)
        .build();
    when(accountDetailsRepository.findAllBy()).thenReturn(Stream.of(account1, account2));

    service.reconcileAccountDetails();

    verify(accountDetailsRepository, never()).findAllByLastModifiedGreaterThanEqual(any());

    InOrder inOrder = inOrder(accountDetailsRepository, eventPublishService);
    inOrder.verify(accountDetailsRepository).bulkUpsertBySub(any());
    inOrder.verify(accountDetailsRepository).deleteByLastModifiedBefore(any());
    inOrder.verify(accountDetailsRepository).findAllBy();
    inOrder.verify(eventPublishService).publishAccountUpdateEvent(account1.id(), account1.sub(),
        account1.email(), account1.traineeId(), FORENAMES_1, SURNAME_1);
    inOrder.verify(eventPublishService).publishAccountUpdateEvent(account2.id(), account2.sub(),
        account2.email(), account2.traineeId(), FORENAMES_2, SURNAME_2);
  }

  @Test
  void shouldNotPublishAccountsWhenListingUsersFailsReconcilingAccountDetails() {
    when(cognitoService.listUsers(any(ListUsersRequest.class)))
        .thenThrow(TooManyRequestsException.class);

    assertThrows(TooManyRequestsException.class, () -> service.reconcileAccountDetails());

    verify(accountDetailsRepository, never()).findAllBy();
    verify(accountDetailsRepository, never()).findAllByLastModifiedGreaterThanEqual(any());
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }

  @Test
  void shouldNotPublishAccountsWhenUpsertFailsReconcilingAccountDetails() {
    UserType user1 = UserType.builder()
        .attributes(
            AttributeType.builder().name(ATTRIBUTE_USER_ID).value(USER_ID_1).build())
        .build();
    when(cognitoService.listUsers(any())).thenReturn(ListUsersResponse.builder()
        .users(user1)
        .build());
    when(accountDetailsRepository.bulkUpsertBySub(any()))
        .thenThrow(new RuntimeException("upsert error"));

    assertThrows(RuntimeException.class, () -> service.reconcileAccountDetails());

    verify(accountDetailsRepository, never()).findAllBy();
    verify(accountDetailsRepository, never()).findAllByLastModifiedGreaterThanEqual(any());
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }

  @Test
  void shouldNotPublishAccountsWhenDeleteFailsReconcilingAccountDetails() {
    when(cognitoService.listUsers(any())).thenReturn(ListUsersResponse.builder().build());
    when(accountDetailsRepository.deleteByLastModifiedBefore(any()))
        .thenThrow(new RuntimeException("delete error"));

    assertThrows(RuntimeException.class, () -> service.reconcileAccountDetails());

    verify(accountDetailsRepository, never()).findAllBy();
    verify(accountDetailsRepository, never()).findAllByLastModifiedGreaterThanEqual(any());
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminDeleteUser", "DeleteUser"})
  void shouldDeleteAccountWhenUserNotFoundDuringDeleteEvent(String apiName) {
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);

    service.updateAccountDetails(event);

    verify(accountDetailsRepository).deleteBySub(USER_ID_1);
    verify(eventPublishService, never()).publishAccountDeleteEvent(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminDeleteUser", "DeleteUser"})
  void shouldPublishAccountDeleteEventWhenAccountDeleted(String apiName) {
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);

    UUID accountId = UUID.randomUUID();
    AccountDetails existingAccount = AccountDetails.builder()
        .id(accountId)
        .sub(USER_ID_1)
        .email(EMAIL)
        .traineeId(TRAINEE_ID_1)
        .build();
    when(accountDetailsRepository.findBySub(USER_ID_1)).thenReturn(Optional.of(existingAccount));

    service.updateAccountDetails(event);

    InOrder inOrder = inOrder(accountDetailsRepository, eventPublishService);
    inOrder.verify(eventPublishService).publishAccountDeleteEvent(accountId);
    inOrder.verify(accountDetailsRepository).deleteBySub(USER_ID_1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminDeleteUser", "DeleteUser"})
  void shouldNotDeleteAccountWhenPublishDeleteEventFails(String apiName) {
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);

    UUID accountId = UUID.randomUUID();
    AccountDetails existingAccount = AccountDetails.builder()
        .id(accountId)
        .sub(USER_ID_1)
        .build();
    when(accountDetailsRepository.findBySub(USER_ID_1)).thenReturn(Optional.of(existingAccount));
    doThrow(new RuntimeException("publish error")).when(eventPublishService)
        .publishAccountDeleteEvent(accountId);

    assertThrows(RuntimeException.class, () -> service.updateAccountDetails(event));

    verify(accountDetailsRepository, never()).deleteBySub(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminCreateUser", "SignUp", "ConfirmSignUp", "AdminUpdateUserAttributes",
      "UpdateUserAttributes"})
  void shouldThrowWhenUserNotFoundForCreateOrUpdateEvent(String apiName) {
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);

    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenThrow(
        UserNotFoundException.class);

    assertThrows(UserNotFoundException.class, () -> service.updateAccountDetails(event));

    verify(accountDetailsRepository, never()).deleteBySub(any());
    verify(accountDetailsRepository, never()).upsertBySub(any());
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminCreateUser", "SignUp", "ConfirmSignUp", "AdminUpdateUserAttributes",
      "UpdateUserAttributes"})
  void shouldUpsertAccountForCreateOrUpdateEvent(String apiName) {
    String newEmail = "new@example.com";
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .forenames(FORENAMES_2)
        .surname(SURNAME_2)
        .build();
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(userDetails);

    AccountDetails upsertedAccount = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(
        new AccountDetailsUpsertResult(upsertedAccount, List.of()));

    service.updateAccountDetails(event);

    ArgumentCaptor<AccountDetailsUpsertRequest> upsertCaptor = ArgumentCaptor.captor();
    verify(accountDetailsRepository).upsertBySub(upsertCaptor.capture());

    AccountDetailsUpsertRequest upsertRequest = upsertCaptor.getValue();
    assertThat("Unexpected sub.", upsertRequest.sub(), is(USER_ID_1));
    assertThat("Unexpected email.", upsertRequest.email(), is("new@example.com"));
    assertThat("Unexpected trainee ID.", upsertRequest.traineeId(), is(TRAINEE_ID_2));
    assertThat("Unexpected forename.", upsertRequest.forename(), is(FORENAMES_2));
    assertThat("Unexpected surname.", upsertRequest.surname(), is(SURNAME_2));
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminCreateUser", "SignUp", "ConfirmSignUp", "AdminUpdateUserAttributes",
      "UpdateUserAttributes"})
  void shouldPublishAccountUpdateEventForCreateOrUpdateEvent(String apiName) {
    String newEmail = "email@email.com";
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .forenames(FORENAMES_2)
        .surname(SURNAME_2)
        .build();
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(userDetails);

    UUID accountId = UUID.randomUUID();
    AccountDetails upsertedAccount = AccountDetails.builder()
        .id(accountId)
        .sub(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .forename(FORENAMES_2)
        .surname(SURNAME_2)
        .build();
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(
        new AccountDetailsUpsertResult(upsertedAccount, List.of()));

    service.updateAccountDetails(event);

    InOrder inOrder = inOrder(accountDetailsRepository, eventPublishService);
    inOrder.verify(accountDetailsRepository).upsertBySub(any());
    inOrder.verify(eventPublishService)
        .publishAccountUpdateEvent(accountId, USER_ID_1, newEmail, TRAINEE_ID_2, FORENAMES_2,
            SURNAME_2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"AdminCreateUser", "SignUp", "ConfirmSignUp", "AdminUpdateUserAttributes",
      "UpdateUserAttributes"})
  void shouldPublishDisplacedAccountsAfterUpsertWhenCreateOrUpdateEvent(String apiName) {
    String newEmail = "email@email.com";
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(userDetails);

    AccountDetails displacedAccount = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub("old-sub")
        .traineeId(TRAINEE_ID_1)
        .forename(FORENAMES_1)
        .surname(SURNAME_1)
        .build();

    UUID accountId = UUID.randomUUID();
    AccountDetails upsertedAccount = AccountDetails.builder()
        .id(accountId)
        .sub(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(
        new AccountDetailsUpsertResult(upsertedAccount, List.of(displacedAccount)));

    CognitoEventDto event = new CognitoEventDto(apiName, Instant.now(), additionalEventData);
    service.updateAccountDetails(event);

    InOrder inOrder = inOrder(accountDetailsRepository, eventPublishService);
    inOrder.verify(accountDetailsRepository).upsertBySub(any());
    inOrder.verify(eventPublishService)
        .publishAccountUpdateEvent(displacedAccount.id(), displacedAccount.sub(), null,
            displacedAccount.traineeId(), FORENAMES_1, SURNAME_1);
    inOrder.verify(eventPublishService)
        .publishAccountUpdateEvent(accountId, USER_ID_1, newEmail, TRAINEE_ID_2, null, null);
  }

  @Test
  void shouldAttemptAllDisplacedAccountsAndRethrowWhenDisplacedPublishFails() {
    String newEmail = "email@email.com";
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(userDetails);

    AccountDetails displacedAccount1 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_2)
        .build();
    AccountDetails displacedAccount2 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_3)
        .build();

    UUID accountId = UUID.randomUUID();
    AccountDetails upsertedAccount = AccountDetails.builder()
        .id(accountId)
        .sub(USER_ID_1)
        .email(newEmail)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(
        new AccountDetailsUpsertResult(upsertedAccount,
            List.of(displacedAccount1, displacedAccount2)));

    RuntimeException publishFailure = new RuntimeException("publish failed");
    doThrow(publishFailure).when(eventPublishService)
        .publishAccountUpdateEvent(eq(displacedAccount1.id()), any(), any(), any(), any(), any());

    CognitoEventDto event = new CognitoEventDto("AdminUpdateUserAttributes", Instant.now(),
        additionalEventData);
    RuntimeException thrown = assertThrows(RuntimeException.class,
        () -> service.updateAccountDetails(event));

    assertThat("Unexpected exception.", thrown, sameInstance(publishFailure));
    verify(eventPublishService)
        .publishAccountUpdateEvent(displacedAccount2.id(), USER_ID_3, null, null, null, null);
    verify(eventPublishService, never())
        .publishAccountUpdateEvent(eq(accountId), any(), any(), any(), any(), any());
  }

  @ParameterizedTest
  @NullAndEmptySource
  void shouldUpsertAndStillPublishTargetAccountWhenEmailIsNullOrEmpty(String email) {
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .email(email)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(userDetails);

    UUID accountId = UUID.randomUUID();
    AccountDetails upsertedAccount = AccountDetails.builder()
        .id(accountId)
        .sub(USER_ID_1)
        .email(email)
        .traineeId(TRAINEE_ID_2)
        .build();
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(
        new AccountDetailsUpsertResult(upsertedAccount, List.of()));

    CognitoEventDto event = new CognitoEventDto("SignUp", Instant.now(), additionalEventData);
    service.updateAccountDetails(event);

    verify(cognitoService, never()).getUser(any());
    verify(accountDetailsRepository).upsertBySub(any(AccountDetailsUpsertRequest.class));
    verify(eventPublishService, times(1))
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
    verify(eventPublishService)
        .publishAccountUpdateEvent(accountId, USER_ID_1, email, TRAINEE_ID_2, null, null);
  }

  @Test
  void shouldUpsertWithoutEmailWhenEmailOwnedByAnotherUser() {
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).email(EMAIL).forenames(FORENAMES_1).build());
    when(cognitoService.getUser(EMAIL)).thenReturn(buildHolder(USER_ID_2, true, TRAINEE_ID_2));
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(new AccountDetailsUpsertResult(
        AccountDetails.builder().sub(USER_ID_1).build(), List.of()));

    service.updateAccountDetails(new CognitoEventDto("AdminUpdateUserAttributes", Instant.now(),
        new AdditionalEventData(USER_ID_1)));

    verify(accountDetailsRepository).upsertBySub(
        AccountDetailsUpsertRequest.builder().sub(USER_ID_1).forename(FORENAMES_1).build());
    verify(metricsService).incrementEmailWithheldCounter();
  }

  @Test
  void shouldUpsertWithEmailWhenVerified() {
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(
        UserAccountDetailsDto.builder().id(USER_ID_1).email(EMAIL).emailVerified(true).build());
    when(accountDetailsRepository.upsertBySub(any())).thenReturn(new AccountDetailsUpsertResult(
        AccountDetails.builder().sub(USER_ID_1).build(), List.of()));

    service.updateAccountDetails(new CognitoEventDto("AdminUpdateUserAttributes", Instant.now(),
        new AdditionalEventData(USER_ID_1)));

    verify(accountDetailsRepository).upsertBySub(
        AccountDetailsUpsertRequest.builder().sub(USER_ID_1).email(EMAIL).build());
    verify(cognitoService, never()).getUser(any());
    verify(metricsService, never()).incrementEmailWithheldCounter();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shouldOnlyUpsertEmailForOwnerWhenHoldersOnSamePage(boolean ownerFirst) {
    UserType owner = buildHolder(USER_ID_1, true, null);
    UserType other = buildHolder(USER_ID_2, false, TRAINEE_ID_2);

    List<List<AccountDetailsUpsertRequest>> batches = reconcilePages(
        List.of(ownerFirst ? List.of(owner, other) : List.of(other, owner)));

    assertThat("Unexpected requests.", batches.get(0), containsInAnyOrder(
        AccountDetailsUpsertRequest.builder().sub(USER_ID_1).email(EMAIL).build(),
        AccountDetailsUpsertRequest.builder().sub(USER_ID_2).traineeId(TRAINEE_ID_2).build()));
    verify(metricsService).setDuplicateEmails(1);
  }

  @Test
  void shouldNotUpsertEmailWhenOwnerOnEarlierPage() {
    List<List<AccountDetailsUpsertRequest>> batches = reconcilePages(List.of(
        List.of(buildHolder(USER_ID_1, true, null)),
        List.of(buildHolder(USER_ID_2, false, TRAINEE_ID_2))));

    assertThat("Unexpected owner email.", batches.get(0).get(0).email(), is(EMAIL));
    assertThat("Unexpected other email.", batches.get(1).get(0).email(), nullValue());
    verify(metricsService).setDuplicateEmails(1);
  }

  @Test
  void shouldUpsertEmailToDisplacePreviousHolderWhenOwnerOnLaterPage() {
    List<List<AccountDetailsUpsertRequest>> batches = reconcilePages(List.of(
        List.of(buildHolder(USER_ID_2, false, null)),
        List.of(buildHolder(USER_ID_1, false, TRAINEE_ID_1))));

    assertThat("Unexpected first email.", batches.get(0).get(0).email(), is(EMAIL));
    assertThat("Unexpected owner email.", batches.get(1).get(0).email(), is(EMAIL));
    verify(metricsService).setDuplicateEmails(1);
  }

  @Test
  void shouldReportNoDuplicatesWhenSameUserReturnedTwice() {
    List<List<AccountDetailsUpsertRequest>> batches = reconcilePages(List.of(
        List.of(buildHolder(USER_ID_1, false, null)),
        List.of(buildHolder(USER_ID_1, false, null))));

    assertThat("Unexpected email.", batches.get(1).get(0).email(), is(EMAIL));
    verify(metricsService).setDuplicateEmails(0);
  }

  @ParameterizedTest
  @NullAndEmptySource
  void shouldNotReportDuplicatesWhenReconcilingUsersWithoutEmails(String email) {
    List<List<AccountDetailsUpsertRequest>> batches = reconcilePages(List.of(List.of(
        buildHolder(USER_ID_1, email, false, null), buildHolder(USER_ID_2, email, false, null))));

    assertThat("Unexpected requests.", batches.get(0), containsInAnyOrder(
        AccountDetailsUpsertRequest.builder().sub(USER_ID_1).email(email).build(),
        AccountDetailsUpsertRequest.builder().sub(USER_ID_2).email(email).build()));
    verify(metricsService).setDuplicateEmails(0);
  }

  /**
   * Reconcile the account details with the given pages of Cognito users.
   *
   * @param pages The pages of users.
   * @return The batches of upsert requests, one per page.
   */
  private List<List<AccountDetailsUpsertRequest>> reconcilePages(List<List<UserType>> pages) {
    when(cognitoService.listUsers(any())).thenAnswer(inv -> {
      String token = inv.getArgument(0, ListUsersRequest.class).paginationToken();
      int page = token == null ? 0 : Integer.parseInt(token);
      return ListUsersResponse.builder()
          .users(pages.get(page))
          .paginationToken(page + 1 < pages.size() ? String.valueOf(page + 1) : null)
          .build();
    });
    when(accountDetailsRepository.bulkUpsertBySub(any())).thenReturn(mock(BulkWriteResult.class));

    service.reconcileAccountDetails();

    ArgumentCaptor<List<AccountDetailsUpsertRequest>> captor = ArgumentCaptor.captor();
    verify(accountDetailsRepository, times(pages.size())).bulkUpsertBySub(captor.capture());
    return captor.getAllValues();
  }

  /**
   * Build a Cognito user holding the test email.
   *
   * @param sub       The sub of the user.
   * @param verified  Whether the email is verified.
   * @param traineeId The linked trainee ID, or null if not linked.
   * @return The built user.
   */
  private static UserType buildHolder(String sub, boolean verified, String traineeId) {
    return buildHolder(sub, EMAIL, verified, traineeId);
  }

  /**
   * Build a Cognito user holding the given email.
   *
   * @param sub       The sub of the user.
   * @param email     The email held by the user, or null if they have no email.
   * @param verified  Whether the email is verified.
   * @param traineeId The linked trainee ID, or null if not linked.
   * @return The built user.
   */
  private static UserType buildHolder(String sub, String email, boolean verified,
      String traineeId) {
    return UserType.builder()
        .attributes(Stream.of(
                AttributeType.builder().name(ATTRIBUTE_USER_ID).value(sub).build(),
                AttributeType.builder().name(ATTRIBUTE_EMAIL).value(email).build(),
                AttributeType.builder().name(ATTRIBUTE_EMAIL_VERIFIED)
                    .value(String.valueOf(verified)).build(),
                AttributeType.builder().name(ATTRIBUTE_TRAINEE_ID).value(traineeId).build())
            .filter(attribute -> attribute.value() != null)
            .toList())
        .build();
  }

  @Test
  void shouldIgnoreUnexpectedCognitoEventName() {
    AdditionalEventData additionalEventData = new AdditionalEventData(USER_ID_1);
    CognitoEventDto event = new CognitoEventDto("UnexpectedEventName", Instant.now(),
        additionalEventData);

    UserAccountDetailsDto userDetails = UserAccountDetailsDto.builder()
        .id(USER_ID_1)
        .build();
    when(cognitoService.getUserDetails(USER_ID_1, false, false)).thenReturn(userDetails);

    service.updateAccountDetails(event);

    verify(accountDetailsRepository, never()).upsertBySub(any());
  }

  @Test
  void shouldPublishUpdateEventForAllAccountsWhenRefreshWithoutStartDate() {
    AccountDetails account1 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_1)
        .email(EMAIL)
        .traineeId(TRAINEE_ID_1)
        .forename(FORENAMES_1)
        .surname(SURNAME_1)
        .build();
    AccountDetails account2 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_2)
        .email("other@example.com")
        .traineeId(TRAINEE_ID_2)
        .forename(FORENAMES_2)
        .surname(SURNAME_2)
        .build();
    when(accountDetailsRepository.findAllBy()).thenReturn(Stream.of(account1, account2));

    service.publishAccountRefresh(null);

    verify(accountDetailsRepository, never()).findAllByLastModifiedGreaterThanEqual(any());
    verify(eventPublishService).publishAccountUpdateEvent(account1.id(), account1.sub(),
        account1.email(), account1.traineeId(), FORENAMES_1, SURNAME_1);
    verify(eventPublishService).publishAccountUpdateEvent(account2.id(), account2.sub(),
        account2.email(), account2.traineeId(), FORENAMES_2, SURNAME_2);
  }

  @Test
  void shouldPublishUpdateEventForAccountsModifiedSinceStartDateWhenRefresh() {
    Instant startDate = Instant.now().minus(Duration.ofDays(1));
    AccountDetails account1 = AccountDetails.builder()
        .id(UUID.randomUUID())
        .sub(USER_ID_1)
        .email(EMAIL)
        .traineeId(TRAINEE_ID_1)
        .forename(FORENAMES_1)
        .surname(SURNAME_1)
        .build();
    when(accountDetailsRepository.findAllByLastModifiedGreaterThanEqual(startDate)).thenReturn(
        Stream.of(account1));

    service.publishAccountRefresh(startDate);

    verify(accountDetailsRepository, never()).findAllBy();
    verify(eventPublishService).publishAccountUpdateEvent(account1.id(), account1.sub(),
        account1.email(), account1.traineeId(), FORENAMES_1, SURNAME_1);
  }

  @Test
  void shouldNotPublishAnyEventsWhenNoAccountsFoundForRefresh() {
    when(accountDetailsRepository.findAllBy()).thenReturn(Stream.of());

    service.publishAccountRefresh(null);

    verify(eventPublishService, never())
        .publishAccountUpdateEvent(any(), any(), any(), any(), any(), any());
  }
}
