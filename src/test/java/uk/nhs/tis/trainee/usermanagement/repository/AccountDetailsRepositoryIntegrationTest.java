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
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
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
import java.util.UUID;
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
    void shouldReassignEmailToExistingAccountOnUpsert() {
      template.insert(AccountDetails.builder().sub(SUB).email("old@example.com").build());
      final AccountDetails owner = insertOtherAccountWithEmail();

      AccountDetailsUpsertResult result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build());

      assertThat("Unexpected upserted email.", result.account().email(), is(EMAIL));
      AccountDetails storedOwner = repository.findById(owner.id()).orElseThrow();
      assertThat("Unexpected previous owner email.", storedOwner.email(), nullValue());

      List<AccountDetails> displaced = result.displacedAccounts();
      assertThat("Unexpected displaced account count.", displaced, hasSize(1));
      assertThat("Unexpected displaced account.", displaced.get(0).id(), is(owner.id()));
      assertThat("Unexpected displaced email.", displaced.get(0).email(), nullValue());
    }

    @Test
    void shouldNotReturnDisplacedAccountsWhenEmailNotReassignedOnUpsert() {
      template.insert(AccountDetails.builder().sub(SUB).email(EMAIL).build());

      AccountDetailsUpsertResult result = repository.upsertBySub(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build());

      assertThat("Unexpected upserted email.", result.account().email(), is(EMAIL));
      assertThat("Unexpected displaced accounts.", result.displacedAccounts(), hasSize(0));
    }

    @Test
    void shouldReassignEmailToExistingAccountOnBulkUpsert() {
      template.insert(AccountDetails.builder().sub(SUB).email("old@example.com").build());
      final AccountDetails owner = insertOtherAccountWithEmail();

      BulkWriteResult result = repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub(SUB).email(EMAIL).traineeId(TRAINEE_ID)
              .build()));

      assertThat("Unexpected modified count.", result.getModifiedCount(), is(1));
      assertThat("Unexpected stored email.", repository.findBySub(SUB).orElseThrow().email(),
          is(EMAIL));
      assertThat("Unexpected previous owner email.",
          repository.findById(owner.id()).orElseThrow().email(), nullValue());
    }

    @Test
    void shouldSwapEmailsWithinBatchOnBulkUpsert() {
      template.insert(AccountDetails.builder().sub("sub-a").email("a@example.com").build());
      template.insert(AccountDetails.builder().sub("sub-b").email("b@example.com").build());

      BulkWriteResult result = repository.bulkUpsertBySub(List.of(
          AccountDetailsUpsertRequest.builder().sub("sub-a").email("b@example.com").build(),
          AccountDetailsUpsertRequest.builder().sub("sub-b").email("a@example.com").build()));

      assertThat("Unexpected modified count.", result.getModifiedCount(), is(2));
      assertThat("Unexpected email for account A.",
          repository.findBySub("sub-a").orElseThrow().email(), is("b@example.com"));
      assertThat("Unexpected email for account B.",
          repository.findBySub("sub-b").orElseThrow().email(), is("a@example.com"));
    }

    /**
     * Insert an account, with a different sub, holding the test email.
     *
     * @return The stored account.
     */
    private AccountDetails insertOtherAccountWithEmail() {
      template.insert(AccountDetails.builder()
          .sub("active-sub").email(EMAIL).traineeId("active-trainee").forename("A").surname("B")
          .build());
      return repository.findBySub("active-sub").orElseThrow();
    }
  }
}
