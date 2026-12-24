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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class AbandonedAccountPropertiesTest {

  @Test
  void shouldBindIsoDurations() {
    Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
        "application.accounts.abandoned.inactivity-period", "P90D",
        "application.accounts.abandoned.grace-period", "P7D")));

    AbandonedAccountProperties properties = binder.bind("application.accounts.abandoned",
        AbandonedAccountProperties.class).get();

    assertThat("Unexpected inactivity period.", properties.inactivityPeriod(),
        is(Duration.ofDays(90)));
    assertThat("Unexpected grace period.", properties.gracePeriod(), is(Duration.ofDays(7)));
  }

  @Test
  void shouldRejectMissingInactivityPeriod() {
    Duration gracePeriod = Duration.ofDays(7);

    assertThrows(NullPointerException.class,
        () -> new AbandonedAccountProperties(null, gracePeriod));
  }

  @Test
  void shouldRejectMissingGracePeriod() {
    Duration inactivityPeriod = Duration.ofDays(90);

    assertThrows(NullPointerException.class,
        () -> new AbandonedAccountProperties(inactivityPeriod, null));
  }
}

