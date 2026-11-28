package ma.ensias.devpilot.knowledge.internal.domain;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeDocumentTest {

    private static final String HASH = "a".repeat(64);

    private KnowledgeDocument validDocument() {
        OffsetDateTime now = OffsetDateTime.now();

        return new KnowledgeDocument(
                UUID.randomUUID(),
                "Spring Boot Guide",
                null,
                "1.0",
                "SPRING",
                DocumentType.MARKDOWN,
                "fr",
                "guide.md",
                HASH,
                1024,
                "Extracted content",
                17,
                DocumentStatus.EXTRACTED,
                true,
                null,
                now,
                now
        );
    }

    @Test
    void shouldCreateValidDocument() {
        KnowledgeDocument document = validDocument();

        assertNotNull(document.id());
        assertEquals("Spring Boot Guide", document.title());
        assertEquals(DocumentType.MARKDOWN, document.docType());
        assertEquals(17, document.extractedChars());
    }

    @Test
    void shouldRejectNullId() {
        KnowledgeDocument document = validDocument();

        assertThrows(
                NullPointerException.class,
                () -> new KnowledgeDocument(
                        null,
                        document.title(),
                        document.sourceUri(),
                        document.docVersion(),
                        document.technology(),
                        document.docType(),
                        document.language(),
                        document.originalFilename(),
                        document.contentHash(),
                        document.sizeBytes(),
                        document.extractedText(),
                        document.extractedChars(),
                        document.status(),
                        document.active(),
                        document.supersedesId(),
                        document.createdAt(),
                        document.updatedAt()
                )
        );
    }

    @Test
    void shouldRejectInvalidHash() {
        KnowledgeDocument document = validDocument();

        assertThrows(
                IllegalArgumentException.class,
                () -> new KnowledgeDocument(
                        document.id(),
                        document.title(),
                        document.sourceUri(),
                        document.docVersion(),
                        document.technology(),
                        document.docType(),
                        document.language(),
                        document.originalFilename(),
                        "invalid-hash",
                        document.sizeBytes(),
                        document.extractedText(),
                        document.extractedChars(),
                        document.status(),
                        document.active(),
                        document.supersedesId(),
                        document.createdAt(),
                        document.updatedAt()
                )
        );
    }

    @Test
    void shouldRejectInconsistentExtractedCharacterCount() {
        KnowledgeDocument document = validDocument();

        assertThrows(
                IllegalArgumentException.class,
                () -> new KnowledgeDocument(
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
                        document.extractedText(),
                        999,
                        document.status(),
                        document.active(),
                        document.supersedesId(),
                        document.createdAt(),
                        document.updatedAt()
                )
        );
    }

    @Test
    void shouldRejectSelfSupersedingDocument() {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();

        assertThrows(
                IllegalArgumentException.class,
                () -> new KnowledgeDocument(
                        id,
                        "Guide",
                        null,
                        null,
                        "JAVA",
                        DocumentType.TEXT,
                        null,
                        "guide.txt",
                        HASH,
                        100,
                        null,
                        0,
                        DocumentStatus.RECEIVED,
                        true,
                        id,
                        now,
                        now
                )
        );
    }

    @Test
    void shouldRejectNonPositiveFileSize() {
        KnowledgeDocument document = validDocument();

        assertThrows(
                IllegalArgumentException.class,
                () -> new KnowledgeDocument(
                        document.id(),
                        document.title(),
                        document.sourceUri(),
                        document.docVersion(),
                        document.technology(),
                        document.docType(),
                        document.language(),
                        document.originalFilename(),
                        document.contentHash(),
                        0,
                        document.extractedText(),
                        document.extractedChars(),
                        document.status(),
                        document.active(),
                        document.supersedesId(),
                        document.createdAt(),
                        document.updatedAt()
                )
        );
    }
}