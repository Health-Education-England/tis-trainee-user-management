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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mongodb.bulk.BulkWriteResult;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.ArgumentCaptor;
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
    void shouldPerformUpsert() {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .forename(FORENAME)
          .surname(SURNAME)
          .build();

      repository.upsertBySub(request);

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<FindAndModifyOptions> optionsCaptor = ArgumentCaptor.captor();

      verify(mongoOperations).findAndModify(queryCaptor.capture(), updateCaptor.capture(),
          optionsCaptor.capture(), eq(AccountDetails.class));

      Query query = queryCaptor.getValue();
      assertThat("Unexpected query.", query.getQueryObject().get("sub"), is(SUB));

      FindAndModifyOptions options = optionsCaptor.getValue();
      assertThat("Expected upsert option.", options.isUpsert(), is(true));
      assertThat("Expected returnNew option.", options.isReturnNew(), is(true));

      Document update = updateCaptor.getValue().getUpdateObject();
      assertThat("Unexpected update keys.", update.keySet(),
          containsInAnyOrder("$set", "$setOnInsert"));

      Document set = update.get("$set", Document.class);
      assertThat("Unexpected set keys.", set.keySet(),
          containsInAnyOrder("sub", "email", "traineeId", "forename", "surname",
              "lastModified", "_class"));
      assertThat("Unexpected update sub.", set.get("sub"), is(SUB));
      assertThat("Unexpected update email.", set.get("email"), is(EMAIL));
      assertThat("Unexpected update traineeId.", set.get("traineeId"), is(TRAINEE_ID));
      assertThat("Unexpected update forename.", set.get("forename"), is(FORENAME));
      assertThat("Unexpected update surname.", set.get("surname"), is(SURNAME));
      assertThat("Unexpected update lastModified.", set.get("lastModified"), notNullValue());
      assertThat("Unexpected update class.", set.get("_class"), is(AccountDetails.class.getName()));

      Document setOnInsert = update.get("$setOnInsert", Document.class);
      assertThat("Unexpected setOnInsert keys.", setOnInsert.keySet(), containsInAnyOrder("_id"));
      assertThat("Unexpected insert id.", setOnInsert.get("_id"), notNullValue());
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

      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(mongoOperations).findAndModify(any(Query.class), updateCaptor.capture(),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));

      Document update = updateCaptor.getValue().getUpdateObject();
      Document set = update.get("$set", Document.class);
      assertThat("Unexpected set keys.", set.keySet(),
          containsInAnyOrder("sub", "lastModified", "_class"));

      Document unset = update.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", unset.keySet(),
          containsInAnyOrder("email", "traineeId", "forename", "surname"));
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

    @Test
    void shouldFindDisplacedAccountsBeforeUnsettingStaleEmail() {
      repository.upsertBySub(AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      ArgumentCaptor<Query> findQueryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Query> unsetQueryCaptor = ArgumentCaptor.captor();

      InOrder inOrder = inOrder(mongoOperations);
      inOrder.verify(mongoOperations).find(findQueryCaptor.capture(), eq(AccountDetails.class));
      inOrder.verify(mongoOperations).updateMulti(unsetQueryCaptor.capture(), any(Update.class),
          eq(AccountDetails.class));
      inOrder.verify(mongoOperations).findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class));

      assertThat("Unexpected displaced accounts query.",
          findQueryCaptor.getValue().getQueryObject(),
          is(unsetQueryCaptor.getValue().getQueryObject()));
    }

    @Test
    void shouldReturnUpsertedAccountAndDisplacedAccountsWithoutEmail() {
      AccountDetails displaced = AccountDetails.builder()
          .id(UUID.randomUUID())
          .sub("displaced-sub")
          .email(EMAIL)
          .traineeId("displaced-trainee")
          .build();
      when(mongoOperations.find(any(Query.class), eq(AccountDetails.class)))
          .thenReturn(List.of(displaced));

      AccountDetails account = AccountDetails.builder().sub(SUB).email(EMAIL).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      AccountDetailsUpsertResult result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).build());

      assertThat("Unexpected upsert result.", result,
          is(new AccountDetailsUpsertResult(account, List.of(displaced.withEmail(null)))));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void shouldNotUnsetStaleEmailWhenNullOrEmpty(String value) {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(value)
          .traineeId(TRAINEE_ID)
          .build();

      AccountDetails account = AccountDetails.builder().sub(SUB).build();
      when(mongoOperations.findAndModify(any(Query.class), any(Update.class),
          any(FindAndModifyOptions.class), eq(AccountDetails.class))).thenReturn(account);

      AccountDetailsUpsertResult result = repository.upsertBySub(request);

      verify(mongoOperations, never()).find(any(Query.class), eq(AccountDetails.class));
      verify(mongoOperations, never()).updateMulti(any(Query.class), any(Update.class),
          eq(AccountDetails.class));
      assertThat("Unexpected upsert result.", result,
          is(new AccountDetailsUpsertResult(account, List.of())));
    }
  }

  @Nested
  class BulkUpsertBySub {

    @Test
    void shouldPerformBulkUpsert() {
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

      ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.captor();
      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();

      verify(mongoOperations).bulkOps(BulkOperations.BulkMode.UNORDERED, AccountDetails.class);
      verify(bulkOperations, times(2)).upsert(queryCaptor.capture(), updateCaptor.capture());
      verify(bulkOperations).execute();

      List<Query> queries = queryCaptor.getAllValues();
      assertThat("Unexpected query.", queries.get(0).getQueryObject().get("sub"), is(SUB));
      assertThat("Unexpected query.", queries.get(1).getQueryObject().get("sub"),
          is(request2.sub()));

      List<Update> updates = updateCaptor.getAllValues();
      Document firstUpdate = updates.get(0).getUpdateObject();
      assertThat("Unexpected update keys.", firstUpdate.keySet(),
          containsInAnyOrder("$set", "$setOnInsert"));

      Document firstSet = firstUpdate.get("$set", Document.class);
      assertThat("Unexpected set keys.", firstSet.keySet(),
          containsInAnyOrder("sub", "email", "traineeId", "forename", "surname", "lastModified",
              "_class"));
      assertThat("Unexpected update sub.", firstSet.get("sub"), is(SUB));
      assertThat("Unexpected update email.", firstSet.get("email"), is(EMAIL));
      assertThat("Unexpected update traineeId.", firstSet.get("traineeId"), is(TRAINEE_ID));
      assertThat("Unexpected update forename.", firstSet.get("forename"), is(FORENAME));
      assertThat("Unexpected update surname.", firstSet.get("surname"), is(SURNAME));
      assertThat("Unexpected update lastModified.", firstSet.get("lastModified"), notNullValue());
      assertThat("Unexpected update class.", firstSet.get("_class"),
          is(AccountDetails.class.getName()));

      Document firstSetOnInsert = firstUpdate.get("$setOnInsert", Document.class);
      assertThat("Unexpected first setOnInsert keys.", firstSetOnInsert.keySet(),
          containsInAnyOrder("_id"));
      assertThat("Unexpected first insert id.", firstSetOnInsert.get("_id"), notNullValue());

      Document secondUpdate = updates.get(1).getUpdateObject();
      assertThat("Unexpected update key.", secondUpdate.keySet(),
          containsInAnyOrder("$set", "$setOnInsert"));

      Document secondSet = secondUpdate.get("$set", Document.class);
      assertThat("Unexpected set keys.", secondSet.keySet(),
          containsInAnyOrder("sub", "email", "traineeId", "forename", "surname", "lastModified",
              "_class"));
      assertThat("Unexpected update sub.", secondSet.get("sub"), is(request2.sub()));
      assertThat("Unexpected update email.", secondSet.get("email"), is(request2.email()));
      assertThat("Unexpected update traineeId.", secondSet.get("traineeId"),
          is(request2.traineeId()));
      assertThat("Unexpected update forename.", secondSet.get("forename"),
          is(request2.forename()));
      assertThat("Unexpected update surname.", secondSet.get("surname"), is(request2.surname()));
      assertThat("Unexpected update lastModified.", secondSet.get("lastModified"), notNullValue());
      assertThat("Unexpected update class.", secondSet.get("_class"),
          is(AccountDetails.class.getName()));

      Document secondSetOnInsert = secondUpdate.get("$setOnInsert", Document.class);
      assertThat("Unexpected second setOnInsert keys.", secondSetOnInsert.keySet(),
          containsInAnyOrder("_id"));
      assertThat("Unexpected second insert id.", secondSetOnInsert.get("_id"), notNullValue());

      assertThat("Unexpected bulk execute result.", result, is(bulkWriteResult));
    }

    @Test
    void shouldUnsetOptionalFieldsWhenNullOrEmpty() {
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

      ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.captor();
      verify(bulkOperations, times(2)).upsert(any(Query.class), updateCaptor.capture());

      List<Update> updates = updateCaptor.getAllValues();

      Document firstUpdate = updates.get(0).getUpdateObject();
      Document firstSet = firstUpdate.get("$set", Document.class);
      assertThat("Unexpected set keys.", firstSet.keySet(),
          containsInAnyOrder("sub", "traineeId", "surname", "lastModified", "_class"));
      Document firstUnset = firstUpdate.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", firstUnset.keySet(),
          containsInAnyOrder("email", "forename"));

      Document secondUpdate = updates.get(1).getUpdateObject();
      Document secondSet = secondUpdate.get("$set", Document.class);
      assertThat("Unexpected set keys.", secondSet.keySet(),
          containsInAnyOrder("sub", "lastModified", "_class"));
      Document secondUnset = secondUpdate.get("$unset", Document.class);
      assertThat("Unexpected unset keys.", secondUnset.keySet(),
          containsInAnyOrder("email", "traineeId", "forename", "surname"));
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
      Document query = queryCaptor.getValue().getQueryObject();
      assertThat("Unexpected query keys.", query.keySet(), containsInAnyOrder("$or"));
      assertThat("Unexpected stale email clauses.", (Collection<?>) query.get("$or"),
          containsInAnyOrder(
              new Document("email", EMAIL).append("sub", new Document("$ne", SUB)),
              new Document("email", "test2@example.com")
                  .append("sub", new Document("$ne", "sub-2"))));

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
  }
}
