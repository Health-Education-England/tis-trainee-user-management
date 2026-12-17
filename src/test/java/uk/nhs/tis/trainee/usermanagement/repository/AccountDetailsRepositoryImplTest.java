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
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.transaction.support.SimpleTransactionStatus;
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
  private MongoTransactionManager transactionManager;
  private SimpleTransactionStatus transactionStatus;

  @BeforeEach
  void setUp() {
    mongoOperations = mock(MongoOperations.class);
    transactionManager = mock(MongoTransactionManager.class);
    transactionStatus = new SimpleTransactionStatus();
    when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);
    repository = new AccountDetailsRepositoryImpl(mongoOperations, transactionManager);
  }

  @Nested
  class UpsertBySub {

    @Test
    void shouldCommitTransactionWhenUpsertAccepted() {
      AccountDetails account = AccountDetails.builder().sub(SUB).build();
      when(mongoOperations.findAndModify(argThat(isActiveQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      repository.upsertBySub(AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      InOrder inOrder = inOrder(transactionManager, mongoOperations);
      inOrder.verify(transactionManager).getTransaction(any());
      inOrder.verify(mongoOperations).findAndModify(argThat(isActiveQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));
      inOrder.verify(transactionManager).commit(transactionStatus);
      verify(transactionManager, never()).rollback(any());
      assertThat("Unexpected rollback only flag.", transactionStatus.isRollbackOnly(), is(false));
    }

    @Test
    void shouldCheckEligibilityBeforeUnsettingStaleEmailAndUpserting() {
      repository.upsertBySub(AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      ArgumentCaptor<Query> eligibilityQueryCaptor = ArgumentCaptor.captor();
      InOrder inOrder = inOrder(mongoOperations);
      inOrder.verify(mongoOperations).find(eligibilityQueryCaptor.capture(),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).findAndModify(argThat(isStaleEmailQuery()),
          any(Update.class), any(FindAndModifyOptions.class), eq(AccountDetails.class));
      inOrder.verify(mongoOperations).upsert(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).findAndModify(argThat(isActiveQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));

      assertDeletedSubsQuery(eligibilityQueryCaptor.getValue(), SUB);
    }

    @Test
    void shouldRejectWithoutSideEffectsWhenAccountDeleted() {
      when(mongoOperations.find(any(Query.class), eq(AccountDetails.class))).thenReturn(
          List.of(AccountDetails.builder().sub(SUB).deleted(true).build()));

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder()
              .sub(SUB)
              .email(EMAIL)
              .traineeId(TRAINEE_ID)
              .build());

      assertThat("Unexpected upsert result.", result, is(Optional.empty()));
      verify(mongoOperations, never()).findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));
      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      verify(mongoOperations, never()).upsert(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
    }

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
    void shouldReturnUpdatedAccountWithoutDisplacedAccountsWhenNoStaleEmail() {
      AccountDetails account = AccountDetails.builder().sub(SUB).email(EMAIL).build();
      when(mongoOperations.findAndModify(argThat(isActiveQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      assertThat("Unexpected upsert result.", result,
          is(Optional.of(new AccountDetailsUpsertResult(account, List.of()))));
    }

    @Test
    void shouldReturnUpdatedAccountAndDisplacedAccountsWhenStaleEmail() {
      AccountDetails displaced1 = AccountDetails.builder().sub("displaced-1").build();
      AccountDetails displaced2 = AccountDetails.builder().sub("displaced-2").build();
      when(mongoOperations.findAndModify(argThat(isStaleEmailQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class)))
          .thenReturn(displaced1, displaced2, (AccountDetails) null);

      AccountDetails account = AccountDetails.builder().sub(SUB).email(EMAIL).build();
      when(mongoOperations.findAndModify(argThat(isActiveQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      assertThat("Unexpected upsert result.", result, is(Optional.of(
          new AccountDetailsUpsertResult(account, List.of(displaced1, displaced2)))));
    }

    @Test
    void shouldReturnEmptyAndRollBackEmailReassignmentWhenAccountNotUpdated() {
      when(mongoOperations.findAndModify(argThat(isStaleEmailQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class)))
          .thenReturn(AccountDetails.builder().sub("displaced").build(), (AccountDetails) null);
      when(mongoOperations.findAndModify(argThat(isActiveQuery()), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(null);

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      assertThat("Unexpected upsert result.", result, is(Optional.empty()));
      assertThat("Expected transaction to be rolled back.", transactionStatus.isRollbackOnly(),
          is(true));
    }

    @Test
    void shouldRollBackAndRethrowWhenUpsertFails() {
      RuntimeException exception = new RuntimeException("upsert error");
      when(mongoOperations.upsert(any(Query.class), any(Update.class), eq(AccountDetails.class)))
          .thenThrow(exception);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .build();
      RuntimeException thrown = assertThrows(RuntimeException.class,
          () -> repository.upsertBySub(request));

      assertThat("Unexpected exception.", thrown, is(exception));
      verify(transactionManager).rollback(transactionStatus);
      verify(transactionManager, never()).commit(any());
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
      ArgumentCaptor<FindAndModifyOptions> optionsCaptor = ArgumentCaptor.captor();
      verify(mongoOperations, times(2)).findAndModify(queryCaptor.capture(),
          updateCaptor.capture(), optionsCaptor.capture(), eq(AccountDetails.class));

      Document query = queryCaptor.getAllValues().get(0).getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(), containsInAnyOrder("sub", "email"));
      assertThat("Unexpected query.", query.get("email"), is(EMAIL));

      Document subCondition = query.get("sub", Document.class);
      assertThat("Unexpected sub condition keys.", subCondition.keySet(),
          containsInAnyOrder("$ne"));
      assertThat("Unexpected sub condition.", subCondition.get("$ne"), is(SUB));

      Document update = updateCaptor.getAllValues().get(0).getUpdateObject();
      assertThat("Unexpected update keys.", update.keySet(),
          containsInAnyOrder("$unset", "$set"));

      Document unset = update.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", unset.keySet(), containsInAnyOrder("email"));

      Document set = update.get("$set", Document.class);
      assertThat("Unexpected set keys.", set.keySet(), containsInAnyOrder("lastModified"));
      assertThat("lastModified should be an instant-like value.", set.get("lastModified"),
          is(notNullValue()));

      FindAndModifyOptions options = optionsCaptor.getAllValues().get(0);
      assertThat("Unexpected upsert option.", options.isUpsert(), is(false));
      assertThat("Unexpected returnNew option.", options.isReturnNew(), is(true));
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

      verify(mongoOperations, never()).findAndModify(argThat(isStaleEmailQuery()),
          any(Update.class), any(FindAndModifyOptions.class), eq(AccountDetails.class));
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

      Document query = queryCaptor.getValue().getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(), containsInAnyOrder("sub", "email"));

      Document emailCondition = query.get("email", Document.class);
      assertThat("Unexpected email condition keys.", emailCondition.keySet(),
          containsInAnyOrder("$in"));
      assertThat("Unexpected email condition.", (Collection<?>) emailCondition.get("$in"),
          containsInAnyOrder(EMAIL, "test2@example.com"));

      Document subCondition = query.get("sub", Document.class);
      assertThat("Unexpected sub condition keys.", subCondition.keySet(),
          containsInAnyOrder("$nin"));
      assertThat("Unexpected sub condition.", (Collection<?>) subCondition.get("$nin"),
          containsInAnyOrder(SUB, "sub-2"));

      Document update = updateCaptor.getValue().getUpdateObject();
      assertThat("Unexpected update keys.", update.keySet(), containsInAnyOrder("$unset"));

      Document unset = update.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", unset.keySet(), containsInAnyOrder("email"));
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

    @Test
    void shouldCheckEligibilityBeforeUnsettingStaleEmailsAndUpsertingInTransaction() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);

      repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build(),
          AccountDetailsUpsertRequest.builder().sub("sub-2").email("test2@example.com").build()));

      ArgumentCaptor<Query> eligibilityQueryCaptor = ArgumentCaptor.captor();
      InOrder inOrder = inOrder(transactionManager, mongoOperations, bulkOperations);
      inOrder.verify(transactionManager).getTransaction(any());
      inOrder.verify(mongoOperations).find(eligibilityQueryCaptor.capture(),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      inOrder.verify(bulkOperations).execute();
      inOrder.verify(transactionManager).commit(transactionStatus);
      verify(transactionManager, never()).rollback(any());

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

      Document query = queryCaptor.getValue().getQueryObject();
      Document emailCondition = query.get("email", Document.class);
      assertThat("Unexpected email condition.", (Collection<?>) emailCondition.get("$in"),
          containsInAnyOrder("test2@example.com"));

      Document subCondition = query.get("sub", Document.class);
      assertThat("Unexpected sub condition.", (Collection<?>) subCondition.get("$nin"),
          containsInAnyOrder("sub-2"));
    }

    @Test
    void shouldNotUnsetStaleEmailWhenAllRequestedAccountsDeleted() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      when(mongoOperations.find(any(Query.class), eq(AccountDetails.class))).thenReturn(
          List.of(AccountDetails.builder().sub(SUB).deleted(true).build()));

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .build();
      repository.bulkUpsertBySub(List.of(request));

      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));

      // The insert and active update queries never modify the soft deleted account.
      ArgumentCaptor<Query> updateQueryCaptor = ArgumentCaptor.captor();
      verify(bulkOperations).updateOne(updateQueryCaptor.capture(), any(Update.class));
      assertActiveQueryBySub(updateQueryCaptor.getValue(), SUB);
      verify(bulkOperations).execute();
    }

    @Test
    void shouldRollBackAndRethrowWhenBulkUpsertFails() {
      BulkOperations bulkOperations = mock(BulkOperations.class);
      when(mongoOperations.bulkOps(BulkOperations.BulkMode.UNORDERED,
          AccountDetails.class)).thenReturn(bulkOperations);
      RuntimeException exception = new RuntimeException("bulk error");
      when(bulkOperations.execute()).thenThrow(exception);

      List<AccountDetailsUpsertRequest> requests = List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());
      RuntimeException thrown = assertThrows(RuntimeException.class,
          () -> repository.bulkUpsertBySub(requests));

      assertThat("Unexpected exception.", thrown, is(exception));
      verify(transactionManager).rollback(transactionStatus);
      verify(transactionManager, never()).commit(any());
    }
  }

  @Nested
  class SoftDeleteBySub {

    @Test
    void shouldSoftDeleteActiveAccountOrInsertTombstoneBySub() {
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
      assertThat("Expected upsert option.", options.isUpsert(), is(true));
      assertThat("Expected returnNew option.", options.isReturnNew(), is(true));

      Document update = new Document(updateCaptor.getValue().getUpdateObject());
      Document setOnInsert = (Document) update.remove("$setOnInsert");
      assertThat("Unexpected insert keys.", setOnInsert.keySet(),
          containsInAnyOrder("_id", "_class"));
      assertThat("Unexpected insert id.", setOnInsert.get("_id"), notNullValue());
      assertThat("Unexpected insert class.", setOnInsert.get("_class"),
          is(AccountDetails.class.getName()));
      assertSoftDeleteUpdate(update);
    }

    @Test
    void shouldReturnSoftDeletedAccountOrTombstone() {
      AccountDetails account = AccountDetails.builder().sub(SUB).deleted(true).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      AccountDetails result = repository.softDeleteBySub(SUB);

      assertThat("Unexpected result.", result, is(account));
      verify(mongoOperations, never()).findOne(any(Query.class), eq(AccountDetails.class));
    }

    @Test
    void shouldReturnExistingDeletedAccountUnchangedWhenAlreadyDeleted() {
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class)))
          .thenThrow(new DuplicateKeyException("duplicate sub"));
      AccountDetails deleted = AccountDetails.builder().sub(SUB).deleted(true).build();
      when(mongoOperations.findOne(any(Query.class), eq(AccountDetails.class)))
          .thenReturn(deleted);

      AccountDetails result = repository.softDeleteBySub(SUB);

      assertThat("Unexpected result.", result, is(deleted));
      verify(mongoOperations).findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).findOne(queryCaptor.capture(), eq(AccountDetails.class));
      Document query = queryCaptor.getValue().getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(), containsInAnyOrder("sub", "deleted"));
      assertThat("Unexpected query sub.", query.get("sub"), is(SUB));
      assertThat("Unexpected query deleted.", query.get("deleted"), is(true));
    }

    @Test
    void shouldRetrySoftDeleteWhenActiveAccountInsertedConcurrently() {
      AccountDetails account = AccountDetails.builder().sub(SUB).deleted(true).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class)))
          .thenThrow(new DuplicateKeyException("duplicate sub"))
          .thenReturn(account);

      AccountDetails result = repository.softDeleteBySub(SUB);

      assertThat("Unexpected result.", result, is(account));
      verify(mongoOperations, times(2)).findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));
    }

    @Test
    void shouldThrowWhenSoftDeleteRetriesExhausted() {
      DuplicateKeyException exception = new DuplicateKeyException("duplicate sub");
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenThrow(exception);

      DuplicateKeyException thrown = assertThrows(DuplicateKeyException.class,
          () -> repository.softDeleteBySub(SUB));

      assertThat("Unexpected exception.", thrown, is(exception));
      verify(mongoOperations, times(2)).findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));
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

      assertSoftDeleteUpdate(updateCaptor.getValue().getUpdateObject());
    }
  }

  /**
   * Match queries for active accounts, i.e. excluding soft deleted accounts.
   *
   * @return The query matcher.
   */
  private static ArgumentMatcher<Query> isActiveQuery() {
    return query -> query != null
        && new Document("$ne", true).equals(query.getQueryObject().get("deleted"));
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

    assertThat("Unexpected query fields.", query.getFieldsObject().keySet(),
        containsInAnyOrder("sub"));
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
   * @param updateObject The update document to verify.
   */
  private static void assertSoftDeleteUpdate(Document updateObject) {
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
