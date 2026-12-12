# M7 — actual Android comparative retrieval

Model manager → installed audited E5 package → package actions →
Comparative retrieval benchmark (M7). Explicit action, no download.
Uses the actual Android index class on a new private cache directory,
24 fixed synthetic Markdown notes, verified bytes and one chunk each.
The same index runs FTS4 evidence retrieval and semantic LSH/cosine;
the existing RRF combines their result paths. Each route uses at most
24 candidates, evaluates first five, and never modifies normal search.

14 fixed questions in Russian/English/cross-language: 12 answerable
with two graded relevant documents each (2 and 1), two without gold.
No-gold hits are counted separately from answerable macro quality:
Recall@5, Precision@5 (fixed denominator 5), MRR@5, graded nDCG@5.
Duplicate/unknown paths and malformed counts fail. SHA-256 binds exact
corpus, queries, grades and limits. The benchmark reports model load,
FTS indexing, embedding+indexing, one warmup and one timed execution
per query. E5 time includes query embedding and semantic lookup;
hybrid is measured component sum plus fusion, not a separate wall-clock
query. Report p50/p95 over 14 questions, not repeated latency trials.
No factuality/abstention claim for no-gold hits.

Existing E5-RANK-M7 synthetic device QA exercises this same runner with
fixed artificial vectors, not real weights or a semantic quality score.
The old small E5 real-weight probe remains available. No persisted
measurements, automatic activation, personal data or network. Cleanup
of the fresh cache is attempted in finally; process death may leave
synthetic cache only. Cooperative cancellation and existing isolated
worker lifecycle; deadline checked between operations.

## Acceptance outstanding
- Physical Android execution with each installed audited E5 variant,
  exact model/manifest/corpus SHA and copyable report; no results yet.
- Larger corpus, repeated timing, 760/20k stress comparisons and real
  LSH quality against exhaustive cosine; current 24-note fixture not
  representative of scale.
- Run the implemented paired M5/M6 experiment on a device. Compare its fixed FTS12 shortlist separately from the E5/RRF report.
- Document resource/thermal measurements and establish quality thresholds
  before enabling any new search provider.

## M6 comparison
The previous three routes are retained, plus matched FTS4/12 and M6
reranking of that exact shortlist. The M6 rank feature means lexical
rank, so neither the RRF list nor the 24-candidate list substitutes
for the actual FTS12 query. Separate six-topic training fixture
(orchid care, clay firing, guitar tuning, ceramic glaze, solar eclipse,
metal corrosion) uses 24 documents, actual FTS4 order, two positive
and two negative rows per query, source-byte verification, production
excerpt and feature code and production grouped split: 16 training,
8 internal validation. Topics, source identities and normalized exact
texts/queries differ from the 14-query external test. Test gold is
used only for scoring; training is repeated from the fixed fixture
in each run, no persistent model or personal checkpoint access.
Report both matched routes, internal validation F1, fit time, training
corpus SHA, external candidate recall ceiling, nDCG@5 paired wins/
ties/losses on 12 answerable queries. Quality warning on any external
aggregate decrease or internal F1/balanced accuracy decrease. Same
candidate set includes no-gold queries (not a threshold/abstention).
M6 latency is FTS12 time plus feature extraction and ranking, excludes
one-time training. These are exploratory synthetic measurements;
small-corpus success is not a production acceptance criterion.
Actual device and real E5 run NOT RUN. The M5 path below shares this fixture. Larger-scale validation remains open.

## M5 paired neural route
Installed approved reranker → M7 neural ranking comparison. Separate
isolated synthetic FTS12 index, same corpus/queries as E5 report,
independent synthetic M6 training. All three methods use exactly
the same byte-verified FTS12 shortlist per query. Worker receives
only numeric fixed fixture IDs, reconstructs bounded prompts, runs
one model load, up to 168 pairs, 900s watchdog, foreground cancel.
No arbitrary text, no weights downloaded by benchmark. Reports
Recall/Precision/MRR/nDCG@5, no-gold counts, paired wins/ties/losses,
candidate recall ceiling, M5 load/M6 fit, score kind and corpus/
weight hashes. M5 timing is FTS verification plus native pair times
and ranking, not full wall-clock/Binder latency. Separate E5/RRF
report uses same corpus but different candidate sets. No real-weight
measurements yet. Not an activation gate.
