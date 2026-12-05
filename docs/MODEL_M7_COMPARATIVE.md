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
- Separate comparable M5 neural reranker and M6 trained personal model
  using fixed independent training/holdout labels, not private labels.
- Document resource/thermal measurements and establish quality thresholds
  before enabling any new search provider.
