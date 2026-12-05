
package ma.ensias.devpilot.knowledge.internal.embedding;

import ma.ensias.devpilot.knowledge.internal.chunking.ChunkDraft;
import ma.ensias.devpilot.knowledge.internal.chunking.DocumentChunker;
import ma.ensias.devpilot.knowledge.internal.chunking.KnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class DocumentChunkEmbeddingService {

    private static final int EMBEDDING_BATCH_SIZE = 32;

    private final DocumentChunker chunker;
    private final TextEmbedder embedder;

    public DocumentChunkEmbeddingService(
            DocumentChunker chunker,
            TextEmbedder embedder
    ) {
        this.chunker = Objects.requireNonNull(chunker);
        this.embedder = Objects.requireNonNull(embedder);
    }

    public List<EmbeddedKnowledgeChunk> prepare(
            KnowledgeDocument document
    ) {
        Objects.requireNonNull(document, "document is required");

        validateDocument(document);

        String extractedText = document.extractedText();

        List<ChunkDraft> drafts = chunker.split(extractedText);

        if (drafts.isEmpty()) {
            throw new IllegalStateException(
                    "Document produced no chunks"
            );
        }

        List<KnowledgeChunk> chunks = createChunks(
                document,
                drafts
        );

        return generateEmbeddings(chunks);
    }

    private void validateDocument(KnowledgeDocument document) {
        if (!document.active()) {
            throw new IllegalStateException(
                    "Inactive documents cannot be indexed"
            );
        }

        if (document.status() != DocumentStatus.EXTRACTED
                && document.status() != DocumentStatus.INDEXING
                && document.status() != DocumentStatus.INDEXED) {
            throw new IllegalStateException(
                    "Only EXTRACTED, INDEXING or INDEXED documents can be indexed"
            );
        }

        if (document.extractedText() == null
                || document.extractedText().isBlank()) {
            throw new IllegalStateException(
                    "Document has no extracted text"
            );
        }

        if (document.extractedChars()
                != document.extractedText().length()) {
            throw new IllegalStateException(
                    "Extracted text length is inconsistent"
            );
        }
    }

    private List<KnowledgeChunk> createChunks(
            KnowledgeDocument document,
            List<ChunkDraft> drafts
    ) {
        List<KnowledgeChunk> chunks = new ArrayList<>(
                drafts.size()
        );

        for (ChunkDraft draft : drafts) {
            chunks.add(new KnowledgeChunk(
                    UUID.randomUUID(),
                    document.id(),
                    draft.index(),
                    draft.content(),
                    draft.startOffset(),
                    draft.endOffset(),
                    createMetadata(document, draft)
            ));
        }

        return List.copyOf(chunks);
    }

    private Map<String, String> createMetadata(
            KnowledgeDocument document,
            ChunkDraft draft
    ) {
        Map<String, String> metadata = new HashMap<>();

        metadata.put("documentId", document.id().toString());
        metadata.put("chunkIndex", String.valueOf(draft.index()));
        metadata.put("title", document.title());
        metadata.put("filename", document.originalFilename());
        metadata.put("technology", document.technology());

        putIfNotNull(metadata, "language", document.language());
        putIfNotNull(metadata, "sourceUri", document.sourceUri());
        putIfNotNull(metadata, "version", document.docVersion());

        return Map.copyOf(metadata);
    }

    private void putIfNotNull(
            Map<String, String> metadata,
            String key,
            String value
    ) {
        if (value != null && !value.isBlank()) {
            metadata.put(key, value);
        }
    }

    private List<EmbeddedKnowledgeChunk> generateEmbeddings(
            List<KnowledgeChunk> chunks
    ) {
        List<EmbeddedKnowledgeChunk> result = new ArrayList<>(
                chunks.size()
        );

        int expectedDimension = embedder.dimension();
        String modelId = embedder.modelId();

        if (expectedDimension <= 0) {
            throw new IllegalStateException(
                    "Invalid embedding dimension"
            );
        }

        if (modelId == null || modelId.isBlank()) {
            throw new IllegalStateException(
                    "Embedding model identifier is missing"
            );
        }

        for (int start = 0; start < chunks.size();
             start += EMBEDDING_BATCH_SIZE) {

            int end = Math.min(
                    start + EMBEDDING_BATCH_SIZE,
                    chunks.size()
            );

            List<KnowledgeChunk> batch = chunks.subList(
                    start,
                    end
            );

            List<String> texts = batch.stream()
                    .map(KnowledgeChunk::content)
                    .toList();

            List<float[]> vectors = embedder.embedAll(texts);

            if (vectors == null || vectors.size() != batch.size()) {
                throw new IllegalStateException(
                        "Embedding count does not match chunk count"
                );
            }

            for (int i = 0; i < batch.size(); i++) {
                float[] vector = vectors.get(i);

                validateVector(vector, expectedDimension);

                result.add(new EmbeddedKnowledgeChunk(
                        batch.get(i),
                        vector,
                        modelId,
                        expectedDimension
                ));
            }
        }

        return List.copyOf(result);
    }

    private void validateVector(
            float[] vector,
            int expectedDimension
    ) {
        if (vector == null || vector.length != expectedDimension) {
            throw new IllegalStateException(
                    "Embedding dimension mismatch"
            );
        }

        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalStateException(
                        "Embedding contains a non-finite value"
                );
            }
        }
    }
}
