package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

@Repository
public class JdbcLexicalChunkSearch implements LexicalChunkSearch {

    private final JdbcClient jdbcClient;

    public JdbcLexicalChunkSearch(JdbcClient jdbcClient) {
        this.jdbcClient = Objects.requireNonNull(jdbcClient);
    }

    @Override
    public List<LexicalSearchHit> search(RetrievalRequest request) {
        Objects.requireNonNull(request, "request is required");

        SearchFilters filters = request.filters();
        StringBuilder sql = new StringBuilder("""
                SELECT
                    c.id AS chunk_id,
                    c.document_id,
                    c.chunk_index,
                    c.content,
                    d.title,
                    d.source_uri,
                    d.technology,
                    d.language,
                    ts_rank_cd(
                        to_tsvector(
                            'simple',
                            concat_ws(' ', c.section_title, c.content)
                        ),
                        websearch_to_tsquery('simple', :query)
                    ) AS lexical_score
                FROM document_chunk c
                JOIN knowledge_document d ON d.id = c.document_id
                WHERE to_tsvector(
                    'simple',
                    concat_ws(' ', c.section_title, c.content)
                ) @@ websearch_to_tsquery('simple', :query)
                  AND (:activeOnly = FALSE OR d.active = TRUE)
                  AND (:indexedOnly = FALSE OR d.status = 'INDEXED')
                """);

        if (!filters.technologies().isEmpty()) {
            sql.append(" AND d.technology IN (:technologies)\n");
        }
        if (!filters.languages().isEmpty()) {
            sql.append(" AND d.language IN (:languages)\n");
        }
        sql.append("""
                ORDER BY lexical_score DESC, d.id, c.id
                LIMIT :limit
                """);

        var query = jdbcClient.sql(sql.toString())
                .param("query", request.query())
                .param("activeOnly", filters.activeOnly())
                .param("indexedOnly", filters.indexedOnly())
                .param("limit", request.candidateLimit());

        if (!filters.technologies().isEmpty()) {
            query = query.param("technologies", filters.technologies());
        }
        if (!filters.languages().isEmpty()) {
            query = query.param("languages", filters.languages());
        }

        return query.query(this::mapHit).list();
    }

    private LexicalSearchHit mapHit(ResultSet rs, int rowNum)
            throws SQLException {
        return new LexicalSearchHit(
                rs.getObject("chunk_id", java.util.UUID.class),
                rs.getObject("document_id", java.util.UUID.class),
                rs.getInt("chunk_index"),
                rs.getString("content"),
                rs.getString("title"),
                rs.getString("source_uri"),
                rs.getString("technology"),
                rs.getString("language"),
                rs.getDouble("lexical_score")
        );
    }
}
