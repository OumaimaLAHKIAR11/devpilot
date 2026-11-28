
package ma.ensias.devpilot.knowledge.internal.embedding;

import ma.ensias.devpilot.knowledge.internal.chunking.KnowledgeChunk;

import java.util.Objects;

public record EmbeddedKnowledgeChunk(
        KnowledgeChunk chunk,
        float[] embedding,
        String embeddingModel,
        int embeddingDimension
) {
    public EmbeddedKnowledgeChunk {
        Objects.requireNonNull(chunk, "chunk is required");
        Objects.requireNonNull(embedding, "embedding is required");

        if (embedding.length == 0) {
            throw new IllegalArgumentException(
                    "Embedding must not be empty"
            );
        }

        if (embeddingDimension <= 0
                || embedding.length != embeddingDimension) {
            throw new IllegalArgumentException(
                    "Embedding dimension mismatch"
            );
        }

        if (embeddingModel == null || embeddingModel.isBlank()) {
            throw new IllegalArgumentException(
                    "Embedding model is required"
            );
        }

        embedding = embedding.clone();

        for (float value : embedding) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException(
                        "Embedding contains a non-finite value"
                );
            }
        }
    }

    @Override
    public float[] embedding() {
        return embedding.clone();
    }
}
