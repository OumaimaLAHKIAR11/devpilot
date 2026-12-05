# Phase 10 — Golden Set quality report

## Status and scope

**Verdict: GOLDEN SET PARTIELLEMENT PRÊT.**

The evaluation schema, annotation procedure, metric definitions, reproducible candidate selection and validation scripts are in place. The 30 v2 lines are traceable local **candidates**, not human-verified gold labels. They must not be used to claim retrieval or RAG quality.

## Dataset/source comparison

| Source | Provenance / size verified in this phase | Structure and technical families | Existing labels / license | Quality, limitations and intended use |
|---|---|---|---|---|
| LogChunks | Zenodo DOI `10.5281/zenodo.3632351`; published description: 797 Travis logs, 80 repositories, 29 languages. Original archive is not local. | Real Travis CI logs; error spans, keywords and structural categories. | Failure-span/category labels; CC BY 4.0 as stated by the Zenodo record. These labels are not RAG qrels. | Best first incident source once the archive and case-to-log mapping are available. Current v1 has only three repositories and no locally verifiable original logs. |
| GHALogs | Project repository and Zenodo record `10154920`; no archive downloaded. Published scale: 116k workflows, 25k repositories, 20 languages, 513k runs, 2.3m steps; metadata archive about 1.06 GB and logs archive about 142.3 GB. | GitHub Actions workflow/run/step metadata and logs; strong CI-family coverage. | CC BY-SA 4.0 listed in Zenodo metadata; verify upstream log/repository-specific reuse conditions. No independent qrels established here. | Select incidents from metadata and retrieve only approved logs. Full download is unnecessary and was not performed. |
| Java Build Results | Local root archive `java-build-results.tar.gz`, 35,362,021 bytes; extracted manifests align with the cited article DOI `10.3390/data5030086`. Authoritative source URL, archive checksum and exact data-file license were not verified. | 2016: 7,264 rows; 2020: 7,233. Repository, status, build-tool flags, timestamps, categories/types and compiler message, plus corresponding `.fail`/`.pass` logs. Maven/Gradle/Java build scope; not evidence for Docker, GitHub Actions, Spring or JUnit incidents. | Build pass/fail and category/type metadata; dataset license unverified. Article license is not inferred as the data license. | Suitable only as a candidate source pending license, log-review, root-cause and redaction checks. Thirty unique Maven/Gradle failure logs were selected without copying excerpts. |
| Indexed documentation | Ten local Markdown documents: 3 Maven, 2 Docker, 2 GitHub Actions, 1 Java, 1 Spring Boot and 1 JUnit. Front matter contains source URLs and versions/titles. | Short runbooks covering all five requested families at a shallow level; no general Gradle runbook. No corpus release manifest or stable chunk/offset export was identified. | Documentation source links are present; per-document reuse terms and exact indexed snapshot still need recording. | This corpus—not upstream source logs—is the basis for document relevance labels. Freeze exact file/chunk hashes before qrel annotation. |

## Existing and new case counts

| Inventory | Cases | Family/source composition | Answerability/root causes | Passages / split / quality state |
|---|---:|---|---|---|
| Existing `golden-set-v1.jsonl` | 20 | All labeled LogChunks; Java; `square/retrofit` 8, `ReactiveX/RxJava` 6, `iluwatar/java-design-patterns` 6 | 10 `answerable`, 10 `unanswerable`; root-cause adjudication and original-log traceability remain unverified | Existing relevant-doc IDs are present, but not a blinded, independently pooled qrel set. No source SHA or independent annotator evidence was verified. Preserve v1; re-audit before using it. |
| `golden-set-v2.jsonl` | 30 | Java Build Results only: Maven 16, Gradle 14; 15 from each source year (2016 and 2020); 30 unique repositories and log hashes; zero repository overlap with v1 | All 30 `unassessed`; no verified root causes or human-approved queries | 0 qrels; all splits `unassigned`; excerpt absent pending redaction; all dataset licenses unverified. Candidate-only. |
| Local GHALogs incident cases | 0 | No logs selected or downloaded | Not assessed | No cases to annotate. |

The v2 candidate error-category inventory is: documentation generation 4; build-file parsing/interpretation 4; external program execution 4; file not found 4; configuration 4; Java compilation 4; dependencies 4; non-Java compilation 2. These are source metadata categories, not confirmed root causes.

## Coverage and quality tables

| Required family | v2 real incident candidates | Indexed documents present | Adjudicated incidents |
|---|---:|---:|---:|
| Maven / Gradle | 30 | Maven coverage; no dedicated general Gradle runbook | 0 |
| Docker | 0 | 2 | 0 |
| GitHub Actions | 0 | 2 | 0 |
| Java / Spring Boot | 0 separate from Maven/Gradle candidates | 2 | 0 |
| Automated tests | 0 | 1 JUnit runbook | 0 |

| Annotation / split criterion | Current verified count |
|---|---:|
| v2 qrels at relevance 0 / 1 / 2 | 0 / 0 / 0 (none annotated; not negative labels) |
| v2 `SUPPORTS` / `CONTRADICTS` / `CONTEXT` | 0 / 0 / 0 |
| v2 independently double-annotated cases | 0 |
| v2 adjudicated causes | 0 |
| v2 development / validation / test / unassigned | 0 / 0 / 0 / 30 |
| v2 duplicate case IDs / repositories / log SHA-256 | 0 / 0 / 0 |
| v2 overlap in repository names with v1 | 0 |
| Existing manual-review CSV rows still pending | 56 |
| Rejected data / measured duplicate incident rate | Not measured; event/fork correlation checks remain outstanding |

## What is and is not validated

- The v2 JSONL parses and all 30 records validate against `golden-set-v2.schema.json`; the validator confirms unique IDs and log hashes and verifies each local candidate log hash. `corpus-snapshot-v2.json` records the ten corpus document hashes and their front-matter source/version metadata.
- Python syntax checks pass for both helper scripts; `git diff --check` passes.
- These checks establish file shape and local byte identity only. They do **not** establish licensing, safe redaction, incident independence, correct root causes, useful queries, qrel relevance, answerability, or representative sampling.
- The candidate generator intentionally stores no raw excerpt. It records source paths/hashes, and marks query, answerability, qrels, license review, annotation, and split as pending/unverified.
- v1's 20 rows and 10/10 answerability counts were checked without modifying the file. The original source logs and source-to-record mapping were not available to independently validate those judgments.
- No benchmark metrics are reported. The retrieval and RAG protocols are specified in `phase-10-evaluation-protocol.md`; meaningful results require adjudicated cases and a frozen test split.

## Phase 10.2 — Required work before evaluation

1. Verify and record authoritative archive URLs, checksums, and data-file reuse terms for Java Build Results; obtain/verify the LogChunks archive and map each v1 record to its original incident.
2. Select real incidents for Docker, GitHub Actions, Java/Spring and automated tests from traceable sources. Use GHALogs metadata for a small, permission-checked sample; do not download its full logs archive.
3. Validate source/build identifiers, repository/fork/event relationships and duplicate incidents; reject or quarantine cases that cannot be distinguished.
4. Review selected raw logs for secrets and personal data, create minimal redacted excerpts, and have a human approve redaction before inclusion.
5. Freeze the indexed corpus, document versions, chunker/index version, per-document hashes, chunk offsets and passage hashes. Record upstream documentation terms.
6. Formulate diagnostic queries and verify observed errors, immediate/root causes, alternatives, fixes and resolution evidence using human evidence. Keep uncertain causes ambiguous.
7. Build a blinded passage pool from lexical, vector, hybrid, independent manual and official-documentation searches; have two anonymous annotators label relevance 0/1/2, relation and answerability, then adjudicate and report agreement.
8. Deduplicate/group by repository, forks and correlated incidents; assign development/validation/test by group and freeze test before tuning. If independent groups are insufficient, report the limitation rather than claim a statistically robust split.
9. Run the v2 validator, including final-mode quality gates; resolve every failure. Then execute the four retrieval comparisons under the frozen corpus, query set, filters and context budget and publish per-case and aggregate results with the experiment manifest.

Until these steps are complete, the required 30-case cross-family, human-annotated evaluation set is **not validated**.

Phase 10.3's follow-up verified local archive-member hashes and matching build
metadata for all 30 candidates, but did not resolve data licensing, human
privacy review, root causes, qrels or splits. Its per-case qualification state
and annotation workbooks are in `phase-10.3-qualification-report.md`.
