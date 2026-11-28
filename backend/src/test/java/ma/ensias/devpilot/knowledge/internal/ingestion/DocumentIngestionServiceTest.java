package ma.ensias.devpilot.knowledge.internal.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.util.UUID;

import ma.ensias.devpilot.knowledge.internal.application.DocumentImportOutcome;
import ma.ensias.devpilot.knowledge.internal.application.DocumentImportResult;
import ma.ensias.devpilot.knowledge.internal.application.KnowledgeDocumentService;
import ma.ensias.devpilot.knowledge.internal.config.KnowledgeIngestionProperties;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJob;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.persistence.IngestionJobRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(MockitoExtension.class)
class DocumentIngestionServiceTest {

    @Mock
    private DocumentTextExtractor extractor;

    @Mock
    private SecretMasker secretMasker;

    @Mock
    private IngestionJobRepository jobs;

    @Mock
    private KnowledgeDocumentService documents;

    @Mock
    private PlatformTransactionManager transactionManager;

    private DocumentIngestionService service;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any()))
                .thenReturn(new SimpleTransactionStatus());

        service = new DocumentIngestionService(
                extractor,
                secretMasker,
                new KnowledgeIngestionProperties(
                        10_485_760,
                        2_000_000,
                        200,
                        java.util.List.of("txt", "md", "markdown", "pdf")
                ),
                jobs,
                documents,
                transactionManager
        );
    }

    @Test
    void shouldIngestTextFileAndPersistMaskedContent() {
        byte[] bytes = "original-content".getBytes();
        IngestionCommand command = command("guide.txt", bytes);

        when(extractor.extract("guide.txt", bytes))
                .thenReturn(new ExtractedContent(
                        "password=secret123",
                        "txt"
                ));

        when(secretMasker.mask("password=secret123"))
                .thenReturn("password=[REDACTED]");

        when(documents.importDocument(
                any(),
                any(KnowledgeDocument.class),
                eq("guide.txt")
        )).thenAnswer(invocation -> {
            KnowledgeDocument document = invocation.getArgument(1);
            return new DocumentImportResult(
                    document,
                    DocumentImportOutcome.CREATED
            );
        });

        IngestionResult result = service.ingest(command);

        assertNotNull(result.jobId());
        assertNotNull(result.documentId());
        assertEquals(IngestionJobStatus.SUCCEEDED, result.status());
        assertEquals(DocumentImportOutcome.CREATED, result.outcome());

        ArgumentCaptor<KnowledgeDocument> captor =
                ArgumentCaptor.forClass(KnowledgeDocument.class);

        verify(documents).importDocument(
                eq(result.jobId()),
                captor.capture(),
                eq("guide.txt")
        );

        KnowledgeDocument persisted = captor.getValue();

        assertEquals("password=[REDACTED]", persisted.extractedText());
        assertEquals(
                persisted.extractedText().length(),
                persisted.extractedChars()
        );
        assertEquals(DocumentStatus.EXTRACTED, persisted.status());
        assertEquals(DocumentType.TEXT, persisted.docType());

        verify(jobs).start(any(IngestionJob.class));
        verify(jobs).finish(
                eq(result.jobId()),
                eq(IngestionJobStatus.SUCCEEDED),
                isNull(),
                anyString()
        );
    }

    @Test
    void shouldUseOriginalBytesForHash() {
        byte[] bytes = "raw-original-content".getBytes();

        when(extractor.extract("guide.txt", bytes))
                .thenReturn(new ExtractedContent("clean text", "txt"));
        when(secretMasker.mask("clean text"))
                .thenReturn("clean text");

        when(documents.importDocument(
                any(),
                any(KnowledgeDocument.class),
                anyString()
        )).thenAnswer(invocation -> {
            KnowledgeDocument document = invocation.getArgument(1);
            return new DocumentImportResult(
                    document,
                    DocumentImportOutcome.CREATED
            );
        });

        IngestionResult result = service.ingest(
                command("guide.txt", bytes)
        );

        ArgumentCaptor<KnowledgeDocument> captor =
                ArgumentCaptor.forClass(KnowledgeDocument.class);

        verify(documents).importDocument(
                eq(result.jobId()),
                captor.capture(),
                eq("guide.txt")
        );

        assertEquals(
                ma.ensias.devpilot.knowledge.internal.domain.ContentHasher
                        .sha256(bytes),
                captor.getValue().contentHash()
        );
    }

    @Test
    void shouldRejectEmptyExtractedTextAndFinalizeJob() {
        byte[] bytes = "content".getBytes();

        when(extractor.extract("guide.txt", bytes))
                .thenReturn(new ExtractedContent("   ", "txt"));

        assertThrows(
                IngestionRejectedException.class,
                () -> service.ingest(command("guide.txt", bytes))
        );

        verify(secretMasker, never()).mask(anyString());

        verify(documents, never()).importDocument(
                any(),
                any(),
                anyString()
        );

        verify(jobs).finish(
                any(),
                eq(IngestionJobStatus.REJECTED),
                eq("EMPTY_EXTRACTED_CONTENT"),
                anyString()
        );
    }
    @Test
    void shouldRejectFileLargerThanConfiguredLimit() {
        byte[] bytes = new byte[10_485_761];

        assertThrows(
                IngestionRejectedException.class,
                () -> service.ingest(command("large.txt", bytes))
        );

        verify(extractor, never()).extract(anyString(), any());
        verify(jobs).finish(
                any(),
                eq(IngestionJobStatus.REJECTED),
                eq("FILE_TOO_LARGE"),
                anyString()
        );
    }

    @Test
    void shouldRejectUnsupportedExtension() {
        byte[] bytes = "content".getBytes();

        assertThrows(
                IngestionRejectedException.class,
                () -> service.ingest(command("archive.zip", bytes))
        );

        verify(extractor, never()).extract(anyString(), any());
        verify(jobs).finish(
                any(),
                eq(IngestionJobStatus.REJECTED),
                eq("UNSUPPORTED_FILE_TYPE"),
                anyString()
        );
    }

    @Test
    void shouldFinalizeJobAsFailedWhenDocumentPersistenceFails() {
        byte[] bytes = "content".getBytes();

        when(extractor.extract("guide.txt", bytes))
                .thenReturn(new ExtractedContent("clean text", "txt"));
        when(secretMasker.mask("clean text"))
                .thenReturn("clean text");

        when(documents.importDocument(
                any(),
                any(KnowledgeDocument.class),
                anyString()
        )).thenThrow(new RuntimeException("database password leaked"));

        IngestionFailedException exception = assertThrows(
                IngestionFailedException.class,
                () -> service.ingest(command("guide.txt", bytes))
        );

        verify(jobs).finish(
                eq(exception.jobId()),
                eq(IngestionJobStatus.FAILED),
                eq("INGESTION_FAILED"),
                eq("Document ingestion failed")
        );
    }
    private static IngestionCommand command(
            String filename,
            byte[] content
    ) {
        return new IngestionCommand(
                filename,
                content,
                "Test document",
                null,
                null,
                "JAVA",
                "en"
        );
    }
}