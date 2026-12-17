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

package uk.nhs.tis.trainee.usermanagement.api.internal;

import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uk.nhs.tis.trainee.usermanagement.service.UserAccountService;

/**
 * REST controller for managing account details.
 */
@Slf4j
@RestController
@RequestMapping("/api/internal/account-details")
public class AccountDetailsResource {

  private final UserAccountService service;

  public AccountDetailsResource(UserAccountService service) {
    this.service = service;
  }

  /**
   * Reconcile the account details in the database with the current state of Cognito. This will get
   * all Cognito users and update the database with their details, creating new records for any
   * users that do not already exist in the database. Any active accounts in the database that do
   * not exist in Cognito will be soft deleted. Once reconciled, all accounts are published to
   * downstream services and soft deleted accounts last modified more than six months ago are
   * permanently deleted.
   */
  @PostMapping("/jobs/reconcile")
  ResponseEntity<Void> reconcileAccountDetails() {
    log.info("Received request to reconcile account details");
    service.reconcileAccountDetails();
    return ResponseEntity.noContent().build();
  }

  /**
   * Publish the current state of all known accounts to the SNS topic, so the downstream services
   * can refresh their account data. Soft deleted accounts are published as deletions and are not
   * modified, regardless of deletion age.
   *
   * @param since The earliest lastModified timestamp include in the refresh job;
   *              if null then refresh all account
   */
  @PostMapping("/jobs/publish-refresh")
  ResponseEntity<Void> publishAccountRefresh(@RequestParam(required = false) Instant since) {
    log.info("Received request to publish account refresh with startDate {}", since);
    service.publishAccountRefresh(since);
    return ResponseEntity.noContent().build();
  }
}
