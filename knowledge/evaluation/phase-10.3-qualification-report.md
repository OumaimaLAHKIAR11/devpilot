# Phase 10.3 — Qualification, redaction and annotation status

## Verdict

**Golden Set v2 remains a candidate inventory; it is not qualified for benchmark use.** All 30 cases are `NEEDS_REVIEW`. None was rejected because no case failed the local identity checks; none was marked `QUALIFIED` because source licensing, authoritative archive provenance, human privacy review, diagnosis/root cause verification and documentary qrels remain incomplete.

The original `golden-set-v1.jsonl`, source archive, and extracted logs were not modified. The new JSONL excerpts are machine-scrubbed working copies, not a declaration that the logs are safe to publish or redistribute.

## Qualification results

| Check | Result | Interpretation |
|---|---:|---|
| v2 candidates assessed | 30 | All candidate records processed. |
| Local extracted log exists and matches the v2 SHA-256 | 30/30 | Confirms current local bytes match the candidate hashes. |
| Matching log member exists in local `java-build-results.tar.gz` and matches SHA-256 | 30/30 | Confirms internal consistency between the local archive and extracted logs, not the archive's authoritative origin. |
| Unique build metadata row matches repository, failed status, tool and category | 30/30 | Local manifest-to-candidate mapping is consistent. Specific Maven/Gradle and Java versions are not verified. |
| Qualification status | 30 `NEEDS_REVIEW`; 0 `QUALIFIED`; 0 `REJECTED` | License and human-validation gates block qualification. |
| Duplicate repository/log SHA-256 within v2 | 0 / 0 | Exact duplicates not found. |
| Same owner namespace | One group, `52North`, with two separate repositories | A grouping signal only; not evidence that the incidents are correlated. Fork/event/incident correlations were not checked. Keep both in the same future split until checked. |
| Build/workflow run IDs present | 0 | The source table/log paths identify the local records, but no per-run identifier is recorded in this set. |

The local archive SHA-256 is `f2faa655a64e2891f2eb4fffc3c8f92591dc3764723ad800ae7fe577404ebdc1`. The article at [DOI 10.3390/data5030086](https://doi.org/10.3390/data5030086) describes 7,264 logs from 2016 and 7,233 from 2020 and reports the article's CC BY 4.0 license. That article license is **not** treated as the license of the separate data archive. The local archive's source URL and data-file reuse terms remain unverified; its filename/content matching the article does not prove provenance.

## Per-case qualification and disposition files

- `qualification-v2.jsonl`: complete machine-screen record for each candidate, hash and manifest checks, reasons for review, correlation observations and prior-review references.
- `candidates-needing-review-v2.jsonl`: all 30 cases requiring human/source review.
- `incidents-qualified-v2.csv`: header only; zero qualified incidents.
- `candidates-rejected-v2.csv`: header only; zero rejected incidents.
- `provenance-registry-v2.jsonl`: repository, dataset reference, local archive/log hashes, internal member verification, metadata match and earlier review record.

There are 30 `NEEDS_REVIEW` decisions because every candidate has unresolved reuse terms, no authenticated original data acquisition record, no run ID, no human-reviewed redaction, no root-cause verification and no adjudicated documentary qrels. No status is inferred from a category label or from a file being present.

## Existing manual review evidence

The existing `datasets/golden-set-manual-review-reviewed-v2.csv` has 10 rows marked `evidence_status_manual=confirmed` and `distinct_case=yes`, but `answerable=pending`; it has no anonymous reviewer identity or adjudication record. Two rows match current v2 cases by repository and log filename. Their review notes describe observed symptoms and hypotheses, not confirmed root causes. They are retained as **prior review assertions requiring revalidation**, not promoted to validated human annotations. Eight further rows in that CSV overlap v2 candidates but remain `pending`; 20 v2 repositories have no matching row there.

Other review CSVs include pending rows and automated evidence excerpts. They are not treated as ground truth. The per-case provenance registry preserves whether an older review row existed and the fields it recorded, without copying old unredacted excerpts.

## Log inspection and anonymization

`cleaned-excerpts-v2.jsonl` contains one short excerpt per case. The generator selects lines around failure/error markers, truncates at 1,800 characters, and scrubs recognized credentials/tokens, email addresses, URLs, account handles, IP addresses, and common local/system paths. Existing source logs and the tar archive are untouched.

The automated scan found candidate strings matching email, URL, IP-address and local/system-path patterns in the raw logs; no matches for the configured GitHub/AWS/service-token, bearer-token, private-key or credential-assignment patterns were counted. The machine scrubber produced 30 excerpts and a second configured-pattern scan found no residual matches for those token, credential, email, URL or path patterns. These checks are only screening. They do not prove the absence of personal data, unfamiliar secret formats, secrets split across lines, or identifying names in ordinary text. Every excerpt is marked `automatically_scrubbed_not_human_reviewed`, and redistribution is held pending source-license review and human approval.

`log-screening-summary-v2.jsonl` and `log-screening-summary-v2.summary.json` store counts only, not raw matching values. The excerpts remain separate from `golden-set-v2.jsonl`; they have not been treated as redaction-approved records.

## Root-cause evidence

`root-cause-register-v2.jsonl` has one record per candidate. All are `UNKNOWN`; symptom, technical error, immediate cause, root cause, alternatives, solution and resolution evidence remain blank unless supported by a later human review. The source `error_category` is retained as dataset metadata only. In particular, neither a category nor a successful build after a hypothetical fix is accepted as proof of a root cause.

The two overlapping older manual reviews mention symptoms and plausible hypotheses. Their own notes state that the root cause is not proven or that evidence is insufficient; they do not satisfy the `CONFIRMED` standard.

## Documentary annotation work

The frozen local corpus currently has ten documents and a recorded file-hash snapshot. Three independent CSV workbooks were generated:

- `document-annotation-annotator-a-v2.csv`
- `document-annotation-annotator-b-v2.csv`
- `document-annotation-adjudication-v2.csv`

Each independent workbook has 300 blank rows (30 candidate incidents × all 10 corpus documents). This exhaustive document-level checklist ensures a passage is not omitted solely because a retrieval method failed to find it. It is not yet a passage qrel pool: queries, passage byte offsets/hashes, relevance grade, relation, certainty and human justification are blank. No lexical/vector/hybrid result provenance is attached or exposed to annotators. The adjudication workbook is also blank.

The rows are **annotation tasks, not automatic annotations**. No document is assigned a grade 0, 1 or 2; no `SUPPORTS`, `CONTRADICTS` or `CONTEXT` relation is asserted. Human annotators must first write a representative query, locate the exact passage in the frozen document, record zero-based half-open UTF-8 byte offsets and hashes, then independently label and justify it. The exact indexed chunker/index version still needs to be recorded before using chunk identifiers.

## Technical coverage and remaining sources

| Family | Real incident logs available/qualified in this phase | Current corpus documents | Finding |
|---|---:|---:|---|
| Maven / Gradle | 30 local candidates; 0 qualified | Maven-specific documents exist; no general Gradle runbook | Candidates are real-looking build failures with internal source/archive/hash matches, but provenance/license and diagnosis remain unresolved. |
| Docker | 0 | 2 | Only local documentation was found; no traceable Docker incident log corpus was present. |
| GitHub Actions | 0 | 2 | No GHALogs data files are local. The Zenodo record describes 116k workflows/25k projects and lists `runs.json.gz` (about 1.06 GB), `repositories.json.gz` (about 69 MB), and `github_run_logs.zip` (about 142 GB), under CC BY-SA 4.0. No files were downloaded. Dataset-wide licensing does not settle rights for every upstream repository's log. A future selection should choose a small metadata subset, verify run/repository identifiers and upstream terms, then fetch only the selected logs. |
| Java / Spring Boot | Included as Java build candidates only; 0 separately qualified Spring incidents | 1 Java and 1 Spring Boot document | Build logs are not evidence of Spring Boot startup incidents unless the specific log establishes that failure family. |
| Automated tests / JUnit | 0 newly qualified cases | 1 JUnit document | No local test-failure log corpus was identified. v1 includes test-like cases but cannot yet be revalidated against its absent LogChunks archive. |

No additional incident datasets were found in `datasets/extracted`; the local extracted data is limited to the Java Build Results 2016/2020 build-data tree. Do not fabricate other-family incidents from the documentation.

## Human annotation and split state

| Deliverable/state | Count |
|---|---:|
| Candidate incidents | 30 |
| Incidents qualified | 0 |
| Incidents requiring review | 30 |
| Incidents rejected | 0 |
| Existing review rows matching v2 | 10 (2 marked confirmed/distinct in that CSV, answerability pending; not independently validated) |
| Machine-screened excerpts | 30; human redaction approvals: 0 |
| Root causes marked `CONFIRMED` | 0 |
| Human qrels / independently double-annotated cases | 0 / 0 |
| Adjudicated incidents | 0 |
| Incidents usable for final retrieval/RAG evaluation | 0 |
| Development / validation / test assignments | None; all remain unassigned |

Do not split yet. The same-owner `52North` pair should be grouped provisionally; fork, project, commit, event and repeated-incident relationships remain unknown. Group by project/repository/fork/correlated incident only after source identifiers and correlation checks are available. Freeze test after group review and annotation, before any parameter tuning.

## Next actions

1. Establish the data archive's authoritative download/source record and data-specific terms; retain the external record and checksum evidence. Keep article rights and dataset rights separate.
2. Obtain the LogChunks source archive only when authorized, then map v1's repository/build identifiers and excerpts back to source bytes; preserve v1 unchanged.
3. Have a human inspect all 30 machine-scrubbed excerpts and raw logs in a controlled environment, approve or revise redactions, and record anonymous reviewer ID/date. Do not publish excerpts before this gate.
4. Review the 30 failures against complete logs and relevant build/configuration/history evidence. Confirm, qualify as probable, mark ambiguous/unknown, or reject each; do not infer cause from category or compile/build success alone.
5. Revalidate the two prior manual-review rows and other existing candidate files; retain original and adjudicated labels separately.
6. Formulate queries only after incident review. Independently search/assess all relevant corpus documents and add retrieval-produced passages from lexical, vector and hybrid runs to the blinded pool; include manual findings not returned by the engines.
7. Record two independent annotators' grades, relations, justifications and certainty; resolve disagreements through documented adjudication. Update the JSONL only after source, redaction and qrel evidence is accepted.
8. Add targeted Docker, GitHub Actions, Spring and test incidents from traceable/licensed sources. For GHALogs, select metadata first and retrieve only individual approved logs, not the full archive.
9. After correlation analysis, assign repository/project groups to development/validation/test, freeze test, and run final-mode validation before benchmark scoring.

## Limitations

Internal archive-member and CSV consistency proves that the selected extracted bytes match the local archive and metadata rows. It does not authenticate who obtained the archive, when, or under what data terms. Regex redaction is incomplete by design; human review is mandatory. Source diversity is insufficient, qrels and root causes are not adjudicated, the corpus is small, and no statistical split is currently defensible.
