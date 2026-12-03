# Publication and privacy boundary

This repository contains the reusable knowledge-system engine, technical documentation, synthetic fixtures, and a Markor-based Android fork in `third_party/markor/`, with original authorship and upstream licenses preserved. The Android integration candidate is not an accepted production release. No branch or release may contain a personal vault, credentials, account identifiers, imported fragments, generated reports, journals, model memories, or full historical Git objects from private sources.

## Rules for contributions

1. Do not commit private Markdown notes, real-person profile fixtures, `.obsidian` data, `ks.json`, `data/`, `reports/`, `var/`, `.env`, secrets, or environment-specific absolute paths.
2. Use newly invented synthetic text for tests. Copying a sentence from a private note into a test is still disclosure.
3. Add files by explicit allowlist and review each diff, including documentation, screenshots, JSON, comments, and workflows.
4. Test public commits and PRs without access to the author's private files. Never configure a CI workflow that reads personal vaults or privileged tokens from untrusted contributions.
5. If private content is accidentally pushed, removing the file in a later commit is insufficient: it remains in history. Contain the exposure, rotate any exposed credentials, and follow the repository host's history-redaction procedures.

## Boundaries

This is a research prototype. The Android integration candidate combines the client and Python knowledge engine, but CI and synthetic fixtures cannot substitute for real-device UI/SAF, privacy, migration or recovery tests. Automated pattern checks reduce accidental leaks but cannot prove that prose contains no sensitive data. Human review and explicit owner approval remain required before release.
