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

import java.time.Instant;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.nhs.tis.trainee.usermanagement.config.AbandonedAccountProperties;
import uk.nhs.tis.trainee.usermanagement.dto.UserAccountDetailsDto;

/**
 * A policy for deciding whether an account was abandoned, and so is safe to delete.
 */
@Slf4j
@Component
public class AbandonedAccountPolicy {

  /**
   * The possible classifications of an account.
   */
  public enum Classification {
    ABANDONED, ACTIVE, LINKED
  }

  private final AbandonedAccountProperties properties;

  AbandonedAccountPolicy(AbandonedAccountProperties properties) {
    this.properties = properties;
  }

  /**
   * Classify the given account.
   *
   * @param account              The account to classify.
   * @param applyGracePeriod     Whether to protect recently created accounts.
   * @param lastSuccessfulSignIn Gets the last successful sign-in, or null if there is none. Only
   *                             called when needed, as the sign-in history is rate limited.
   * @return The account's classification.
   */
  public Classification classify(UserAccountDetailsDto account, boolean applyGracePeriod,
      Supplier<Instant> lastSuccessfulSignIn) {
    String id = account.getId();

    if (account.getTraineeId() != null) {
      log.info("Account '{}' is linked to trainee '{}'.", id, account.getTraineeId());
      return Classification.LINKED;
    }

    if (account.isEmailVerified()) {
      log.info("Account '{}' is active, the email is verified.", id);
      return Classification.ACTIVE;
    }

    Instant now = Instant.now();
    Instant created = account.getAccountCreated();

    if (applyGracePeriod
        && (created == null || created.isAfter(now.minus(properties.gracePeriod())))) {
      log.info("Account '{}' is active, created {} is within the grace period.", id, created);
      return Classification.ACTIVE;
    }

    Instant lastSignIn = lastSuccessfulSignIn.get();

    if (lastSignIn != null && lastSignIn.isAfter(now.minus(properties.inactivityPeriod()))) {
      log.info("Account '{}' is active, last signed in {}.", id, lastSignIn);
      return Classification.ACTIVE;
    }

    log.info("Account '{}' is abandoned, unlinked and unverified with last sign in {}.", id,
        lastSignIn);
    return Classification.ABANDONED;
  }
}
