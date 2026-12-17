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
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.springframework.data.domain.Sort.Direction.ASC;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.client.FindIterable;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.mongo.DataMongoTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.nhs.tis.trainee.usermanagement.DockerImageNames;
import uk.nhs.tis.trainee.usermanagement.config.MongoConfiguration;
import uk.nhs.tis.trainee.usermanagement.model.AccountDetails;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertRequest;
import uk.nhs.tis.trainee.usermanagement.repository.AccountDetailsRepositoryCustom.AccountDetailsUpsertResult;

@DataMongoTest
@Import(MongoConfiguration.class)
@ActiveProfiles("test")
@Testcontainers
class AccountDetailsRepositoryIntegrationTest {

  @Container
  @ServiceConnection
  private static final MongoDBContainer mongoContainer = new MongoDBContainer(
      DockerImageNames.MONGO);

  @BeforeEach
  void setUp() {
    template.findAllAndRemove(new Query(), AccountDetails.class);
  }

  @Autowired
  private MongoTemplate template;

  @Nested
  class RepositoryConfiguration {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        _id_       | _id
        traineeId  | traineeId
        """)
    void shouldCreateSimpleIndexes(String indexName, String fieldName) {
      IndexOperations indexOperations = template.indexOps(AccountDetails.class);
      List<IndexInfo> indexes = indexOperations.getIndexInfo();

      assertThat("Unexpected index count.", indexes, hasSize(5));

      IndexInfo index = indexes.stream()
          .filter(i -> i.getName().equals(indexName))
          .findFirst()
          .orElseThrow(() -> new AssertionError("Expected index not found."));

      List<IndexField> indexFields = index.getIndexFields();
      assertThat("Unexpected index field count.", indexFields, hasSize(1));

      IndexField indexField = indexFields.get(0);
      assertThat("Unexpected index field key.", indexField.getKey(), is(fieldName));
      assertThat("Unexpected index field direction.", indexField.getDirection(), is(ASC));

      assertThat("Unexpected hidden index.", index.isHidden(), is(false));
      assertThat("Unexpected hashed index.", index.isHashed(), is(false));
      assertThat("Unexpected sparse index.", index.isSparse(), is(false));
      assertThat("Unexpected unique index.", index.isUnique(), is(false));
      assertThat("Unexpected wildcard index.", index.isWildcard(), is(false));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        sub   | sub   | false
        email | email | true
        """)
    void shouldCreateUniqueIndexes(String indexName, String fieldName, boolean sparse) {
      IndexOperations indexOperations = template.indexOps(AccountDetails.class);
      List<IndexInfo> indexes = indexOperations.getIndexInfo();

      assertThat("Unexpected index count.", indexes, hasSize(5));

      IndexInfo index = indexes.stream()
          .filter(i -> i.getName().equals(indexName))
          .findFirst()
          .orElseThrow(() -> new AssertionError("Expected index not found."));

      List<IndexField> indexFields = index.getIndexFields();
      assertThat("Unexpected index field count.", indexFields, hasSize(1));

      IndexField indexField = indexFields.get(0);
      assertThat("Unexpected index field key.", indexField.getKey(), is(fieldName));
      assertThat("Unexpected index field direction.", indexField.getDirection(), is(ASC));

      assertThat("Unexpected hidden index.", index.isHidden(), is(false));
      assertThat("Unexpected hashed index.", index.isHashed(), is(false));
      assertThat("Unexpected sparse index.", index.isSparse(), is(sparse));
      assertThat("Unexpected unique index.", index.isUnique(), is(true));
      assertThat("Unexpected wildcard index.", index.isWildcard(), is(false));
    }

    @Test
    void shouldStoreWithUuidIdType() throws JsonProcessingException {
      AccountDetails account = AccountDetails.builder().build();
      template.insert(account);

      String document = template.execute(AccountDetails.class, collection -> {
        FindIterable<Document> documents = collection.find();
        return documents.cursor().next().toJson();
      });

      ObjectNode jsonDocument = (ObjectNode) new ObjectMapper().readTree(document);

      String idType = jsonDocument.get("_id").get("$binary").get("subType").textValue();
      assertThat("Unexpected ID format.", idType, is("04"));
    }

    @Test
    void shouldPopulateLastModified() {
      AccountDetails account = AccountDetails.builder()
          .sub("test-sub")
          .email("test@example.com")
          .traineeId("test-trainee-id")
          .build();
      template.insert(account);

      List<AccountDetails> savedRecords = template.find(new Query(), AccountDetails.class);
      assertThat("Unexpected saved records.", savedRecords.size(), is(1));
      AccountDetails savedRecord = savedRecords.get(0);
      assertThat("Unexpected saved record id.", savedRecord.id(), notNullValue());
      assertThat("Unexpected saved record lastModified timestamp.",
          (double) Duration.between(savedRecord.lastModified(), Instant.now()).toSeconds(),
          closeTo(0, 1));
    }
  }

  @Nested
  class RepositoryCustomMethods {

    private static final String SUB = UUID.randomUUID().toString();
    private static final String EMAIL = "test@example.com";
    private static final String TRAINEE_ID = UUID.randomUUID().toString();


    @Autowired
    private AccountDetailsRepository repository;

    @Autowired
    private MongoTransactionManager transactionManager;

    @Test
    void shouldPopulateMetadataOnUpsertInsert() {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.upsertBySub(request);

      Optional<AccountDetails> accountDetails = repository.findBySub(SUB);
      assertThat("Expected account details to be present.", accountDetails.isPresent(), is(true));
      assertThat("Unexpected id.", accountDetails.get().id(), notNullValue());
      assertThat("Unexpected lastModified.", accountDetails.get().lastModified(), notNullValue());
    }

    @Test
    void shouldUpdateMetadataOnUpsertUpdate() {
      AccountDetails inserted = template.insert(AccountDetails.builder()
          .sub(SUB)
          .build());
      final UUID id = inserted.id();

      final Instant lastModified = Instant.now().minus(Duration.ofMinutes(1))
          .truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
          Update.update("lastModified", lastModified), AccountDetails.class);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.upsertBySub(request);

      Optional<AccountDetails> accountDetails = repository.findById(id);
      assertThat("Expected account details to be present.", accountDetails.isPresent(), is(true));
      assertThat("Unexpected id.", accountDetails.get().id(), is(id));
      assertThat("lastModified should be updated.",
          accountDetails.get().lastModified().isAfter(lastModified), is(true));
    }

    @Test
    void shouldUpdateLastModifiedWhenUnsettingStaleEmail() {
      AccountDetails staleAccount = template.insert(AccountDetails.builder()
          .sub(UUID.randomUUID().toString())
          .email(EMAIL)
          .traineeId(UUID.randomUUID().toString())
          .build());
      final UUID staleId = staleAccount.id();

      final Instant past = Instant.now().minus(Duration.ofMinutes(1))
          .truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("_id").is(staleId)),
          Update.update("lastModified", past), AccountDetails.class);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.upsertBySub(request);

      Optional<AccountDetails> staleAccountDetails = repository.findById(staleId);
      assertThat("Expected stale account details to still be present.",
          staleAccountDetails.isPresent(), is(true));
      assertThat("email should have been unset.", staleAccountDetails.get().email(),
          is(nullValue()));
      assertThat("lastModified should be updated.",
          staleAccountDetails.get().lastModified().isAfter(past), is(true));
    }

    @Test
    void shouldPopulateMetadataOnBulkUpsertInsert() {
      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.bulkUpsertBySub(List.of(request));

      Optional<AccountDetails> accountDetails = repository.findBySub(SUB);
      assertThat("Expected account details to be present.", accountDetails.isPresent(), is(true));
      assertThat("Unexpected id.", accountDetails.get().id(), notNullValue());
      assertThat("Unexpected lastModified.", accountDetails.get().lastModified(), notNullValue());
    }

    @Test
    void shouldUpdateMetadataOnBulkUpsertUpdate() {
      AccountDetails inserted = template.insert(AccountDetails.builder()
          .sub(SUB)
          .build());
      final UUID id = inserted.id();
      final Instant lastModified = Instant.now().minus(Duration.ofMinutes(1))
          .truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
          Update.update("lastModified", lastModified), AccountDetails.class);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.bulkUpsertBySub(List.of(request));

      Optional<AccountDetails> accountDetails = repository.findById(id);
      assertThat("Expected account details to be present.", accountDetails.isPresent(), is(true));
      assertThat("Unexpected id.", accountDetails.get().id(), is(id));
      assertThat("lastModified should be updated.",
          accountDetails.get().lastModified().isAfter(lastModified), is(true));
    }

    @Test
    void shouldNotUpdateLastModifiedWhenBulkUnsettingStaleEmail() {
      AccountDetails staleAccount = template.insert(AccountDetails.builder()
          .sub(UUID.randomUUID().toString())
          .email(EMAIL)
          .traineeId(UUID.randomUUID().toString())
          .build());
      final UUID staleId = staleAccount.id();
      final Instant staleLastModified = staleAccount.lastModified().truncatedTo(ChronoUnit.MILLIS);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .build();

      repository.bulkUpsertBySub(List.of(request));

      Optional<AccountDetails> staleAccountDetails = repository.findById(staleId);
      assertThat("Expected stale account details to still be present.",
          staleAccountDetails.isPresent(), is(true));
      assertThat("email should have been unset.", staleAccountDetails.get().email(),
          is(nullValue()));
      assertThat("lastModified should not be updated.",
          staleAccountDetails.get().lastModified(), is(staleLastModified));
    }

    @Test
    void shouldFindAccountsOnlyModifiedOnOrAfterProvidedStartDate() {
      Instant now = Instant.now();
      Instant startDate = now.minus(Duration.ofMinutes(5));
      Instant beforeStartDate = now.minus(Duration.ofMinutes(10));

      AccountDetails staleAccount = template.insert(AccountDetails.builder()
          .sub(UUID.randomUUID().toString())
          .build());
      template.updateFirst(Query.query(Criteria.where("sub").is(staleAccount.sub())),
          Update.update("lastModified", beforeStartDate), AccountDetails.class);

      AccountDetails recentAccount = template.insert(AccountDetails.builder()
          .sub(UUID.randomUUID().toString())
          .build());


      Stream<AccountDetails> stream = repository.findAllByLastModifiedGreaterThanEqual(startDate);
      List<AccountDetails> found = stream.toList();


      assertThat("Unexpected account count.", found, hasSize(1));
      assertThat("Unexpected account id.", found.get(0).id(), is(recentAccount.id()));
    }

    @Test
    void shouldSoftDeleteBySubRetainingSubAndTraineeId() {
      AccountDetails inserted = template.insert(AccountDetails.builder()
          .sub(SUB)
          .email(EMAIL)
          .traineeId(TRAINEE_ID)
          .forename("Anthony")
          .surname("Gilliam")
          .build());
      Instant past = Instant.now().minus(Duration.ofMinutes(1)).truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
          Update.update("lastModified", past), AccountDetails.class);

      final AccountDetails result = repository.softDeleteBySub(SUB);

      AccountDetails stored = repository.findById(inserted.id()).orElseThrow();
      assertThat("Unexpected deleted flag.", stored.deleted(), is(true));
      assertThat("Unexpected sub.", stored.sub(), is(SUB));
      assertThat("Unexpected trainee ID.", stored.traineeId(), is(TRAINEE_ID));
      assertThat("Unexpected email.", stored.email(), nullValue());
      assertThat("Unexpected forename.", stored.forename(), nullValue());
      assertThat("Unexpected surname.", stored.surname(), nullValue());
      assertThat("lastModified should be updated.", stored.lastModified().isAfter(past),
          is(true));
      assertThat("Unexpected returned account.", result, is(stored));
      assertThat("Unexpected account count.", repository.count(), is(1L));
    }

    @Test
    void shouldNotModifyAlreadyDeletedAccountWhenSoftDeletingBySub() {
      template.insert(AccountDetails.builder()
          .sub(SUB)
          .traineeId(TRAINEE_ID)
          .deleted(true)
          .build());
      Instant past = Instant.now().minus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
          Update.update("lastModified", past), AccountDetails.class);
      AccountDetails deleted = repository.findBySub(SUB).orElseThrow();

      AccountDetails result = repository.softDeleteBySub(SUB);

      assertThat("Expected existing deletion to be returned.", result, is(deleted));
      AccountDetails stored = repository.findBySub(SUB).orElseThrow();
      assertThat("Expected existing deletion to be unchanged.", stored, is(deleted));
      assertThat("lastModified should not be updated.", stored.lastModified(), is(past));
      assertThat("Unexpected account count.", repository.count(), is(1L));
    }

    @Test
    void shouldInsertTombstoneWhenSoftDeletingMissingSub() {
      final Instant before = Instant.now().truncatedTo(ChronoUnit.MILLIS);

      AccountDetails result = repository.softDeleteBySub(SUB);

      AccountDetails stored = repository.findBySub(SUB).orElseThrow();
      assertThat("Unexpected returned tombstone.", result, is(stored));
      assertThat("Unexpected id.", stored.id(), notNullValue());
      assertThat("Unexpected deleted flag.", stored.deleted(), is(true));
      assertThat("Unexpected email.", stored.email(), nullValue());
      assertThat("Unexpected trainee ID.", stored.traineeId(), nullValue());
      assertThat("Unexpected forename.", stored.forename(), nullValue());
      assertThat("Unexpected surname.", stored.surname(), nullValue());
      assertThat("Unexpected lastModified.", stored.lastModified().isBefore(before), is(false));
      assertThat("Unexpected account count.", repository.count(), is(1L));
    }

    @Test
    void shouldNotResetTombstoneTimestampWhenSoftDeletingMissingSubAgain() {
      AccountDetails tombstone = repository.softDeleteBySub(SUB);
      Instant past = Instant.now().minus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
          Update.update("lastModified", past), AccountDetails.class);

      AccountDetails result = repository.softDeleteBySub(SUB);

      assertThat("Unexpected tombstone id.", result.id(), is(tombstone.id()));
      assertThat("lastModified should not be updated.", result.lastModified(), is(past));
      assertThat("Unexpected account count.", repository.count(), is(1L));
    }

    @Test
    void shouldNotInsertActiveAccountOnUpsertAfterDeleteBeforeFirstUpsert() {
      AccountDetails tombstone = repository.softDeleteBySub(SUB);
      AccountDetails active = insertActiveAccountWithEmail();

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder()
              .sub(SUB).email(EMAIL).traineeId(TRAINEE_ID).forename("F").surname("S").build());

      assertThat("Unexpected upsert result.", result.isPresent(), is(false));
      assertThat("Expected tombstone to be unchanged.",
          repository.findBySub(SUB).orElseThrow(), is(tombstone));
      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
    }

    @Test
    void shouldNotInsertActiveAccountOnBulkUpsertAfterDeleteBeforeFirstUpsert() {
      final AccountDetails tombstone = repository.softDeleteBySub(SUB);
      final AccountDetails active = insertActiveAccountWithEmail();

      BulkWriteResult result = repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder()
              .sub(SUB).email(EMAIL).traineeId(TRAINEE_ID).forename("F").surname("S").build()));

      assertThat("Unexpected inserted count.", result.getUpserts().size(), is(0));
      assertThat("Unexpected modified count.", result.getModifiedCount(), is(0));
      assertThat("Expected tombstone to be unchanged.",
          repository.findBySub(SUB).orElseThrow(), is(tombstone));
      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
    }

    @Test
    void shouldRollBackInsertWhenDeletedBeforeFirstUpsertConcurrently() {
      AccountDetails active = insertActiveAccountWithEmail();

      AccountDetailsRepositoryImpl concurrentRepository = new AccountDetailsRepositoryImpl(
          softDeleteAfterEligibilityCheck(), transactionManager);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB).email(EMAIL).traineeId(TRAINEE_ID).build();
      assertThrows(DataAccessException.class, () -> concurrentRepository.upsertBySub(request));

      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
      AccountDetails tombstone = repository.findBySub(SUB).orElseThrow();
      assertThat("Unexpected deleted flag.", tombstone.deleted(), is(true));
      assertThat("Unexpected tombstone email.", tombstone.email(), nullValue());
      assertThat("Unexpected tombstone trainee ID.", tombstone.traineeId(), nullValue());
      assertThat("Unexpected account count.", repository.count(), is(2L));
    }

    @Test
    void shouldRollBackBulkInsertWhenDeletedBeforeFirstUpsertConcurrently() {
      AccountDetails active = insertActiveAccountWithEmail();

      AccountDetailsRepositoryImpl concurrentRepository = new AccountDetailsRepositoryImpl(
          softDeleteAfterEligibilityCheck(), transactionManager);

      List<AccountDetailsUpsertRequest> requests = List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build());
      assertThrows(DataAccessException.class,
          () -> concurrentRepository.bulkUpsertBySub(requests));

      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
      AccountDetails tombstone = repository.findBySub(SUB).orElseThrow();
      assertThat("Unexpected deleted flag.", tombstone.deleted(), is(true));
      assertThat("Unexpected tombstone trainee ID.", tombstone.traineeId(), nullValue());
      assertThat("Unexpected account count.", repository.count(), is(2L));
    }

    @Test
    void shouldSoftDeleteOnlyActiveAccountsLastModifiedBeforeTimestamp() {
      Instant cutoff = Instant.now().minus(Duration.ofMinutes(5));
      Instant beforeCutoff = cutoff.minus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.MILLIS);

      AccountDetails orphan = template.insert(AccountDetails.builder()
          .sub("orphan").email(EMAIL).traineeId(TRAINEE_ID).forename("F").surname("S").build());
      final AccountDetails alreadyDeleted = template.insert(AccountDetails.builder()
          .sub("deleted").traineeId(TRAINEE_ID).deleted(true).build());
      final AccountDetails recent = template.insert(AccountDetails.builder()
          .sub("recent").email("recent@example.com").traineeId(TRAINEE_ID).build());
      template.updateMulti(Query.query(Criteria.where("sub").in("orphan", "deleted")),
          Update.update("lastModified", beforeCutoff), AccountDetails.class);

      long count = repository.softDeleteByLastModifiedBefore(cutoff);

      assertThat("Unexpected soft deleted count.", count, is(1L));

      AccountDetails storedOrphan = repository.findById(orphan.id()).orElseThrow();
      assertThat("Unexpected deleted flag.", storedOrphan.deleted(), is(true));
      assertThat("Unexpected trainee ID.", storedOrphan.traineeId(), is(TRAINEE_ID));
      assertThat("Unexpected email.", storedOrphan.email(), nullValue());
      assertThat("Unexpected forename.", storedOrphan.forename(), nullValue());
      assertThat("Unexpected surname.", storedOrphan.surname(), nullValue());

      AccountDetails storedDeleted = repository.findById(alreadyDeleted.id()).orElseThrow();
      assertThat("Deleted account lastModified should not be updated.",
          storedDeleted.lastModified(), is(beforeCutoff));

      AccountDetails storedRecent = repository.findById(recent.id()).orElseThrow();
      assertThat("Unexpected deleted flag.", storedRecent.deleted(), is(false));
      assertThat("Unexpected email.", storedRecent.email(), is("recent@example.com"));
    }

    @Test
    void shouldReturnInsertedAccountOnUpsertInsert() {
      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder()
              .sub(SUB).email(EMAIL).traineeId(TRAINEE_ID).forename("F").surname("S").build());

      AccountDetails account = result.orElseThrow().account();
      assertThat("Unexpected id.", account.id(), notNullValue());
      assertThat("Unexpected sub.", account.sub(), is(SUB));
      assertThat("Unexpected email.", account.email(), is(EMAIL));
      assertThat("Unexpected trainee ID.", account.traineeId(), is(TRAINEE_ID));
      assertThat("Unexpected forename.", account.forename(), is("F"));
      assertThat("Unexpected surname.", account.surname(), is("S"));
      assertThat("Unexpected deleted flag.", account.deleted(), is(false));
      assertThat("Unexpected stored account.", repository.findBySub(SUB).orElseThrow(),
          is(account));
      assertThat("Unexpected displaced accounts.", result.get().displacedAccounts(), hasSize(0));
    }

    @Test
    void shouldReturnDisplacedAccountsOnUpsertWhenEmailReassigned() {
      AccountDetails other = template.insert(AccountDetails.builder()
          .sub("other-sub").email(EMAIL).traineeId("other-trainee").forename("O").build());

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build());

      AccountDetails storedOther = repository.findById(other.id()).orElseThrow();
      assertThat("Unexpected displaced email.", storedOther.email(), nullValue());
      assertThat("Unexpected displaced accounts.", result.orElseThrow().displacedAccounts(),
          is(List.of(storedOther)));
      assertThat("Unexpected upserted email.", result.get().account().email(), is(EMAIL));
    }

    @Test
    void shouldNotModifyDeletedAccountOnUpsert() {
      AccountDetails deleted = insertDeletedAccount();

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder()
              .sub(SUB).email(EMAIL).traineeId("new-trainee").forename("F").surname("S").build());

      assertThat("Unexpected upsert result.", result.isPresent(), is(false));
      assertThat("Unexpected account count.", repository.count(), is(1L));
      assertThat("Expected deleted account to be unchanged.",
          repository.findById(deleted.id()).orElseThrow(), is(deleted));
    }

    @Test
    void shouldNotUnsetReusedEmailOfActiveAccountOnUpsertOfDeletedAccount() {
      insertDeletedAccount();
      AccountDetails active = insertActiveAccountWithEmail();

      Optional<AccountDetailsUpsertResult> result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build());

      assertThat("Unexpected upsert result.", result.isPresent(), is(false));
      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
    }

    @Test
    void shouldRollBackEmailReassignmentWhenAccountDeletedConcurrentlyDuringUpsert() {
      template.insert(AccountDetails.builder().sub(SUB).traineeId(TRAINEE_ID).build());
      AccountDetails active = insertActiveAccountWithEmail();

      AccountDetailsRepositoryImpl concurrentRepository = new AccountDetailsRepositoryImpl(
          softDeleteAfterEligibilityCheck(), transactionManager);

      AccountDetailsUpsertRequest request = AccountDetailsUpsertRequest.builder()
          .sub(SUB).email(EMAIL).traineeId(TRAINEE_ID).build();
      assertThrows(DataAccessException.class, () -> concurrentRepository.upsertBySub(request));

      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
      AccountDetails deleted = repository.findBySub(SUB).orElseThrow();
      assertThat("Unexpected deleted flag.", deleted.deleted(), is(true));
      assertThat("Unexpected deleted email.", deleted.email(), nullValue());
    }

    @Test
    void shouldCountInsertsAndModificationsOnBulkUpsert() {
      template.insert(AccountDetails.builder().sub(SUB).traineeId("stale-trainee").build());

      BulkWriteResult result = repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).traineeId(TRAINEE_ID).build(),
          AccountDetailsUpsertRequest.builder().sub("new-sub").traineeId(TRAINEE_ID).build()));

      assertThat("Unexpected inserted count.", result.getUpserts().size(), is(1));
      assertThat("Unexpected modified count.", result.getModifiedCount(), is(1));
      assertThat("Unexpected inserted trainee ID.",
          repository.findBySub("new-sub").orElseThrow().traineeId(), is(TRAINEE_ID));
      assertThat("Unexpected updated trainee ID.",
          repository.findBySub(SUB).orElseThrow().traineeId(), is(TRAINEE_ID));
    }

    @Test
    void shouldNotModifyDeletedAccountOnBulkUpsert() {
      final AccountDetails deleted = insertDeletedAccount();

      BulkWriteResult result = repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder()
              .sub(SUB).email(EMAIL).traineeId("new-trainee").forename("F").surname("S").build(),
          AccountDetailsUpsertRequest.builder()
              .sub("new-sub").email("new@example.com").traineeId(TRAINEE_ID).build()));

      assertThat("Unexpected inserted count.", result.getUpserts().size(), is(1));
      assertThat("Unexpected modified count.", result.getModifiedCount(), is(0));
      assertThat("Unexpected account count.", repository.count(), is(2L));
      assertThat("Expected deleted account to be unchanged.",
          repository.findById(deleted.id()).orElseThrow(), is(deleted));
    }

    @Test
    void shouldNotUnsetReusedEmailOfActiveAccountOnBulkUpsertOfDeletedAccount() {
      final AccountDetails deleted = insertDeletedAccount();
      final AccountDetails active = insertActiveAccountWithEmail();

      BulkWriteResult result = repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build()));

      assertThat("Unexpected inserted count.", result.getUpserts().size(), is(0));
      assertThat("Unexpected modified count.", result.getModifiedCount(), is(0));
      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
      assertThat("Expected deleted account to be unchanged.",
          repository.findById(deleted.id()).orElseThrow(), is(deleted));
    }

    @Test
    void shouldRollBackEmailReassignmentWhenAccountDeletedConcurrentlyDuringBulkUpsert() {
      template.insert(AccountDetails.builder().sub(SUB).traineeId(TRAINEE_ID).build());
      AccountDetails active = insertActiveAccountWithEmail();

      AccountDetailsRepositoryImpl concurrentRepository = new AccountDetailsRepositoryImpl(
          softDeleteAfterEligibilityCheck(), transactionManager);

      List<AccountDetailsUpsertRequest> requests = List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build(),
          AccountDetailsUpsertRequest.builder().sub("new-sub").email("new@example.com").build());
      assertThrows(DataAccessException.class,
          () -> concurrentRepository.bulkUpsertBySub(requests));

      assertThat("Expected active account to be unchanged.",
          repository.findById(active.id()).orElseThrow(), is(active));
      assertThat("Expected new account insert to be rolled back.",
          repository.findBySub("new-sub").isPresent(), is(false));
      AccountDetails deleted = repository.findBySub(SUB).orElseThrow();
      assertThat("Unexpected deleted flag.", deleted.deleted(), is(true));
      assertThat("Unexpected deleted email.", deleted.email(), nullValue());
    }

    @Test
    void shouldPermanentlyDeleteOnlyDeletedAccountsLastModifiedBeforeTimestamp() {
      Instant cutoff = Instant.now().minus(Duration.ofDays(180));
      Instant beforeCutoff = cutoff.minus(Duration.ofDays(1));

      template.insert(AccountDetails.builder().sub("expired").deleted(true).build());
      final AccountDetails recentDeleted = template.insert(AccountDetails.builder()
          .sub("recent-deleted").deleted(true).build());
      final AccountDetails oldActive = template.insert(AccountDetails.builder()
          .sub("old-active").build());
      template.updateMulti(Query.query(Criteria.where("sub").in("expired", "old-active")),
          Update.update("lastModified", beforeCutoff), AccountDetails.class);

      long count = repository.deleteByDeletedIsTrueAndLastModifiedBefore(cutoff);

      assertThat("Unexpected permanently deleted count.", count, is(1L));
      assertThat("Expected expired deletion to be removed.",
          repository.findBySub("expired").isPresent(), is(false));
      assertThat("Expected recent deletion to be retained.",
          repository.findById(recentDeleted.id()).isPresent(), is(true));
      assertThat("Expected old active account to be retained.",
          repository.findById(oldActive.id()).isPresent(), is(true));
    }

    @Test
    void shouldFindOnlyActiveAccountsByTraineeId() {
      final AccountDetails active = template.insert(AccountDetails.builder()
          .sub("active").traineeId(TRAINEE_ID).build());
      template.insert(AccountDetails.builder()
          .sub("deleted").traineeId(TRAINEE_ID).deleted(true).build());
      template.insert(AccountDetails.builder()
          .sub("other").traineeId("other-trainee").build());

      // Legacy document without the deleted field should be treated as active.
      template.insert(AccountDetails.builder().sub("legacy").traineeId(TRAINEE_ID).build());
      template.updateFirst(Query.query(Criteria.where("sub").is("legacy")),
          new Update().unset("deleted"), AccountDetails.class);

      Set<AccountDetails> found = repository.findAllActiveByTraineeId(TRAINEE_ID);

      Set<String> subs = found.stream().map(AccountDetails::sub).collect(Collectors.toSet());
      assertThat("Unexpected active accounts.", subs, containsInAnyOrder("active", "legacy"));
      assertThat("Unexpected active account deleted flag.",
          found.stream().filter(a -> a.id().equals(active.id())).findFirst().orElseThrow()
              .deleted(), is(false));
    }

    /**
     * Insert a soft deleted account for the test sub, last modified in the past.
     *
     * @return The stored deleted account.
     */
    private AccountDetails insertDeletedAccount() {
      template.insert(AccountDetails.builder()
          .sub(SUB).traineeId(TRAINEE_ID).deleted(true).build());
      Instant past = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.MILLIS);
      template.updateFirst(Query.query(Criteria.where("sub").is(SUB)),
          Update.update("lastModified", past), AccountDetails.class);
      return repository.findBySub(SUB).orElseThrow();
    }

    /**
     * Insert an active account, with a different sub, holding the test email.
     *
     * @return The stored active account.
     */
    private AccountDetails insertActiveAccountWithEmail() {
      template.insert(AccountDetails.builder()
          .sub("active-sub").email(EMAIL).traineeId("active-trainee").forename("A").surname("B")
          .build());
      return repository.findBySub("active-sub").orElseThrow();
    }

    /**
     * Create MongoOperations which soft delete the test sub's account (or insert a tombstone if
     * missing), outside the transaction, immediately after the upsert's eligibility check has read
     * from the transaction snapshot.
     *
     * @return The MongoOperations simulating a concurrent deletion.
     */
    private MongoOperations softDeleteAfterEligibilityCheck() {
      MongoTemplate concurrentTemplate = spy(template);
      doAnswer(invocation -> {
        Object result = invocation.callRealMethod();
        // Run on another thread so the soft delete is not bound to the transaction.
        CompletableFuture.runAsync(() -> repository.softDeleteBySub(SUB)).join();
        return result;
      }).when(concurrentTemplate).find(any(Query.class), eq(AccountDetails.class));
      return concurrentTemplate;
    }
  }
}
