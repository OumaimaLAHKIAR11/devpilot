# Phase 13.2: test independence and commit preparation

| | |
|---|---|
| Date | 2026-12-05 |
| Branch / HEAD | `feature/knowledge-ingestion` / `abd30bc` (unchanged) |
| Scope | Make the automated tests independent of unlicensed third-party CI-log excerpts, verify everything from clean checkouts on disposable databases, and prepare the commit manifests. |
| Git | Nothing staged, committed or pushed. |

## 1. Verdict

**`READY_TO_COMMIT`**, for the 120 files in the five commits of §7. They need your explicit authorization first.

That verdict covers only those five commits. Kept out of Git on purpose:

- the 3 third-party excerpt files;
- the corrupted pool v4;
- the 11 dataset-metadata files.

They are excluded, not blocked: nothing in the build or the tests needs them (§4).

## 2. Files changed in this phase, and why

| File | Change | Why |
|---|---|---|
| `scripts/tests/fixtures/golden-set-v3-synthetic.jsonl` | **New**, 3 records | Fabricated v3 cases (`synthetic-case-0001`…`0003`) replacing the dependency on `golden-set-v4-exploratory.jsonl` |
| `scripts/tests/fixtures/golden-set-v2-synthetic.jsonl` | **New**, 3 records | Matching v2 rows with an invented `observed_error` category, replacing the dependency on `golden-set-v2.jsonl` |
| `scripts/tests/fixtures/README.md` | **New** | States that the fixtures are synthetic and why they exist |
| `scripts/tests/test_retrieval_evaluation.py` | Modified (untracked; part of commit 2a) | Loads the fixtures; tests detailed in §2.2 |
| `knowledge/evaluation/phase-13.2-test-independence-report.md` | **New** | This report |
| `knowledge/evaluation/pre-commit-audit-report.md` | Status note added | Points to this report |

Not changed:

- production code;
- the public API;
- migrations: V12 untouched, no V13;
- `scripts/retrieval-evaluation.py`: its `DEFAULT_INPUT` still names the local v4 file for real exploratory runs;
- the Java harness;
- Golden Sets v1–v4, the 3 excerpt files, pool v4, the 11 metadata files: none were deleted, moved or edited;
- `SecurityConfig`, Agents IA, MCP, teammates' files;
- `devpilot-source.zip`.

### 2.1 How the fixtures were made

The fixtures were written from scratch by a one-off generator outside the repository.

- **Nothing copied from real data.** No value was copied or derived from any dataset record. Every excerpt starts with `[SYNTHETIC FIXTURE - NOT A REAL LOG]` and uses `example`/`Synthetic*` names.
- **Computed hashes.** Each `excerpt_sha256` and `source_hash` is the SHA-256 of the invented text.
- **Real snapshot reference.** `corpus_snapshot` points at the committed `corpus-snapshot-v2.json`.
- **Nothing invented that could be mistaken for a benchmark:**
  - `relevant_passages` and `root_cause_hypotheses` are empty;
  - `generated_analysis` is `NOT_GENERATED_NO_LLM_CALL`;
  - there is no reviewer, and no claim of human review.
- **Schema validity.** Both files validate against their schema (`jsonschema` 4.26, with format checking): 0 errors.
- **Content scan, 0 hits:** redaction markers, emails, IPv4 addresses, tokens, Azure hosts, URLs, real case IDs.

### 2.2 Test changes: no assertion weakened

| Test | Before | After |
|---|---|---|
| `setUpClass` | `sample` = real v4 row 0 | `sample` = synthetic row 0; also reads the committed snapshot ID |
| `test_jsonl_loader_and_schema_validation` | real v4: 10 valid, 0 skipped | fixtures: 3 valid, 0 skipped, **now also checked against the corpus snapshot ID** |
| `test_missing_query_uses_marked_synthetic_v2_category` | real v4 and v2; prefix, suffix and source checks | Same three checks on the fixtures, **plus the exact query string** |
| `test_invalid_and_duplicate…`, three qrel tests | Copies of `sample` | Unchanged code; `sample` is now synthetic |
| **New** `test_case_from_another_corpus_snapshot_is_skipped` | (none) | `CORPUS_SNAPSHOT_MISMATCH` path |
| **New** `test_synthetic_query_names_the_build_tool_or_falls_back` | (none) | Maven, Gradle and `Java` fallback; missing v2 source gives `MISSING_QUERY_AND_SOURCE_CATEGORY` |
| **New** `test_local_exploratory_golden_set_is_valid_when_present` | (none) | Keeps the original real-data assertion (10 valid, 0 skipped), now also checking the snapshot and that every case resolves a query. **Skipped, with its reason shown, when the local research data is absent.** |

Mutation check: changing the snapshot ID in the v3 fixture makes `test_jsonl_loader_and_schema_validation` **fail**, as it should. The fixture was restored afterwards.

## 3. Verification results

### 3.1 Environment and isolation

All `AZURE*` and `OPENAI*` variables were removed (0 left), so no external LLM call could happen.

**Clean checkouts.** Each state was rebuilt outside the repository: `git archive HEAD` plus the manifest overlays.

**Disposable database for the plain context test.**

- `DevpilotBackendApplicationTests` is a plain `@SpringBootTest` with no Testcontainers (see `pre-commit-audit-report.md` §3.2). It was pointed at a **disposable** `pgvector/pgvector:pg16` container (`devpilot-p132-verify`, `127.0.0.1:55433`) through `SPRING_DATASOURCE_*` environment variables.
- `POSTGRES_PASSWORD` was **unset**, so it could not fall back to the local database. No file was changed for this.
- The other integration tests use `@DynamicPropertySource`, which takes precedence over environment variables, so they kept their own Testcontainers databases.

### 3.2 Python tests

| Run | Excerpt files | Result |
|---|---|---|
| Working tree | **Present** (real v2, v3, v4 files on disk) | **Ran 30, OK**: 0 failures, 0 errors, 0 skipped; the real-data test ran and passed |
| Clean checkout, state 2a | **Absent**; none of the 4 files exist (checked) | **Ran 30, OK (skipped=1)**: only `test_local_exploratory…`, reason "local research data (not in Git) is unavailable" |
| Clean checkout, final state | **Absent** | **Ran 30, OK (skipped=1)** (same) |
| Final state + the 11 metadata files (real v2 present, v4 absent) | Absent | **Ran 30, OK (skipped=1)** |
| Mutation (wrong snapshot ID in fixture) | Absent | **FAILED (failures=1)**: `test_jsonl_loader_and_schema_validation`, as expected |

Before this phase, the same "absent" run errored in `setUpClass` and only 12 tests ran.

### 3.3 Maven `verify` from clean checkouts (offline, `-o -B`)

| State | Unit (Surefire) | Integration (Failsafe) | Build |
|---|---|---|---|
| Stage 2a: HEAD + commits 1, 2a | 142 run, 0 failures, 0 errors, 0 skipped | 44 run, 0 failures, 0 errors, 0 skipped | `BUILD SUCCESS` |
| **Final**: HEAD + commits 1, 2a, 3, 4, 5 | **148** run, 0 failures, 0 errors, 0 skipped | **53** run, 0 failures, 0 errors, 0 skipped | **`BUILD SUCCESS`** |

The 2026-12-05 audit runs on the same code (pre-commit report §2) remain valid for stage 1 (commit 1 alone: 137/43) and for "commits 1, 3, 4, 5 without commit 2" (143/52). Phase 13.2 changed only commit 2's Python tests and data.

**Migrations V1→V12**, as Flyway logged them:

| Database | Migrations |
|---|---|
| Final state: 7 independent Testcontainers databases | Each `Successfully applied 4 migrations … now at version v12`, from empty |
| Stage 2a: 7 Testcontainers databases | V1→V11 (V12 belongs to commit 4) |
| Disposable 55433 database | V1, V10, V11 in stage 2a, then **only V12** in the final state. This is the **V11→V12 upgrade path** your local database took. |

**No log line contains the local port `:5433/`** (exact pattern `[^0-9]5433/`): 0 in both logs. All database URLs Flyway touched were `127.0.0.1:55433/devpilot` or `localhost:<random>/test`.

### 3.4 Phase 11 baseline comparison

`RetrievalEvaluationHarnessIT` ran inside each Maven verify with its default inputs:

- `run-phase-11/retrieval-evaluation-cases.json`
- `corpus-snapshot-v2.json`
- `document-candidate-pools-v3.jsonl`
- all 4 strategies, limit 5, 2 repeats

Its raw output was compared row by row with the committed `run-phase-11/retrieval-evaluation-raw.jsonl`. The key was case, strategy and repetition; the compared value was status, query and the **ordered list of chunk IDs**.

| Run | Rows | Identical | Key sets equal |
|---|---|---|---|
| Stage 2a | 80 / 80 | **80/80** | yes |
| Final state | 80 / 80 | **80/80** | yes |

**The comparison is reproducible.** Two separate clean-checkout runs in this phase, and four more earlier on 2026-12-05 (pre-commit report §2), all produced 80/80 identical rankings. Chunk IDs are name-based UUIDs and ranking is deterministic.

The harness reads none of the excerpt files, pool v4 or the 11 metadata files; it ran in clean checkouts where none of them exist.

### 3.5 Local `devpilot-db`: unchanged

A read-only snapshot (`BEGIN READ ONLY`, `SELECT` only) was taken **before** the runs and compared **after**:

| | Before | After |
|---|---|---|
| `flyway_schema_history` rows | 4 | 4 |
| Highest version | 12 | 12 |
| Last `installed_on` | 2026-12-02 14:48:25.094231 | 2026-12-02 14:48:25.094231 |
| Sum of checksums | 4447196289 | 4447196289 |
| `knowledge_document` rows | 1 | 1 |
| Public tables | `document_chunk`, `flyway_schema_history`, `knowledge_document`, `knowledge_ingestion_job` | identical |

`diff` of the two snapshots: **identical**.

Per-row history (unchanged):

| Rank | Version | Description | Checksum | Installed on |
|---|---|---|---|---|
| 1 | V1 | init | -929483003 | 2026-11-14 16:56:23 |
| 2 | V10 | knowledge foundation | 1829687568 | 2026-11-15 11:36:41 |
| 3 | V11 | knowledge chunk metadata and offsets | 1950836683 | 2026-11-28 15:02:39 |
| 4 | V12 | document indexing lifecycle | 1596155041 | 2026-12-02 14:48:25 |

V12 was applied by Copilot's Phase 13 build, as recorded in the pre-commit report. No migration was run against this database in Phase 13.2.

**Disposable container:** stopped and removed after the runs. 0 containers remain by name or label, and nothing is listening on 55433.

### 3.6 Post-review update

After this report was first written, a review of the commit 2a manifest found the hardcoded Azure endpoint described under R-HOST. That was fixed before commit 2a was made, and each commit state was then re-checked on clean checkouts. Every result below comes from an actual run.

**Fix (part of commit 2a)**

- `scripts/golden-set-llm-assist.py`:
  - `DEFAULT_BASE_URL = ""`;
  - the endpoint comes from `AZURE_OPENAI_BASE_URL` or `--base-url`;
  - `build_provider()` raises an explicit error when none is set;
  - external calls remain opt-in (`--allow-external-provider`).
- New tests in `scripts/tests/test_golden_set_llm_assist.py`:
  - `test_no_provider_endpoint_is_hardcoded`;
  - `test_configured_provider_endpoint_is_used_without_network_call`, which uses a `.invalid` domain and makes no network call.
- None of the 45 commit 2a files contains an Azure hostname.

**Python suite after the fix: 32 tests (previously 30)**

| Run | Third-party excerpt files | Result |
|---|---|---|
| Working tree | Present | Ran 32, OK |
| Clean checkout: `abd30bc` + commits 1 and 2a | Absent (0 present) | Ran 32, OK (skipped=1) |
| Clean checkout: `32d78dd` + commit 4 | Absent (0 present) | Ran 32, OK (skipped=1) |

The skipped test is always `test_local_exploratory_golden_set_is_valid_when_present`, with its reason shown.

**Commit 3 state** (clean checkout: `d28f067` + commit 3)

- `KnowledgeEngineEndToEndIT` ran alone (unit tests excluded): 2 run, 0 failures, 0 errors, `BUILD SUCCESS`.
- The only database was a Testcontainers one; no log line contains `:5433/`.

**Commit 4 state** (clean checkout: `32d78dd` + commit 4; full `./mvnw -o -B verify`)

- Provider variables and `POSTGRES_PASSWORD` were unset. The context test used a disposable `pgvector/pgvector:pg16` database on `127.0.0.1:55434`, removed afterwards.
- Surefire: **148** run, 0 failures, 0 errors, 0 skipped.
- Failsafe: **53** run, 0 failures, 0 errors, 0 skipped. `BUILD SUCCESS`.
  - `KnowledgeIndexingAndRetrievalIT`: 12/12
  - `KnowledgeDocumentLifecycleControllerTest`: 6/6
  - `RetrievalEvaluationHarnessIT`: 1/1
  - `DevpilotBackendApplicationTests`: 1/1
- Flyway applied V1→V12 from empty **8 times**: 7 Testcontainers databases and the disposable one.
- No log line contains `:5433/`.
- Phase 11 rankings: **80/80** identical to the baseline.
- Flyway checksum of `V12__document_indexing_lifecycle.sql`: **1596155041**, equal to the checksum already applied on the local database. The file has not drifted.

**Local `devpilot-db`**

After all these runs, a read-only snapshot is **identical** to the one in §3.5: 4 migrations, highest version 12, last installed 2026-12-02 14:48:25.094231, checksum sum 4447196289, 1 document, 4 tables.

**Commits made by the repository owner**

Each commit's file list was checked against its manifest, and each matches exactly:

| Commit | Hash | Files |
|---|---|---:|
| 1 | `3ea8eef` | 51 |
| 2a | `d28f067` | 45 |
| 3 | `32d78dd` | 2 |
| 4 | `4b19b08` | 19 |

## 4. Dataset isolation

| Files | Reason | Status |
|---|---|---|
| `cleaned-excerpts-v2.jsonl`, `golden-set-v3-llm-assisted.jsonl`, `golden-set-v4-exploratory.jsonl` | Third-party CI-log excerpts, licence unverified, automatic redaction only | Kept local, untracked, unmodified. **Never stage.** |
| `document-candidate-pools-v4.jsonl` | Corrupted: contains the Phase 12 prompt | Kept as is. Do not restore or commit until regenerated from source in an isolated copy that has `datasets/`. |
| 11 metadata files (§7, "never stage") | Derived from the unverified dataset (repository names, log paths, categories). **Exclusion confirmed by you.** | Kept local, untracked, unmodified. **Never stage.** |

**What commit 2a still carries from the dataset.** It holds no log text; a content scan found no redaction marker, Maven/javac error line or email outside code and the synthetic fixture. What it does carry are **opaque case identifiers** `jbr-<year>-<12 hex>` in seven files:

- the 3 blank annotation templates;
- the pool v3;
- the 3 Phase 11 artifacts.

These identifiers are computed by our own `prepare-golden-set-v2-candidates.py` (a truncated hash), not copied from the dataset. The content of those files is ours:

- passages are verbatim from `knowledge/corpus`;
- queries are templates over a category word;
- metrics are computed.

`phase-10-provenance.md` mentions the public dataset's reference URL. I consider these files of verified provenance. If you disagree, they would need synthetic replacements too, and the Phase 11 baseline could no longer be compared.

## 5. Open risks

| ID | Risk | Status |
|---|---|---|
| R-DB | `DevpilotBackendApplicationTests` uses the local datasource. A plain `mvn verify` on a developer machine still runs Flyway against `localhost:5433`, so a future V13 would be auto-applied there. | Not fixed: shared, project-wide test, outside this scope. Mitigated in this phase by environment overrides. **Agree a fix with the team** (`@ActiveProfiles("test")` + Testcontainers). |
| R-V4POOL | Pool v4 is corrupted locally. | Excluded. Regenerate in isolation later. |
| R-LIC | Licence of the Java Build Results data is unverified. | All excerpt and metadata files excluded. Local exploratory runs of `retrieval-evaluation.py` still default to v4. |
| R-ID | Commit 2a contains opaque dataset-derived case IDs (§4). | Judged acceptable; your call. |
| R-GHP | The synthetic `ghp_abcd…` fixture in `RagPromptBuilderTest` may trigger GitHub push protection. | Mark it as a test fixture if a push is blocked. |
| R-HOST | `scripts/golden-set-llm-assist.py` hardcoded the team's Azure endpoint hostname. It was not a credential. | **Resolved** (§3.6): `DEFAULT_BASE_URL` is now empty; the endpoint comes from `AZURE_OPENAI_BASE_URL` or `--base-url`, and `build_provider()` refuses to run without one. Covered by 2 new tests. |
| R-13.1 | R1/R2 from the 13.1 review (nested transaction; job left `RUNNING` after a double DB fault) | Follow-up issues |
| R-V12 | No automated test that V12 rejects invalid statuses | Small IT later |
| R-PYC | Untracked `__pycache__` files could be added by accident | Optional `.gitignore` entry, with approval |

## 6. Verification artifacts

All outside the repository, in the session scratchpad `…/scratchpad/commits/`:

- `run-13-2.sh` and `run-13-2.out`
- `stage2a-maven.log` and `stagefinal-maven.log`
- `localdb-before-13-2.txt` and `localdb-after-13-2.txt`
- manifests `c1.txt`, `c2a.txt`, `c3.txt`, `c4.txt`, `c5-132.txt`, `c2b.txt` (excluded) and `never.txt`
- the fixture generator `make_fixtures.py`

## 7. Commit manifests (120 files)

Stage each commit with `git add -- <paths>` only, never `git add .`. Before committing, check that `git diff --cached --name-only` equals the list.

### Commit 1: `feat(knowledge): add hybrid retrieval and grounded RAG answers` (51)

Unchanged from `pre-commit-audit-report.md` Appendix A, "Commit 1".

### Commit 2a: `feat(knowledge): add retrieval evaluation harness with synthetic test fixtures` (45)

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
scripts/validate-golden-set-v2.py
scripts/tests/test_golden_set_llm_assist.py
scripts/tests/test_retrieval_evaluation.py
scripts/tests/fixtures/README.md
scripts/tests/fixtures/golden-set-v2-synthetic.jsonl
scripts/tests/fixtures/golden-set-v3-synthetic.jsonl
knowledge/evaluation/README.md
knowledge/evaluation/corpus-snapshot-v2.json
knowledge/evaluation/document-annotation-adjudication-v2.csv
knowledge/evaluation/document-annotation-annotator-a-v2.csv
knowledge/evaluation/document-annotation-annotator-b-v2.csv
knowledge/evaluation/document-candidate-pools-v3.jsonl
knowledge/evaluation/golden-set-v2.schema.json
knowledge/evaluation/golden-set-v3.schema.json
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
knowledge/evaluation/requirements.txt
knowledge/evaluation/retrieval-pool-input-v3.schema.json
knowledge/evaluation/retrieval-results-export-v3.schema.json
knowledge/evaluation/run-phase-11/retrieval-evaluation-cases.json
knowledge/evaluation/run-phase-11/retrieval-evaluation-raw.jsonl
knowledge/evaluation/run-phase-11/retrieval-evaluation-report.md
knowledge/evaluation/run-phase-11/retrieval-evaluation-results.json
knowledge/evaluation/run-phase-11/retrieval-evaluation-summary.csv
```

### Commit 3: `test(knowledge): add knowledge engine end-to-end integration test` (2)

```
backend/src/test/java/ma/ensias/devpilot/knowledge/internal/rag/KnowledgeEngineEndToEndIT.java
knowledge/evaluation/phase-12-finalization-report.md
```

### Commit 4: `feat(knowledge): add document indexing lifecycle with crash recovery` (19)

Unchanged from `pre-commit-audit-report.md` Appendix A, "Commit 4". It includes `V12__document_indexing_lifecycle.sql` and the single knowledge hunk in `application.yml`.

### Commit 5: `docs(knowledge): add handover, pre-commit audit and test-independence reports` (3)

```
knowledge/evaluation/copilot-to-claude-handover-report.md
knowledge/evaluation/pre-commit-audit-report.md
knowledge/evaluation/phase-13.2-test-independence-report.md
```

Each message ends with the repository's attribution trailer.

### Never stage

```
devpilot-source.zip
lot5.pdf
lot7_8.pdf
scripts/__pycache__/
scripts/tests/__pycache__/
knowledge/evaluation/cleaned-excerpts-v2.jsonl
knowledge/evaluation/golden-set-v3-llm-assisted.jsonl
knowledge/evaluation/golden-set-v4-exploratory.jsonl
knowledge/evaluation/document-candidate-pools-v4.jsonl
knowledge/evaluation/candidates-needing-review-v2.jsonl
knowledge/evaluation/candidates-rejected-v2.csv
knowledge/evaluation/golden-set-v2.jsonl
knowledge/evaluation/human-review-queue-v3.csv
knowledge/evaluation/human-review-queue-v4.csv
knowledge/evaluation/incidents-qualified-v2.csv
knowledge/evaluation/log-screening-summary-v2.jsonl
knowledge/evaluation/log-screening-summary-v2.summary.json
knowledge/evaluation/provenance-registry-v2.jsonl
knowledge/evaluation/qualification-v2.jsonl
knowledge/evaluation/root-cause-register-v2.jsonl
```

### Checks on the manifests

- 120 proposed paths, all unique, all present on disk.
- Together with the "never stage" entries they account for **every** entry of `git status --short -uall`, with nothing left over.
- 0 paths under `SecurityConfig`, `agent`, `ai`, `config` or `mcp`, and 0 working-tree changes in those areas.
- No credentials or `.env`:
  - `application.yml` uses only `${…}` placeholders;
  - the only token-like strings are labelled test fixtures.
- No personal data: no emails, no reviewer identities, and no IP addresses other than the loopback address of the disposable test database. No Azure hostname remains in the scripts (R-HOST, resolved). The team's hostname is still in `application.yml`, where it predates these commits and was not changed by them.
