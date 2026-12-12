# M5 — experimental neural reranking (not yet accepted)

This is the first actual native scoring implementation, not a production
search provider. It shares the manual debug-only ARM64 CPU build from
[MODEL_M4_EXPERIMENTAL.md](MODEL_M4_EXPERIMENTAL.md). The normal APK
contains no llama.cpp binary and neither experiment is enabled in it.

Two exact existing catalog weights: Qwen3 Reranker 0.6B GGUF Q4_K_M
and Q8_0. The official [Qwen model card](https://huggingface.co/Qwen/Qwen3-Reranker-0.6B)
describes last-token yes/no logits and the chat pair format. The
[ggml Q8 conversion](https://huggingface.co/ggml-org/Qwen3-Reranker-0.6B-Q8_0-GGUF)
is a candidate, not an accepted model. A GGUF conversion must provide a compatible causal vocabulary output
or an explicitly labelled Qwen3 rank head (see follow-up below);
no silent substitute with embedding similarity or generated text. Reference scores must be
compared on the same exact prompt and model revision before acceptance.

Model manager → installed eligible reranker → package actions →
experimental neural reranking benchmark → confirm. Separate IPC
request, role and digest allowlist; worker sees only FD, size, hash and
fixed fixture selector. The shared worker watchdog and foreground
cancellation remain unchanged. Single CPU model/context; clear KV state
for each pair. The native result is a fixed 272-byte frame: version
magic, pair count, load milliseconds, then 16 finite double logit
differences with elapsed milliseconds. Raw differences preserve ranking
without sigmoid saturation. No arbitrary prompts or personal notes.

Four fixed queries, four candidates each, Russian, English and
cross-language relevance, two relevant candidates per query and
graded gold. Same candidate sets on both sides: distinct word overlap
(not FTS) versus model score; stable ties retain the baseline order.
Report aggregate nDCG@3, Recall@2, MRR@4, top-1, pair p50/p95 and
model load time; corpus hash includes every exact prompt and grade.
Any decreased aggregate metric produces an explicit warning. A match
or improvement on this tiny corpus is not approval for production.

## Remaining hardware and reference checks
- Inspect the two weight
  conversions for correct causal vocabulary or rank output; compare against
  original Qwen reference yes/no logits and desktop same-GGUF scores.
- Test both variants on ARM64, verify timings, isolation and cancellation,
  model corruption, wrong role, out-of-memory and process termination.
- Check candidate identity, real FTS/hybrid top-K comparison, larger
  graded multilingual hard-negative corpus, ties and per-query errors.
  Establish acceptable quality and latency thresholds before applying.
- Later expose explicit enable/OFF and verified source selection; no
  automatic re-ranking, user-label use or modification of journal now.
M4 and M5 remain partial; no real inference or hardware PASS.

## Native score formats
Pinned llama.cpp conversion/qwen.py writes RANK pooling and labelled
yes/no classifier outputs for newer Qwen3 reranker conversions;
src/llama-graph.cpp applies softmax. Inspect qwen3 architecture,
pooling metadata and classifier labels/count before context creation.
With RANK and exactly two labelled classes, use the sequence
probability of yes (magic 0x44505232, range 0..1, sum check).
With no pooling and no classifier labels, retain causal vocabulary
yes-minus-no logit difference (magic 0x44505231). Reject any
ambiguous head; never interpret a probability as a raw logit.
Both frames retain 16 pairs and the same corpus; report score kind.
Probability saturation can create ties; stable baseline tie order
still applies. Actual metadata of both catalog files and parity
with reference output remain unverified. No real-weight inference
claim. Native compile/packaging gate described in M4.

## Copyable M5 parity evidence
The fixed fixture report now has a copy action with a machine-readable
DPKS-M5-PARITY-V1 suffix: model/corpus SHA, score kind, load time and
16 rows (query/document index, SHA of exact prompt, gold grade,
roundtrip score and pair time). No user notes or prompt content.
Compare two reports of the same model/corpus/prompts with:
```bash
python3 scripts/compare_m5_parity.py android.txt reference.txt --tolerance 0.01
```
The tolerance is chosen explicitly by the reviewer, not a validated
release threshold. Causal logit differences are converted by stable
sigmoid; rank probabilities already share this scale. Report maximum/
mean error and order disagreements outside the tolerance tie region.
Different weight hashes are refused (original HF versus GGUF quality
needs separate quantization-aware validation). A synthetic fixture
match is not production acceptance. Desktop report generation is available below. Paired measurements with real
weights on both systems remain pending.
After a packaging failure in 47574556532, [run 47577780123](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47577780123) verified both debug APKs at `35c766d6`.

## M7 same-corpus comparison
The 16-pair parity fixture remains unchanged. Separate numeric-only
M7 request evaluates actual FTS12 shortlist on the fixed 24-note/
14-query corpus with identical M6 and M5 candidates. One model load,
up to 168 pairs, separate 900s worker deadline. Fixed source text
reconstructed inside worker. See MODEL_M7_COMPARATIVE.md. No personal
data, production search or automatic acceptance; physical test pending.

## Desktop CPU reference for the same GGUF

The offline Linux utility in [scripts/m5_reference](../scripts/m5_reference/)
scores the same 16 bilingual pairs as Android. It accepts no prompt, folder of
notes, remote model ID or URL. Use a local copy of one of the two exact
reranker GGUFs in the Android catalog. Generation weights are incompatible.
No model is downloaded or bundled. Check the model license before use.

Build outside the source tree with a C++17 compiler, CMake 3.22+, Git and
OpenSSL development headers. Use a clean local llama.cpp checkout at
`d3146f2b56c2db4711ac8391871c9e529d1946d7`. Reconfigure in a fresh build
directory when changing the checkout. The build pins the same revision as
the experimental Android adapter.

```bash
cmake -S scripts/m5_reference -B /tmp/dpks-m5-build \
  -DLLAMA_SOURCE=/path/to/llama.cpp -DCMAKE_BUILD_TYPE=Release
cmake --build /tmp/dpks-m5-build --target dpks-m5-reference --parallel 2
/tmp/dpks-m5-build/dpks-m5-reference --fixture
```

The last command checks the corpus identity without opening weights. Its
first line must report SHA-256
`5204fd201f04b5991392359e56f257e76f9b38c1d2f297019d8221afc2e26c8e`.
The other lines identify each prompt and grade. These lines contain no scores.
The Android JVM test independently calculates and checks the same digest.

Save the Android M5 parity export outside the repository. Run the following in
a private scratch directory with enough free space for one copy of the model.
Use the actual file, not a symlink. The reference checks the size and SHA-256
while copying to an anonymous temporary file and loads that snapshot only.
The 180 s scoring budget starts after the copy. A model mismatch, ambiguous
head, invalid output or timeout invalidates the run. Only use a report from
an invocation that returned zero.

```bash
/tmp/dpks-m5-build/dpks-m5-reference --model /path/to/approved.gguf > desktop.txt &&
python3 /path/to/DP_Knowledge_System/scripts/compare_m5_parity.py \
  android.txt desktop.txt --tolerance 0.01
```

The comparison reports score differences and order changes. It exits 0
within the supplied tolerance and 1 for a numerical mismatch. Choose the
tolerance before inspecting results. Record the model and corpus identities,
the exact application revision, both score kinds and the comparison. Reference
timings describe host CPU execution only. A matching report tests portability
of the same conversion. Validation against the original Qwen weights, device
performance and production eligibility remain separate tasks.
