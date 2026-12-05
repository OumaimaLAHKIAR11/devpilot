# Phase 10 — Annotation protocol

## Unit of annotation

The unit is one independently traceable CI/build incident paired with one diagnostic query and one frozen version of the indexed document corpus. A source dataset's error span or keyword label identifies log content; it is not a document-relevance judgment.

## Incident and root-cause record

For each candidate, preserve the upstream dataset and incident identifiers, repository/project group, workflow/build identifier when supplied, source URL or archive locator, raw-log SHA-256, and the collection date. Never replace missing identifiers with invented values. Record the observed failure separately from the immediate cause, verified root cause, alternatives, secondary symptoms, proposed fix, and evidence that the fix resolved the incident. Mark a root cause unknown/ambiguous when logs, configuration, history, documentation, reproduction, or validation do not establish it.

Before quoting a log, review it for credentials, tokens, personal data and private URLs. Store a short redacted excerpt only after human review; otherwise retain a protected local reference and hash. A regex scan is a screening aid, not proof of safe redaction.

## Passage relevance and evidence pool

Freeze the corpus and chunker/index snapshot first. For each incident, create a blinded candidate pool using lexical, vector, hybrid, independent manual search, and relevant official documentation. Deduplicate identical passages, retain the exact document version, full-document SHA-256, passage SHA-256 and offsets, and preserve a chunk ID only as a convenience because chunk IDs can change. Offsets are zero-based, half-open UTF-8 byte offsets in the frozen Markdown file; the passage hash is computed over exactly those bytes. Hide which retrieval method found each passage from annotators. A passage that no system retrieved can still be added by independent search.

Annotate each passage on this scale:

- **0 — Not relevant:** does not help diagnose or resolve this incident.
- **1 — Context / indirect:** provides useful background or an indirect diagnostic clue, but is not sufficient evidence by itself.
- **2 — Direct evidence:** directly supports a diagnostic step, cause, or resolution applicable to the case.

Add exactly one primary relation per qrel: `SUPPORTS`, `CONTRADICTS`, or `CONTEXT`. A contradiction is a relation to a stated hypothesis or case fact, not an instruction to discard the passage. Record a human justification. Do not infer semantic claim support from a matching chunk ID.

## Answerability and ambiguity

Assess answerability only against the pinned corpus:

- `answerable`: the corpus contains sufficient, applicable evidence for a bounded answer.
- `unanswerable`: after documented independent search, it does not contain sufficient evidence.
- `ambiguous`: multiple materially plausible explanations remain, the corpus contains conflicting evidence, or the source incident itself cannot be resolved.
- `unassessed`: candidate state only; never included in benchmark metrics.

Record which evidence is necessary and why missing evidence prevents a reliable answer. The LLM's prompted abstention is not an annotation rule or an independent contradiction detector.

## Independent review and adjudication

Two people independently annotate relevance, answerability, and root-cause confidence where feasible. Use anonymous annotator IDs. Report raw agreement and a chance-corrected agreement statistic for ordinal relevance (weighted Cohen's kappa for two raters; state missingness and prevalence caveats); report answerability agreement separately. Adjudicate every answerability/root-cause disagreement and a random, predeclared sample of relevance disagreements. Preserve original ratings and the adjudicated label; never overwrite disagreement.

LLM suggestions may be used only as explicitly labeled drafts. A human must verify and approve every qrel, cause, and answerability label before adjudication.

The Phase 10.3 CSV workbooks enumerate every current case/document pair (30 × 10) without a retrieval-method column. These are blank tasks, not automatic annotations. Annotators must add the query, exact passage offsets/hash, grade, relation, certainty and justification. The adjudication workbook has separate fields for both independent ratings and the adjudicated result; preserve the original ratings.

## Quality gates

Reject or hold a case if its source cannot be traced, the log is unavailable or unreviewed for secrets, the incident duplicates or correlates with another case, the root cause is asserted without evidence, a qrel lacks stable passage identity, or no independent annotation has been completed. An empty qrel list is meaningful only after documented search and a human-reviewed `unanswerable` label.
