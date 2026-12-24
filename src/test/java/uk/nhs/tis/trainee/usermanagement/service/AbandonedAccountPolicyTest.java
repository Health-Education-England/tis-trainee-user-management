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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static uk.nhs.tis.trainee.usermanagement.service.AbandonedAccountPolicy.Classification.ABANDONED;
import static uk.nhs.tis.trainee.usermanagement.service.AbandonedAccountPolicy.Classification.ACTIVE;
import static uk.nhs.tis.trainee.usermanagement.service.AbandonedAccountPolicy.Classification.LINKED;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.nhs.tis.trainee.usermanagement.config.AbandonedAccountProperties;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;
import uk.nhs.tis.trainee.usermanagement.service.AbandonedAccountPolicy.Classification;

class AbandonedAccountPolicyTest {

  private static final Supplier<Instant> NOT_CALLED = () -> fail("Sign-in history was requested.");

  private AbandonedAccountPolicy policy;

  @BeforeEach
  void setUp() {
    policy = new AbandonedAccountPolicy(
        new AbandonedAccountProperties(Duration.ofDays(90), Duration.ofDays(7)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shouldBeLinkedWhenAccountHasTraineeId(boolean emailVerified) {
    UserAccountDetailsDto account = UserAccountDetailsDto.builder()
        .traineeId("40")
        .emailVerified(emailVerified)
        .build();

    assertThat("Unexpected classification.", policy.classify(account, false, NOT_CALLED),
        is(LINKED));
  }

  @Test
  void shouldBeActiveWhenEmailVerified() {
    UserAccountDetailsDto account = UserAccountDetailsDto.builder().emailVerified(true).build();

    assertThat("Unexpected classification.", policy.classify(account, false, NOT_CALLED),
        is(ACTIVE));
  }

  @ParameterizedTest
  @CsvSource({"89, ACTIVE", "91, ABANDONED"})
  void shouldApplyInactivityPeriod(int daysSinceSignIn, Classification expected) {
    UserAccountDetailsDto account = UserAccountDetailsDto.builder().build();
    Instant lastSignIn = Instant.now().minus(Duration.ofDays(daysSinceSignIn));

    assertThat("Unexpected classification.", policy.classify(account, false, () -> lastSignIn),
        is(expected));
  }

  @ParameterizedTest
  @CsvSource({
      "6, true, ACTIVE",
      "8, true, ABANDONED",
      "6, false, ABANDONED"
  })
  void shouldApplyGracePeriodOnlyWhenRequested(int daysSinceCreated, boolean applyGracePeriod,
      Classification expected) {
    UserAccountDetailsDto account = UserAccountDetailsDto.builder()
        .accountCreated(Instant.now().minus(Duration.ofDays(daysSinceCreated)))
        .build();

    assertThat("Unexpected classification.", policy.classify(account, applyGracePeriod, () -> null),
        is(expected));
  }

  @Test
  void shouldBeActiveWhenGracePeriodAppliedAndCreationUnknown() {
    UserAccountDetailsDto account = UserAccountDetailsDto.builder().build();

    assertThat("Unexpected classification.", policy.classify(account, true, NOT_CALLED),
        is(ACTIVE));
  }
}
