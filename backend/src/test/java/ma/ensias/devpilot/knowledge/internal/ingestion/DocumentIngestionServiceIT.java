
package ma.ensias.devpilot.knowledge.internal.ingestion;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import ma.ensias.devpilot.ai.LlmService;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;
import ma.ensias.devpilot.knowledge.internal.persistence.IngestionJobRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
@ActiveProfiles("test")
class DocumentIngestionServiceIT {

    @Autowired
    private DocumentIngestionService ingestionService;

    @Autowired
    private IngestionJobRepository jobs;

    @Autowired
    private KnowledgeDocumentRepository documents;

    @Autowired
    private JdbcClient jdbc;

    /**
     * Empêche le chargement d'un véritable ChatModel
     * dans le contexte Spring du test.
     */
    @MockitoBean
    private LlmService llmService;

    @MockitoBean
    private ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder
            textEmbedder;

    @Test
    void shouldPersistDocumentAndFinalizeJob() {
        String uniqueName = "lot5-" + UUID.randomUUID() + ".txt";

        IngestionCommand command = new IngestionCommand(
                uniqueName,
                "Spring Boot uses dependency injection."
                        .getBytes(StandardCharsets.UTF_8),
                "Spring Boot test document",
                null,
                "1.0",
                "JAVA",
                "en"
        );

        IngestionResult result = ingestionService.ingest(command);

        assertNotNull(result.jobId());
        assertNotNull(result.documentId());

        assertEquals(
                IngestionJobStatus.SUCCEEDED,
                result.status()
        );

        var persisted = documents.findById(result.documentId());

        assertTrue(persisted.isPresent());

        assertEquals(
                "Spring Boot uses dependency injection.",
                persisted.get().extractedText()
        );

        var job = jobs.findById(result.jobId());

        assertTrue(job.isPresent());

        assertEquals(
                IngestionJobStatus.SUCCEEDED,
                job.get().status()
        );

        assertEquals(
                result.documentId(),
                job.get().documentId()
        );
    }

    @Test
    void shouldRejectUnsupportedFileAndKeepJobTraceable() {
        String uniqueName = "lot5-" + UUID.randomUUID() + ".zip";

        IngestionCommand command = new IngestionCommand(
                uniqueName,
                "not a supported file".getBytes(StandardCharsets.UTF_8),
                "Unsupported document",
                null,
                null,
                "JAVA",
                "en"
        );

        IngestionRejectedException exception = assertThrows(
                IngestionRejectedException.class,
                () -> ingestionService.ingest(command)
        );

        assertEquals(
                "UNSUPPORTED_FILE_TYPE",
                exception.code()
        );

        /*
         * Le nom est unique pour ce test.
         * On récupère directement l'identifiant du job créé.
         */
        UUID jobId = jdbc.sql("""
                SELECT id
                FROM knowledge_ingestion_job
                WHERE filename = :filename
                ORDER BY started_at DESC
                LIMIT 1
                """)
                .param("filename", uniqueName)
                .query(UUID.class)
                .single();

        var job = jobs.findById(jobId);

        assertTrue(job.isPresent());

        assertEquals(
                IngestionJobStatus.REJECTED,
                job.get().status()
        );

        assertNull(job.get().documentId());

        assertEquals(
                "UNSUPPORTED_FILE_TYPE",
                job.get().errorCode()
        );
    }
}
