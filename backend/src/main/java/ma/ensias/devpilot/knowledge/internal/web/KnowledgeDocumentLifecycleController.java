package ma.ensias.devpilot.knowledge.internal.web;

import ma.ensias.devpilot.knowledge.api.DocumentIndexingResponse;
import ma.ensias.devpilot.knowledge.api.KnowledgeDocumentStatusResponse;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingFailedException;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingRejectedException;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingResult;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingService;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/knowledge/documents")
public class KnowledgeDocumentLifecycleController {

    private final DocumentIndexingService indexing;
    private final KnowledgeDocumentRepository documents;

    public KnowledgeDocumentLifecycleController(
            DocumentIndexingService indexing,
            KnowledgeDocumentRepository documents
    ) {
        this.indexing = indexing;
        this.documents = documents;
    }

    @PostMapping("/{documentId}/index")
    public DocumentIndexingResponse index(
            @PathVariable UUID documentId
    ) {
        DocumentIndexingResult result = indexing.index(documentId);
        return new DocumentIndexingResponse(
                result.documentId(),
                "INDEXED",
                result.chunkCount(),
                result.alreadyIndexed(),
                result.jobId()
        );
    }

    @GetMapping("/{documentId}")
    public ResponseEntity<KnowledgeDocumentStatusResponse> getStatus(
            @PathVariable UUID documentId
    ) {
        return documents.findById(documentId)
                .map(KnowledgeDocumentStatusResponse::from)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @ExceptionHandler(DocumentIndexingRejectedException.class)
    public ResponseEntity<ApiError> handleRejected(
            DocumentIndexingRejectedException exception
    ) {
        HttpStatus status = exception.code().equals("DOCUMENT_NOT_FOUND")
                ? HttpStatus.NOT_FOUND
                : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(
                new ApiError(exception.code(), exception.getMessage())
        );
    }

    @ExceptionHandler(DocumentIndexingFailedException.class)
    public ResponseEntity<ApiError> handleFailed(
            DocumentIndexingFailedException exception
    ) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(
                new ApiError(
                        "INDEXING_FAILED",
                        "Document indexing failed. Retry indexing or inspect "
                                + "the document status.",
                        exception.documentId(),
                        exception.jobId()
                )
        );
    }

    public record ApiError(
            String code,
            String message,
            UUID documentId,
            UUID jobId
    ) {
        public ApiError(String code, String message) {
            this(code, message, null, null);
        }
    }
}
