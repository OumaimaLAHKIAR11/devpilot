package ma.ensias.devpilot.knowledge.internal.retrieval;

import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeChunkRepository;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Component
public class RepositoryVectorChunkSearch implements VectorChunkSearch {

    private static final int EXPECTED_DIMENSION = 1536;

    private final TextEmbedder embedder;
    private final KnowledgeChunkRepository chunks;

    public RepositoryVectorChunkSearch(
            TextEmbedder embedder,
            KnowledgeChunkRepository chunks
    ) {
        this.embedder = Objects.requireNonNull(embedder);
        this.chunks = Objects.requireNonNull(chunks);
    }

    @Override
    public List<RetrievalCandidate> search(RetrievalRequest request) {
        Objects.requireNonNull(request, "request is required");

        float[] vector;
        try {
            vector = embedder.embed(request.query());
        } catch (RuntimeException exception) {
            throw new KnowledgeRetrievalException(
                    "Vector query embedding failed",
                    exception
            );
        }

        if (vector == null
                || vector.length != embedder.dimension()
                || vector.length != EXPECTED_DIMENSION) {
            throw new KnowledgeRetrievalException(
                    "Query embedding has an invalid dimension"
            );
        }

        return chunks.search(
                        vector,
                        request.candidateLimit(),
                        request.filters()
                )
                .stream()
                .map(RetrievalCandidate::fromVector)
                .toList();
    }
}
