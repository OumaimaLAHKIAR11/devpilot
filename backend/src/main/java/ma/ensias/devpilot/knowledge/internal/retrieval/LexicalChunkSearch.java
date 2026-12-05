package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.List;

public interface LexicalChunkSearch {

    List<LexicalSearchHit> search(RetrievalRequest request);
}
