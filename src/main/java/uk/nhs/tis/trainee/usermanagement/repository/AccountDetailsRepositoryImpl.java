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
  public AccountDetails upsertBySub(AccountDetailsUpsertRequest upsertRequest) {
    String email = upsertRequest.email();

    if (email != null && !email.isEmpty()) {
      // Unset any stale email assignment that would break the unique constraint.
      mongoOperations.updateMulti(Query.query(Criteria
              .where(EMAIL_FIELD).is(email)
              .and(SUB_FIELD).ne(upsertRequest.sub())),
          new Update().unset(EMAIL_FIELD).set(LAST_MODIFIED_FIELD, Instant.now()),
          AccountDetails.class);
    }

    Query query = Query.query(Criteria.where(SUB_FIELD).is(upsertRequest.sub()));
    return mongoOperations.findAndModify(query, buildUpsertUpdate(upsertRequest),
        FindAndModifyOptions.options().upsert(true).returnNew(true), AccountDetails.class);
  }

  @Override
  public BulkWriteResult bulkUpsertBySub(List<AccountDetailsUpsertRequest> upsertRequests) {
    // Unset any stale email assignments that would break the unique constraints.
    Set<String> requestEmails = upsertRequests.stream()
        .map(AccountDetailsUpsertRequest::email)
        .filter(email -> email != null && !email.isEmpty())
        .collect(Collectors.toSet());

    if (!requestEmails.isEmpty()) {
      Set<String> requestSubs = upsertRequests.stream()
          .map(AccountDetailsUpsertRequest::sub)
          .collect(Collectors.toSet());

      mongoOperations.updateMulti(Query.query(Criteria
              .where(EMAIL_FIELD).in(requestEmails)
              .and(SUB_FIELD).nin(requestSubs)
          ),
          new Update().unset(EMAIL_FIELD), AccountDetails.class);
    }

    // Perform bulk upsert operations for each request.
    BulkOperations bulkOps = mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
        AccountDetails.class);

    upsertRequests.forEach(request -> {
      Query query = Query.query(Criteria.where(SUB_FIELD).is(request.sub()));
      bulkOps.upsert(query, buildUpsertUpdate(request));
    });
    return bulkOps.execute();
  }

  @Override
  public Optional<AccountDetails> softDeleteBySub(String sub) {
    Query query = Query.query(Criteria
        .where(SUB_FIELD).is(sub)
        .and(DELETED_FIELD).ne(true));
    AccountDetails account = mongoOperations.findAndModify(query, buildSoftDeleteUpdate(),
        FindAndModifyOptions.options().returnNew(true), AccountDetails.class);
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

  @Override
  public long removeDeletedPersonalDetails() {
    Query query = Query.query(Criteria.where(DELETED_FIELD).is(true).orOperator(
        Criteria.where(EMAIL_FIELD).exists(true),
        Criteria.where(FORENAME_FIELD).exists(true),
        Criteria.where(SURNAME_FIELD).exists(true)));
    UpdateResult result = mongoOperations.updateMulti(query,
        unsetPersonalDetails(new Update()), AccountDetails.class);
    return result.getModifiedCount();
  }

  /**
   * Build the update document for a soft delete, marking the account as deleted and removing
   * personal details while retaining the sub and trainee ID.
   *
   * @return The populated {@link Update}.
   */
  private Update buildSoftDeleteUpdate() {
    return unsetPersonalDetails(new Update()
        .set(DELETED_FIELD, true)
        .set(LAST_MODIFIED_FIELD, Instant.now()));
  }

  /**
   * Add the removal of personal details (email and names) to the given update.
   *
   * @param update The update to modify.
   * @return The modified {@link Update}.
   */
  private Update unsetPersonalDetails(Update update) {
    return update
        .unset(EMAIL_FIELD)
        .unset(FORENAME_FIELD)
        .unset(SURNAME_FIELD);
  }

  /**
   * Build the update document for an upsert, setting non-empty values and unsetting fields whose
   * value is null or empty so stale data is not retained.
   *
   * @param request The account details to apply to the update.
   * @return The populated {@link Update}.
   */
  private Update buildUpsertUpdate(AccountDetailsUpsertRequest request) {
    Update update = new Update()
        .setOnInsert(ID_FIELD, UUID.randomUUID())
        .set(SUB_FIELD, request.sub())
        .set(LAST_MODIFIED_FIELD, Instant.now())
        .set(CLASS_FIELD, AccountDetails.class.getName());
    setOrUnset(update, EMAIL_FIELD, request.email());
    setOrUnset(update, TRAINEE_ID_FIELD, request.traineeId());
    setOrUnset(update, FORENAME_FIELD, request.forename());
    setOrUnset(update, SURNAME_FIELD, request.surname());
    return update;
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
