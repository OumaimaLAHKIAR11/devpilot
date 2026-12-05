package ma.ensias.devpilot.knowledge.internal.rag.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ma.ensias.devpilot.ai.LlmService;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import ma.ensias.devpilot.knowledge.internal.chunking.KnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeChunkRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;
import ma.ensias.devpilot.knowledge.internal.retrieval.CandidateFusionService;
import ma.ensias.devpilot.knowledge.internal.retrieval.CandidateReranker;
import ma.ensias.devpilot.knowledge.internal.retrieval.LexicalChunkSearch;
import ma.ensias.devpilot.knowledge.internal.retrieval.LexicalSearchHit;
import ma.ensias.devpilot.knowledge.internal.retrieval.RetrievalCandidate;
import ma.ensias.devpilot.knowledge.internal.retrieval.RetrievalRequest;
import ma.ensias.devpilot.knowledge.internal.retrieval.SearchFilters;
import ma.ensias.devpilot.knowledge.internal.retrieval.VectorChunkSearch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
class RetrievalEvaluationHarnessIT {

    private static final int EMBEDDING_DIMENSION = 1536;
    private static final String EMBEDDING_MODEL = "local-token-hash-v1";
    private static final int CANDIDATE_LIMIT = 200;
    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("[\\p{L}\\p{N}_]+");

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    /*
     * scripts/retrieval-evaluation.py supplies every evaluation.* property
     * (absolute paths) for exploratory runs. Without them, e.g. in a plain
     * `mvn verify`, the defaults below replay the pinned Phase 11 run
     * (knowledge/evaluation/run-phase-11) as a regression check. Relative
     * paths resolve against the repository root; the default output goes to
     * backend/target so committed evaluation artifacts are never overwritten.
     * Paths are injected as strings: Spring's Path conversion would resolve
     * relative values against the classpath instead of the file system.
     */
    @Value("${evaluation.repo-root:}")
    String repoRootProperty;

    @Value("${evaluation.cases:"
            + "knowledge/evaluation/run-phase-11/retrieval-evaluation-cases.json}")
    String casesProperty;

    @Value("${evaluation.output:"
            + "backend/target/retrieval-evaluation/retrieval-evaluation-raw.jsonl}")
    String outputProperty;

    @Value("${evaluation.snapshot:"
            + "knowledge/evaluation/corpus-snapshot-v2.json}")
    String snapshotProperty;

    @Value("${evaluation.pool:"
            + "knowledge/evaluation/document-candidate-pools-v3.jsonl}")
    String poolProperty;

    Path repoRoot;
    Path casesPath;
    Path outputPath;
    Path snapshotPath;
    Path poolPath;

    @Value("${evaluation.strategies:lexical,vector,hybrid-rrf,hybrid-reranker}")
    String strategiesProperty;

    @Value("${evaluation.result-limit:5}")
    int resultLimit;

    @Value("${evaluation.repeats:2}")
    int repeats;

    @Value("${evaluation.technologies:}")
    String technologiesProperty;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    KnowledgeDocumentRepository documents;

    @Autowired
    KnowledgeChunkRepository chunks;

    @Autowired
    VectorChunkSearch vectorSearch;

    @Autowired
    LexicalChunkSearch lexicalSearch;

    @Autowired
    CandidateFusionService fusion;

    @Autowired
    CandidateReranker reranker;

    @MockitoBean
    LlmService llmService;

    @MockitoBean
    TextEmbedder embedder;

    @BeforeEach
    void configureLocalEmbedder() {
        when(embedder.dimension()).thenReturn(EMBEDDING_DIMENSION);
        when(embedder.modelId()).thenReturn(EMBEDDING_MODEL);
        when(embedder.embed(anyString()))
                .thenAnswer(invocation -> localEmbedding(invocation.getArgument(0)));
    }

    @Test
    void runsSelectedRetrievalStrategiesAgainstPinnedLocalCorpus()
            throws Exception {
        if (resultLimit < 1 || resultLimit > 50 || repeats < 1 || repeats > 10) {
            throw new IllegalArgumentException("Invalid evaluation limit or repeats");
        }
        resolveInputPaths();

        JsonNode input = objectMapper.readTree(casesPath.toFile());
        JsonNode snapshot = objectMapper.readTree(snapshotPath.toFile());
        if (!input.path("snapshot_id").asText().equals(
                snapshot.path("snapshot_id").asText()
        )) {
            throw new IllegalStateException("Input corpus snapshot does not match");
        }

        Map<String, JsonNode> snapshotDocuments = verifySnapshotDocuments(snapshot);
        Map<UUID, PassageRef> passageByChunkId = loadAndIndexCorpus(
                snapshotDocuments
        );
        List<JsonNode> cases = new ArrayList<>();
        input.path("cases").forEach(cases::add);
        List<String> selectedStrategies = parseStrategies(strategiesProperty);
        SearchFilters filters = new SearchFilters(
                commaSeparated(technologiesProperty),
                List.of(),
                true,
                true
        );

        Files.createDirectories(outputPath.toAbsolutePath().getParent());
        try (BufferedWriter writer = Files.newBufferedWriter(
                outputPath,
                StandardCharsets.UTF_8
        )) {
            for (JsonNode evaluationCase : cases) {
                executeCase(
                        writer,
                        evaluationCase,
                        selectedStrategies,
                        filters,
                        passageByChunkId
                );
            }
        }

        // Every case x strategy x repetition must produce exactly one row,
        // including ERROR rows, otherwise downstream metrics are skewed.
        List<String> rows = Files.readAllLines(outputPath, StandardCharsets.UTF_8);
        assertThat(rows)
                .hasSize(cases.size() * selectedStrategies.size() * repeats);
        for (String row : rows) {
            assertThat(objectMapper.readTree(row).path("strategy").asText())
                    .isIn(selectedStrategies);
        }
    }

    /**
     * Resolves relative inputs against the repository root, so the defaults
     * work from the backend module; absolute paths (script mode) are kept.
     */
    private void resolveInputPaths() {
        repoRoot = repoRootProperty.isBlank()
                ? locateRepositoryRoot()
                : Path.of(repoRootProperty).toAbsolutePath().normalize();
        casesPath = repoRoot.resolve(casesProperty).normalize();
        outputPath = repoRoot.resolve(outputProperty).normalize();
        snapshotPath = repoRoot.resolve(snapshotProperty).normalize();
        poolPath = repoRoot.resolve(poolProperty).normalize();
        for (Path input : List.of(casesPath, snapshotPath, poolPath)) {
            if (!Files.isRegularFile(input)) {
                throw new IllegalStateException(
                        "Evaluation input not found: " + input
                );
            }
        }
    }

    /** Walks up from the working directory to the repository root. */
    private static Path locateRepositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("backend/pom.xml"))
                    && Files.isRegularFile(
                            current.resolve("scripts/retrieval-evaluation.py"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException(
                "Repository root not found; set -Devaluation.repo-root"
        );
    }

    private void executeCase(
            BufferedWriter writer,
            JsonNode evaluationCase,
            List<String> selectedStrategies,
            SearchFilters filters,
            Map<UUID, PassageRef> passages
    ) throws Exception {
        String caseId = evaluationCase.path("case_id").asText();
        String query = evaluationCase.path("query").asText();
        String querySource = evaluationCase.path("query_source").asText();
        RetrievalRequest request = new RetrievalRequest(
                query,
                CANDIDATE_LIMIT,
                resultLimit,
                filters
        );

        boolean needsVector = selectedStrategies.stream().anyMatch(strategy ->
                strategy.equals("vector")
                        || strategy.equals("hybrid-rrf")
                        || strategy.equals("hybrid-reranker")
        );
        boolean needsLexical = selectedStrategies.stream().anyMatch(strategy ->
                strategy.equals("lexical")
                        || strategy.equals("hybrid-rrf")
                        || strategy.equals("hybrid-reranker")
        );
        for (int repetition = 0; repetition < repeats; repetition++) {
            Attempt<List<RetrievalCandidate>> vector = needsVector
                    ? attempt(() -> vectorSearch.search(request))
                    : Attempt.notRequested();
            Attempt<List<LexicalSearchHit>> lexical = needsLexical
                    ? attempt(() -> lexicalSearch.search(request))
                    : Attempt.notRequested();
            Attempt<List<RetrievalCandidate>> fused = needsVector && needsLexical
                    ? attempt(() -> fusion.fuse(vector.value(), lexical.value()))
                    : Attempt.notRequested();
            Attempt<List<RetrievalCandidate>> reranked =
                    selectedStrategies.contains("hybrid-reranker")
                            ? rerankWithProvenanceCheck(fused)
                            : Attempt.notRequested();
            for (String strategy : selectedStrategies) {
                Attempt<List<RetrievalCandidate>> result;
                long latencyNanos;
                switch (strategy) {
                    case "lexical" -> {
                        result = lexical.isSuccessful()
                                ? Attempt.success(
                                        lexicalCandidates(lexical.value()),
                                        lexical.durationNanos()
                                )
                                : Attempt.failure(lexical.error());
                        latencyNanos = lexical.durationNanos();
                    }
                    case "vector" -> {
                        result = vector;
                        latencyNanos = vector.durationNanos();
                    }
                    case "hybrid-rrf" -> {
                        result = fused;
                        latencyNanos = vector.durationNanos()
                                + lexical.durationNanos()
                                + fused.durationNanos();
                    }
                    case "hybrid-reranker" -> {
                        result = reranked;
                        latencyNanos = vector.durationNanos()
                                + lexical.durationNanos()
                                + fused.durationNanos()
                                + reranked.durationNanos();
                    }
                    default -> throw new IllegalArgumentException(
                            "Unsupported strategy: " + strategy
                    );
                }
                writeResult(
                        writer,
                        caseId,
                        query,
                        querySource,
                        strategy,
                        repetition,
                        latencyNanos,
                        result,
                        passages
                );
            }
        }
    }

    private Attempt<List<RetrievalCandidate>> rerankWithProvenanceCheck(
            Attempt<List<RetrievalCandidate>> fused
    ) {
        if (!fused.isSuccessful()) {
            return Attempt.failure(fused.error());
        }
        return attempt(() -> {
            List<RetrievalCandidate> original = fused.value();
            List<RetrievalCandidate> rerankedCandidates = reranker.rerank(original);
            Set<UUID> originalIds = new HashSet<>();
            original.forEach(candidate -> originalIds.add(candidate.chunkId()));
            Set<UUID> rerankedIds = new HashSet<>();
            for (RetrievalCandidate candidate : rerankedCandidates) {
                if (!originalIds.contains(candidate.chunkId())
                        || !rerankedIds.add(candidate.chunkId())) {
                    throw new IllegalStateException(
                            "Reranker introduced or duplicated a candidate"
                    );
                }
            }
            if (!originalIds.equals(rerankedIds)) {
                throw new IllegalStateException(
                        "Reranker did not preserve the complete candidate set"
                );
            }
            return rerankedCandidates;
        });
    }

    private List<RetrievalCandidate> lexicalCandidates(
            List<LexicalSearchHit> hits
    ) {
        return hits.stream()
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
    }

    private void writeResult(
            BufferedWriter writer,
            String caseId,
            String query,
            String querySource,
            String strategy,
            int repetition,
            long latencyNanos,
            Attempt<List<RetrievalCandidate>> attempt,
            Map<UUID, PassageRef> passages
    ) throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case_id", caseId);
        row.put("query", query);
        row.put("query_source", querySource);
        row.put("strategy", strategy);
        row.put("repetition", repetition);
        row.put("latency_ms", latencyNanos / 1_000_000.0);
        row.put("candidate_limit", CANDIDATE_LIMIT);
        row.put("result_limit", resultLimit);
        if (!attempt.isSuccessful()) {
            row.put("status", "ERROR");
            row.put("result_count", 0);
            row.put("duplicate_count", 0);
            row.put("candidates", List.of());
            row.put("error_type", attempt.error().getClass().getName());
            row.put("error_message", safeMessage(attempt.error()));
        } else {
            List<Map<String, Object>> candidates = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            int duplicates = 0;
            List<RetrievalCandidate> results = attempt.value();
            row.put("candidate_pool_count", results.size());
            if (results.size() > resultLimit) {
                results = results.subList(0, resultLimit);
            }
            for (int index = 0; index < results.size(); index++) {
                RetrievalCandidate result = results.get(index);
                PassageRef passage = passages.get(result.chunkId());
                if (passage == null) {
                    throw new IllegalStateException(
                            "Retrieved chunk has no frozen-corpus identity"
                    );
                }
                if (!seen.add(passage.passageId())) {
                    duplicates++;
                }
                candidates.add(candidateMap(index + 1, result, passage, strategy));
            }
            row.put("status", "SUCCESS");
            row.put("result_count", candidates.size());
            row.put("duplicate_count", duplicates);
            row.put("candidates", candidates);
            if (strategy.equals("hybrid-reranker")) {
                row.put("reranker_candidate_provenance_valid", true);
            }
        }
        writer.write(objectMapper.writeValueAsString(row));
        writer.newLine();
    }

    private Map<String, Object> candidateMap(
            int rank,
            RetrievalCandidate candidate,
            PassageRef passage,
            String strategy
    ) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rank", rank);
        result.put("passage_id", passage.passageId());
        result.put("chunk_id", candidate.chunkId().toString());
        result.put("document_id", candidate.documentId().toString());
        result.put("document_path", passage.documentPath());
        result.put("document_sha256", passage.documentSha256());
        result.put("start_offset", passage.startOffset());
        result.put("end_offset", passage.endOffset());
        result.put("passage_sha256", passage.passageSha256());
        result.put("text", candidate.content());
        result.put("score", switch (strategy) {
            case "lexical" -> candidate.lexicalScore();
            case "vector" -> candidate.vectorScore();
            case "hybrid-rrf" -> candidate.fusedScore();
            case "hybrid-reranker" -> candidate.rerankScore();
            default -> null;
        });
        result.put("vector_score", candidate.vectorScore());
        result.put("lexical_score", candidate.lexicalScore());
        result.put("fused_score", candidate.fusedScore());
        result.put("rerank_score", candidate.rerankScore());
        result.put("matched_by", candidate.matchedBy());
        return result;
    }

    private Map<String, JsonNode> verifySnapshotDocuments(JsonNode snapshot)
            throws Exception {
        Map<String, JsonNode> entries = new LinkedHashMap<>();
        for (JsonNode entry : snapshot.path("documents")) {
            String relativePath = entry.path("path").asText();
            Path file = repoRoot.resolve(relativePath).normalize();
            if (!file.startsWith(repoRoot) || !Files.isRegularFile(file)) {
                throw new IllegalStateException(
                        "Missing or out-of-workspace corpus file: " + relativePath
                );
            }
            byte[] content = Files.readAllBytes(file);
            if (!sha256(content).equals(entry.path("sha256").asText())) {
                throw new IllegalStateException(
                        "Frozen corpus hash mismatch: " + relativePath
                );
            }
            entries.put(relativePath, entry);
        }
        return entries;
    }

    private Map<UUID, PassageRef> loadAndIndexCorpus(
            Map<String, JsonNode> snapshotDocuments
    ) throws Exception {
        Map<String, byte[]> documentBytes = new HashMap<>();
        for (String relativePath : snapshotDocuments.keySet()) {
            documentBytes.put(
                    relativePath,
                    Files.readAllBytes(repoRoot.resolve(relativePath))
            );
        }
        Map<String, PassageRef> byPassageId = new LinkedHashMap<>();
        try (var reader = Files.newBufferedReader(poolPath, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode pool = objectMapper.readTree(line);
                for (JsonNode passage : pool.path("passages")) {
                    String passageId = passage.path("passage_id").asText();
                    String path = passage.path("document_path").asText();
                    JsonNode document = snapshotDocuments.get(path);
                    byte[] content = documentBytes.get(path);
                    int start = passage.path("start_offset").asInt(-1);
                    int end = passage.path("end_offset").asInt(-1);
                    if (document == null || content == null
                            || start < 0 || end <= start || end > content.length) {
                        throw new IllegalStateException(
                                "Invalid passage reference: " + passageId
                        );
                    }
                    byte[] excerpt = Arrays.copyOfRange(content, start, end);
                    if (!sha256(excerpt).equals(
                            passage.path("passage_sha256").asText()
                    )) {
                        throw new IllegalStateException(
                                "Passage hash mismatch: " + passageId
                        );
                    }
                    String text = new String(excerpt, StandardCharsets.UTF_8);
                    if (!text.strip().equals(passage.path("text").asText())) {
                        throw new IllegalStateException(
                                "Passage text mismatch: " + passageId
                        );
                    }
                    PassageRef ref = new PassageRef(
                            passageId,
                            path,
                            document.path("sha256").asText(),
                            start,
                            end,
                            passage.path("passage_sha256").asText(),
                            passage.path("document_title").asText()
                    );
                    PassageRef prior = byPassageId.putIfAbsent(passageId, ref);
                    if (prior != null && !prior.equals(ref)) {
                        throw new IllegalStateException(
                                "Conflicting identity for passage " + passageId
                        );
                    }
                }
            }
        }

        Map<String, List<PassageRef>> byDocument = new LinkedHashMap<>();
        byPassageId.values().forEach(passage ->
                byDocument.computeIfAbsent(
                        passage.documentPath(),
                        ignored -> new ArrayList<>()
                ).add(passage)
        );

        Map<UUID, PassageRef> byChunkId = new HashMap<>();
        for (Map.Entry<String, List<PassageRef>> entry : byDocument.entrySet()) {
            String path = entry.getKey();
            JsonNode metadata = snapshotDocuments.get(path);
            byte[] bytes = documentBytes.get(path);
            String extractedText = new String(bytes, StandardCharsets.UTF_8);
            String documentHash = metadata.path("sha256").asText();
            UUID documentId = stableUuid("document:" + path);
            String technology = technologyFromTitle(metadata.path("title").asText());
            OffsetDateTime now = OffsetDateTime.now();
            documents.insert(new KnowledgeDocument(
                    documentId,
                    metadata.path("title").asText(),
                    metadata.path("source_url").asText(),
                    metadata.path("version").asText(),
                    technology,
                    DocumentType.MARKDOWN,
                    null,
                    Path.of(path).getFileName().toString(),
                    documentHash,
                    Math.max(1, bytes.length),
                    extractedText,
                    extractedText.length(),
                    DocumentStatus.INDEXED,
                    true,
                    null,
                    now,
                    now
            ));

            List<PassageRef> passages = entry.getValue().stream()
                    .sorted(Comparator.comparingInt(PassageRef::startOffset))
                    .toList();
            List<EmbeddedKnowledgeChunk> embedded = new ArrayList<>();
            for (int index = 0; index < passages.size(); index++) {
                PassageRef passage = passages.get(index);
                UUID chunkId = stableUuid("passage:" + passage.passageId());
                String text = passage.textFrom(documentBytes.get(path));
                Map<String, String> chunkMetadata = Map.of(
                        "passageId", passage.passageId(),
                        "sourcePath", path,
                        "documentSha256", passage.documentSha256(),
                        "startOffsetBytes", Integer.toString(passage.startOffset()),
                        "endOffsetBytes", Integer.toString(passage.endOffset()),
                        "passageSha256", passage.passageSha256(),
                        "sectionTitle", passage.documentTitle()
                );
                KnowledgeChunk chunk = new KnowledgeChunk(
                        chunkId,
                        documentId,
                        index,
                        text,
                        0,
                        text.length(),
                        chunkMetadata
                );
                embedded.add(new EmbeddedKnowledgeChunk(
                        chunk,
                        localEmbedding(text),
                        EMBEDDING_MODEL,
                        EMBEDDING_DIMENSION
                ));
                byChunkId.put(chunkId, passage);
            }
            chunks.insertAll(embedded);
        }
        return byChunkId;
    }

    private float[] localEmbedding(String text) {
        float[] vector = new float[EMBEDDING_DIMENSION];
        Matcher matcher = TOKEN_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        double norm = 0;
        while (matcher.find()) {
            String token = matcher.group();
            int index = Math.floorMod(token.hashCode(), EMBEDDING_DIMENSION);
            vector[index] += 1.0f;
            norm += 1.0;
        }
        if (norm == 0) {
            vector[0] = 1.0f;
            return vector;
        }
        float denominator = (float) Math.sqrt(norm);
        for (int index = 0; index < vector.length; index++) {
            vector[index] /= denominator;
        }
        return vector;
    }

    private String technologyFromTitle(String title) {
        int separator = title.indexOf(':');
        String family = separator > 0 ? title.substring(0, separator) : title;
        return family.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
    }

    private List<String> commaSeparated(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        List<String> result = new ArrayList<>();
        for (String part : value.split(",")) {
            if (!part.isBlank()) {
                String normalized = part.trim().toUpperCase(Locale.ROOT);
                if (seen.add(normalized)) {
                    result.add(normalized);
                }
            }
        }
        return List.copyOf(result);
    }

    private List<String> parseStrategies(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("At least one strategy is required");
        }
        Set<String> seen = new HashSet<>();
        List<String> result = new ArrayList<>();
        for (String part : value.split(",")) {
            String strategy = part.trim().toLowerCase(Locale.ROOT);
            if (!Set.of(
                    "lexical", "vector", "hybrid-rrf", "hybrid-reranker"
            ).contains(strategy)) {
                throw new IllegalArgumentException(
                        "Unsupported strategy: " + strategy
                );
            }
            if (seen.add(strategy)) {
                result.add(strategy);
            }
        }
        return List.copyOf(result);
    }

    private <T> Attempt<T> attempt(CheckedSupplier<T> supplier) {
        long start = System.nanoTime();
        try {
            return Attempt.success(supplier.get(), System.nanoTime() - start);
        } catch (RuntimeException error) {
            return Attempt.failure(error, System.nanoTime() - start);
        }
    }

    private String safeMessage(RuntimeException error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }

    private String sha256(byte[] input) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(input);
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest) {
            hex.append(String.format("%02x", value));
        }
        return hex.toString();
    }

    private UUID stableUuid(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private record PassageRef(
            String passageId,
            String documentPath,
            String documentSha256,
            int startOffset,
            int endOffset,
            String passageSha256,
            String documentTitle
    ) {
        private String textFrom(byte[] source) {
            return new String(
                    Arrays.copyOfRange(source, startOffset, endOffset),
                    StandardCharsets.UTF_8
            ).strip();
        }
    }

    private record Attempt<T>(
            T value,
            RuntimeException error,
            long durationNanos,
            boolean requested
    ) {
        private static <T> Attempt<T> success(T value, long durationNanos) {
            return new Attempt<>(value, null, durationNanos, true);
        }

        private static <T> Attempt<T> failure(
                RuntimeException error,
                long durationNanos
        ) {
            return new Attempt<>(null, error, durationNanos, true);
        }

        private static <T> Attempt<T> failure(RuntimeException error) {
            return new Attempt<>(null, error, 0, true);
        }

        private static <T> Attempt<T> notRequested() {
            return new Attempt<>(null, null, 0, false);
        }

        private boolean isSuccessful() {
            return requested && error == null;
        }
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get();
    }
}
