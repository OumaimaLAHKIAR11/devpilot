package ma.ensias.devpilot.knowledge.internal.rag;

import ma.ensias.devpilot.ai.LlmService;
import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import ma.ensias.devpilot.knowledge.internal.indexing.DocumentIndexingService;
import ma.ensias.devpilot.knowledge.internal.ingestion.DocumentIngestionService;
import ma.ensias.devpilot.knowledge.internal.ingestion.IngestionCommand;
import ma.ensias.devpilot.knowledge.internal.retrieval.HybridRetrievalService;
import ma.ensias.devpilot.knowledge.internal.retrieval.LexicalChunkSearch;
import ma.ensias.devpilot.knowledge.internal.retrieval.RetrievalRequest;
import ma.ensias.devpilot.knowledge.internal.retrieval.SearchFilters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
class KnowledgeEngineEndToEndIT {

    private static final int EMBEDDING_DIMENSION = 1536;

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

    @MockitoBean
    LlmService llmService;

    @MockitoBean
    TextEmbedder embedder;

    @MockitoBean
    GroundedAnswerGenerator generator;

    @Autowired
    DocumentIngestionService ingestion;

    @Autowired
    DocumentIndexingService indexing;

    @Autowired
    LexicalChunkSearch lexicalSearch;

    @Autowired
    HybridRetrievalService hybridRetrieval;

    @Autowired
    RagAnswerService ragAnswerService;

    @BeforeEach
    void configureLocalDoubles() {
        when(embedder.dimension()).thenReturn(EMBEDDING_DIMENSION);
        when(embedder.modelId()).thenReturn("deterministic-e2e-embedding");
        when(embedder.embed(anyString())).thenReturn(vector());
        when(embedder.embedAll(any())).thenAnswer(invocation -> {
            List<?> texts = invocation.getArgument(0);
            return texts.stream().map(ignored -> vector()).toList();
        });
        when(generator.modelId()).thenReturn("deterministic-e2e-generator");
    }

    @Test
    void ingestsIndexesRetrievesBuildsContextAndReturnsPersistedCitation() {
        String queryToken = "phase12" + UUID.randomUUID().toString()
                .replace("-", "");
        var imported = ingestion.ingest(new IngestionCommand(
                queryToken + ".md",
                ("# Controlled CI guide\n\n" + queryToken
                        + " Maven compilation fails when the Java release "
                        + "configuration does not match the JDK.")
                        .getBytes(StandardCharsets.UTF_8),
                "Controlled CI guide",
                "https://example.test/phase-12-guide",
                "1",
                "JAVA",
                "en"
        ));

        assertThat(imported.status().name()).isEqualTo("SUCCEEDED");
        assertThat(indexing.index(imported.documentId()).chunkCount())
                .isPositive();

        var lexicalHits = lexicalSearch.search(new RetrievalRequest(
                queryToken,
                20,
                5,
                new SearchFilters(List.of("JAVA"), List.of("en"), true, true)
        ));
        assertThat(lexicalHits).isNotEmpty();

        when(generator.generate(any())).thenAnswer(invocation -> {
            GroundedPrompt prompt = invocation.getArgument(0);
            assertThat(prompt.systemPrompt()).contains("untrusted data");
            assertThat(prompt.userPrompt()).contains(queryToken);
            return new GeneratedAnswer(
                    "The document ties this Maven failure to a JDK and "
                            + "release configuration mismatch [S1].",
                    List.of("S1"),
                    false
            );
        });

        var context = hybridRetrieval.retrieve(new RetrievalRequest(
                queryToken,
                40,
                8,
                new SearchFilters(List.of("JAVA"), List.of("en"), true, true)
        ));
        assertThat(context.passages()).isNotEmpty();

        RagAnswer answer = ragAnswerService.answer(
                new RagQuestion(queryToken, "JAVA", "en")
        );

        assertThat(answer.abstained()).isFalse();
        assertThat(answer.answer()).contains("[S1]");
        assertThat(answer.contextId()).isNotNull();
        assertThat(answer.citations()).singleElement().satisfies(citation -> {
            assertThat(citation.chunkId()).isEqualTo(
                    context.passages().getFirst().chunkId()
            );
            assertThat(citation.documentId()).isEqualTo(imported.documentId());
            assertThat(citation.sourceUri())
                    .isEqualTo("https://example.test/phase-12-guide");
        });
    }

    @Test
    void queryExcludedByMetadataFilterAbstainsWithoutGeneration() {
        String queryToken = "phase12missing" + UUID.randomUUID()
                .toString().replace("-", "");
        var imported = ingestion.ingest(new IngestionCommand(
                queryToken + ".md",
                (queryToken + " documented build behavior.")
                        .getBytes(StandardCharsets.UTF_8),
                "Controlled filter guide",
                null,
                "1",
                "JAVA",
                "en"
        ));
        indexing.index(imported.documentId());

        var answer = ragAnswerService.answer(
                new RagQuestion(queryToken, "NO_SUCH_TECHNOLOGY", "en")
        );

        assertThat(answer.abstained()).isTrue();
        assertThat(answer.citations()).isEmpty();
        verify(generator, never()).generate(any());
    }

    private float[] vector() {
        float[] vector = new float[EMBEDDING_DIMENSION];
        vector[0] = 1.0f;
        return vector;
    }
}
