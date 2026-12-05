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

## Follow-up: opt-in encrypted checkpoint
The session-only mode remains the default. Three explicit actions save,
load or delete a single checkpoint per selected canonical shared vault.
Save replaces the previous checkpoint; load replaces session labels/model
only on success. Delete clears the stored checkpoint and session; ordinary
session reset does not delete storage. The codec saves hashes, numerical
features, labels and optional weights, not raw query/path/excerpt. Version
is the SHA-256 of the exact plaintext schema-v1 payload (including fit
time), not a security proof or readiness flag. Device-local AES-256-GCM
AndroidKeyStore key, root-specific AAD, AtomicFile, bounded reads.
No automatic backup or portability; uninstall/key loss can make it
unrecoverable. Restored labels are historical snapshots, not fresh
source verification. No guarantee of physical secure erasure or
anti-rollback against privileged filesystem access. The model may be
compared independently but cannot be applied to search. Multi-version
history, portable migration, rollback/application and real device
keystore/restart/lock tests remain open. No automatic training.

## Follow-up: version history and evaluated preview
The single-checkpoint format above is now read-compatible legacy.
Save writes one encrypted, bounded history (three distinct versions,
newest first) in the same AtomicFile and with the same key/root AAD.
No eager conversion. A malformed/authentication-failed existing record
is not treated as empty; explicit deletion is necessary. Save deduplicates
by exact version digest, moves it to the front, and evicts the oldest
when full. Load opens a version list and separately confirms replacement
of the session; saved history is unchanged. Save the restored version to
promote it. Clear session leaves stored versions; delete removes all
stored versions and session. Revoked examples may remain in older
historical versions until all are explicitly deleted; no secure erase.

Separate comparison of the exact fitted/restored model is required before
a preview, and F1/balanced accuracy may not decrease on its small holdout.
Preview is a manual query, same up-to-12 fresh byte-verified indexed
excerpts, model feature score and stable ties in lexical order. Show old
rank, new rank and score; recheck current source before showing excerpt.
It is not a calibrated probability or evidence that general search
improves. Changing labels/model invalidates evaluation; restore needs
fresh compare. No ordinary search provider, production apply/rollback,
automatic training, cloud or journal writes. Physical Keystore, restart,
root/lock and UI acceptance remain NOT RUN.
