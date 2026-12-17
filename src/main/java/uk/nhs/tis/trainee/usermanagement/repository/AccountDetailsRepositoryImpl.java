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
import com.mongodb.client.result.UpdateResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;

/**
 * Implementation of the custom repository interface for {@link AccountDetails} entities.
 */
public class AccountDetailsRepositoryImpl implements AccountDetailsRepositoryCustom {

  private static final String ID_FIELD = "_id";
  private static final String SUB_FIELD = "sub";
  private static final String EMAIL_FIELD = "email";
  private static final String TRAINEE_ID_FIELD = "traineeId";
  private static final String FORENAME_FIELD = "forename";
  private static final String SURNAME_FIELD = "surname";
  private static final String DELETED_FIELD = "deleted";
  private static final String LAST_MODIFIED_FIELD = "lastModified";
  private static final String CLASS_FIELD = "_class";

  private final MongoOperations mongoOperations;

  /**
   * Constructor for {@link AccountDetailsRepositoryImpl}.
   *
   * @param mongoOperations The MongoOperations instance used for database operations.
   */
  public AccountDetailsRepositoryImpl(MongoOperations mongoOperations) {
    this.mongoOperations = mongoOperations;
  }

  @Override
  public Optional<AccountDetailsUpsertResult> upsertBySub(
      AccountDetailsUpsertRequest upsertRequest) {
    String sub = upsertRequest.sub();

    // Soft deleted accounts are never modified, so check first to ensure a rejected upsert has no
    // side effects on other accounts.
    if (!findDeletedSubs(List.of(sub)).isEmpty()) {
      return Optional.empty();
    }

    List<AccountDetails> displacedAccounts = unsetStaleEmail(sub, upsertRequest.email());

    // Insert if absent, then update only if active, so soft deleted accounts are never modified.
    Instant now = Instant.now();
    mongoOperations.upsert(buildQueryBySub(sub), buildInsertUpdate(upsertRequest, now),
        AccountDetails.class);
    AccountDetails account = mongoOperations.findAndModify(buildActiveQueryBySub(sub),
        buildActiveUpdate(upsertRequest, now), FindAndModifyOptions.options().returnNew(true),
        AccountDetails.class);
    return Optional.ofNullable(account)
        .map(upserted -> new AccountDetailsUpsertResult(upserted, displacedAccounts));
  }

  @Override
  public BulkWriteResult bulkUpsertBySub(List<AccountDetailsUpsertRequest> upsertRequests) {
    // Soft deleted accounts are never modified, so exclude them to ensure rejected upserts have no
    // side effects on other accounts.
    Set<String> deletedSubs = findDeletedSubs(upsertRequests.stream()
        .map(AccountDetailsUpsertRequest::sub)
        .toList());
    unsetStaleEmails(upsertRequests.stream()
        .filter(request -> !deletedSubs.contains(request.sub()))
        .toList());

    // Perform bulk upsert operations for each request, the operations for a request are safe to
    // execute in any order as the insert has no effect on existing (active or deleted) accounts.
    BulkOperations bulkOps = mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
        AccountDetails.class);

    Instant now = Instant.now();
    upsertRequests.forEach(request -> {
      bulkOps.upsert(buildQueryBySub(request.sub()), buildInsertUpdate(request, now));
      bulkOps.updateOne(buildActiveQueryBySub(request.sub()), buildActiveUpdate(request, now));
    });
    return bulkOps.execute();
  }

  @Override
  public Optional<AccountDetails> softDeleteBySub(String sub) {
    AccountDetails account = mongoOperations.findAndModify(buildActiveQueryBySub(sub),
        buildSoftDeleteUpdate(), FindAndModifyOptions.options().returnNew(true),
        AccountDetails.class);
    return Optional.ofNullable(account);
  }

  @Override
  public long softDeleteByLastModifiedBefore(Instant timestamp) {
    Query query = Query.query(Criteria
        .where(DELETED_FIELD).ne(true)
        .and(LAST_MODIFIED_FIELD).lt(timestamp));
    UpdateResult result = mongoOperations.updateMulti(query, buildSoftDeleteUpdate(),
        AccountDetails.class);
    return result.getModifiedCount();
  }

  /**
   * Find which of the given subs belong to soft deleted accounts.
   *
   * @param subs The subs to check.
   * @return The subs of soft deleted accounts.
   */
  private Set<String> findDeletedSubs(List<String> subs) {
    Query query = Query.query(Criteria.where(SUB_FIELD).in(subs).and(DELETED_FIELD).is(true));
    query.fields().include(SUB_FIELD);
    return mongoOperations.find(query, AccountDetails.class).stream()
        .map(AccountDetails::sub)
        .collect(Collectors.toSet());
  }

  /**
   * Unset the email of any other account linked to the given email, as it would break the unique
   * constraint when reassigned to the account with the given sub.
   *
   * @param sub   The sub of the account the email is being reassigned to.
   * @param email The email being reassigned.
   * @return The accounts which had their email unset.
   */
  private List<AccountDetails> unsetStaleEmail(String sub, String email) {
    if (email == null || email.isEmpty()) {
      return List.of();
    }

    Query query = Query.query(Criteria.where(EMAIL_FIELD).is(email).and(SUB_FIELD).ne(sub));
    List<AccountDetails> displacedAccounts = mongoOperations.find(query, AccountDetails.class);
    mongoOperations.updateMulti(query,
        new Update().unset(EMAIL_FIELD).set(LAST_MODIFIED_FIELD, Instant.now()),
        AccountDetails.class);
    return displacedAccounts.stream()
        .map(displaced -> displaced.withEmail(null))
        .toList();
  }

  /**
   * Unset the email of any other accounts linked to one of the request emails, as they would break
   * the unique constraint when reassigned to the requested accounts. This includes requested
   * accounts whose current email is reassigned to another requested account, e.g. a swap. The last
   * modified timestamp is not updated, so accounts which no longer exist in Cognito are still soft
   * deleted by reconciliation.
   *
   * @param requests The requests reassigning emails.
   */
  private void unsetStaleEmails(List<AccountDetailsUpsertRequest> requests) {
    List<Criteria> staleEmailCriteria = requests.stream()
        .filter(request -> request.email() != null && !request.email().isEmpty())
        .map(request -> Criteria.where(EMAIL_FIELD).is(request.email())
            .and(SUB_FIELD).ne(request.sub()))
        .toList();

    if (!staleEmailCriteria.isEmpty()) {
      mongoOperations.updateMulti(Query.query(new Criteria().orOperator(staleEmailCriteria)),
          new Update().unset(EMAIL_FIELD), AccountDetails.class);
    }
  }

  /**
   * Build a query matching the account with the given sub, whether active or soft deleted.
   *
   * @param sub The sub to match.
   * @return The built {@link Query}.
   */
  private Query buildQueryBySub(String sub) {
    return Query.query(Criteria.where(SUB_FIELD).is(sub));
  }

  /**
   * Build a query matching the account with the given sub, only if it is not soft deleted.
   *
   * @param sub The sub to match.
   * @return The built {@link Query}.
   */
  private Query buildActiveQueryBySub(String sub) {
    return Query.query(Criteria.where(SUB_FIELD).is(sub).and(DELETED_FIELD).ne(true));
  }

  /**
   * Build the update document for a soft delete, marking the account as deleted and removing
   * personal details while retaining the sub and trainee ID.
   *
   * @return The populated {@link Update}.
   */
  private Update buildSoftDeleteUpdate() {
    return new Update()
        .set(DELETED_FIELD, true)
        .set(LAST_MODIFIED_FIELD, Instant.now())
        .unset(EMAIL_FIELD)
        .unset(FORENAME_FIELD)
        .unset(SURNAME_FIELD);
  }

  /**
   * Build the update document to insert a new account, only non-empty values are inserted. The
   * update only uses $setOnInsert, so existing (active or soft deleted) accounts are not modified.
   *
   * @param request The account details to apply to the update.
   * @param now     The timestamp to use as the last modified date.
   * @return The populated {@link Update}.
   */
  private Update buildInsertUpdate(AccountDetailsUpsertRequest request, Instant now) {
    Update update = new Update()
        .setOnInsert(ID_FIELD, UUID.randomUUID())
        .setOnInsert(LAST_MODIFIED_FIELD, now)
        .setOnInsert(CLASS_FIELD, AccountDetails.class.getName());
    setOnInsertIfPresent(update, EMAIL_FIELD, request.email());
    setOnInsertIfPresent(update, TRAINEE_ID_FIELD, request.traineeId());
    setOnInsertIfPresent(update, FORENAME_FIELD, request.forename());
    setOnInsertIfPresent(update, SURNAME_FIELD, request.surname());
    return update;
  }

  /**
   * Build the update document for an active account, setting non-empty values and unsetting
   * fields whose value is null or empty so stale data is not retained.
   *
   * @param request The account details to apply to the update.
   * @param now     The timestamp to use as the last modified date.
   * @return The populated {@link Update}.
   */
  private Update buildActiveUpdate(AccountDetailsUpsertRequest request, Instant now) {
    Update update = new Update()
        .set(LAST_MODIFIED_FIELD, now)
        .set(CLASS_FIELD, AccountDetails.class.getName());
    setOrUnset(update, EMAIL_FIELD, request.email());
    setOrUnset(update, TRAINEE_ID_FIELD, request.traineeId());
    setOrUnset(update, FORENAME_FIELD, request.forename());
    setOrUnset(update, SURNAME_FIELD, request.surname());
    return update;
  }

  /**
   * Set the given field on insert if the value is not null/empty.
   *
   * @param update The update to modify.
   * @param field  The field to set.
   * @param value  The value to set, if present.
   */
  private void setOnInsertIfPresent(Update update, String field, String value) {
    if (value != null && !value.isEmpty()) {
      update.setOnInsert(field, value);
    }
  }

  /**
   * Set the given field to the value if it is not null/empty, otherwise unset the field.
   *
   * @param update The update to modify.
   * @param field  The field to set or unset.
   * @param value  The value to set, if present.
   */
  private void setOrUnset(Update update, String field, String value) {
    if (value != null && !value.isEmpty()) {
      update.set(field, value);
    } else {
      update.unset(field);
    }
  }
}
