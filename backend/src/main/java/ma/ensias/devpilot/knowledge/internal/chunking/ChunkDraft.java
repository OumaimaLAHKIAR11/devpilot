
package ma.ensias.devpilot.knowledge.internal.chunking;

import java.util.Objects;

/**
 * Intermediate chunk produced by the chunker.
 *
 * Offsets refer to the original extracted text.
 * endOffset is exclusive.
 */
public record ChunkDraft(
        int index,
        String content,
        int startOffset,
        int endOffset
) {
    public ChunkDraft {
        if (index < 0) {
            throw new IllegalArgumentException(
                    "index must be >= 0"
            );
        }

        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException(
                    "content must not be blank"
            );
        }

        if (startOffset < 0 || endOffset <= startOffset) {
            throw new IllegalArgumentException(
                    "Invalid chunk offsets"
            );
        }

        if (endOffset - startOffset != content.length()) {
            throw new IllegalArgumentException(
                    "Offsets must match content length"
            );
        }
    }
}
