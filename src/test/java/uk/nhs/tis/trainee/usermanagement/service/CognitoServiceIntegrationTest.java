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

package uk.nhs.tis.trainee.usermanagement.service;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminGetUserRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminGetUserResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminUpdateUserAttributesRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ListUsersRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.ListUsersResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserType;
import uk.nhs.tis.trainee.usermanagement.DockerImageNames;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class CognitoServiceIntegrationTest {

  private static final String EMAIL = "trainee@example.com";
  private static final String VERIFIED_ID = UUID.randomUUID().toString();
  private static final String UNVERIFIED_ID = UUID.randomUUID().toString();

  @Container
  @ServiceConnection
  private static final MongoDBContainer mongoDBContainer = new MongoDBContainer(
      DockerImageNames.MONGO);

  @Autowired
  private CognitoService service;

  @MockitoBean
  private CognitoIdentityProviderClient cognitoClient;

  @MockitoBean
  private EventPublishService eventPublishService;

  @Test
  void shouldListAllUsersHoldingEmailWithVerificationState() {
    when(cognitoClient.listUsers(any(ListUsersRequest.class))).thenReturn(
        ListUsersResponse.builder()
            .users(user(UNVERIFIED_ID, false), user(VERIFIED_ID, true))
            .build());

    List<UserAccountDetailsDto> users = service.listUsersByEmail(EMAIL);

    assertThat("Unexpected user count.", users, hasSize(2));
    assertThat("Unexpected ID.", users.get(0).getId(), is(UNVERIFIED_ID));
    assertThat("Unexpected verified flag.", users.get(0).isEmailVerified(), is(false));
    assertThat("Unexpected ID.", users.get(1).getId(), is(VERIFIED_ID));
    assertThat("Unexpected verified flag.", users.get(1).isEmailVerified(), is(true));
  }

  @Test
  void shouldGetOwnerWhenSeveralUsersHoldEmail() {
    when(cognitoClient.listUsers(any(ListUsersRequest.class))).thenReturn(
        ListUsersResponse.builder()
            .users(user(UNVERIFIED_ID, false), user(VERIFIED_ID, true))
            .build());

    UserAccountDetailsDto user = service.getUserDetails(EMAIL, false, false);

    assertThat("Unexpected ID.", user.getId(), is(VERIFIED_ID));
  }

  @Test
  void shouldNotModifyUserWhenGettingDetailsWithoutMfaTypeBackfill() {
    when(cognitoClient.listUsers(any(ListUsersRequest.class))).thenReturn(
        ListUsersResponse.builder().users(user(UNVERIFIED_ID, false)).build());
    when(cognitoClient.adminGetUser(any(AdminGetUserRequest.class))).thenReturn(
        AdminGetUserResponse.builder().userAttributes(List.of()).build());

    UserAccountDetailsDto user = service.getUserDetails(UNVERIFIED_ID, false, true, false);

    assertThat("Unexpected MFA status.", user.getMfaStatus(), is("NO_MFA"));
    verify(cognitoClient, never()).adminUpdateUserAttributes(
        any(AdminUpdateUserAttributesRequest.class));
  }

  /**
   * Create a Cognito user holding the {@link #EMAIL}.
   *
   * @param sub           The sub of the user.
   * @param emailVerified Whether the email is verified.
   * @return The created user.
   */
  private UserType user(String sub, boolean emailVerified) {
    return UserType.builder()
        .attributes(
            AttributeType.builder().name("sub").value(sub).build(),
            AttributeType.builder().name("email").value(EMAIL).build(),
            AttributeType.builder().name("email_verified").value(String.valueOf(emailVerified))
                .build())
        .build();
  }
}

