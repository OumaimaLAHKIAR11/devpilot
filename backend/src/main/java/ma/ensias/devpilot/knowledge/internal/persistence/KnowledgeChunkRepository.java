
package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.retrieval.SearchFilters;

import java.util.List;
import java.util.UUID;

public interface KnowledgeChunkRepository {

    void deleteByDocumentId(UUID documentId);

    void insertAll(List<EmbeddedKnowledgeChunk> chunks);

    List<ChunkSearchHit> search(
            float[] queryEmbedding,
            int limit,
            String technology
    );

    List<ChunkSearchHit> search(
            float[] queryEmbedding,
            int limit,
            SearchFilters filters
    );

    int countByDocumentId(UUID documentId);
}
