
package ma.ensias.devpilot.knowledge.internal.embedding;

import ma.ensias.devpilot.knowledge.internal.chunking.ChunkDraft;
import ma.ensias.devpilot.knowledge.internal.chunking.DocumentChunker;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DocumentChunkEmbeddingServiceTest {

    @Mock
    private DocumentChunker chunker;

    @Mock
    private TextEmbedder embedder;

    private DocumentChunkEmbeddingService service;

    private KnowledgeDocument document;

    @BeforeEach
    void setUp() {
        service = new DocumentChunkEmbeddingService(
                chunker,
                embedder
        );

        OffsetDateTime now = OffsetDateTime.now();

        String extractedText = "Masked document content";

        document = new KnowledgeDocument(
                UUID.randomUUID(),
                "Maven troubleshooting",
                "https://example.com/maven-guide",
                "1.0",
                "MAVEN",
                DocumentType.MARKDOWN,
                "en",
                "maven.md",
                "a".repeat(64),
                100,
                extractedText,
                extractedText.length(),
                DocumentStatus.EXTRACTED,
                true,
                null,
                now,
                now
        );
    }

    @Test
    void shouldGenerateEmbeddingsForValidDocument() {
        List<ChunkDraft> drafts = List.of(
                new ChunkDraft(0, "Masked document", 0, 15),
                new ChunkDraft(1, "content", 16, 23)
        );

        when(chunker.split(document.extractedText()))
                .thenReturn(drafts);

        when(embedder.dimension()).thenReturn(1536);
        when(embedder.modelId()).thenReturn("fake-embedding");

        when(embedder.embedAll(List.of(
                "Masked document",
                "content"
        ))).thenReturn(List.of(
                vector(1536),
                vector(1536)
        ));

        var result = service.prepare(document);

        assertEquals(2, result.size());
        assertEquals(document.id(), result.get(0).chunk().documentId());
        assertEquals("Maven troubleshooting",
                result.get(0).chunk().metadata().get("title"));
        assertEquals(1536, result.get(0).embeddingDimension());
        assertEquals("fake-embedding", result.get(0).embeddingModel());

        verify(embedder).embedAll(List.of(
                "Masked document",
                "content"
        ));
    }

    @Test
    void shouldRejectInactiveDocument() {
        KnowledgeDocument inactive = copyDocument(
                DocumentStatus.EXTRACTED,
                false,
                document.extractedText()
        );

        assertThrows(
                IllegalStateException.class,
                () -> service.prepare(inactive)
        );

        verifyNoInteractions(chunker, embedder);
    }

    @Test
    void shouldRejectDocumentNotInExtractedStatus() {
        KnowledgeDocument received = copyDocument(
                DocumentStatus.RECEIVED,
                true,
                document.extractedText()
        );

        assertThrows(
                IllegalStateException.class,
                () -> service.prepare(received)
        );

        verifyNoInteractions(chunker, embedder);
    }

    @Test
    void shouldRejectEmptyExtractedText() {
        KnowledgeDocument empty = copyDocument(
                DocumentStatus.EXTRACTED,
                true,
                ""
        );

        assertThrows(
                IllegalStateException.class,
                () -> service.prepare(empty)
        );

        verifyNoInteractions(chunker, embedder);
    }

    @Test
    void shouldRejectWrongEmbeddingDimension() {
        when(chunker.split(document.extractedText()))
                .thenReturn(List.of(
                        new ChunkDraft(0, "chunk", 0, 5)
                ));

        when(embedder.dimension()).thenReturn(1536);
        when(embedder.modelId()).thenReturn("fake-embedding");

        when(embedder.embedAll(List.of("chunk")))
                .thenReturn(List.of(vector(3)));

        assertThrows(
                IllegalStateException.class,
                () -> service.prepare(document)
        );
    }

    @Test
    void shouldRejectNonFiniteEmbeddingValues() {
        float[] invalid = vector(1536);
        invalid[10] = Float.NaN;

        when(chunker.split(document.extractedText()))
                .thenReturn(List.of(
                        new ChunkDraft(0, "chunk", 0, 5)
                ));

        when(embedder.dimension()).thenReturn(1536);
        when(embedder.modelId()).thenReturn("fake-embedding");

        when(embedder.embedAll(List.of("chunk")))
                .thenReturn(List.of(invalid));

        assertThrows(
                IllegalStateException.class,
                () -> service.prepare(document)
        );
    }

    @Test
    void shouldRejectIncorrectNumberOfEmbeddings() {
        when(chunker.split(document.extractedText()))
                .thenReturn(List.of(
                        new ChunkDraft(0, "chunk one", 0, 9),
                        new ChunkDraft(1, "chunk two", 10, 19)
                ));

        when(embedder.dimension()).thenReturn(1536);
        when(embedder.modelId()).thenReturn("fake-embedding");

        when(embedder.embedAll(List.of(
                "chunk one",
                "chunk two"
        ))).thenReturn(List.of(vector(1536)));

        assertThrows(
                IllegalStateException.class,
                () -> service.prepare(document)
        );
    }

    private float[] vector(int dimension) {
        float[] vector = new float[dimension];
        vector[0] = 1.0f;
        return vector;
    }

    private KnowledgeDocument copyDocument(
            DocumentStatus status,
            boolean active,
            String text
    ) {
        return new KnowledgeDocument(
                document.id(),
                document.title(),
                document.sourceUri(),
                document.docVersion(),
                document.technology(),
                document.docType(),
                document.language(),
                document.originalFilename(),
                document.contentHash(),
                document.sizeBytes(),
                text,
                text.length(),
                status,
                active,
                document.supersedesId(),
                document.createdAt(),
                document.updatedAt()
        );
    }
}
