package ma.ensias.devpilot.knowledge.internal.web;

import java.io.IOException;

import ma.ensias.devpilot.knowledge.api.KnowledgeIngestionRequest;
import ma.ensias.devpilot.knowledge.api.KnowledgeIngestionResponse;
import ma.ensias.devpilot.knowledge.internal.ingestion.DocumentIngestionService;
import ma.ensias.devpilot.knowledge.internal.ingestion.IngestionCommand;
import ma.ensias.devpilot.knowledge.internal.ingestion.IngestionFailedException;
import ma.ensias.devpilot.knowledge.internal.ingestion.IngestionRejectedException;
import ma.ensias.devpilot.knowledge.internal.ingestion.IngestionResult;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/knowledge/documents")
public class KnowledgeIngestionController {

    private final DocumentIngestionService ingestionService;

    public KnowledgeIngestionController(
            DocumentIngestionService ingestionService
    ) {
        this.ingestionService = ingestionService;
    }

    @PostMapping(
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<KnowledgeIngestionResponse> ingest(
            @RequestPart("file") MultipartFile file,
            @RequestPart("metadata") KnowledgeIngestionRequest metadata
    ) throws IOException {

        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }

        if (metadata == null) {
            return ResponseEntity.badRequest().build();
        }

        IngestionCommand command = new IngestionCommand(
                file.getOriginalFilename(),
                file.getBytes(),
                metadata.title(),
                metadata.sourceUri(),
                metadata.sourceVersion(),
                metadata.technology(),
                metadata.language()
        );

        IngestionResult result = ingestionService.ingest(command);

        KnowledgeIngestionResponse response =
                new KnowledgeIngestionResponse(
                        result.jobId(),
                        result.documentId(),
                        result.status().name(),
                        result.outcome().name()
                );

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @ExceptionHandler(IngestionRejectedException.class)
    public ResponseEntity<ApiError> handleRejected(
            IngestionRejectedException exception
    ) {
        return ResponseEntity.unprocessableEntity().body(
                new ApiError(
                        exception.code(),
                        exception.getMessage()
                )
        );
    }

    @ExceptionHandler(IngestionFailedException.class)
    public ResponseEntity<ApiError> handleFailed(
            IngestionFailedException exception
    ) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiError(
                        "INGESTION_FAILED",
                        "Document ingestion failed. Job: "
                                + exception.jobId()
                ));
    }

    public record ApiError(String code, String message) {
    }
}