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

import static java.util.Comparator.naturalOrder;
import static java.util.Comparator.nullsFirst;

import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Collectors;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AttributeType;
import software.amazon.awssdk.services.cognitoidentityprovider.model.UserType;

/**
 * The details of a Cognito user which determine whether they own the email they hold. When multiple
 * users hold the same email, {@link #OWNERSHIP} orders the owner last.
 *
 * @param sub          The user's subject identifier.
 * @param verified     Whether the user's email is verified.
 * @param linked       Whether the user is linked to a trainee.
 * @param lastModified When the user was last modified.
 */
record EmailHolder(String sub, boolean verified, boolean linked, Instant lastModified) {

  /**
   * Verified users take precedence, then linked users, then the most recently modified. The sub is
   * only used to give a consistent result when all else is equal.
   */
  static final Comparator<EmailHolder> OWNERSHIP = Comparator
      .comparing(EmailHolder::verified)
      .thenComparing(EmailHolder::linked)
      .thenComparing(EmailHolder::lastModified, nullsFirst(naturalOrder()))
      .thenComparing(EmailHolder::sub, nullsFirst(naturalOrder()));

  /**
   * Create an email holder from a Cognito user.
   *
   * @param user The Cognito user.
   * @return The email holder.
   */
  static EmailHolder from(UserType user) {
    Map<String, String> attributes = user.attributes().stream()
        .collect(Collectors.toMap(AttributeType::name, AttributeType::value));
    return new EmailHolder(attributes.get("sub"),
        Boolean.parseBoolean(attributes.get("email_verified")),
        attributes.get("custom:tisId") != null, user.userLastModifiedDate());
  }
}
