# Git Repository Timelapse — Project Guide

A full-stack application for exploring Git repository evolution, commit details, file changes, metrics, and repository monitoring. The COMP 490 proposal also describes future AI-assisted explanations, embeddings, and semantic evolution search; **do not assume these are implemented in the provided source snapshots**.

## Documentation map

- [Backend developer guide](backend/README.md): Java services, REST endpoints, Git extraction, sync, PostgreSQL, and extension points.
- [Frontend developer guide](frontend/README.md): React pages, components, API clients, types, and feature workflows.

## Source snapshots and layout

The supplied archives contain **`src/` directories only**, not complete build roots. Place the backend `src/` under its Spring Boot project root (with `pom.xml` or `build.gradle`), and the frontend `src/` under its React project root (with `package.json`, Vite config, and dependencies). Those root build files were not included; exact installation/build commands and dependency versions cannot be verified from these uploads.

```text
project/
├── backend/
│   ├── src/main/java/com/timelapse/backend/
│   │   ├── controller/   # HTTP entry points
│   │   ├── service/      # orchestration and business logic
│   │   │   ├── git/      # Git extraction, diff, trees, metrics
│   │   │   └── github/   # GitHub integration and webhooks
│   │   ├── dto/          # API data contracts
│   │   ├── entity/       # persisted records
│   │   ├── repository/   # JPA access
│   │   ├── config/       # application configuration
│   │   └── types/        # shared enums
│   ├── src/main/resources/db/migration/
│   └── src/test/java/
└── frontend/
    └── src/
        ├── pages/       # routed screens
        ├── components/  # UI building blocks
        ├── api/         # HTTP calls
        ├── types/       # TypeScript contracts
        ├── App.tsx      # routes
        └── config.ts    # API and GitHub App URLs
```

## Runtime architecture

```text
React pages and components
         ↓
frontend/src/api/* → Spring Boot controllers → services
                                              ├── git/* → Git repository data
                                              ├── github/* → GitHub API/webhooks
                                              └── JPA → PostgreSQL (Flyway schema)
```

Git remains the authoritative source of commit history; PostgreSQL stores repository and monitoring state. The proposal describes incremental synchronization of the tracked default branch, using polling, signed webhooks, or a GitHub App installation as triggers.

## Local setup checklist

1. Restore the complete frontend and backend project roots (the uploaded archives omit build manifests).
2. Start PostgreSQL and create the database/user configured in `backend/src/main/resources/application.properties` (defaults: database `git_timelapse`, user `timelapse`). Avoid committing real credentials.
3. Set backend environment variables as needed: `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `REPOSITORIES_DIRECTORY`, `REPOSITORY_POLL_INTERVAL_MS`, `FRONTEND_ORIGIN`, `GITHUB_APP_ID`, `GITHUB_APP_PRIVATE_KEY`, `GITHUB_WEBHOOK_SECRET`, `GITHUB_APP_SLUG`.
4. Start Spring Boot using the project's actual Maven/Gradle setup; the backend configuration assumes port 8080 unless overridden. Check `GET /health`.
5. Configure the frontend `VITE_API_BASE_URL` (default `http://localhost:8080`) and optional `VITE_GITHUB_APP_INSTALL_URL`; start Vite using the frontend project's actual package scripts (typically `npm install` then `npm run dev`). The backend CORS origin defaults to `http://localhost:5173`.
6. Open the frontend and test repository listing, repository selection, commit navigation, and sync.

**Note:** The supplied frontend API helper should be reviewed when configuring the base URL: it uses `fetch(endpoint)` directly in the snapshot, so verify that callers provide full URLs or that a development proxy is configured.

## How to navigate a request

For a UI feature, start at `frontend/src/App.tsx`, open the matching `pages/*Page.tsx`, trace its `components/` and `api/` imports, then follow the requested backend URL to `controller/`, `service/`, and the relevant `dto/` or Git/JPA implementation.

## Adding a feature end-to-end

1. Describe the user interaction and the required Git/database information.
2. Define or extend the backend DTO and controller endpoint; put Git operations in `service/git/` and orchestration in `service/`.
3. Add a Flyway migration if persistence changes; avoid modifying migrations already applied.
4. Add a typed frontend API function under `src/api/` and matching types under `src/types/`.
5. Implement the page/component and connect loading, error, and empty states.
6. Add backend unit/integration tests and verify the complete user flow manually; add frontend tests if the full project has a test runner.
7. Update the relevant README, including configuration and endpoint changes.

## Scope and implementation status

The uploaded source shows repository pages, commit/timeline UI, metrics, GitHub integration, Git extraction, polling/webhook sync, and PostgreSQL migrations. The proposal additionally plans LLM commit interpretation, pgvector embeddings, semantic search, and advanced summaries. Treat proposal items as roadmap until corresponding source code and tests exist.

## Suggested first reads

`frontend/src/App.tsx` → `frontend/src/pages/RepositoryPage.tsx` → `frontend/src/api/commits.ts` → `backend/.../controller/CommitController.java` → `backend/.../service/git/GitCommitService.java`.







# Phase 2 integration

The archives contain the **src/** trees only (no Maven `pom.xml` or Gradle build files), so the dependency must be added to the existing backend build file:

```xml
<dependency>
  <groupId>com.github.tsantalis</groupId>
  <artifactId>refactoring-miner</artifactId>
  <version>3.0.11</version>
</dependency>
```

RefactoringMiner may require JitPack as a repository depending on the chosen release/build environment; confirm the artifact coordinates against the project's dependency resolution.

Copy the updated `backend/src` into the backend project. Flyway migration V5 creates analysis jobs and results. The frontend remains unchanged for Phase 2.

REST API (repository UUID in place of `{repoKey}`):

- `GET /api/repositories/{repoKey}/refactorings?limit=50&offset=0` — job summaries.
- `GET /api/repositories/{repoKey}/refactorings/{sha}` — job and saved results.
- `POST /api/repositories/{repoKey}/refactorings/{sha}` — explicitly request analysis, even when toggle off.
- `POST /api/repositories/{repoKey}/refactorings/{sha}/retry` — retry failed analysis.

On Git sync, newly processed commits are queued only when the repository toggle is on. Processing is asynchronous and backed by PostgreSQL. A scheduled worker claims queued jobs. Detector failures and timeouts require an explicit retry; expired leases recover jobs interrupted by a stopped backend. The DB uniqueness constraint avoids duplicate analysis for the same repository/SHA. When the toggle is off, automatic jobs are not claimed. Previously completed results remain readable.

`GET /refactorings/coverage?branch=...` reports existing jobs; `POST /refactorings/history?branch=...` queues missing jobs for that branch. Pending jobs are already queued, so they do not need another history request. Each queue reuses a supervised JVM across commits, with a hard per-commit deadline (`REFACTORING_TIMEOUT_SECONDS`, default 60 seconds, maximum 300) and a Java heap limit (`REFACTORING_MAX_HEAP_MB`, default 768 MB; native allocations are separate). A timed-out or failed process is killed and reaped; the next job starts a replacement worker. Healthy workers remain alive between jobs, avoiding repeated JVM and parser startup. Only fully completed output is persisted; a timeout is never recorded as an empty detection result. Failed jobs do not automatically repeat. The selected commit's Retry with more time button calls `POST /refactorings/{sha}/retry?longer=true` for one explicit attempt with a five-minute deadline. The worker command supports Maven/IDE launches and the executable Spring Boot jar. Migration V7 adds renewable leases so interrupted jobs can be recovered after a restart. Three scheduler threads keep repository polling from starving refactoring dispatch.

## Known limitations / validation

- Process-isolation tests cover a real Java class rename with source locations, forced termination of a hanging worker, and queue continuation after a timeout. Timeouts still mean that analysis of that commit is incomplete; increasing the deadline does not guarantee a result.
- Merge commits are analyzed explicitly against their first parent, which matches the persisted `parent_sha`. Analysis against every merge parent is not implemented.
- A configurable history pool (`REFACTORING_HISTORY_WORKERS`, default 2, range 1–8) processes different repositories concurrently. A separate single-thread manual worker reserves capacity for explicit requests. At the default setting, at most three reusable detector JVMs run per backend instance. Migration V9 adds repository leases so only one history job per repository can run at a time across backend instances. History workers claim the history queue; the manual worker claims explicit requests. Repositories are selected by least recent analysis activity, so an older repository backlog cannot monopolize the history worker; the active commit finishes before another repository gets its turn. Database claims and renewable leases prevent duplicate ownership across backend instances. Turning refactoring off prevents new automatic claims; it does not cancel an active analysis.
- Large initial syncs can enqueue many commits; consider bounded historical backfill and rate limiting before deployment.
- Authorization is currently the same as existing repository-key endpoints; add user-specific access checks when authentication is introduced.

## Phase 6: method and class evolution

Enable **Refactoring**, select a file, expand **Method and class evolution**, and choose an observed method or class. The timeline follows saved rename, move, extraction, and declaration-change evidence through the selected branch head. Before/after buttons open the exact revision and highlight the saved source range. Extractions appear as branches rather than replacing the source method's identity.

Migration V14 stores revision-specific element identities, source locations, and links to the original detected refactoring. Restart the backend to apply it. Existing completed detections are indexed on demand; opening the panel does not run RefactoringMiner or call an AI model. Use the existing refactoring history analysis controls to analyze missing commits first.

**Detector-confirmed** means RefactoringMiner supplied an unambiguous declaration relationship. **Inferred** links are explicitly distinguished: legacy locations may lack declaration types, and identical source/signature/path at separate observed revisions can suggest continuity without proving every intervening commit. Ambiguous declarations are not arbitrarily paired. Failed and missing analyses remain visible in coverage.

The view covers elements observed in saved structural detections, not every method/class in the repository. It follows at most 500 first-parent commits (including the boundary parent for before locations), so historical views cannot include later or unrelated-branch evidence. Reads and graphs are bounded; unavailable source hashes or exceeded bounds mark the history as potentially incomplete. Index requests process at most 100 saved refactorings, with two concurrent indexing requests per backend instance; the panel automatically loads up to ten batches and offers **Load more history** for additional evidence.

- `GET /api/repositories/{repoKey}/evolution?head={fullSha}&path={filePath}[&elementId={id}]` returns element choices, connected history, and analysis coverage.
- `POST /api/repositories/{repoKey}/evolution/index?head={fullSha}` indexes a bounded batch of existing completed detections.
