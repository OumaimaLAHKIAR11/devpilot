package ma.ensias.devpilot.knowledge.internal.web;

import ma.ensias.devpilot.config.SecurityConfig;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingFailedException;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingRejectedException;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingResult;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingService;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.security.test.context.support.WithMockUser;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

@WebMvcTest(KnowledgeDocumentLifecycleController.class)
@Import(SecurityConfig.class)
class KnowledgeDocumentLifecycleControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    DocumentIndexingService indexing;

    @MockitoBean
    KnowledgeDocumentRepository documents;

    @Test
    @WithMockUser
    void indexesDocumentAndReturnsCountsAndIdempotenceFlag() throws Exception {
        UUID documentId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        when(indexing.index(documentId)).thenReturn(
                new DocumentIndexingResult(documentId, 3, false, jobId)
        );

        mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/knowledge/documents/{id}/index",
                        documentId
                ))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.documentId")
                        .value(documentId.toString()))
                .andExpect(MockMvcResultMatchers.jsonPath("$.status")
                        .value("INDEXED"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.chunkCount")
                        .value(3))
                .andExpect(MockMvcResultMatchers.jsonPath("$.alreadyIndexed")
                        .value(false))
                .andExpect(MockMvcResultMatchers.jsonPath("$.jobId")
                        .value(jobId.toString()));
        verify(indexing).index(documentId);
    }

    @Test
    void deniesUnauthenticatedIndexAndStatusRequests() throws Exception {
        UUID documentId = UUID.randomUUID();
        mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/knowledge/documents/{id}/index",
                        documentId
                ))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
        mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/knowledge/documents/{id}",
                        documentId
                ))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void returnsNotFoundForUnknownDocument() throws Exception {
        UUID documentId = UUID.randomUUID();
        doThrow(new DocumentIndexingRejectedException(
                "DOCUMENT_NOT_FOUND",
                "Document not found"
        )).when(indexing).index(documentId);

        mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/knowledge/documents/{id}/index",
                        documentId
                ))
                .andExpect(MockMvcResultMatchers.status().isNotFound())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code")
                        .value("DOCUMENT_NOT_FOUND"));
    }

    @Test
    @WithMockUser
    void reportsConflictingAndFailedIndexingWithoutLeakingProviderDetails()
            throws Exception {
        UUID inProgress = UUID.randomUUID();
        doThrow(new DocumentIndexingRejectedException(
                "INDEXING_IN_PROGRESS",
                "Document indexing is already in progress"
        )).when(indexing).index(inProgress);
        mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/knowledge/documents/{id}/index",
                        inProgress
                ))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code")
                        .value("INDEXING_IN_PROGRESS"));

        UUID failed = UUID.randomUUID();
        doThrow(new DocumentIndexingFailedException(
                failed,
                UUID.randomUUID(),
                new IllegalStateException("private provider response")
        )).when(indexing).index(failed);
        mockMvc.perform(MockMvcRequestBuilders.post(
                        "/api/knowledge/documents/{id}/index",
                        failed
                ))
                .andExpect(MockMvcResultMatchers.status().isServiceUnavailable())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code")
                        .value("INDEXING_FAILED"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.message")
                        .value(org.hamcrest.Matchers.not(
                                org.hamcrest.Matchers.containsString(
                                        "private provider response"
                                )
                        )));
    }

    @Test
    @WithMockUser
    void returnsDocumentLifecycleStatusWithoutExtractedContent()
            throws Exception {
        UUID documentId = UUID.randomUUID();
        when(documents.findById(documentId)).thenReturn(Optional.of(
                document(documentId, DocumentStatus.INDEXING_FAILED)
        ));

        mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/knowledge/documents/{id}",
                        documentId
                ))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.documentId")
                        .value(documentId.toString()))
                .andExpect(MockMvcResultMatchers.jsonPath("$.status")
                        .value("INDEXING_FAILED"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.extractedText")
                        .doesNotExist());
    }

    @Test
    @WithMockUser
    void returnsNotFoundWhenStatusDocumentDoesNotExist() throws Exception {
        UUID documentId = UUID.randomUUID();
        when(documents.findById(documentId)).thenReturn(Optional.empty());
        mockMvc.perform(MockMvcRequestBuilders.get(
                        "/api/knowledge/documents/{id}",
                        documentId
                ))
                .andExpect(MockMvcResultMatchers.status().isNotFound());
    }

    private KnowledgeDocument document(
            UUID id,
            DocumentStatus status
    ) {
        OffsetDateTime now = OffsetDateTime.now();
        return new KnowledgeDocument(
                id,
                "Lifecycle test guide",
                "https://example.test/guide",
                "1",
                "JAVA",
                DocumentType.MARKDOWN,
                "en",
                "guide.md",
                "a".repeat(64),
                100,
                "private extracted content",
                "private extracted content".length(),
                status,
                true,
                null,
                now,
                now
        );
    }
}
