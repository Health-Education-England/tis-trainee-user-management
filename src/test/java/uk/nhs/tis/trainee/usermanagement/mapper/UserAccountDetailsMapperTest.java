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

package uk.nhs.tis.trainee.usermanagement.mapper;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminGetUserResponse;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserType;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;

class UserAccountDetailsMapperTest {

  private static final String ATTRIBUTE_EMAIL_VERIFIED = "email_verified";

  private UserAccountDetailsMapper mapper;

  @BeforeEach
  void setUp() {
    mapper = new UserAccountDetailsMapperImpl();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shouldMapEmailVerifiedFromUser(boolean emailVerified) {
    UserType user = UserType.builder()
        .attributes(emailVerifiedAttribute(emailVerified))
        .build();

    UserAccountDetailsDto dto = mapper.toDto(user, List.of());

    assertThat("Unexpected email verified.", dto.isEmailVerified(), is(emailVerified));
  }

  @Test
  void shouldMapEmailNotVerifiedFromUserWhenAttributeMissing() {
    UserType user = UserType.builder().attributes(List.of()).build();

    UserAccountDetailsDto dto = mapper.toDto(user, List.of());

    assertThat("Unexpected email verified.", dto.isEmailVerified(), is(false));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shouldMapEmailVerifiedFromAdminGetUserResponse(boolean emailVerified) {
    AdminGetUserResponse response = AdminGetUserResponse.builder()
        .userAttributes(emailVerifiedAttribute(emailVerified))
        .build();

    UserAccountDetailsDto dto = mapper.toDto(response, List.of());

    assertThat("Unexpected email verified.", dto.isEmailVerified(), is(emailVerified));
  }

  @Test
  void shouldMapEmailNotVerifiedFromAdminGetUserResponseWhenAttributeMissing() {
    AdminGetUserResponse response = AdminGetUserResponse.builder()
        .userAttributes(List.of())
        .build();

    UserAccountDetailsDto dto = mapper.toDto(response, List.of());

    assertThat("Unexpected email verified.", dto.isEmailVerified(), is(false));
  }

  private AttributeType emailVerifiedAttribute(boolean emailVerified) {
    return AttributeType.builder()
        .name(ATTRIBUTE_EMAIL_VERIFIED)
        .value(String.valueOf(emailVerified))
        .build();
  }
}

