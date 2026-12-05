package ma.ensias.devpilot.knowledge.internal.web;

import ma.ensias.devpilot.knowledge.api.RagAskRequest;
import ma.ensias.devpilot.knowledge.api.RagAskResponse;
import ma.ensias.devpilot.knowledge.internal.rag.RagAnswerService;
import ma.ensias.devpilot.knowledge.internal.rag.RagGenerationException;
import ma.ensias.devpilot.knowledge.internal.retrieval.HybridRetrievalException;
import ma.ensias.devpilot.knowledge.internal.retrieval.ContextBudgetExceededException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;

@Validated
@RestController
@RequestMapping("/api/knowledge")
public class RagAskController {

    private final RagAnswerService answerService;

    public RagAskController(RagAnswerService answerService) {
        this.answerService = answerService;
    }

    @PostMapping("/ask")
    public RagAskResponse ask(@Valid @RequestBody RagAskRequest request) {
        return RagAskResponse.from(answerService.answer(
                request.toQuestion()
        ));
    }

    @ExceptionHandler(RagGenerationException.class)
    public ResponseEntity<RagAskResponse> handleGenerationFailure(
            RagGenerationException exception
    ) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new RagAskResponse(
                        exception.answerId(),
                        "",
                        List.of(),
                        true,
                        "Answer generation is temporarily unavailable."
                ));
    }

    @ExceptionHandler(HybridRetrievalException.class)
    public ResponseEntity<RagAskResponse> handleRetrievalFailure(
            HybridRetrievalException exception
    ) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new RagAskResponse(
                        UUID.randomUUID(),
                        "",
                        List.of(),
                        true,
                        "Knowledge retrieval is temporarily unavailable."
                ));
    }

    @ExceptionHandler(ContextBudgetExceededException.class)
    public ResponseEntity<RagAskResponse> handleContextBudgetExceeded(
            ContextBudgetExceededException exception
    ) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new RagAskResponse(
                        UUID.randomUUID(),
                        "",
                        List.of(),
                        true,
                        "Retrieved evidence exceeds the configured context limit."
                ));
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<ApiError> handleInvalidRequest(Exception exception) {
        return ResponseEntity.badRequest().body(
                new ApiError("INVALID_REQUEST", "Invalid knowledge ask request.")
        );
    }

    public record ApiError(String code, String message) {
    }
}
