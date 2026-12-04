# Phase 5 On-demand explanations

Implemented 23 November 2026.

Phase 5 covers all explanation targets in the reference table: commits (Phase 4), file snapshots, file changes, file evolution, repositories, and date/commit ranges. All generation is explicitly requested. Browsing, changing a revision, filtering, or playing the timeline makes no generation calls.

## Controls

- **Explain ▾** is beside the selected file viewer and offers File, Changes and Evolution. The file is explained at the selected commit, including files unchanged in that commit.
- **Explain repo** is in the repository header. It explains the head of the selected branch.
- **Explain range** is always beside the timeline controls. Its dialog offers Dates or Commits; date fields are initialized from the timeline date filters. Dates are inclusive UTC calendar dates; author, message, category, and tag filters do not change the period's scope.
- Explanations use the existing compact dialog, close button, and retry icon. Invalid ranges and empty periods show a short message without using the provider. Temporary overload, provider quota and timeout failures have short messages.

## Evidence and caching

All targets use the explicit AI service and the existing V10 cache. No additional database migration is required.

| Target | Cache identity | Evidence |
| --- | --- | --- |
| File | Repository, FILE_SNAPSHOT, SHA and path, provider/model/prompt profile | Selected file contents, bounded to 12,000 characters; binary files rejected |
| Repository | Repository, REPOSITORY, head SHA, profile | Bounded paths, README and up to 12 recent commit messages/classifications |
| Period | Repository, PERIOD, head SHA and normalized date bounds, profile | Latest 30 matching reachable commits, cached classification where available, and small Git change excerpts |

Results also store an evidence hash. Changing branch head, file path, date bounds or model/profile creates a different cache identity. Identical requests reuse saved results, including after a backend restart and when new generation is disabled by the daily limit.

Period evidence is bounded to about 16,000 characters. The prompt states the full matching count and sampled count and asks the model to disclose partial coverage. Repository evidence is likewise partial, not an exhaustive repository audit. Git evidence remains authoritative; cached AI classification is supplemental.

The AI layer supplies `AI_FILE_MAX_BYTES` (default 48,000) to the generic Git file reader, which streams at most that many bytes of a Git blob rather than loading an arbitrarily large file. It preserves the original file size and marks truncated text. The regular file viewer's API is unchanged.

Quota accounting, explicit public-repository restriction, serialized cache-miss generation and JSON validation remain shared with Phase 4. Failed provider attempts count against the daily budget. Automatic retries/fallback are separate Phase 4 reliability work and were not added here.

## API

`POST /api/repositories/{repoKey}/ai/explain`

Required: `type` and full `sha`.

- `type=FILE_SNAPSHOT&sha=...&path=src/App.java`
- `type=FILE_CHANGE&sha=...&path=src/App.java`
- `type=FILE_EVOLUTION&sha=...&path=src/App.java`
- `type=REPOSITORY&sha=...`
- `type=PERIOD&sha=...&from=2026-10-01&to=2026-10-31`

For a date PERIOD, at least one date bound is required. Alternatively pass both `fromSha` and `toSha`: the start must be an ancestor of the end, and the end must be reachable from the selected branch head. Commit ranges exclude the start and include the end, following Git range semantics. Dates and commit bounds cannot be mixed. An omitted bound is open-ended. Reversed or malformed dates fail before generation. The head SHA anchors reachable history, preventing unrelated branch commits from entering the period.

## Verification performed

- Full backend test suite and frontend production build pass. One optional local-repository fixture test is skipped in a normal test run.
- Explicit AI tests cover inclusive date boundaries, cache reuse and distinct date-range identities, invalid/empty ranges, bounded period sampling, short overload messages, file/repository caching and public/path/binary restrictions.
- A real JGit fixture verifies bounded reads of a 100,000-byte text file, binary detection and missing-file handling.
- Live Gemini generation succeeded for file snapshots, file changes, file evolution, an uncached repository revision, date periods and a commit range on the public minecraft-lunar repository. Repeated file-change, file-evolution and commit-range requests returned identical cached results. The browser verified both range modes and all three file menu options.
- Repeated successful requests matched their saved result with zero additional provider attempts. File/repository results that existed before validation were also reused.
- A separate validation backend was restarted with generation disabled to check persistent cache reads. Normal development-server configuration was not changed.

## Scope boundaries

The original Phase 5 file/repository/period scope is implemented. File-change and file-evolution explanations are implemented. Evolution follows at most 500 first-parent commits and includes at most 20 changes, tracking Git-detected renames backward and stopping at creation. Rename links are similarity-based, not confirmed semantic identity. Code-element lineage, embeddings and semantic search remain separate. Large histories are summarized from bounded evidence, and unavailable providers can still prevent an uncached explanation.

Restart the normal backend and refresh the frontend to activate the new period endpoint and control. Use Explain range directly, or select a file and choose File, Changes or Evolution under Explain ▾.

## Expanded file and range support

FILE_CHANGE uses only the selected file patch against the first parent, including additions/deletions/renames; unchanged files fail without a provider call. FILE_EVOLUTION gathers file-specific patches backward from the selected revision, follows detected renames and stops at creation. Both use their own SHA/path/type cache identities. Commit ranges use head/from/to identities distinct from date ranges.

Tests include real JGit rename/creation history, unrelated-file exclusion, unchanged-file rejection, root-commit diffs, separate file-action caches, ancestry checks, mixed-range rejection and range cache reuse.
