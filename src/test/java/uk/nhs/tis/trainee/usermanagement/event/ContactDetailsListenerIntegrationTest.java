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
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.SQS;
import static software.amazon.awssdk.services.sqs.model.QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES;
import static software.amazon.awssdk.services.sqs.model.QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE;

import io.awspring.cloud.sns.core.SnsTemplate;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminDeleteUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminListUserAuthEventsResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AuthEventType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventResponseType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.EventType;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import uk.nhs.tis.trainee.usermanagement.DockerImageNames;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;
import uk.nhs.tis.trainee.usermanagement.model.AccountEvent;
import uk.nhs.tis.trainee.usermanagement.model.AccountEvent.AccountEventDetail;
import uk.nhs.tis.trainee.usermanagement.model.AccountEvent.EmailHolderDetail;
import uk.nhs.tis.trainee.usermanagement.model.AccountEvent.EmailUpdatedDetail;
import uk.nhs.tis.trainee.usermanagement.model.AccountEventType;
import uk.nhs.tis.trainee.usermanagement.service.CognitoService;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class ContactDetailsListenerIntegrationTest {

  private static final String CONTACT_DETAILS_QUEUE = UUID.randomUUID().toString();

  private static final String USER_ID = UUID.randomUUID().toString();
  private static final String TRAINEE_ID = UUID.randomUUID().toString();
  private static final String USER_EMAIL_OLD = "old@example.com";
  private static final String USER_EMAIL_NEW = "new@example.com";
  private static final String FORENAMES_NEW = "New Forenames";
  private static final String SURNAME_NEW = "New Surname";

  private static final String UNLINKED_ID = UUID.randomUUID().toString();
  private static final String DUPLICATE_ID = UUID.randomUUID().toString();
  private static final String LINKED_ID = UUID.randomUUID().toString();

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
    registry.add("application.aws.sqs.contact-details.updated", () -> CONTACT_DETAILS_QUEUE);

    registry.add("spring.cloud.aws.region.static", localstack::getRegion);
    registry.add("spring.cloud.aws.credentials.access-key", localstack::getAccessKey);
    registry.add("spring.cloud.aws.credentials.secret-key", localstack::getSecretKey);
    registry.add("spring.cloud.aws.sqs.endpoint",
        () -> localstack.getEndpointOverride(SQS).toString());
    registry.add("spring.cloud.aws.sqs.enabled", () -> true);
  }

  @BeforeAll
  static void setUpBeforeAll() throws IOException, InterruptedException {
    localstack.execInContainer("awslocal sqs create-queue --queue-name", CONTACT_DETAILS_QUEUE);
  }

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private SqsTemplate sqsTemplate;

  @Autowired
  private SqsAsyncClient sqsAsyncClient;

  @MockitoBean
  private CognitoService cognitoService;

  @MockitoBean
  private SnsTemplate snsTemplate;

  @AfterEach
  void cleanUp() {
    mongoTemplate.findAllAndRemove(new Query(), AccountEvent.class);
    mongoTemplate.findAllAndRemove(new Query(), AccountDetails.class);
  }

  @Test
  void shouldStoreAccountEventWhenContactDetailsUpdated() {
    mongoTemplate.save(AccountDetails.builder()
        .sub(USER_ID)
        .traineeId(TRAINEE_ID)
        .email(USER_EMAIL_OLD)
        .build());

    UserAccountDetailsDto oldDetails = UserAccountDetailsDto.builder()
        .id(USER_ID)
        .traineeId(TRAINEE_ID)
        .email(USER_EMAIL_OLD)
        .build();

    when(cognitoService.getUserDetails(USER_ID)).thenReturn(oldDetails);
    when(cognitoService.listUsersByEmail(USER_EMAIL_NEW)).thenReturn(List.of());

    String message = """
        {
          "record": {
            "data": {
              "id": "%s",
              "email": "%s"
            }
          }
        }
        """.formatted(TRAINEE_ID, USER_EMAIL_NEW);

    sqsTemplate.send(CONTACT_DETAILS_QUEUE, message);

    Criteria criteria = Criteria.where("userId").is(USER_ID);
    Query query = Query.query(criteria);

    await()
        .pollInterval(Duration.ofSeconds(2))
        .atMost(Duration.ofSeconds(10))
        .ignoreExceptions()
        .untilAsserted(() -> {
          AccountEvent found = mongoTemplate.findOne(query, AccountEvent.class);
          assertThat("No account event found.", found, notNullValue());

          AccountEventDetail eventDetail = found.detail();
          assertThat("Unexpected event detail type.", eventDetail,
              instanceOf(EmailUpdatedDetail.class));

          EmailUpdatedDetail emailUpdatedDetail = (EmailUpdatedDetail) eventDetail;
          assertThat("Unexpected old email.", emailUpdatedDetail.before(), is(USER_EMAIL_OLD));
          assertThat("Unexpected new email.", emailUpdatedDetail.after(), is(USER_EMAIL_NEW));
        });
  }

  @Test
  void shouldDeleteAbandonedEmailHolderWhenContactDetailsUpdated() {
    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(
        AdminListUserAuthEventsResponse.builder().build());

    sendUpdateWithEmailHolder(UserAccountDetailsDto.builder()
        .id(UNLINKED_ID)
        .userStatus("UNCONFIRMED")
        .build());

    awaitEvent(AccountEventType.ABANDONED_ACCOUNT_DELETED, UNLINKED_ID);
    awaitMessageAcknowledged();

    ArgumentCaptor<AdminDeleteUserRequest> deleteCaptor = ArgumentCaptor.captor();
    verify(cognitoService).adminDeleteUser(deleteCaptor.capture());
    assertThat("Unexpected deleted user.", deleteCaptor.getValue().username(), is(UNLINKED_ID));
    verify(cognitoService).updateAttributes(eq(USER_ID), any());
  }

  @Test
  void shouldRecordConflictWithoutRedeliveryWhenEmailHolderIsLinked() {
    sendUpdateWithEmailHolder(
        UserAccountDetailsDto.builder().id(LINKED_ID).traineeId("otherTrainee").build());

    awaitEvent(AccountEventType.EMAIL_UPDATE_CONFLICT, LINKED_ID);
    awaitMessageAcknowledged();

    long conflictCount = mongoTemplate.count(
        eventQuery(AccountEventType.EMAIL_UPDATE_CONFLICT), AccountEvent.class);
    assertThat("Unexpected conflict event count.", conflictCount, is(1L));
    verify(cognitoService, times(1)).listUsersByEmail(USER_EMAIL_NEW);
    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  @Test
  void shouldRecordConflictWhenEmailHolderIsVerifiedButNotLinked() {
    sendUpdateWithEmailHolder(UserAccountDetailsDto.builder()
        .id(UNLINKED_ID)
        .userStatus("CONFIRMED")
        .emailVerified(true)
        .build());

    awaitEvent(AccountEventType.EMAIL_UPDATE_CONFLICT, UNLINKED_ID);
    awaitMessageAcknowledged();

    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  @Test
  void shouldRecordConflictWhenUnlinkedEmailHolderSignedInWithinDefaultInactivityPeriod() {
    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(
        AdminListUserAuthEventsResponse.builder()
            .authEvents(AuthEventType.builder()
                .creationDate(Instant.now().minus(Duration.ofDays(89)))
                .eventType(EventType.SIGN_IN)
                .eventResponse(EventResponseType.PASS)
                .build())
            .build());

    sendUpdateWithEmailHolder(UserAccountDetailsDto.builder()
        .id(UNLINKED_ID)
        .userStatus("CONFIRMED")
        .build());

    awaitEvent(AccountEventType.EMAIL_UPDATE_CONFLICT, UNLINKED_ID);
    awaitMessageAcknowledged();

    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  @Test
  void shouldOnlyUpdateNamesWhenEmailAlreadyHeldAlongsideAbandonedAccount() {
    saveAccount(USER_ID, USER_EMAIL_NEW);

    when(cognitoService.listUsersByEmail(USER_EMAIL_NEW)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(UNLINKED_ID).email(USER_EMAIL_NEW).build(),
        UserAccountDetailsDto.builder()
            .id(USER_ID)
            .traineeId(TRAINEE_ID)
            .email(USER_EMAIL_NEW)
            .emailVerified(true)
            .build()));

    sendContactDetailsUpdate();

    awaitMessageAcknowledged();

    ArgumentCaptor<List<AttributeType>> attributesCaptor = ArgumentCaptor.captor();
    verify(cognitoService).updateAttributes(eq(USER_ID), attributesCaptor.capture());
    assertThat("Unexpected updated attributes.", attributesCaptor.getValue(), containsInAnyOrder(
        AttributeType.builder().name("given_name").value(FORENAMES_NEW).build(),
        AttributeType.builder().name("family_name").value(SURNAME_NEW).build()));
    verify(cognitoService, never()).adminDeleteUser(any());
    assertThat("Unexpected account event count.",
        mongoTemplate.count(new Query(), AccountEvent.class), is(0L));
  }

  @Test
  void shouldKeepDuplicateHoldingCurrentEmailWhenAbandonedAccountAlsoHoldsIt() {
    saveAccount(USER_ID, USER_EMAIL_OLD);
    saveAccount(DUPLICATE_ID, null);

    when(cognitoService.listUsersByEmail(USER_EMAIL_NEW)).thenReturn(List.of(
        UserAccountDetailsDto.builder().id(UNLINKED_ID).email(USER_EMAIL_NEW).build(),
        UserAccountDetailsDto.builder()
            .id(USER_ID)
            .traineeId(TRAINEE_ID)
            .email(USER_EMAIL_NEW)
            .emailVerified(true)
            .build()));
    when(cognitoService.getUserDetails(DUPLICATE_ID, false, true, false)).thenReturn(
        UserAccountDetailsDto.builder().mfaStatus("NO_MFA").userStatus("CONFIRMED").build());

    sendContactDetailsUpdate();

    awaitMessageAcknowledged();

    ArgumentCaptor<AdminDeleteUserRequest> deleteCaptor = ArgumentCaptor.captor();
    verify(cognitoService).adminDeleteUser(deleteCaptor.capture());
    assertThat("Unexpected deleted user.", deleteCaptor.getValue().username(), is(DUPLICATE_ID));
  }

  /**
   * Store the account details of a user account linked to the trainee.
   *
   * @param sub   The ID of the user account.
   * @param email The email of the user account, may be null.
   */
  private void saveAccount(String sub, String email) {
    mongoTemplate.save(AccountDetails.builder()
        .sub(sub)
        .traineeId(TRAINEE_ID)
        .email(email)
        .build());
  }

  /**
   * Send a contact details update, where the new email is held by another account.
   *
   * @param holder The other account.
   */
  private void sendUpdateWithEmailHolder(UserAccountDetailsDto holder) {
    saveAccount(USER_ID, USER_EMAIL_OLD);

    when(cognitoService.getUserDetails(USER_ID)).thenReturn(UserAccountDetailsDto.builder()
        .id(USER_ID)
        .traineeId(TRAINEE_ID)
        .email(USER_EMAIL_OLD)
        .build());
    when(cognitoService.listUsersByEmail(USER_EMAIL_NEW)).thenReturn(List.of(holder));

    sendContactDetailsUpdate();
  }

  /**
   * Send a contact details update for the trainee with the new email and names.
   */
  private void sendContactDetailsUpdate() {
    sqsTemplate.send(CONTACT_DETAILS_QUEUE, """
        {
          "record": {
            "data": {
              "id": "%s",
              "email": "%s",
              "forenames": "%s",
              "surname": "%s"
            }
          }
        }
        """.formatted(TRAINEE_ID, USER_EMAIL_NEW, FORENAMES_NEW, SURNAME_NEW));
  }

  /**
   * Get a query for the user's account events of the given type.
   *
   * @param type The event type.
   * @return The built query.
   */
  private Query eventQuery(AccountEventType type) {
    return Query.query(Criteria.where("userId").is(USER_ID).and("type").is(type));
  }

  /**
   * Wait for an event to be stored with details of the other account.
   *
   * @param type     The expected event type.
   * @param holderId The expected ID of the other account.
   */
  private void awaitEvent(AccountEventType type, String holderId) {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          AccountEvent found = mongoTemplate.findOne(eventQuery(type), AccountEvent.class);
          assertThat("No account event found.", found, notNullValue());
          assertThat("Unexpected event detail.", found.detail(),
              is(new EmailHolderDetail(holderId, USER_EMAIL_NEW)));
        });
  }

  /**
   * Wait for the sent message to be acknowledged. A message which failed processing stays in
   * flight until its visibility timeout expires, so would not be acknowledged in time.
   */
  private void awaitMessageAcknowledged() {
    String queueUrl = sqsAsyncClient.getQueueUrl(request -> request
        .queueName(CONTACT_DETAILS_QUEUE)).join().queueUrl();

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          Map<QueueAttributeName, String> attributes = sqsAsyncClient.getQueueAttributes(
              request -> request
                  .queueUrl(queueUrl)
                  .attributeNames(APPROXIMATE_NUMBER_OF_MESSAGES,
                      APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)).join().attributes();
          assertThat("Unexpected waiting messages.",
              attributes.get(APPROXIMATE_NUMBER_OF_MESSAGES), is("0"));
          assertThat("Unexpected in flight messages.",
              attributes.get(APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE), is("0"));
        });
  }
}
