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

package uk.nhs.tis.trainee.usermanagement.config;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for identifying abandoned accounts.
 *
 * @param inactivityPeriod How long since the last successful sign-in before an account is inactive.
 * @param gracePeriod      How long after creation an account is protected as a sign-up in progress.
 */
@ConfigurationProperties("application.accounts.abandoned")
public record AbandonedAccountProperties(Duration inactivityPeriod, Duration gracePeriod) {

  /**
   * Validate the configuration, so that missing values fail at startup rather than on first use.
   *
   * @param inactivityPeriod How long since the last successful sign-in before an account is
   *                         inactive.
   * @param gracePeriod      How long after creation an account is protected as a sign-up in
   *                         progress.
   */
  public AbandonedAccountProperties {
    Objects.requireNonNull(inactivityPeriod, "An inactivity period is required.");
    Objects.requireNonNull(gracePeriod, "A grace period is required.");
  }
}
