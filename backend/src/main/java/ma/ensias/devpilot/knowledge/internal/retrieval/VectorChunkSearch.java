package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.List;

public interface VectorChunkSearch {

    List<RetrievalCandidate> search(RetrievalRequest request);
}
