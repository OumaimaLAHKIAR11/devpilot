package ma.ensias.devpilot.knowledge.internal.retrieval;

import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import ma.ensias.devpilot.knowledge.internal.persistence.ChunkSearchHit;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeChunkRepository;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

@Service
public class KnowledgeRetrievalService {

    private final TextEmbedder embedder;
    private final KnowledgeChunkRepository chunks;

    public KnowledgeRetrievalService(
            TextEmbedder embedder,
            KnowledgeChunkRepository chunks
    ) {
        this.embedder = Objects.requireNonNull(embedder);
        this.chunks = Objects.requireNonNull(chunks);
    }

    public List<ChunkSearchHit> search(
            String question,
            int limit,
            String technology
    ) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question is required");
        }

        if (limit < 1 || limit > 50) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and 50"
            );
        }

        float[] vector = embedQuery(question);

        if (vector.length != embedder.dimension()) {
            throw new KnowledgeRetrievalException(
                    "Query embedding is invalid"
            );
        }

        String filter = technology == null || technology.isBlank()
                ? null
                : technology;

        return chunks.search(vector, limit, filter);
    }

    private float[] embedQuery(String question) {
        try {
            float[] vector = embedder.embed(question);

            if (vector == null || vector.length == 0) {
                throw new KnowledgeRetrievalException(
                        "Query embedding is invalid"
                );
            }

            return vector;
        } catch (KnowledgeRetrievalException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new KnowledgeRetrievalException(
                    "Query embedding failed",
                    exception
            );
        }
    }
}
