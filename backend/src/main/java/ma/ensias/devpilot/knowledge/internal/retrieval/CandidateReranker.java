package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.List;

public interface CandidateReranker {

    List<RetrievalCandidate> rerank(List<RetrievalCandidate> candidates);
}
