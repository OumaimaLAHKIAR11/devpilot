
package ma.ensias.devpilot.knowledge.internal.chunking;

import java.util.List;

public interface DocumentChunker {

    List<ChunkDraft> split(String text);
}
