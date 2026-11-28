
package ma.ensias.devpilot.knowledge;

import ma.ensias.devpilot.ai.LlmService;
import ma.ensias.devpilot.knowledge.internal.application.DocumentImportOutcome;
import ma.ensias.devpilot.knowledge.internal.application.DocumentImportResult;
import ma.ensias.devpilot.knowledge.internal.application.KnowledgeDocumentService;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJob;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.embedding.FakeTextEmbedder;
import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import ma.ensias.devpilot.knowledge.internal.persistence.IngestionJobRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
@Import(KnowledgeRepositoriesIT.FakeEmbeddingConfiguration.class)
class KnowledgeRepositoriesIT {

    @MockitoBean
    LlmService llmService;

    @Container
    static PostgreSQLContainer pg = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", pg::getJdbcUrl);
        registry.add("spring.datasource.username", pg::getUsername);
        registry.add("spring.datasource.password", pg::getPassword);
    }

    @Autowired
    KnowledgeDocumentRepository documentRepository;

    @Autowired
    IngestionJobRepository jobRepository;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    KnowledgeDocumentService knowledgeDocumentService;

    @Autowired
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void cleanDatabase() {
        jdbc.sql("DELETE FROM document_chunk").update();
        jdbc.sql("DELETE FROM knowledge_ingestion_job").update();
        jdbc.sql("DELETE FROM knowledge_document").update();
    }

    // ---------------------------------------------------------
    // KNOWLEDGE DOCUMENT REPOSITORY
    // ---------------------------------------------------------

    @Test
    void shouldInsertAndFindDocumentById() {

        KnowledgeDocument document = newDocument(
                UUID.randomUUID(),
                "guide.md",
                hash('a'),
                true,
                null
        );

        documentRepository.insert(document);

        var result = documentRepository.findById(document.id());

        assertThat(result).isPresent();
        assertThat(result.get().id()).isEqualTo(document.id());
        assertThat(result.get().title()).isEqualTo("Test document");
        assertThat(result.get().originalFilename()).isEqualTo("guide.md");
        assertThat(result.get().contentHash()).isEqualTo(hash('a'));
        assertThat(result.get().status()).isEqualTo(DocumentStatus.EXTRACTED);
        assertThat(result.get().active()).isTrue();
    }

    @Test
    void shouldFindActiveDocumentByHash() {

        KnowledgeDocument document = newDocument(
                UUID.randomUUID(),
                "guide.md",
                hash('b'),
                true,
                null
        );

        documentRepository.insert(document);

        var result = documentRepository.findActiveByHash(hash('b'));

        assertThat(result).isPresent();
        assertThat(result.get().id()).isEqualTo(document.id());
    }

    @Test
    void shouldFindActiveDocumentByCaseInsensitiveFilename() {

        KnowledgeDocument document = newDocument(
                UUID.randomUUID(),
                "Guide.MD",
                hash('c'),
                true,
                null
        );

        documentRepository.insert(document);

        var result =
                documentRepository.findActiveByFilename("guide.md");

        assertThat(result).isPresent();
        assertThat(result.get().id()).isEqualTo(document.id());
    }

    @Test
    void shouldNotFindInactiveDocumentByHashOrFilename() {

        KnowledgeDocument document = newDocument(
                UUID.randomUUID(),
                "guide.md",
                hash('d'),
                false,
                null
        );

        documentRepository.insert(document);

        assertThat(documentRepository.findActiveByHash(hash('d')))
                .isEmpty();

        assertThat(documentRepository.findActiveByFilename("guide.md"))
                .isEmpty();

        assertThat(documentRepository.findById(document.id()))
                .isPresent();
    }

    @Test
    void shouldDeactivateAnActiveDocument() {

        KnowledgeDocument document = newDocument(
                UUID.randomUUID(),
                "guide.md",
                hash('e'),
                true,
                null
        );

        documentRepository.insert(document);

        documentRepository.deactivate(document.id());

        assertThat(documentRepository.findActiveByHash(hash('e')))
                .isEmpty();

        assertThat(documentRepository.findById(document.id()))
                .isPresent()
                .get()
                .extracting(KnowledgeDocument::active)
                .isEqualTo(false);
    }

    @Test
    void shouldRejectTwoActiveDocumentsWithSameHash() {

        KnowledgeDocument first = newDocument(
                UUID.randomUUID(),
                "first.md",
                hash('f'),
                true,
                null
        );

        KnowledgeDocument second = newDocument(
                UUID.randomUUID(),
                "second.md",
                hash('f'),
                true,
                null
        );

        documentRepository.insert(first);

        assertThatThrownBy(() -> documentRepository.insert(second))
                .isInstanceOf(
                        org.springframework.dao.DataAccessException.class
                );
    }

    @Test
    void shouldAcquireFilenameAdvisoryLock() {

        TransactionTemplate template =
                new TransactionTemplate(transactionManager);

        template.executeWithoutResult(status ->
                documentRepository.lockFilename("guide.md")
        );
    }

    // ---------------------------------------------------------
    // INGESTION JOB REPOSITORY
    // ---------------------------------------------------------

    @Test
    void shouldStartAndFindAnIngestionJob() {

        UUID jobId = UUID.randomUUID();

        IngestionJob job = new IngestionJob(
                jobId,
                null,
                "guide.md",
                IngestionJobStatus.RUNNING,
                null,
                null,
                now(),
                null
        );

        jobRepository.start(job);

        var result = jobRepository.findById(jobId);

        assertThat(result).isPresent();
        assertThat(result.get().id()).isEqualTo(jobId);
        assertThat(result.get().filename()).isEqualTo("guide.md");
        assertThat(result.get().status())
                .isEqualTo(IngestionJobStatus.RUNNING);
        assertThat(result.get().finishedAt()).isNull();
    }

    @Test
    void shouldAttachDocumentToRunningJob() {

        KnowledgeDocument document = newDocument(
                UUID.randomUUID(),
                "guide.md",
                hash('1'),
                true,
                null
        );

        documentRepository.insert(document);

        UUID jobId = UUID.randomUUID();

        jobRepository.start(new IngestionJob(
                jobId,
                null,
                "guide.md",
                IngestionJobStatus.RUNNING,
                null,
                null,
                now(),
                null
        ));

        jobRepository.attachDocument(jobId, document.id());

        var result = jobRepository.findById(jobId);

        assertThat(result).isPresent();
        assertThat(result.get().documentId()).isEqualTo(document.id());
    }

    @Test
    void shouldFinishRunningJobSuccessfully() {

        UUID jobId = UUID.randomUUID();

        jobRepository.start(new IngestionJob(
                jobId,
                null,
                "guide.md",
                IngestionJobStatus.RUNNING,
                null,
                null,
                now(),
                null
        ));

        jobRepository.finish(
                jobId,
                IngestionJobStatus.SUCCEEDED,
                null,
                "Document processed successfully"
        );

        var result = jobRepository.findById(jobId);

        assertThat(result).isPresent();
        assertThat(result.get().status())
                .isEqualTo(IngestionJobStatus.SUCCEEDED);
        assertThat(result.get().finishedAt()).isNotNull();
        assertThat(result.get().errorCode()).isNull();
    }

    @Test
    void shouldRejectFinishingTheSameJobTwice() {

        UUID jobId = UUID.randomUUID();

        jobRepository.start(new IngestionJob(
                jobId,
                null,
                "guide.md",
                IngestionJobStatus.RUNNING,
                null,
                null,
                now(),
                null
        ));

        jobRepository.finish(
                jobId,
                IngestionJobStatus.SUCCEEDED,
                null,
                null
        );

        assertThatThrownBy(() ->
                jobRepository.finish(
                        jobId,
                        IngestionJobStatus.FAILED,
                        "PROCESSING_ERROR",
                        "Processing failed"
                )
        ).isInstanceOf(
                org.springframework.dao.DataAccessException.class
        );
    }

    // ---------------------------------------------------------
    // KNOWLEDGE DOCUMENT SERVICE - IDEMPOTENCE
    // ---------------------------------------------------------

    @Test
    void shouldReturnDuplicateWhenSameHashAndSameFilename() {

        String filename = "guide-java.md";
        String contentHash = hash('a');

        KnowledgeDocument existing = newDocument(
                UUID.randomUUID(),
                filename,
                contentHash,
                true,
                null
        );

        documentRepository.insert(existing);

        UUID jobId = createRunningJob(filename);

        DocumentImportResult result =
                knowledgeDocumentService.importDocument(
                        jobId,
                        newDocument(
                                UUID.randomUUID(),
                                filename,
                                contentHash,
                                true,
                                null
                        ),
                        filename
                );

        assertThat(result.outcome())
                .isEqualTo(DocumentImportOutcome.DUPLICATE);

        assertThat(result.document().id())
                .isEqualTo(existing.id());

        assertThat(documentRepository.findActiveByHash(contentHash))
                .isPresent();

        assertThat(jobRepository.findById(jobId))
                .get()
                .extracting(IngestionJob::documentId)
                .isEqualTo(existing.id());
    }

    @Test
    void shouldReturnDuplicateWhenSameHashAndDifferentFilename() {

        String contentHash = hash('b');

        KnowledgeDocument existing = newDocument(
                UUID.randomUUID(),
                "guide-java.md",
                contentHash,
                true,
                null
        );

        documentRepository.insert(existing);

        String newFilename = "java-reference.md";
        UUID jobId = createRunningJob(newFilename);

        DocumentImportResult result =
                knowledgeDocumentService.importDocument(
                        jobId,
                        newDocument(
                                UUID.randomUUID(),
                                newFilename,
                                contentHash,
                                true,
                                null
                        ),
                        newFilename
                );

        assertThat(result.outcome())
                .isEqualTo(DocumentImportOutcome.DUPLICATE);

        assertThat(result.document().id())
                .isEqualTo(existing.id());

        assertThat(documentRepository.findActiveByFilename("guide-java.md"))
                .isPresent();

        assertThat(documentRepository.findActiveByFilename(newFilename))
                .isEmpty();
    }

    // ---------------------------------------------------------
    // KNOWLEDGE DOCUMENT SERVICE - VERSIONING
    // ---------------------------------------------------------

    @Test
    void shouldCreateNewVersionWhenSameFilenameAndDifferentHash() {

        String filename = "guide-java.md";

        KnowledgeDocument previous = newDocument(
                UUID.randomUUID(),
                filename,
                hash('c'),
                true,
                null
        );

        documentRepository.insert(previous);

        UUID jobId = createRunningJob(filename);

        DocumentImportResult result =
                knowledgeDocumentService.importDocument(
                        jobId,
                        newDocument(
                                UUID.randomUUID(),
                                filename,
                                hash('d'),
                                true,
                                null
                        ),
                        filename
                );

        assertThat(result.outcome())
                .isEqualTo(DocumentImportOutcome.VERSIONED);

        assertThat(result.document().supersedesId())
                .isEqualTo(previous.id());

        assertThat(result.document().active()).isTrue();

        KnowledgeDocument oldDocument =
                documentRepository.findById(previous.id())
                        .orElseThrow();

        assertThat(oldDocument.active()).isFalse();

        assertThat(documentRepository.findActiveByFilename(filename))
                .get()
                .extracting(KnowledgeDocument::id)
                .isEqualTo(result.document().id());
    }

    @Test
    void shouldCreateDocumentWhenPreviousDocumentWithSameHashIsInactive() {

        String filename = "guide-java.md";
        String contentHash = hash('e');

        KnowledgeDocument previous = newDocument(
                UUID.randomUUID(),
                filename,
                contentHash,
                true,
                null
        );

        documentRepository.insert(previous);
        documentRepository.deactivate(previous.id());

        UUID jobId = createRunningJob(filename);

        DocumentImportResult result =
                knowledgeDocumentService.importDocument(
                        jobId,
                        newDocument(
                                UUID.randomUUID(),
                                filename,
                                contentHash,
                                true,
                                null
                        ),
                        filename
                );

        assertThat(result.outcome())
                .isEqualTo(DocumentImportOutcome.CREATED);

        assertThat(result.document().id())
                .isNotEqualTo(previous.id());

        assertThat(result.document().active()).isTrue();

        assertThat(documentRepository.findActiveByHash(contentHash))
                .get()
                .extracting(KnowledgeDocument::id)
                .isEqualTo(result.document().id());
    }

    // ---------------------------------------------------------
    // KNOWLEDGE DOCUMENT SERVICE - TRANSACTION / ROLLBACK
    // ---------------------------------------------------------

    @Test
    void shouldRollbackDeactivationWhenNewDocumentInsertionFails() {

        String filename = "guide-java.md";

        KnowledgeDocument previous = newDocument(
                UUID.randomUUID(),
                filename,
                hash('f'),
                true,
                null
        );

        documentRepository.insert(previous);

        UUID conflictingId = UUID.randomUUID();

        KnowledgeDocument conflicting = newDocument(
                conflictingId,
                "another-file.md",
                hash('1'),
                true,
                null
        );

        documentRepository.insert(conflicting);

        UUID jobId = createRunningJob(filename);

        KnowledgeDocument candidate = newDocument(
                conflictingId,
                filename,
                hash('2'),
                true,
                null
        );

        assertThatThrownBy(() ->
                knowledgeDocumentService.importDocument(
                        jobId,
                        candidate,
                        filename
                )
        ).isInstanceOf(RuntimeException.class);

        KnowledgeDocument reloadedPrevious =
                documentRepository.findById(previous.id())
                        .orElseThrow();

        assertThat(reloadedPrevious.active()).isTrue();

        IngestionJob reloadedJob =
                jobRepository.findById(jobId)
                        .orElseThrow();

        assertThat(reloadedJob.documentId()).isNull();
    }

    // ---------------------------------------------------------
    // KNOWLEDGE DOCUMENT SERVICE - CONCURRENCY
    // ---------------------------------------------------------

    @Test
    void shouldKeepOnlyOneActiveDocumentForConcurrentImportsWithSameHash()
            throws Exception {

        String filename = "concurrent-guide.md";
        String contentHash = hash('3');

        UUID firstJobId = createRunningJob(filename);
        UUID secondJobId = createRunningJob(filename);

        KnowledgeDocument firstCandidate = newDocument(
                UUID.randomUUID(),
                filename,
                contentHash,
                true,
                null
        );

        KnowledgeDocument secondCandidate = newDocument(
                UUID.randomUUID(),
                filename,
                contentHash,
                true,
                null
        );

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor =
                     Executors.newFixedThreadPool(2)) {

            Future<DocumentImportResult> firstFuture =
                    executor.submit(() -> {

                        ready.countDown();

                        if (!start.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Start timeout");
                        }

                        return knowledgeDocumentService.importDocument(
                                firstJobId,
                                firstCandidate,
                                filename
                        );
                    });

            Future<DocumentImportResult> secondFuture =
                    executor.submit(() -> {

                        ready.countDown();

                        if (!start.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Start timeout");
                        }

                        return knowledgeDocumentService.importDocument(
                                secondJobId,
                                secondCandidate,
                                filename
                        );
                    });

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();

            start.countDown();

            DocumentImportResult firstResult =
                    firstFuture.get(30, TimeUnit.SECONDS);

            DocumentImportResult secondResult =
                    secondFuture.get(30, TimeUnit.SECONDS);

            assertThat(firstResult.document().id())
                    .isEqualTo(secondResult.document().id());

            assertThat(List.of(
                    firstResult.outcome(),
                    secondResult.outcome()
            )).contains(
                    DocumentImportOutcome.CREATED,
                    DocumentImportOutcome.DUPLICATE
            );
        }

        Long activeCount = jdbc.sql("""
                SELECT COUNT(*)
                FROM knowledge_document
                WHERE content_hash = :hash
                  AND active = TRUE
                """)
                .param("hash", contentHash)
                .query(Long.class)
                .single();

        assertThat(activeCount).isEqualTo(1);

        UUID firstAttachedDocument =
                jobRepository.findById(firstJobId)
                        .orElseThrow()
                        .documentId();

        UUID secondAttachedDocument =
                jobRepository.findById(secondJobId)
                        .orElseThrow()
                        .documentId();

        assertThat(firstAttachedDocument)
                .isEqualTo(secondAttachedDocument);
    }

    // ---------------------------------------------------------
    // HELPERS
    // ---------------------------------------------------------

    private UUID createRunningJob(String filename) {

        UUID jobId = UUID.randomUUID();

        IngestionJob job = new IngestionJob(
                jobId,
                null,
                filename,
                IngestionJobStatus.RUNNING,
                null,
                null,
                now(),
                null
        );

        jobRepository.start(job);

        return jobId;
    }

    private KnowledgeDocument newDocument(
            UUID id,
            String filename,
            String contentHash,
            boolean active,
            UUID supersedesId
    ) {

        String extractedText = "Extracted content";

        return new KnowledgeDocument(
                id,
                "Test document",
                null,
                null,
                "JAVA",
                DocumentType.MARKDOWN,
                "en",
                filename,
                contentHash,
                100L,
                extractedText,
                extractedText.length(),
                DocumentStatus.EXTRACTED,
                active,
                supersedesId,
                now(),
                now()
        );
    }

    private static String hash(char character) {
        return String.valueOf(character).repeat(64);
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    // ---------------------------------------------------------
    // TEST CONFIGURATION
    // ---------------------------------------------------------

    @TestConfiguration
    static class FakeEmbeddingConfiguration {

        @Bean
        TextEmbedder textEmbedder() {
            return new FakeTextEmbedder();
        }
    }
}
