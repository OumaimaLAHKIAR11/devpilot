
package ma.ensias.devpilot.knowledge.internal.chunking;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Component
public class SlidingWindowDocumentChunker
        implements DocumentChunker {

    private static final int BOUNDARY_SEARCH_WINDOW = 150;

    private final ChunkingProperties properties;

    public SlidingWindowDocumentChunker(
            ChunkingProperties properties
    ) {
        this.properties = Objects.requireNonNull(properties);
    }

    @Override
    public List<ChunkDraft> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        List<ChunkDraft> chunks = new ArrayList<>();

        int start = 0;
        int index = 0;

        while (start < text.length()) {
            int hardEnd = Math.min(
                    start + properties.chunkSize(),
                    text.length()
            );

            int end = chooseBoundary(text, start, hardEnd);

            if (end <= start) {
                end = hardEnd;
            }

            int actualStart = skipLeadingWhitespace(
                    text,
                    start,
                    end
            );

            int actualEnd = skipTrailingWhitespace(
                    text,
                    actualStart,
                    end
            );

            if (actualEnd > actualStart) {
                String content = text.substring(
                        actualStart,
                        actualEnd
                );

                boolean isFinalChunk = end == text.length();

                /*
                 * Do not discard the final non-empty remainder.
                 * This avoids silently losing document content when
                 * the last chunk is smaller than minimumChunkSize.
                 */
                if (content.length() >= properties.minimumChunkSize()
                        || isFinalChunk) {

                    chunks.add(new ChunkDraft(
                            index++,
                            content,
                            actualStart,
                            actualEnd
                    ));
                }
            }

            if (end == text.length()) {
                break;
            }

            int nextStart = Math.max(
                    start + 1,
                    end - properties.overlap()
            );

            start = nextStart;
        }

        return List.copyOf(chunks);
    }

    private int chooseBoundary(
            String text,
            int start,
            int hardEnd
    ) {
        if (hardEnd == text.length()) {
            return hardEnd;
        }

        int floor = Math.max(
                start + 1,
                hardEnd - BOUNDARY_SEARCH_WINDOW
        );

        int paragraph = text.lastIndexOf("\n\n", hardEnd - 2);

        if (paragraph >= floor) {
            return paragraph + 2;
        }

        int sentence = findLastSentenceBoundary(
                text,
                floor,
                hardEnd
        );

        if (sentence >= floor) {
            return sentence;
        }

        int whitespace = findLastWhitespace(
                text,
                floor,
                hardEnd
        );

        if (whitespace >= floor) {
            return whitespace + 1;
        }

        return hardEnd;
    }

    private int findLastSentenceBoundary(
            String text,
            int floor,
            int hardEnd
    ) {
        for (int i = hardEnd - 1; i >= floor; i--) {
            char current = text.charAt(i);

            if (current == '.' || current == '!' || current == '?') {
                return i + 1;
            }
        }

        return -1;
    }

    private int findLastWhitespace(
            String text,
            int floor,
            int hardEnd
    ) {
        for (int i = hardEnd - 1; i >= floor; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }

        return -1;
    }

    private int skipLeadingWhitespace(
            String text,
            int start,
            int end
    ) {
        int position = start;

        while (position < end
                && Character.isWhitespace(text.charAt(position))) {
            position++;
        }

        return position;
    }

    private int skipTrailingWhitespace(
            String text,
            int start,
            int end
    ) {
        int position = end;

        while (position > start
                && Character.isWhitespace(text.charAt(position - 1))) {
            position--;
        }

        return position;
    }
}
