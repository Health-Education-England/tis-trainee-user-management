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
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.SQS;

import io.awspring.cloud.sns.core.SnsTemplate;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminListUserAuthEventsResponse;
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
    when(cognitoService.getUserDetails("abandonedId", false, true, false)).thenReturn(
        UserAccountDetailsDto.builder().mfaStatus("NO_MFA").userStatus("UNCONFIRMED").build());
    when(cognitoService.adminListUserAuthEvents(any())).thenReturn(
        AdminListUserAuthEventsResponse.builder().build());

    sendUpdateWithEmailHolder(UserAccountDetailsDto.builder().id("abandonedId").build());

    awaitEvent(AccountEventType.ABANDONED_ACCOUNT_DELETED, "abandonedId");
    await().atMost(Duration.ofSeconds(10)).untilAsserted(
        () -> verify(cognitoService).updateAttributes(eq(USER_ID), any()));
    verify(cognitoService).adminDeleteUser(any());
  }

  @Test
  void shouldRecordConflictWhenEmailHolderIsLinked() {
    sendUpdateWithEmailHolder(
        UserAccountDetailsDto.builder().id("linkedId").traineeId("otherTrainee").build());

    awaitEvent(AccountEventType.EMAIL_UPDATE_CONFLICT, "linkedId");
    verify(cognitoService, never()).adminDeleteUser(any());
    verify(cognitoService, never()).updateAttributes(any(), any());
  }

  /**
   * Send a contact details update, where the new email is held by another account.
   *
   * @param holder The other account.
   */
  private void sendUpdateWithEmailHolder(UserAccountDetailsDto holder) {
    mongoTemplate.save(AccountDetails.builder()
        .sub(USER_ID)
        .traineeId(TRAINEE_ID)
        .email(USER_EMAIL_OLD)
        .build());

    when(cognitoService.getUserDetails(USER_ID)).thenReturn(UserAccountDetailsDto.builder()
        .id(USER_ID)
        .traineeId(TRAINEE_ID)
        .email(USER_EMAIL_OLD)
        .build());
    when(cognitoService.listUsersByEmail(USER_EMAIL_NEW)).thenReturn(List.of(holder));

    sqsTemplate.send(CONTACT_DETAILS_QUEUE, """
        {
          "record": {
            "data": {
              "id": "%s",
              "email": "%s"
            }
          }
        }
        """.formatted(TRAINEE_ID, USER_EMAIL_NEW));
  }

  /**
   * Wait for an event to be stored with details of the other account.
   *
   * @param type     The expected event type.
   * @param holderId The expected ID of the other account.
   */
  private void awaitEvent(AccountEventType type, String holderId) {
    Query query = Query.query(Criteria.where("userId").is(USER_ID).and("type").is(type));

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          AccountEvent found = mongoTemplate.findOne(query, AccountEvent.class);
          assertThat("No account event found.", found, notNullValue());
          assertThat("Unexpected event detail.", found.detail(),
              is(new EmailHolderDetail(holderId, USER_EMAIL_NEW)));
        });
  }
}
