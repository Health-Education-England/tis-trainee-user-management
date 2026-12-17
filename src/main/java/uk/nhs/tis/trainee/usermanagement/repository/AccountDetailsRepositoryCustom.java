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

package uk.nhs.tis.trainee.usermanagement.repository;

import com.mongodb.bulk.BulkWriteResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.Builder;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;

/**
 * Custom repository interface for {@link AccountDetails} entities, providing additional methods
 * beyond the standard CRUD operations.
 */
public interface AccountDetailsRepositoryCustom {

  /**
   * Upsert (update or insert) account details based on the provided
   * {@link AccountDetailsUpsertRequest} object. If an active account with the same sub exists, it
   * will be updated; if no account exists, a new account will be created. Soft deleted accounts are
   * never modified, and other accounts are not modified when the upsert is rejected. Otherwise, any
   * other accounts linked to the request email will have their email unset.
   *
   * @param upsertRequest The account details to upsert.
   * @return The upsert result, empty if the account is soft deleted.
   */
  Optional<AccountDetailsUpsertResult> upsertBySub(AccountDetailsUpsertRequest upsertRequest);

  /**
   * Bulk upsert (update or insert) account details based on the provided list of
   * {@link AccountDetailsUpsertRequest} objects. If an active account with the same sub exists, it
   * will be updated; if no account exists, a new account will be created. Soft deleted accounts are
   * never modified, and other accounts are not modified for rejected upserts. Otherwise, any other
   * accounts linked to one of the request emails will have their email unset, including requested
   * accounts whose email is reassigned within the batch.
   *
   * @param upsertRequests The list of account details to upsert.
   * @return The result of the bulk write operation.
   */
  BulkWriteResult bulkUpsertBySub(List<AccountDetailsUpsertRequest> upsertRequests);

  /**
   * Soft delete the active account details for the given sub. The account is marked as deleted,
   * personal details (email and names) are removed and the sub and trainee ID are retained.
   * Accounts which are already deleted are not modified.
   *
   * @param sub The sub of the account to soft delete.
   * @return The soft deleted account details, empty if no active account was found.
   */
  Optional<AccountDetails> softDeleteBySub(String sub);

  /**
   * Soft delete all active account details that were last modified before the given timestamp.
   * The accounts are marked as deleted, personal details (email and names) are removed and the sub
   * and trainee ID are retained.
   *
   * @param timestamp The timestamp to compare against.
   * @return The number of account details soft deleted.
   */
  long softDeleteByLastModifiedBefore(Instant timestamp);


  /**
   * Record representing the request to upsert account details.
   *
   * @param sub       The user's subject identifier.
   * @param email     The user's email address.
   * @param traineeId The user's trainee ID.
   * @param forename  The user's forename.
   * @param surname   The user's surname.
   */
  @Builder
  record AccountDetailsUpsertRequest(String sub, String email, String traineeId, String forename,
                                     String surname) {

  }

  /**
   * Record representing the result of an accepted upsert.
   *
   * @param account           The upserted account details.
   * @param displacedAccounts Other accounts which had their email unset, as it was reassigned to
   *                          the upserted account.
   */
  record AccountDetailsUpsertResult(AccountDetails account,
                                    List<AccountDetails> displacedAccounts) {

  }
}
