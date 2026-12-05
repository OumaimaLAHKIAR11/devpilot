package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class CandidateFusionService {

    private final ReciprocalRankFusion fusion;

    public CandidateFusionService(ReciprocalRankFusion fusion) {
        this.fusion = Objects.requireNonNull(fusion);
    }

    public List<RetrievalCandidate> fuse(
            List<RetrievalCandidate> vectorCandidates,
            List<LexicalSearchHit> lexicalHits
    ) {
        List<RetrievalCandidate> lexicalCandidates = lexicalHits.stream()
                .map(hit -> new RetrievalCandidate(
                        hit.chunkId(),
                        hit.documentId(),
                        hit.chunkIndex(),
                        hit.content(),
                        hit.title(),
                        hit.sourceUri(),
                        hit.technology(),
                        hit.language(),
                        null,
                        hit.score(),
                        null,
                        null,
                        0,
                        null,
                        Set.of("LEXICAL")
                ))
                .toList();
        return fusion.fuse(vectorCandidates, lexicalCandidates);
    }
}
