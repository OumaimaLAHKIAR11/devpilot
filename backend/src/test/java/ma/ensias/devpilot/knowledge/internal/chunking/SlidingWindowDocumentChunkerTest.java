
package ma.ensias.devpilot.knowledge.internal.chunking;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SlidingWindowDocumentChunkerTest {

    private SlidingWindowDocumentChunker createChunker(
            int chunkSize,
            int overlap,
            int minimumChunkSize
    ) {
        return new SlidingWindowDocumentChunker(
                new ChunkingProperties(
                        chunkSize,
                        overlap,
                        minimumChunkSize
                )
        );
    }

    @Test
    void shouldReturnEmptyListForNullOrBlankText() {
        var chunker = createChunker(100, 10, 10);

        assertTrue(chunker.split(null).isEmpty());
        assertTrue(chunker.split("").isEmpty());
        assertTrue(chunker.split("   \n  ").isEmpty());
    }

    @Test
    void shouldReturnSingleChunkForShortText() {
        var chunker = createChunker(100, 10, 10);

        String text = "Short document about Java.";

        List<ChunkDraft> chunks = chunker.split(text);

        assertEquals(1, chunks.size());
        assertEquals(text, chunks.getFirst().content());
        assertEquals(0, chunks.getFirst().startOffset());
        assertEquals(text.length(), chunks.getFirst().endOffset());
    }

    @Test
    void shouldSplitLongTextIntoMultipleChunks() {
        var chunker = createChunker(10, 2, 1);

        String text = "abcdefghijklmnopqrstuvwxyz";

        List<ChunkDraft> chunks = chunker.split(text);

        assertTrue(chunks.size() > 1);

        for (ChunkDraft chunk : chunks) {
            assertTrue(chunk.content().length() <= 10);
        }
    }

    @Test
    void shouldAssignSequentialIndexesStartingAtZero() {
        var chunker = createChunker(10, 2, 1);

        List<ChunkDraft> chunks = chunker.split(
                "abcdefghijklmnopqrstuvwxyz"
        );

        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i, chunks.get(i).index());
        }
    }

    @Test
    void shouldNeverProduceBlankChunks() {
        var chunker = createChunker(10, 2, 1);

        List<ChunkDraft> chunks = chunker.split(
                "   abcdefghijklmnopqrstuvwxyz   "
        );

        assertFalse(chunks.isEmpty());

        assertTrue(chunks.stream()
                .noneMatch(chunk -> chunk.content().isBlank()));
    }

    @Test
    void shouldRespectMaximumChunkSize() {
        var chunker = createChunker(20, 5, 1);

        String text = "A".repeat(100);

        List<ChunkDraft> chunks = chunker.split(text);

        assertFalse(chunks.isEmpty());

        assertTrue(chunks.stream()
                .allMatch(chunk -> chunk.content().length() <= 20));
    }

    @Test
    void shouldApplyConfiguredOverlap() {
        var chunker = createChunker(10, 3, 1);

        List<ChunkDraft> chunks = chunker.split(
                "abcdefghijklmnopqrstuvwxyz"
        );

        assertTrue(chunks.size() >= 2);

        ChunkDraft first = chunks.get(0);
        ChunkDraft second = chunks.get(1);

        assertEquals(
                first.endOffset() - 3,
                second.startOffset()
        );
    }

    @Test
    void shouldPreserveExactOffsetsWhenFragmentsAreRepeated() {
        var chunker = createChunker(10, 0, 1);

        String text = "abcdefghijabcdefghij";

        List<ChunkDraft> chunks = chunker.split(text);

        assertEquals(2, chunks.size());

        assertEquals("abcdefghij", chunks.get(0).content());
        assertEquals(0, chunks.get(0).startOffset());
        assertEquals(10, chunks.get(0).endOffset());

        assertEquals("abcdefghij", chunks.get(1).content());
        assertEquals(10, chunks.get(1).startOffset());
        assertEquals(20, chunks.get(1).endOffset());
    }

    @Test
    void shouldPreserveUnicodeAndAccents() {
        var chunker = createChunker(100, 10, 1);

        String text = "Débogage Java : échec de l'indexation.";

        List<ChunkDraft> chunks = chunker.split(text);

        assertEquals(1, chunks.size());
        assertEquals(text, chunks.getFirst().content());
        assertEquals(text.length(), chunks.getFirst().endOffset());
    }

    @Test
    void shouldPreferParagraphBoundaryWhenAvailable() {
        var chunker = createChunker(20, 0, 1);

        String text = "abcdefghij\n\nklmnopqrstuv";

        List<ChunkDraft> chunks = chunker.split(text);

        assertFalse(chunks.isEmpty());

        assertEquals(
                "abcdefghij",
                chunks.getFirst().content()
        );
    }

    @Test
    void shouldKeepFinalRemainderEvenWhenBelowMinimumSize() {
        var chunker = createChunker(10, 0, 5);

        String text = "abcdefghijk";

        List<ChunkDraft> chunks = chunker.split(text);

        assertEquals(2, chunks.size());
        assertEquals("abcdefghij", chunks.get(0).content());
        assertEquals("k", chunks.get(1).content());
    }

    @Test
    void shouldRejectInvalidChunkingConfiguration() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChunkingProperties(0, 0, 0)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> new ChunkingProperties(100, 100, 10)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> new ChunkingProperties(100, 10, 101)
        );
    }
}
