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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.client.result.UpdateResult;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.InOrder;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertRequest;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertResult;

class AccountDetailsRepositoryImplTest {

  private static final String SUB = UUID.randomUUID().toString();
  private static final String EMAIL = "test@example.com";
  private static final String TRAINEE_ID = UUID.randomUUID().toString();
  private static final String FORENAME = "Anthony";
  private static final String SURNAME = "Gilliam";

  private AccountDetailsRepositoryImpl repository;
  private MongoOperations mongoOperations;

  @BeforeEach
  void setUp() {
    mongoOperations = mock(MongoOperations.class);
    repository = new AccountDetailsRepositoryImpl(mongoOperations);
  }

  @Nested
  class UpsertBySub {

    @Test
    void shouldInsertIfAbsentThenUpdateIfActive() {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .forename(FORENAME)
          .surname(SURNAME)
          .build();

      repository.upsertBySub(request);

      ArgumentCaptor<Query> insertQueryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> insertUpdateCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Query> updateQueryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<FindAndModifyOptions> optionsCaptor = ArgumentCaptor.captor();

      InOrder inOrder = inOrder(mongoOperations);
      inOrder.verify(mongoOperations).upsert(insertQueryCaptor.capture(),
          insertUpdateCaptor.capture(), eq(AccountDetails.class));
      inOrder.verify(mongoOperations).findAndModify(updateQueryCaptor.capture(),
          updateCaptor.capture(), optionsCaptor.capture(), eq(AccountDetails.class));

      assertQueryBySub(insertQueryCaptor.getValue(), SUB);
      assertInsertUpdate(insertUpdateCaptor.getValue(), request);

      assertActiveQueryBySub(updateQueryCaptor.getValue(), SUB);
      assertActiveUpdate(updateCaptor.getValue(), request);

      FindAndModifyOptions options = optionsCaptor.getValue();
      assertThat("Unexpected upsert option.", options.isUpsert(), is(false));
      assertThat("Unexpected returnNew option.", options.isReturnNew(), is(true));
    }

    @Test
    void shouldReturnUpdatedAccountWhenActive() {
      AccountDetails account = AccountDetails.builder().sub(SUB).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).build());

      assertThat("Unexpected upsert result.", result,
          is(Optional.of(new AccountDetailsUpsertResult(account, List.of()))));
    }

    @Test
    void shouldReturnEmptyWhenAccountDeleted() {
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(null);

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).build());

      assertThat("Unexpected upsert result.", result, is(Optional.empty()));
    }

    @Test
    void shouldRejectWithoutSideEffectsWhenAccountDeleted() {
      when(mongoOperations.find(argThat(isDeletedSubsQuery()), eq(AccountDetails.class)))
          .thenReturn(List.of(AccountDetails.builder().sub(SUB).deleted(true).build()));

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      assertThat("Unexpected upsert result.", result, is(Optional.empty()));
      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      verify(mongoOperations, never()).upsert(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      verify(mongoOperations, never()).findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));
    }

    @Test
    void shouldCheckEligibilityBeforeUnsettingStaleEmail() {
      repository.upsertBySub(AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      InOrder inOrder = inOrder(mongoOperations);
      inOrder.verify(mongoOperations).find(argThat(isDeletedSubsQuery()),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).upsert(any(Query.class), any(Update.class),
          eq(AccountDetails.class));

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      verify(mongoOperations, times(2)).find(queryCaptor.capture(), eq(AccountDetails.class));
      assertDeletedSubsQuery(queryCaptor.getAllValues().get(0), SUB);
    }

    @Test
    void shouldReturnDisplacedAccountsWithoutEmail() {
      AccountDetails displaced = AccountDetails.builder()
          .id(UUID.randomUUID())
          .sub("displaced-sub")
          .email(EMAIL)
          .traineeId("displaced-trainee")
          .build();
      when(mongoOperations.find(argThat(isStaleEmailQuery()), eq(AccountDetails.class)))
          .thenReturn(List.of(displaced));

      AccountDetails account = AccountDetails.builder().sub(SUB).email(EMAIL).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      assertThat("Unexpected upsert result.", result, is(Optional.of(
          new AccountDetailsUpsertResult(account, List.of(displaced.withEmail(null))))));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void shouldUnsetOptionalFieldsWhenNullOrEmpty(String value) {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(value)
          .traineeId(value)
          .forename(value)
          .surname(value)
          .build();

      repository.upsertBySub(request);

      ArgumentCaptor<Update> insertUpdateCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).upsert(any(Query.class), insertUpdateCaptor.capture(),
          eq(AccountDetails.class));
      assertInsertUpdate(insertUpdateCaptor.getValue(), request);

      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).findAndModify(any(Query.class), updateCaptor.capture(),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));
      assertActiveUpdate(updateCaptor.getValue(), request);
    }

    @Test
    void shouldUnsetStaleEmail() {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.upsertBySub(request);

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).updateMulti(queryCaptor.capture(), updateCaptor.capture(),
          eq(AccountDetails.class));

      Document query = queryCaptor.getValue().getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(), containsInAnyOrder("sub", "email"));
      assertThat("Unexpected query.", query.get("email"), is(EMAIL));

      Document subCondition = query.get("sub", Document.class);
      assertThat("Unexpected sub condition keys.", subCondition.keySet(),
          containsInAnyOrder("$ne"));
      assertThat("Unexpected sub condition.", subCondition.get("$ne"), is(SUB));

      Document update = updateCaptor.getValue().getUpdateObject();
      assertThat("Unexpected update keys.", update.keySet(),
          containsInAnyOrder("$unset", "$set"));

      Document unset = update.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", unset.keySet(), containsInAnyOrder("email"));

      Document set = update.get("$set", Document.class);
      assertThat("Unexpected set keys.", set.keySet(), containsInAnyOrder("lastModified"));
      assertThat("lastModified should be an instant-like value.", set.get("lastModified"),
          is(notNullValue()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void shouldNotUnsetStaleEmailWhenNullOrEmpty(String value) {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(value)
          .traineeId(TRAINEE_ID)
          .build();

      repository.upsertBySub(request);

      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
    }
  }

  @Nested
  class BulkUpsertBySub {

    @Test
    void shouldInsertIfAbsentThenUpdateIfActiveForEachRequest() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      BulkWriteResult bulkWriteResult = mock(BulkWriteResult.class);

      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      when(bulkOperations.execute()).thenReturn(bulkWriteResult);

      AccountDetailsUpsertRequest request1 = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .forename(FORENAME)
          .surname(SURNAME)
          .build();

      AccountDetailsUpsertRequest request2 = AccountDetailsUpsertRequest.builder()
          .sub(UUID.randomUUID().toString())
          .email("test2@example.com")
          .traineeId(UUID.randomUUID().toString())
          .forename("Forename2")
          .surname("Surname2")
          .build();

      final BulkWriteResult result = repository.bulkUpsertBySub(List.of(request1, request2));

      ArgumentCaptor<Query> insertQueryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> insertUpdateCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Query> updateQueryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();

      verify(mongoOperations).bulkOps(BulkOperations.BulkMode.UNORDERED, AccountDetails.class);
      verify(bulkOperations, times(2)).upsert(insertQueryCaptor.capture(),
          insertUpdateCaptor.capture());
      verify(bulkOperations, times(2)).updateOne(updateQueryCaptor.capture(),
          updateCaptor.capture());
      verify(bulkOperations).execute();

      List<AccountDetailsUpsertRequest> requests = List.of(request1, request2);
      for (int i = 0; i < requests.size(); i++) {
        AccountDetailsUpsertRequest request = requests.get(i);
        assertQueryBySub(insertQueryCaptor.getAllValues().get(i), request.sub());
        assertInsertUpdate(insertUpdateCaptor.getAllValues().get(i), request);
        assertActiveQueryBySub(updateQueryCaptor.getAllValues().get(i), request.sub());
        assertActiveUpdate(updateCaptor.getAllValues().get(i), request);
      }

      assertThat("Unexpected bulk execute result.", result, is(bulkWriteResult));
    }

    @Test
    void shouldUnsetOptionalFieldsWhenNullOrEmpty() {
      BulkOperations bulkOperations = mock(BulkOperations.class);

      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);

      AccountDetailsUpsertRequest request1 = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(null)
          .traineeId(TRAINEE_ID)
          .forename(null)
          .surname(SURNAME)
          .build();

      AccountDetailsUpsertRequest request2 = AccountDetailsUpsertRequest.builder()
          .sub(UUID.randomUUID().toString())
          .email("")
          .traineeId("")
          .forename("")
          .surname("")
          .build();

      repository.bulkUpsertBySub(List.of(request1, request2));

      ArgumentCaptor<Update> insertUpdateCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(bulkOperations, times(2)).upsert(any(Query.class), insertUpdateCaptor.capture());
      verify(bulkOperations, times(2)).updateOne(any(Query.class), updateCaptor.capture());

      assertInsertUpdate(insertUpdateCaptor.getAllValues().get(0), request1);
      assertActiveUpdate(updateCaptor.getAllValues().get(0), request1);
      assertInsertUpdate(insertUpdateCaptor.getAllValues().get(1), request2);
      assertActiveUpdate(updateCaptor.getAllValues().get(1), request2);
    }

    @Test
    void shouldUnsetStaleEmail() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      BulkWriteResult bulkWriteResult = mock(BulkWriteResult.class);

      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      when(bulkOperations.upsert(any(Query.class), any(Update.class))).thenReturn(bulkOperations);
      when(bulkOperations.execute()).thenReturn(bulkWriteResult);

      AccountDetailsUpsertRequest request1 = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      AccountDetailsUpsertRequest request2 = AccountDetailsUpsertRequest.builder()
          .sub("sub-2")
          .email("test2@example.com")
          .traineeId(UUID.randomUUID().toString())
          .build();

      repository.bulkUpsertBySub(List.of(request1, request2));

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).updateMulti(queryCaptor.capture(), updateCaptor.capture(),
          eq(AccountDetails.class));

      // Each email is only unset from accounts other than its requested owner, so requested
      // accounts also release an email being reassigned within the batch (e.g. a swap).
      assertStaleEmailsQuery(queryCaptor.getValue(),
          new Document("email", EMAIL).append("sub", new Document("$ne", SUB)),
          new Document("email", "test2@example.com").append("sub", new Document("$ne", "sub-2")));

      Document update = updateCaptor.getValue().getUpdateObject();
      assertThat("Unexpected update keys.", update.keySet(), containsInAnyOrder("$unset"));

      Document unset = update.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", unset.keySet(), containsInAnyOrder("email"));
    }

    @Test
    void shouldCheckEligibilityOfAllRequests() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);

      repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build(),
          AccountDetailsUpsertRequest.builder().sub("sub-2").email("test2@example.com").build()));

      ArgumentCaptor<Query> eligibilityQueryCaptor = ArgumentCaptor.captor();
      InOrder inOrder = inOrder(mongoOperations, bulkOperations);
      inOrder.verify(mongoOperations).find(eligibilityQueryCaptor.capture(),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      inOrder.verify(bulkOperations).execute();

      assertDeletedSubsQuery(eligibilityQueryCaptor.getValue(), SUB, "sub-2");
    }

    @Test
    void shouldNotUnsetStaleEmailForDeletedAccountRequests() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      when(mongoOperations.find(any(Query.class), eq(AccountDetails.class))).thenReturn(
          List.of(AccountDetails.builder().sub(SUB).deleted(true).build()));

      repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build(),
          AccountDetailsUpsertRequest.builder().sub("sub-2").email("test2@example.com").build()));

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).updateMulti(queryCaptor.capture(), any(Update.class),
          eq(AccountDetails.class));
      assertStaleEmailsQuery(queryCaptor.getValue(),
          new Document("email", "test2@example.com").append("sub", new Document("$ne", "sub-2")));
    }

    @Test
    void shouldNotUnsetStaleEmailWhenAllRequestedAccountsDeleted() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      when(mongoOperations.find(any(Query.class), eq(AccountDetails.class))).thenReturn(
          List.of(AccountDetails.builder().sub(SUB).deleted(true).build()));

      repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build()));

      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      verify(bulkOperations).execute();
    }

    @Test
    void shouldNotUnsetStaleEmailWhenNullOrEmpty() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      BulkWriteResult bulkWriteResult = mock(BulkWriteResult.class);

      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      when(bulkOperations.upsert(any(Query.class), any(Update.class))).thenReturn(bulkOperations);
      when(bulkOperations.execute()).thenReturn(bulkWriteResult);

      AccountDetailsUpsertRequest request1 = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(null)
          .traineeId(TRAINEE_ID)
          .build();
      AccountDetailsUpsertRequest request2 = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email("")
          .traineeId(TRAINEE_ID)
          .build();

      repository.bulkUpsertBySub(List.of(request1, request2));

      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
    }
  }

  @Nested
  class SoftDeleteBySub {

    @Test
    void shouldSoftDeleteActiveAccountBySub() {
      repository.softDeleteBySub(SUB);

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<FindAndModifyOptions> optionsCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).findAndModify(queryCaptor.capture(), updateCaptor.capture(),
          optionsCaptor.capture(), eq(AccountDetails.class));

      Document query = queryCaptor.getValue().getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(), containsInAnyOrder("sub", "deleted"));
      assertThat("Unexpected query sub.", query.get("sub"), is(SUB));

      Document deletedCondition = query.get("deleted", Document.class);
      assertThat("Unexpected deleted condition keys.", deletedCondition.keySet(),
          containsInAnyOrder("$ne"));
      assertThat("Unexpected deleted condition.", deletedCondition.get("$ne"), is(true));

      FindAndModifyOptions options = optionsCaptor.getValue();
      assertThat("Unexpected upsert option.", options.isUpsert(), is(false));
      assertThat("Expected returnNew option.", options.isReturnNew(), is(true));

      assertSoftDeleteUpdate(updateCaptor.getValue());
    }

    @Test
    void shouldReturnSoftDeletedAccountWhenFound() {
      AccountDetails account = AccountDetails.builder().sub(SUB).deleted(true).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      Optional<AccountDetails> result = repository.softDeleteBySub(SUB);

      assertThat("Unexpected result presence.", result.isPresent(), is(true));
      assertThat("Unexpected result.", result.get(), is(account));
    }

    @Test
    void shouldReturnEmptyWhenActiveAccountNotFound() {
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(null);

      Optional<AccountDetails> result = repository.softDeleteBySub(SUB);

      assertThat("Unexpected result presence.", result.isPresent(), is(false));
    }
  }

  @Nested
  class SoftDeleteByLastModifiedBefore {

    @Test
    void shouldSoftDeleteActiveAccountsLastModifiedBeforeTimestamp() {
      UpdateResult updateResult = mock(UpdateResult.class);
      when(updateResult.getModifiedCount()).thenReturn(3L);
      when(mongoOperations.updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class))).thenReturn(updateResult);

      Instant timestamp = Instant.now();
      long count = repository.softDeleteByLastModifiedBefore(timestamp);

      assertThat("Unexpected soft deleted count.", count, is(3L));

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).updateMulti(queryCaptor.capture(), updateCaptor.capture(),
          eq(AccountDetails.class));

      Document query = queryCaptor.getValue().getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(),
          containsInAnyOrder("deleted", "lastModified"));

      Document deletedCondition = query.get("deleted", Document.class);
      assertThat("Unexpected deleted condition keys.", deletedCondition.keySet(),
          containsInAnyOrder("$ne"));
      assertThat("Unexpected deleted condition.", deletedCondition.get("$ne"), is(true));

      Document lastModifiedCondition = query.get("lastModified", Document.class);
      assertThat("Unexpected lastModified condition keys.", lastModifiedCondition.keySet(),
          containsInAnyOrder("$lt"));
      assertThat("Unexpected lastModified condition.", lastModifiedCondition.get("$lt"),
          is(timestamp));

      assertSoftDeleteUpdate(updateCaptor.getValue());
    }
  }

  /**
   * Match queries for soft deleted accounts by sub.
   *
   * @return The query matcher.
   */
  private static ArgumentMatcher<Query> isDeletedSubsQuery() {
    return query -> query != null && Boolean.TRUE.equals(query.getQueryObject().get("deleted"));
  }

  /**
   * Match queries for other accounts linked to a reassigned email.
   *
   * @return The query matcher.
   */
  private static ArgumentMatcher<Query> isStaleEmailQuery() {
    return query -> query != null && query.getQueryObject().containsKey("email");
  }

  /**
   * Assert that the given query finds the soft deleted accounts for the given subs.
   *
   * @param query The query to verify.
   * @param subs  The expected subs.
   */
  private static void assertDeletedSubsQuery(Query query, Object... subs) {
    Document queryObject = query.getQueryObject();
    assertThat("Unexpected query keys.", queryObject.keySet(),
        containsInAnyOrder("sub", "deleted"));
    assertThat("Unexpected query deleted condition.", queryObject.get("deleted"), is(true));

    Document subCondition = queryObject.get("sub", Document.class);
    assertThat("Unexpected sub condition keys.", subCondition.keySet(),
        containsInAnyOrder("$in"));
    assertThat("Unexpected sub condition.", (Collection<?>) subCondition.get("$in"),
        containsInAnyOrder(subs));
  }

  /**
   * Assert that the given query unsets reassigned emails from accounts other than their requested
   * owner, using one clause per email.
   *
   * @param query           The query to verify.
   * @param expectedClauses The expected email/owner clauses.
   */
  private static void assertStaleEmailsQuery(Query query, Document... expectedClauses) {
    Document queryObject = query.getQueryObject();
    assertThat("Unexpected query keys.", queryObject.keySet(), containsInAnyOrder("$or"));
    assertThat("Unexpected stale email clauses.", (Collection<?>) queryObject.get("$or"),
        containsInAnyOrder((Object[]) expectedClauses));
  }

  /**
   * Assert that the given query matches the sub only, whether the account is active or deleted.
   *
   * @param query The query to verify.
   * @param sub   The expected sub.
   */
  private static void assertQueryBySub(Query query, String sub) {
    Document queryObject = query.getQueryObject();
    assertThat("Unexpected query keys.", queryObject.keySet(), containsInAnyOrder("sub"));
    assertThat("Unexpected query sub.", queryObject.get("sub"), is(sub));
  }

  /**
   * Assert that the given query matches the sub, only when the account is not soft deleted.
   *
   * @param query The query to verify.
   * @param sub   The expected sub.
   */
  private static void assertActiveQueryBySub(Query query, String sub) {
    Document queryObject = query.getQueryObject();
    assertThat("Unexpected query keys.", queryObject.keySet(),
        containsInAnyOrder("sub", "deleted"));
    assertThat("Unexpected query sub.", queryObject.get("sub"), is(sub));
    assertThat("Unexpected query deleted condition.", queryObject.get("deleted"),
        is(new Document("$ne", true)));
  }

  /**
   * Assert that the given update only inserts the non-empty request values, so that existing
   * accounts are not modified.
   *
   * @param update  The update to verify.
   * @param request The request the update was built from.
   */
  private static void assertInsertUpdate(Update update, AccountDetailsUpsertRequest request) {
    Document updateObject = update.getUpdateObject();
    assertThat("Unexpected insert update keys.", updateObject.keySet(),
        containsInAnyOrder("$setOnInsert"));

    Document setOnInsert = new Document(updateObject.get("$setOnInsert", Document.class));
    assertThat("Unexpected insert id.", setOnInsert.remove("_id"), notNullValue());
    assertThat("Unexpected insert lastModified.", setOnInsert.remove("lastModified"),
        notNullValue());
    assertThat("Unexpected insert class.", setOnInsert.remove("_class"),
        is(AccountDetails.class.getName()));
    assertThat("Unexpected inserted values.", setOnInsert, is(nonEmptyValues(request)));
  }

  /**
   * Assert that the given update sets the non-empty request values and unsets the others.
   *
   * @param update  The update to verify.
   * @param request The request the update was built from.
   */
  private static void assertActiveUpdate(Update update, AccountDetailsUpsertRequest request) {
    Document updateObject = update.getUpdateObject();

    Document set = new Document(updateObject.get("$set", Document.class));
    assertThat("Unexpected update lastModified.", set.remove("lastModified"), notNullValue());
    assertThat("Unexpected update class.", set.remove("_class"),
        is(AccountDetails.class.getName()));
    Document expectedSet = nonEmptyValues(request);
    assertThat("Unexpected set values.", set, is(expectedSet));

    Document unset = updateObject.get("$unset", Document.class);
    Set<String> unsetKeys = unset == null ? Set.of() : unset.keySet();
    Set<String> expectedUnsetKeys = new HashSet<>(
        Set.of("email", "traineeId", "forename", "surname"));
    expectedUnsetKeys.removeAll(expectedSet.keySet());
    assertThat("Unexpected unset keys.", unsetKeys, is(expectedUnsetKeys));
  }

  /**
   * Get the non-empty account values from the given request.
   *
   * @param request The request to get the values from.
   * @return The non-empty values, keyed by field name.
   */
  private static Document nonEmptyValues(AccountDetailsUpsertRequest request) {
    Document values = new Document();
    values.put("email", request.email());
    values.put("traineeId", request.traineeId());
    values.put("forename", request.forename());
    values.put("surname", request.surname());
    values.values().removeIf(value -> value == null || ((String) value).isEmpty());
    return values;
  }

  /**
   * Assert that the given update marks the account as deleted and removes personal details.
   *
   * @param update The update to verify.
   */
  private static void assertSoftDeleteUpdate(Update update) {
    Document updateObject = update.getUpdateObject();
    assertThat("Unexpected update keys.", updateObject.keySet(),
        containsInAnyOrder("$set", "$unset"));

    Document set = updateObject.get("$set", Document.class);
    assertThat("Unexpected set keys.", set.keySet(), containsInAnyOrder("deleted", "lastModified"));
    assertThat("Unexpected deleted flag.", set.get("deleted"), is(true));
    assertThat("Unexpected lastModified.", set.get("lastModified"), notNullValue());

    Document unset = updateObject.get("$unset", Document.class);
    assertThat("Unexpected unset keys.", unset.keySet(),
        containsInAnyOrder("email", "forename", "surname"));
  }
}
