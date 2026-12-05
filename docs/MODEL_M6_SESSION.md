# M6 — temporary manual relevance training

Library → query tools → Personal relevance training. Unlocked shared
Markdown only. Explicit session consent; enter queries, review at most
12 exact byte-verified indexed excerpts per query, mark relevant /
not relevant / skip. The label describes the shown excerpt, not a fact
or full document. Verify current source before adding a label.
No journal, API, automatic background work, persistence or private
encrypted notebook access. Closing the review or leaving the activity
invalidates the session; Java memory is not cryptographically scrubbed.

At most 96 labels; relabel same normalized question/source replaces
previous entry. Undo last label or clear all, invalidating any model.
Only the four numeric features and in-memory identity digests are kept
in the dataset: distinct query-term coverage, distinct excerpt-term
coverage, literal normalized phrase presence and reciprocal lexical rank.
The transient candidate review also holds the exact excerpt and path.
No weight file, raw text export, or new backup schema.

Train requires explicit action. Fixed connected-component split by
normalized question digest, source path digest, or identical source
bytes digest; every third component in collection order is held out.
Minimum 8 train/4 validation, at least two of each train class and one
of each validation class. No repeated split search or label-based
optimization. Fixed 200 full-batch steps, class-balanced logistic
loss, L2 regularization, fixed 0.5 decision threshold. Compare is a
separate action over held-out examples, with precision, recall, F1 and
balanced accuracy against fixed query coverage >= 0.5. No claims of
generalization to paraphrased questions/edited near-duplicate notes.
The tiny holdout is exploratory, not a production benchmark; a user can
choose different queries or change labels after seeing metrics, so it is
not a sealed external test set.

## Remaining gates
Physical Android UI/source-change/root-change/lock/cancel tests NOT RUN.
Ordinary CI validates Java and static contracts, not actual user labels.
Need persistent encrypted/portable training data design, explicit
versioned train/evaluate/apply/rollback, actual FTS/hybrid baseline,
more diverse labels, model import/feature identity, and larger grouped
holdout; no automatic enable, journal writes or decision acceptance.
M6 remains partial.
