# Refactoring implementation and validation log Nov 22

Date: 22 November 2026

This document records the refactoring work discussed and implemented in this chat. It covers the investigation of stalled history analysis, timeout containment, reusable workers, parallel scheduling, restart recovery, compact UI changes, and validation. AI commit explanation changes are outside this document's scope.

## Final architecture

Refactoring jobs and results remain in PostgreSQL. Git remains the source of commit evidence. The backend coordinates detection without running the detector inside HTTP requests.

```text
Git sync / history request                 Explicit Analyze / Retry
           |                                         |
           v                                         v
    History job queue                         Manual job queue
           |                                         |
  Configurable history pool                 One manual worker
  default: two workers                              |
           |                                         |
  One active history job                     Separate reusable
  per repository, enforced                   detector JVM
  by a database repository lease
           |
  Reusable detector JVM per pool thread
           |
           +------ validated complete output --------+
                               |
                     Atomic result persistence
                               |
                    Coverage and commit endpoints
                               |
                       Timeline and file UI
```

At the default configuration, one backend instance can run two history analyses for different repositories and one manual analysis concurrently. The number of history processes grows with the configured pool size, not with the total number of registered repositories. Processes start lazily when their worker receives work.

The repository lease applies to history work. Manual work has separate capacity and may analyze a different commit in a repository whose history worker is busy. Atomic job claims prevent both workers from owning the same active commit job.

## Initial problem and findings

The UI repeatedly requested coverage while appearing not to start analysis. Investigation distinguished missing jobs from queued work:

- Coverage reports existing jobs and their results. Reading coverage does not run RefactoringMiner.
- The history endpoint queues missing reachable commits for the selected branch.
- The frontend calls history when the returned job count is smaller than the branch's commit count.
- Pending jobs already exist in the queue; another history request is not required merely because analysis is incomplete.

For `assetviewer`, the database initially contained all 107 jobs: 106 pending and one running. A JVM thread dump showed the active detector spending time in RefactoringMiner statement matching. The queue was held behind that analysis, rather than waiting for a missing history request.

The running backend also had not applied the workspace's V7 job lease migration at the first inspection. That existing lease-recovery implementation was reviewed and V7 was subsequently verified against the local database.

## Detection containment and failure handling

### Evolution of the implementation

1. Added a configurable timeout using RefactoringMiner's timeout overload so a slow commit would not hold the history queue indefinitely.
2. Logs subsequently showed that timed-out detector code could continue briefly after the timeout returned. The same expensive commits were also automatically retried.
3. Moved detection into an isolated child JVM, initially starting one JVM per commit. The parent could forcibly terminate the process at the deadline.
4. Replaced per-commit JVM startup with reusable supervised worker JVMs. Each coordinator thread now reuses its process across successful analyses.

The final implementation uses parent-supervised process termination, rather than relying on the detector library to honor thread interruption.

### Current worker protocol

`RefactoringDetector` maintains a worker session per coordinator thread. Each session owns a temporary directory, a child process, and request/result files.

- The backend writes a request to a temporary file, then atomically publishes `request.json`.
- The worker reads the request and analyzes the selected SHA from the local Git repository.
- The worker writes complete output to a temporary result file, then atomically publishes `result.json`.
- The backend reads the result and removes it before sending another job through that session.
- Healthy worker JVMs remain available for the next commit, reusing loaded classes and parser infrastructure.
- Timeout, process failure, malformed output, or interruption causes the session to be discarded. A replacement process starts on the next job.
- A discarded process is killed and reaped before that coordinator starts another analysis.
- The child watches its stdin connection and exits if its parent disappears. Backend shutdown also closes tracked worker sessions.

The worker entry point is handled by `BackendApplication` before Spring starts. Detector workers therefore do not start an HTTP server or connect to the database. Both normal Maven/IDE classpaths and the packaged Spring Boot jar are supported. The earlier one-shot worker entry remains supported.

The child environment excludes credential variables and inherited JVM agent options. The Java heap limit does not limit all native allocations.

### Results and failures

Only complete detector output is persisted as a successful result. Root commits return an empty result because there is no parent to compare. For merge commits, analysis explicitly uses the first parent, matching the saved parent SHA.

A timeout is saved as `FAILED` with a `TIMEOUT:` error prefix. It means the commit has not been fully analyzed; it must not be interpreted as zero refactorings.

Failed detector jobs no longer automatically repeat. Explicit retry resets the failed job to pending, clears its error, marks it as manually requested, and optionally assigns a longer per-job deadline. Cached completed results remain readable without running another detector.

## Parallel execution and repository scheduling

### Manual requests

The original single worker meant that a manual retry could wait behind history work or delay later history jobs. Manual requests now have their own single-thread executor and reusable JVM. History and manual workers claim separate job classes using `requested_explicitly`.

A manual retry runs alongside history analysis when manual capacity is free. Multiple manual requests share the manual queue; they do not create an unbounded number of processes.

### Fairness and the history pool

A later investigation found that restart recovery was working, but the old global oldest-first ordering kept choosing jobs from an earlier repository. The local database showed an `ecs-survivors` backlog while all 39 jobs for the new Java repository, `minecraft-lunar`, were waiting.

Repository scheduling was first changed to favor repositories with the least recent analysis activity. It was then extended to a configurable history pool so different repositories can progress concurrently.

Each history claim now:

1. Selects an enabled repository with eligible history jobs and an available or expired repository lease.
2. Locks the candidate repository using PostgreSQL row locks with `SKIP LOCKED`.
3. Atomically assigns a repository claim token and lease, with a lease check on the update itself.
4. Claims a job belonging to that repository and assigns the same token to the job.

Other history workers can claim other repositories, but cannot claim a second history job from a repository with an active lease. Least-recently-served ordering remains useful when more repositories are queued than the pool can run at once.

Job and repository leases last one minute and are renewed approximately every ten seconds. Completing a claim clears the corresponding repository lease. An interrupted analysis remains recoverable through lease expiry after restart. Claim-token checks prevent an expired owner from saving results over a newer owner.

## SQL binding bug corrected during the work

The first version of the split queues passed the claim UUID before the manual/history boolean, although the SQL expected the boolean first. PostgreSQL rejected the query with `operator does not exist: boolean = uuid`.

The binding order and test expectations were corrected. The final query declares its inputs in a `parameters` CTE: boolean first, UUID second. Both manual and history claim SQL were checked against PostgreSQL after the correction.

## Database migrations

| Migration | Purpose | Verification in this chat |
| --- | --- | --- |
| V7 | Adds `claim_token` and `lease_expires_at` to refactoring jobs | Applied and verified locally; this migration already existed in the workspace when investigated |
| V8 | Adds nullable per-job `timeout_seconds`, constrained to 1–300 | Applied and verified locally |
| V9 | Adds repository-level `refactoring_claim_token` and `refactoring_lease_until` | Implementation added; equivalent claim behavior checked with temporary PostgreSQL tables; normal backend restart applies the migration |

No saved results were intentionally deleted or reset as part of the investigations. SQL scheduling verification used temporary tables and/or rolled-back transactions. Temporary verification servers did process eligible local jobs under the normal analysis limits and were stopped afterward.

## Configuration

| Environment variable | Default | Meaning |
| --- | --- | --- |
| `REFACTORING_TIMEOUT_SECONDS` | 60 | Normal per-commit deadline; valid range 1–300 seconds |
| `REFACTORING_MAX_HEAP_MB` | 768 | Maximum Java heap per detector JVM; minimum 128 MB |
| `REFACTORING_HISTORY_WORKERS` | 2 | Concurrent history workers; valid range 1–8 |

One additional worker is reserved for manual requests. Increasing the history pool increases possible JVM and native memory use. These limits are per backend instance, while database ownership checks coordinate claims across instances.

The Spring scheduling pool was set to three threads so a slow repository sync would not starve refactoring dispatch or AI scheduling. A separate executor handles lease renewal. Dispatch also runs periodically, approximately every 15 seconds, to recover or discover eligible queued work.

## API and network behavior

All routes below begin with `/api/repositories/{repoKey}`.

| Method and route | Behavior |
| --- | --- |
| `GET /refactoring/settings` | Loads the repository toggle |
| `PATCH /refactoring/settings` | Saves the repository toggle |
| `GET /refactorings/coverage?branch=...` | Reads progress and available results for the selected branch |
| `POST /refactorings/history?branch=...&preferredSha=...` | Queues missing reachable branch commits; does not repeat completed detection |
| `GET /refactorings/{sha}` | Reads a job and its saved refactorings; absent analysis returns no content |
| `POST /refactorings/{sha}` | Explicitly requests commit analysis |
| `POST /refactorings/{sha}/retry?longer=true` | Retries a failed commit in the manual queue with a 300-second deadline |

Coverage polling continues while branch jobs are pending or running. Timeline playback and commit selection should not repeatedly restart history scheduling. Background detection does not create browser network requests of its own.

Turning the repository toggle off prevents new automatic history claims. It does not cancel an already active detector. Explicit manual requests remain a separate path.

## Compact UI changes

The first diagnostic UI displayed analyzed/pending/failed totals and a verbose selected-commit error row. At the user's request, this was simplified:

- Commits with detected refactorings retain orange timeline dots.
- Failed commits use matching red dots that jump to the commit.
- The selected failed commit shows a compact flag and icon-only retry button beside its summary.
- `ErrorFlag.tsx` and its stylesheet provide a reusable component with hover details and accessible labels.
- The retry icon requests the five-minute manual retry.
- The extra status rows were removed and commit-summary padding was reduced.
- Failed commits do not count as successfully analyzed progress.

The frontend result cache was also adjusted to compare cached job status against coverage status, avoiding reuse of a stale failed result after retry. Manual requests refresh coverage tracking so retry progress can be observed.

## Supporting build and test corrections

To make validation reproducible, this chat also corrected:

- `FileDiff` path fallback to use `newPath` or `oldPath` instead of a nonexistent `path` property.
- The repository header metrics prop to accept the summary fields it actually displays.
- Vite environment type declarations through `vite-env.d.ts`.
- Stale sync-test mocks to match `getCommitsForSync` and the current credential-aware fetch signature, including a check that sync queues refactoring work.
- Maven Surefire configuration to load Mockito as a Java agent, avoiding self-attachment failures under the observed Java 25 environment.

## Validation performed

Backend test runs passed after the final pool implementation. The frontend production build passed after the UI changes. SQL whitespace checks also passed.

Tests and direct checks covered:

- Real Java class rename detection with before/after source locations.
- Reuse of one process across repeated successful analyses.
- Killing a deliberately hanging worker before returning a timeout.
- A problematic `assetviewer` commit timing out while a later quick commit could still be analyzed.
- Queue continuation after timeout, without automatically requeuing failed jobs.
- Per-job extended retry deadlines.
- Concurrent history workers and a separate manual worker while history analysis remains busy.
- Packaged Spring Boot worker execution without starting the server.
- PostgreSQL parameter types for manual and history claims.
- Repository fairness: a new repository gets a turn before the older backlog monopolizes the queue.
- Pooled repository claims: two repositories can be claimed, a further history claim cannot select either active repository, and an expired claim can be recovered.

The repository-specific detector test is conditional on `gitlapse.test.repository` pointing to the local `assetviewer` Git directory. Default test runs skip that optional fixture-dependent test. Database claim checks were performed directly with temporary PostgreSQL fixtures; they are not an automated database integration suite.

## Investigation of TypeScript and Vue performance

The installed dependency is RefactoringMiner 3.1.6. `assetviewer` is a Vue/TypeScript project with 107 commits. One repeatedly slow commit changed only two files, with 30 additions and two deletions; its changed TypeScript file was approximately 486 lines. Stack traces located the expensive work in nested-function and statement matching.

Upstream release notes include JavaScript/JSX improvements, so the detector is not simply Java-only. However, equivalent performance and complete Vue single-file-component support were not established. No alternative detector version was benchmarked or adopted in this chat.

Process reuse removes repeated JVM startup overhead. Isolation, deadlines, pooling, and explicit retries improve containment and responsiveness. None of those changes proves that the underlying TypeScript/Vue matcher issue is resolved or that every commit will complete within five minutes.

Remaining investigation:

1. Measure parsing and matching time independently on the same slow commits.
2. Verify exactly which TypeScript and Vue content 3.1.6 analyzes.
3. Compare another compatible version using the same commits and resource limits.
4. Measure throughput and memory use under realistic concurrent repositories.
5. Extend automated database tests to exercise simultaneous claims from separate connections.

Upstream references checked during the discussion:

- [assetviewer repository](https://github.com/prometheusreengineering/assetviewer)
- [RefactoringMiner 3.1.6 release](https://github.com/tsantalis/RefactoringMiner/releases/tag/3.1.6)
- [RefactoringMiner API documentation](https://github.com/tsantalis/RefactoringMiner/blob/master/documentation/api.md)

## Main implementation files

- `backend/src/main/java/com/timelapse/backend/service/refactoring/RefactoringAnalysisService.java`: queues, scheduling, claims, renewals, retries, and persistence.
- `backend/src/main/java/com/timelapse/backend/service/refactoring/RefactoringDetector.java`: reusable supervised JVM sessions and deadlines.
- `backend/src/main/java/com/timelapse/backend/service/refactoring/RefactoringWorker.java`: detector process loop and complete-result protocol.
- `backend/src/main/java/com/timelapse/backend/service/refactoring/RefactoringResult.java`: process-boundary result records.
- `backend/src/main/java/com/timelapse/backend/BackendApplication.java`: worker entry point before Spring startup.
- `backend/src/main/java/com/timelapse/backend/controller/RefactoringAnalysisController.java`: analysis and retry routes.
- `backend/src/main/resources/db/migration/V7__refactoring_job_leases.sql`, `V8__refactoring_job_timeout.sql`, and `V9__repository_refactoring_leases.sql`: persistence changes.
- `backend/src/main/resources/application.properties`: scheduling and worker limits.
- `backend/src/test/java/com/timelapse/backend/service/refactoring/`: detector and coordinator tests.
- `frontend/src/pages/RepositoryPage.tsx`: coverage flow, cache refresh, selected-commit flag, and retry action.
- `frontend/src/components/TimeLine.tsx` and styles: markers and progress.
- `frontend/src/components/ErrorFlag.tsx` and styles: reusable compact error indicator.
- `frontend/src/components/CommitSummary.tsx` and styles: inline flag placement and compact spacing.
- `frontend/src/api/refactoring.ts`: explicit extended retry request.

## Activation

Restart the normal backend to load the final code and apply pending Flyway migrations, including V9. Refresh the frontend for the compact UI changes. Existing completed results remain available; pending jobs and expired active claims are handled by the configured workers. This chat did not deploy the changes to a production server.


## 30 November 2026 — persistent fair history turns

V11 introduces a database sequence ticket per repository instead of inferring history
priority from general job timestamps. Each history claim consumes one commit turn and
moves the repository to the tail. Repository leases still prevent simultaneous history
jobs for the same repository. Running commits finish or time out before the next turn.

Idle repositories receiving new work join the tail. Repeated enqueue requests do not
reset an already waiting repository's turn. Manual requests use separate capacity and
do not affect history turns. Tickets persist across restarts and coordinate backend
instances through the shared database. A partial index supports active history lookup.

One commit per turn avoids large-repository monopolization; this equalizes opportunities,
not CPU time. The default remains two history workers plus one manual worker. Supporting
100 users does not mean launching 100 JVMs: waiting time still depends on detector time
and configured capacity. Tune concurrency only after measuring deployment CPU/memory.
Fairness is per repository, not per account. Existing least-recent-job scheduling in the
earlier sections describes the implementation before this change.

RefactoringFairnessTest exercises production SQL with 100 queued repositories, late
arrivals, manual activity isolation, idle rejoining, simultaneous claims, and expired
lease recovery. Set REFACTORING_TEST_DB_URL to a disposable PostgreSQL database; tests
create and drop isolated schemas. They are skipped when the variable is absent.
Restarting the backend applies V11 automatically through Flyway.
