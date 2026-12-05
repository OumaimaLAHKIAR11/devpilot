# Pre-commit audit: DevPilot Knowledge Engine, Phases 7–13.1

| | |
|---|---|
| Date | 2026-12-05 (revision 2: verified against command output; corrects revision 1) |
| Branch | `feature/knowledge-ingestion` |
| HEAD | `abd30bc feat(knowledge): complete lot 6 chunking and vector indexing` (unchanged) |
| Scope | Audit only. Nothing was staged, committed, pushed, reset or checked out, and no source file was modified. The only edits were Markdown reports (§10). |

> **Status update (Phase 13.2, 2026-12-05).** The commit 2 blockers below are
> resolved:
>
> - The Python tests now use synthetic fixtures. They pass with the excerpt
>   files present and absent.
> - The excerpt files, the corrupted pool v4 and the 11 metadata files (W1b,
>   exclusion confirmed) stay out of Git.
> - Commit 2 is now "2a" (45 files). Commit 5 gains the Phase 13.2 report.
>
> See [`phase-13.2-test-independence-report.md`](phase-13.2-test-independence-report.md)
> for the current verdict and manifests. The sections below are kept as the
> audit record.

## 1. Verdict

| Scope | Verdict |
|---|---|
| Commits 1, 3, 4, 5 (retrieval + RAG, E2E, lifecycle, reports) | **`READY_WITH_WARNINGS`**: verified as clean checkouts, in both orders |
| Commit 2 (evaluation harness and data) | **`BLOCKED`**, pending three decisions from you (§7) |

There are no code defects. Commit 2 is blocked for three reasons:

1. Three files contain third-party CI-log excerpts. Their license is unverified, and their redaction was never reviewed by a person.
2. `document-candidate-pools-v4.jsonl` is corrupted: it contains the Phase 12 prompt instead of JSONL.
3. Without the excerpt files, the Python suite cannot run on a clean checkout until a test-only synthetic-fixture change is approved (§6).

**Correction to revision 1.** Revision 1 said the local development database was "not touched". That was wrong. A pre-existing test connects to it, and V12 had already been applied there by Copilot's Phase 13 build (§3.2).

---

## 2. Stage results (clean checkouts)

### 2.1 Method

Each commit state was rebuilt **outside the repository**:

1. `git archive HEAD` (read-only) extracted into a scratch directory;
2. that state's manifest files (Appendix A) overlaid on top;
3. `./mvnw -o -B verify`, with every `AZURE*`/`OPENAI*` variable unset;
4. `python -B -m unittest discover -s scripts/tests -p "test_*.py"`, where scripts exist.

The Phase 11 harness's own output, in each stage's `backend/target/retrieval-evaluation/`, was compared with the committed `run-phase-11/retrieval-evaluation-raw.jsonl`.

### 2.2 Proposed order, all files

| Stage | Contents | Maven | Unit | IT (per class) | Phase 11 harness | Python |
|---|---|---|---:|---|---|---|
| 1 | HEAD + commit 1 | `BUILD SUCCESS` | 137 ✅ | 43 ✅: Repositories 17, PgVectorSchema 5, Indexing 5, Ingestion 2, ChunkRepo 4, HybridRetrieval 10 | (not yet present) | (not yet present) |
| 2 | + commit 2 | `BUILD SUCCESS` | 142 ✅ | 44 ✅ (+ harness 1) | ✅ 80 rows, **80/80 rankings identical** | **27 OK** |
| 3 | + commit 3 | `BUILD SUCCESS` | 142 ✅ | 46 ✅ (+ E2E 2) | ✅ 80/80 | 27 OK |
| 4 | + commit 4 (final state) | `BUILD SUCCESS` | **148 ✅** | **53 ✅** (Indexing now 12) | ✅ 80/80 | **27 OK** |

- Every stage: 0 failures, 0 errors, 0 skipped.
- `DevpilotBackendApplicationTests` (1 test) passed in every stage; see §3.2 for what it connects to.
- Commit 5 is Markdown only.

### 2.3 Additional clean-checkout runs for the decisions

| Run | Contents | Maven | Unit | IT | Python |
|---|---|---|---:|---:|---|
| **No commit 2** | HEAD + commits 1, 3, 4, 5 | `BUILD SUCCESS` | 143 ✅ | 52 ✅ | (no scripts) |
| **Excerpts excluded** | HEAD + all commits **minus** the 3 excerpt files and pool v4 | `BUILD SUCCESS` | 148 ✅ | 53 ✅, harness passes | **❌ `setUpClass` error in `RetrievalEvaluationTest`: 12 run, the class's 15 tests do not run** |

The "No commit 2" run shows that commit 2 can be deferred without affecting commits 1, 3, 4 and 5.

I did not separately build the intermediate state "commits 1 + 3". Commit 3 adds only `KnowledgeEngineEndToEndIT`, which passed in stage 3 and in "No commit 2", and it has no dependency on commit 2.

### 2.4 Working tree (Phase 13.1)

The full suite passed in the working tree too: 148 unit tests and 53 integration tests, 27 Python tests, and 80/80 Phase 11 rankings. `KnowledgeIndexingAndRetrievalIT` passed 12/12 in three consecutive runs.

---

## 3. Migration V12

### 3.1 Compatibility: safe to include

| Check | Result | Evidence |
|---|---|---|
| Adds only `INDEXING` and `INDEXING_FAILED` | ✅ | V10's set plus exactly those two values. No table, column, index or data changes. |
| Existing data preserved | ✅ | Throwaway `pgvector:pg16` container: rows with all 4 legacy statuses survived V12 unchanged. |
| Constraint handling | ✅ | It drops `knowledge_document_status_check`, which is PostgreSQL's generated name for V10's inline `CHECK`, confirmed via `pg_constraint`. It adds `chk_knowledge_document_status`. Afterwards both new values are accepted and `'BOGUS'` is rejected. |
| Width | ✅ | `INDEXING_FAILED` is 15 characters; the column is `VARCHAR(20)`. |
| Atomic, fails loudly | ✅ | Runs inside `BEGIN … COMMIT`. Re-applying it raises `constraint … does not exist`; there is no silent `IF EXISTS`. |
| Order V1 → V10 → V11 → V12 | ✅ | Applied manually on the throwaway container, and by Flyway in every Testcontainers IT |

The throwaway container (`v12audit-*`) was removed afterwards.

No automated test asserts that invalid statuses are rejected (W6). Rolling back to pre-Phase 13 code would require resetting any `INDEXING`/`INDEXING_FAILED` rows by hand.

### 3.2 Local development database: was touched (correction)

`DevpilotBackendApplicationTests` (`backend/src/test/java/ma/ensias/devpilot/devpilot_backend/`, pre-existing, project-wide) is a plain `@SpringBootTest`:

- no Testcontainers;
- no `@ActiveProfiles("test")`.

It therefore uses `application.yml`'s datasource, `jdbc:postgresql://localhost:5433/devpilot` (the running `devpilot-db` container), with `spring.flyway.enabled: true`. It authenticates with `POSTGRES_PASSWORD`, which is set in the shell environment. **Every `mvn verify`, Copilot's and mine, connected to the local database and ran Flyway against it.**

Read-only check (`BEGIN READ ONLY`, `SELECT` only) of `devpilot-db`:

| Fact | Value |
|---|---|
| `flyway_schema_history` | V1, V10, V11, **V12 "document indexing lifecycle", installed_on 2026-12-02 14:48:25.094**, success |
| When V12 was applied | During Copilot's Phase 13 Maven run (its Surefire reports are timestamped 14:48:16–14:48:42) |
| Checksum | Applied `1596155041` = Flyway CRC32 of the current V12 file → **no drift** |
| Constraint present | `chk_knowledge_document_status` |
| After all of today's runs (5 clean-checkout stages + 2 decision runs) | Still 4 rows, last installed 2026-12-02 14:48:25 → **nothing new applied today** |

In stages 1–3, V12 was a "future" migration from Flyway's point of view and was ignored, so nothing was rolled back or re-applied. I have not modified the local database at any point; my only access was the read-only queries above.

Risk: the next migration (V13) will be applied to `devpilot-db` by **any** `mvn verify`, without anyone noticing. Proposed fix, not implemented (W3): give the test `@ActiveProfiles("test")` and a Testcontainers datasource, as the knowledge ITs already have. The file is project-wide, so agree this with the team first.

---

## 4. Phase 13.1 reliability review (unchanged conclusion)

Reviewed:

- `KnowledgeDocumentLifecycleController` and `DocumentIndexingService`;
- the document and job repositories;
- `stale-after` configuration;
- transaction boundaries and concurrency.

There is **no defect requiring a change.** Each property is backed by an integration test:

- recovery of stale attempts;
- no takeover of a live attempt: fencing tokens, `updatedAt` read back via `getObject(OffsetDateTime)` at full microsecond precision;
- single winner across instances;
- previous index kept at every failure point: embedding, chunk insert, the `INDEXED` update, and the job's `SUCCEEDED` update;
- idempotence;
- retry;
- one-transaction replacement.

Non-blocking follow-ups:

- **R1:** `index()` deadlocks if called inside an existing transaction. No current caller does so.
- **R2:** a job can stay `RUNNING` after a double database fault.
- **R3:** the documented 13.1 limitations: lazy recovery, the threshold must exceed the worst-case indexing time, job matching by start message, and `updated_at` used as the token.

---

## 5. External log content: classification

### 5.1 Method

Every one of the 131 commit candidates was scanned **by content**, not by field name. The scan looked for:

- scrubber markers `<REDACTED_*>`;
- Maven `[ERROR]`/`[INFO]` lines;
- `BUILD FAILURE`;
- javac `X.java:[n]` and `error:` forms;
- Gradle task lines;
- stack frames.

Every structured file (CSV, JSON, JSONL) was also checked for free-text values of 60 characters or more.

| File | External log content? | Classification |
|---|---|---|
| `knowledge/evaluation/cleaned-excerpts-v2.jsonl` | **Yes.** 30 excerpts, about 32k characters (181 redaction markers, 200 Maven lines, 32 javac lines) from Java Build Results logs | **Must remain excluded pending licence verification** |
| `knowledge/evaluation/golden-set-v3-llm-assisted.jsonl` | **Yes.** 30 `logs.excerpt` values, about 30k characters (same excerpts) | **Must remain excluded pending licence verification** |
| `knowledge/evaluation/golden-set-v4-exploratory.jsonl` | **Yes.** 10 `logs.excerpt` values, about 9k characters, marked `redaction_status: AUTOMATIC_ONLY_NEEDS_HUMAN_REVIEW` | **Must remain excluded pending licence verification and human redaction review** |
| `backend/src/test/resources/rag/golden-set.jsonl` | No. 3 synthetic question records | **Synthetic fixture: safe** |
| `scripts/tests/test_golden_set_llm_assist.py` | Only an invented line, `error: cannot find symbol Widget` | **Synthetic fixture: safe** |
| `backend/src/test/java/…/rag/RagPromptBuilderTest.java` | Invented `ghp_abcd…` and `SuperSecretPassword123`, used to assert masking | **Synthetic fixture: safe** |
| No file | (n/a) | Nothing qualifies as **safe with verified licence**: `phase-10-provenance.md` records the Java Build Results data-file licence as **unverified** |

Automatic scrubbing does not grant redistribution rights. The project's own `phase-10-provenance.md` says: "Do not publish, redistribute or score candidate records until dataset rights and source traceability are settled."

### 5.2 Related data without log text

These files are **not** log excerpts, but your decision may still cover them:

- **Own corpus, safe:**
  - `document-candidate-pools-v3.jsonl`: all **1,320/1,320** passages occur verbatim (whitespace-normalised) in the tracked `knowledge/corpus/`.
  - `corpus-snapshot-v2.json`: hashes of the tracked corpus.
- **Candidate metadata derived from the same dataset:** `golden-set-v2.jsonl`, `candidates-needing-review-v2.jsonl`, `qualification-v2.jsonl`, `provenance-registry-v2.jsonl`, `log-screening-summary-v2.jsonl`/`.summary.json`, `root-cause-register-v2.jsonl`, `incidents-qualified-v2.csv`, `human-review-queue-v3/v4.csv`, and `run-phase-11/*` (case IDs and synthetic queries).
  - They contain no log text, no free-text value of 60+ characters beyond short notes, and no reviewer identities; all annotator columns are empty.
  - They do contain public repository names, dataset-relative log paths, SHA-256 hashes and error categories.
  - The provenance rule's wording ("candidate records") arguably covers them. The risk is lower (facts and identifiers), but it is your call (W1b).
  - The Java harness needs `corpus-snapshot-v2.json`, `document-candidate-pools-v3.jsonl` and `run-phase-11/retrieval-evaluation-cases.json`. The Python tests need `golden-set-v2.jsonl` (only for `test_missing_query_uses_marked_synthetic_v2_category`).

### 5.3 New defect: `document-candidate-pools-v4.jsonl` is corrupted

The file is not JSONL. It is a 192-line French Markdown document, "# Phase 12 — RAG Socle Finalization & End-to-End Validation", which is your Phase 12 prompt. It was last modified 2026-12-02 14:15, during Phase 12.

- The real file is an output of `scripts/prepare-mini-golden-set-v4.py`.
- No test, harness or script reads it. It is only mentioned in `README.md`.
- **It must not be committed.**

**Restoration (proposal, not done):**

- The generator rewrites Golden Set v4 and its report at fixed paths, and it needs the git-ignored `datasets/` source logs.
- So restoration means running it in an isolated full copy that includes `datasets/`, checking that the regenerated `golden-set-v4-exploratory.jsonl` is **byte-identical** to the current one (proving determinism), and then copying **only** the pool file back.
- A first attempt in a scratch copy without `datasets/` produced well-formed pool rows, but the generator failed source validation ("source log missing"), so that attempt proves nothing.

---

## 6. Proposal: reproducible Python tests with synthetic fixtures (not implemented)

**Current dependency.** `scripts/tests/test_retrieval_evaluation.py` uses the real dataset in three places:

- `setUpClass` reads `golden-set-v4-exploratory.jsonl[0]`, so all 15 tests in the class error if the file is missing;
- `test_jsonl_loader_and_schema_validation` expects 10 valid v4 rows;
- `test_missing_query_uses_marked_synthetic_v2_category` reads `golden-set-v2.jsonl` via `DEFAULT_V2`.

The tests that use the sample are:

- `test_invalid_and_duplicate_cases…`
- `test_missing_query…`
- `test_human_qrel_with_unknown_source_reference…`
- `test_human_qrels_require_case_and_each_passage_review_evidence`
- `test_qrels_require_human_validation_not_automatic_status`

`test_golden_set_llm_assist.py` uses only inline synthetic data. **The Java harness does not depend on v2, v3 or v4** (§2.3, "Excerpts excluded": harness green).

**Proposed change.** Test files only; no production script, schema or Java change.

1. Add `scripts/tests/fixtures/golden-set-synthetic.jsonl`:
   - 3 records written **from scratch against `golden-set-v3.schema.json`**, not derived from real records, so no external text can carry over;
   - IDs `syn-0001`…`syn-0003`;
   - `snapshot_id` = the committed `corpus-snapshot-v2.json` ID;
   - obviously invented excerpts (e.g. `[ERROR] Failed to execute goal … (synthetic)`) with matching `excerpt_sha256`;
   - `query` omitted in one record, to exercise the synthetic-query path;
   - qrels shaped to satisfy the three qrel tests.
2. Add `scripts/tests/fixtures/golden-set-v2-synthetic.jsonl`: v2-shaped rows for the same IDs with an invented `expected.observed_error` category, so `resolve_query` can build "How can I diagnose … build?".
3. In `test_retrieval_evaluation.py`:
   - point `setUpClass`, `test_jsonl_loader_and_schema_validation` and `test_missing_query…` at the two fixtures (module constants `FIXTURES / …`);
   - change the expected count from 10 to 3.

   Every assertion keeps its meaning. `test_frozen_corpus_snapshot…` keeps using the real, committed snapshot.
4. **Unchanged:**
   - `scripts/retrieval-evaluation.py`: `DEFAULT_INPUT` still names v4, so real exploratory runs still use the local file;
   - the Java harness;
   - Golden Sets v1–v4.
5. **Verification before proposing a commit:**
   - validate both fixtures with `jsonschema` in an isolated venv;
   - run the Python suite with v3/v4 **present** and **absent** (clean checkout), expecting 27 OK both times;
   - re-run the content scan on the fixtures, expecting 0 redaction markers;
   - run a full clean-checkout `verify`.

---

## 7. Decisions needed

| ID | Severity | Item | Recommendation |
|---|---|---|---|
| **W1a** | **Blocker (commit 2)** | 3 excerpt files: licence unverified, redaction automatic only (§5.1) | Keep them untracked. Approve §6 so the Python tests stay reproducible. |
| **W1b** | Decision | Candidate metadata files (§5.2) | Commit them (needed by the harness/tests; no log text), or hold them under the provenance rule. If held, the Java harness's inputs `run-phase-11/retrieval-evaluation-cases.json` and `document-candidate-pools-v3.jsonl` would need the same synthetic-fixture treatment. |
| **W1c** | **Blocker (commit 2)** | `document-candidate-pools-v4.jsonl` corrupted (§5.3) | Exclude it now. Restore it later via the isolated regeneration in §5.3. Optionally keep your Phase 12 prompt elsewhere. |
| **W2** | Decision | Formal acceptance of V12 | Technical review is clean (§3.1). V12 is already applied locally with a matching checksum. |
| **W3** | Medium (outside this commit) | `DevpilotBackendApplicationTests` runs Flyway against the local `devpilot-db` (§3.2) | Fix separately, agreed with the team. Until then, any new migration is auto-applied locally by `mvn verify`. |
| W4 | Low | Synthetic `ghp_…` fixture vs GitHub push protection | If a push is blocked, mark it as a test fixture. |
| W5 | Low | R1/R2 (§4) | Follow-up issue |
| W6 | Low | No automated test that V12 rejects invalid statuses | Small IT later |
| W7 | Info | `scripts/golden-set-llm-assist.py` hardcodes the team's Azure **endpoint hostname** (`DEFAULT_BASE_URL`). It is not a credential; the same host is already committed in `application.yml` at HEAD. | Optionally read it from the environment. |
| W8 | Info | Untracked personal artifacts could be added by accident later | Optionally add `__pycache__/`/`*.pyc` to `.gitignore` (with approval) |

---

## 8. Exclusions, secrets and ownership: verified

**Excluded, and absent from every manifest:**

- `devpilot-source.zip`, `lot5.pdf`, `lot7_8.pdf`;
- `scripts/__pycache__/` (4 files) and `scripts/tests/__pycache__/` (2 files);
- the 3 excerpt files and the corrupted pool v4 (W1a, W1c).

Already git-ignored: `.env`, `.idea/`, `**/target/`, `*.log` (including `run-phase-11/maven-run.log`), `datasets/raw|extracted`, `java-build-results.tar.gz`.

**Secrets:**

- No OpenAI, AWS, GitHub or Slack token; no JWT; no private key; no `*.openai.azure.com` host. The only `ghp_` match is the synthetic fixture.
- **`application.yml` (HEAD and working tree):** `password` and all three `api-key` entries are environment placeholders (`${POSTGRES_PASSWORD}`, `${AZURE_OPENAI_API_KEY}`). This was checked by structure, without printing the values.

**Personal data:**

- No email addresses or IP addresses.
- No reviewer or annotator identities (the columns are empty).
- The only personal-name match is a teammate's first name inside the Azure resource hostname (W7), which is already in HEAD.

**Teammate-owned areas:**

- No `config/SecurityConfig`, `agent/`, `ai/`, `controller/` or `mcp-servers/` path appears in any manifest, and those areas have **0** working-tree changes.
- The only shared file, `backend/src/main/resources/application.yml`, has one hunk: it adds `devpilot.knowledge.indexing.stale-after: PT15M`.

**Line endings:** the "LF will be replaced by CRLF" warnings are harmless. `core.autocrlf=true` and `.gitattributes` mean the index stores LF.

---

## 9. Proposed commit sequence

The grouping follows the real dependencies:

- **Retrieval and RAG share commit 1:** `HybridRetrievalIT` imports `internal.rag`.
- **Phases 13 and 13.1 share commit 4:** 13.1 rewrote the same files, and the Phase 13 intermediate state no longer exists.
- **Commit 2 moves to the end** because it is blocked. The order 1 → 3 → 4 → 5 is verified (§2.3).

| # | Message | Files | Purpose | Status |
|---|---|---:|---|---|
| 1 | `feat(knowledge): add hybrid retrieval and grounded RAG answers` | 51 | Phases 7–8: lexical, vector and RRF retrieval, reranker, context builder, grounded generation, citations, abstention, `/api/knowledge/ask`, with tests | Ready |
| 3 | `test(knowledge): add knowledge engine end-to-end integration test` | 2 | Phase 12 E2E and report | Ready |
| 4 | `feat(knowledge): add document indexing lifecycle with crash recovery` | 19 | Phases 13 and 13.1: V12, lifecycle endpoints, fenced claims, stale recovery, configuration, tests, docs | Ready (after W2) |
| 5 | `docs(knowledge): add handover and pre-commit audit reports` | 2 | Audit trail, including the corrections | Ready |
| 2 | `feat(knowledge): add retrieval evaluation harness and evaluation data` | 53 now (+ fixture files after §6) | Phases 10–11 | **Blocked:** W1a, W1b, W1c and the §6 approval |

Each message ends with the repository's attribution trailer.

**Staging rule.** Run `git add -- <explicit paths>` from Appendix A. Never use `git add .`. Before each commit, compare `git diff --cached --name-only` with the manifest.

---

## 10. Files modified by this audit

Markdown only; no source changed.

- `knowledge/evaluation/pre-commit-audit-report.md`: this file, rewritten.
- `knowledge/evaluation/copilot-to-claude-handover-report.md`: §7, correction note on local database access.
- `knowledge/evaluation/phase-13.1-regression-recovery-report.md`: §6, the same correction.

All scratch work (clean-checkout stages, logs, a throwaway venv with `jsonschema`) stayed in the session's temporary directory, outside the repository. Git state: 140 changed paths (13 modified, 127 untracked), nothing staged, HEAD `abd30bc`.

---

## Appendix A: Exact commit manifests

### Commit 1: retrieval and RAG (51)

```
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/CandidateFusionService.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/CandidateReranker.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/ContextBudgetExceededException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/ContextPassage.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/HybridRetrievalException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/HybridRetrievalService.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/JdbcLexicalChunkSearch.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/KnowledgeContext.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/KnowledgeContextBuilder.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/LexicalChunkSearch.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/LexicalSearchHit.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/ReciprocalRankFusion.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/RepositoryVectorChunkSearch.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/RetrievalCandidate.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/RetrievalRequest.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/RrfCandidateReranker.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/SearchFilters.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/retrieval/VectorChunkSearch.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/CitationValidator.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/GeneratedAnswer.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/GroundedAnswerGenerator.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/GroundedGenerationException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/GroundedPrompt.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/InvalidCitationException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/InvalidGeneratedAnswerException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/PromptBudgetExceededException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/RagAnswer.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/RagAnswerService.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/RagGenerationException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/RagPromptBuilder.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/RagQuestion.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/SpringAiGroundedAnswerGenerator.java
backend/src/main/java/ma/ensias/devpilot/knowledge/api/AnswerCitation.java
backend/src/main/java/ma/ensias/devpilot/knowledge/api/RagAskRequest.java
backend/src/main/java/ma/ensias/devpilot/knowledge/api/RagAskResponse.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/web/RagAskController.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/KnowledgeChunkRepository.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/JdbcKnowledgeChunkRepository.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/CandidateFusionServiceTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/HybridRetrievalIT.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/HybridRetrievalServiceTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/KnowledgeContextBuilderTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/ReciprocalRankFusionTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/RetrievalContractTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/retrieval/RrfCandidateRerankerTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/CitationValidatorTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/RagAnswerServiceTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/RagPromptBuilderTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/SpringAiGroundedAnswerGeneratorTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/TestGroundedAnswerGenerator.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/web/RagAskControllerTest.java
```

`JdbcKnowledgeChunkRepository` and `KnowledgeChunkRepository` also carry Phase 13's self-contained `countByDocumentId`.

### Commit 3: Phase 12 end-to-end (2)

```
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/KnowledgeEngineEndToEndIT.java
knowledge/evaluation/phase-12-finalization-report.md
```

### Commit 4: indexing lifecycle, Phases 13 and 13.1 (19)

```
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/domain/DocumentStatus.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/embedding/DocumentChunkEmbeddingService.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingResult.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingService.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/indexing/DocumentIndexingFailedException.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/IngestionJobRepository.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/JdbcIngestionJobRepository.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/KnowledgeDocumentRepository.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/persistence/JdbcKnowledgeDocumentRepository.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/web/KnowledgeDocumentLifecycleController.java
backend/src/main/java/ma/ensias/devpilot/knowledge/api/DocumentIndexingResponse.java
backend/src/main/java/ma/ensias/devpilot/knowledge/api/KnowledgeDocumentStatusResponse.java
backend/src/main/resources/db/migration/V12__document_indexing_lifecycle.sql
backend/src/main/resources/application.yml
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/indexing/KnowledgeIndexingAndRetrievalIT.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/web/KnowledgeDocumentLifecycleControllerTest.java
knowledge/knowledge-engine.md
knowledge/evaluation/phase-13-indexing-lifecycle-report.md
knowledge/evaluation/phase-13.1-regression-recovery-report.md
```

### Commit 5: audit reports (2)

```
knowledge/evaluation/copilot-to-claude-handover-report.md
knowledge/evaluation/pre-commit-audit-report.md
```

### Commit 2: evaluation harness and data (blocked; 53 files now, plus §6 fixtures and test change once approved)

Files marked ‡ are subject to W1b.

```
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RetrievalEvaluationCase.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RetrievalEvaluator.java
backend/src/main/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RetrievalMetrics.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RagGoldenSetValidationTest.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RetrievalEvaluationHarnessIT.java
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/evaluation/RetrievalEvaluatorTest.java
backend/src/test/resources/rag/golden-set.jsonl
scripts/golden-set-llm-assist.py
scripts/map-retrieval-results-to-pool.py
scripts/prepare-golden-set-v2-candidates.py
scripts/prepare-mini-golden-set-v4.py
scripts/qualify-golden-set-v2.py
scripts/retrieval-evaluation.py
scripts/tests/test_golden_set_llm_assist.py
scripts/tests/test_retrieval_evaluation.py
scripts/validate-golden-set-v2.py
knowledge/evaluation/README.md
knowledge/evaluation/candidates-needing-review-v2.jsonl            ‡
knowledge/evaluation/candidates-rejected-v2.csv                    ‡
knowledge/evaluation/corpus-snapshot-v2.json
knowledge/evaluation/document-annotation-adjudication-v2.csv
knowledge/evaluation/document-annotation-annotator-a-v2.csv
knowledge/evaluation/document-annotation-annotator-b-v2.csv
knowledge/evaluation/document-candidate-pools-v3.jsonl
knowledge/evaluation/golden-set-v2.jsonl                           ‡
knowledge/evaluation/golden-set-v2.schema.json
knowledge/evaluation/golden-set-v3.schema.json
knowledge/evaluation/human-review-queue-v3.csv                     ‡
knowledge/evaluation/human-review-queue-v4.csv                     ‡
knowledge/evaluation/incidents-qualified-v2.csv                    ‡
knowledge/evaluation/log-screening-summary-v2.jsonl                ‡
knowledge/evaluation/log-screening-summary-v2.summary.json         ‡
knowledge/evaluation/phase-10-annotation-protocol.md
knowledge/evaluation/phase-10-evaluation-protocol.md
knowledge/evaluation/phase-10-provenance.md
knowledge/evaluation/phase-10-quality-report.md
knowledge/evaluation/phase-10.3-qualification-report.md
knowledge/evaluation/phase-10.4-coverage-report.md
knowledge/evaluation/phase-10.4-llm-assist-protocol.md
knowledge/evaluation/phase-10.4-quality-report.md
knowledge/evaluation/phase-10.5-mini-golden-set-report.md
knowledge/evaluation/phase-11-evaluation-architecture.md
knowledge/evaluation/provenance-registry-v2.jsonl                  ‡
knowledge/evaluation/qualification-v2.jsonl                        ‡
knowledge/evaluation/requirements.txt
knowledge/evaluation/retrieval-pool-input-v3.schema.json
knowledge/evaluation/retrieval-results-export-v3.schema.json
knowledge/evaluation/root-cause-register-v2.jsonl                  ‡
knowledge/evaluation/run-phase-11/retrieval-evaluation-cases.json
knowledge/evaluation/run-phase-11/retrieval-evaluation-raw.jsonl
knowledge/evaluation/run-phase-11/retrieval-evaluation-report.md
knowledge/evaluation/run-phase-11/retrieval-evaluation-results.json
knowledge/evaluation/run-phase-11/retrieval-evaluation-summary.csv
```

### Never stage (as of this audit)

```
devpilot-source.zip
lot5.pdf
lot7_8.pdf
scripts/__pycache__/
scripts/tests/__pycache__/
knowledge/evaluation/cleaned-excerpts-v2.jsonl          (W1a: third-party log excerpts)
knowledge/evaluation/golden-set-v3-llm-assisted.jsonl   (W1a)
knowledge/evaluation/golden-set-v4-exploratory.jsonl    (W1a)
knowledge/evaluation/document-candidate-pools-v4.jsonl  (W1c: corrupted, contains the Phase 12 prompt)
```
