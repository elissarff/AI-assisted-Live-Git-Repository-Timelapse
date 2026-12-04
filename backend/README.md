# Backend Developer Guide

## Purpose and architecture

The backend is a Java Spring Boot application (`BackendApplication.java`). It exposes repository/commit HTTP endpoints, reads authoritative Git history, computes metrics, manages repository registrations, and synchronizes repositories using polling or GitHub events. PostgreSQL persists application state through JPA and Flyway.

## Package navigation

| Location under `src/main/java/com/timelapse/backend/` | Responsibility |
|---|---|
| `controller/` | Request mapping, input/output HTTP boundary |
| `service/RepositoryService.java` | Repository application operations |
| `service/RepositorySyncService.java` | Shared repository synchronization workflow |
| `service/RepositoryPollingService.java` | Scheduled sync checks |
| `service/git/GitRepositoryService.java` | Git repository access |
| `service/git/GitCommitService.java` | Commit history and details |
| `service/git/GitDiffService.java` | Diff extraction |
| `service/git/GitFileService.java` | File content |
| `service/git/GitTreeService.java` | Repository trees |
| `service/git/GitMiningService.java` | Git mining utilities |
| `service/git/GitMetricsService.java` | Metrics aggregation |
| `service/git/metrics/` | Individual metrics: activity, churn, contributor, directory, hotspots, co-change |
| `service/github/` | GitHub API, installation, token, webhook and signature services |
| `dto/` | Request/response shapes (commit, file change, tree, metrics, repository, sync) |
| `entity/` and `repository/` | JPA entities and repositories |
| `types/` | Enums for monitoring, visibility, file changes, diff lines |
| `config/` | Git properties and web/CORS configuration |
| `exception/` | Application exception handling |

## HTTP entry points

- `HealthController`: `GET /health`.
- `RepositoryController`: `/api/repositories`, including `GET /{id}` and `POST /{id}/sync`; inspect the controller for other mappings without explicit paths.
- `CommitController`: `/api/repositories/{repositoryId}/commits`, including `/branches`, `/metrics`, `/metrics/{name}`, `/{sha}`, `/{sha}/tree`, and `/{sha}/file`.
- `GitHubConnectionController`: `/api/github/installations`, including `POST /{installationId}/connect` and `GET /{installationId}/repositories`.
- `GitHubWebhookController`: `/api/webhooks/github` for GitHub event intake.

Read the annotations and method signatures for exact verbs, query parameters, payloads, and response types; do not infer them from this route overview.

## How synchronization works

The proposal defines one shared sync pipeline: polling, a signed GitHub push webhook, and GitHub App authorization can all trigger `RepositorySyncService`. Git operations remain in the Git service layer. The tracked default branch and last-processed SHA form the checkpoint. A feature-branch push should not advance the default-branch checkpoint unless that branch changes. Start reading `RepositorySyncService.java`, then `RepositoryPollingService.java`, `service/github/GitHubWebhookService.java`, and `service/git/GitRepositoryService.java`.

## Database and configuration

- Flyway migrations: `src/main/resources/db/migration/V1__create_repositories.sql` and `V2__add_repository_monitoring.sql`.
- Persistent classes: `RepositoryEntity`, `GitHubInstallationEntity`; repositories: `RepositoryJpaRepository`, `GitHubInstallationJpaRepository`.
- `src/main/resources/application.properties` configures `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, Git repository directory, poll interval, GitHub App values, and frontend origin.
- `spring.jpa.hibernate.ddl-auto=validate` and `spring.flyway.enabled=true`: schema changes should be added as new numbered Flyway migrations.
- Defaults in this snapshot are development-oriented. Set a strong `GITHUB_WEBHOOK_SECRET`, database password, and private key securely for deployment; never expose installation tokens to the browser or persist them.

## Common extension recipes

**Add a commit API field:** extend the relevant DTO in `dto/`, populate it in `service/git/`, confirm the controller returns it, then update frontend `types/` and API consumers.

**Add a metric:** implement `Metric` in `service/git/metrics/` and add its class name to `metrics.txt` in that same folder. `MetricRegistry` reads this UTF-8 classpath resource once, preserving file order, and creates fresh instances through reflection. Blank lines and `#` comments are supported; fully qualified class names can also be used. Maven packages the file with the application, so registration works from an executable jar without relying on a source-tree path.

**Add a monitoring mode:** keep trigger handling separate from `RepositorySyncService`; preserve one synchronization path, signature verification for webhooks, short-lived token handling, and the tracked-branch checkpoint semantics.

**Add stored data:** create a new `V3__...sql` (or next available migration), update entity/repository/DTO/service layers, and test migration against a clean database and an upgraded database.

**Add AI analysis later:** create separate analysis services, prompt/schema versioning and caching; preserve original Git evidence and label LLM results as interpretations. The supplied backend snapshot does not establish that these services are implemented.

## Testing and debugging

Existing tests include `BackendApplicationTests`, `RepositorySyncServiceTest`, `RepositoryPollingServiceTest`, `GitHubWebhookServiceTest`, and `GitHubWebhookSignatureServiceTest`. Run with the actual project's Maven/Gradle test command (build files were not uploaded). For debugging, follow `controller → service → git/JPA`, inspect application logs, verify database connectivity and Flyway migrations, and check webhook signature/branch conditions before investigating the UI.

## Local environment for Maven startup

Run `./mvnw clean spring-boot:run` from `backend`. The Unix Maven wrapper loads and exports the adjacent `backend/.env` before starting Maven, including `GEMINI_API_KEY` and `GITHUB_APP_PRIVATE_KEY`. Plain single-token values do not need quotes; quote values containing spaces or multiline PEM data. The file is shell-sourced, so keep shell assignment syntax and treat it as local configuration code. Restart the backend after changing it. Spring Boot itself does not load this file; direct IDE, `mvn`, Windows wrapper, and packaged-jar launches need their own environment setup.

### Synchronous AI traffic and allowances

Saved explanations are read before admission and remain available even when generation is busy or its budget is exhausted. A new explanation keeps its HTTP request open while Gemini runs. There is no background queue or automatic same-model retry: excess work returns `status: FAILED` with a busy or allowance message. Rolling-minute admission failures also include `code: AI_RATE_LIMITED` and `retryAfterMs: 61000`. Explanation requests remain manual retries; a user-started categorization run uses that hint to pause with a countdown and continue its remaining batches. Ordinary capacity/provider failures and exhaustion of all configured model daily budgets still stop the run. A structured provider quota response can fall back to a different eligible model within the same HTTP request.

PostgreSQL leases deduplicate identical requests across backend instances. Duplicates share a local future, with at most one database poller per target per instance for remote work, and wait for the owner's validated result without holding a database connection and do not consume another AI attempt. Waiting is bounded to 100 duplicate requests per instance, two per identity, and 100 seconds. Leases renew during active work and expire after three minutes if an instance crashes. Short transactions coordinate capacity and reserve quota; Gemini and Git evidence building run outside those transactions. Completed/failed lease responses remain available briefly for overlapping requests; the existing results table remains the persistent explanation cache.

Defaults are tuned to the supplied Gemini 3.5 Flash Lite project dashboard: 15 requests/minute, 250,000 input tokens/minute, and 500 requests/day. The application leaves a small buffer below those limits. The following model quota settings apply to the preferred model; additional routes have their own budgets:

| Setting | Default | Scope |
| --- | --- | --- |
| `AI_MAX_CONCURRENT` | 14 | Active work across instances for the configured model pool |
| `AI_CLASSIFICATION_CONCURRENT` | 1 | Categorization; leaves one explanation slot when concurrency is greater than one |
| `AI_USER_MAX_CONCURRENT` | 2 | Active new work per identity |
| `AI_MAX_DAILY_REQUESTS` | 480 | Preferred-model attempts per day, including failures; zero disables generation |
| `AI_REQUESTS_PER_MINUTE` | 14 | Preferred-model attempts in a rolling minute |
| `AI_INPUT_TOKENS_PER_MINUTE` | 225000 | Preferred-model reserved input-token budget in a rolling minute |
| `AI_USER_REQUESTS_PER_MINUTE` | 10 | Provider attempts per identity in a rolling minute |
| `AI_USER_REQUESTS_PER_DAY` | 100 | Provider attempts per identity per day |
| `AI_MAX_DUPLICATE_WAITERS` | 100 | Concurrent duplicate waiters per backend instance |

Daily budgets reset at midnight America/Los_Angeles. Input reservation uses UTF-8 bytes plus prompt/schema overhead as a conservative estimate, rather than claiming that character counts are tokens. Every outbound attempt, including failures, is recorded under its actual selected model before the call. Daily/RPM/TPM budgets are separate per model; individual allowances span the whole pool, so fallback never resets a person's allowance. Saved results and identical requests sharing active work do not consume additional attempts. Individual allowances are ceilings, not reservations or guarantees. With the default four-model pool, 100 equally active users share at most 996 configured daily attempts (an average of 9.96 each), before other limits and external usage. Recheck the dashboard when changing models or projects. Restart the backend after changing environment settings; ensure deployment environment overrides match these values.

Identity uses an authenticated principal when available, otherwise a hash of `request.remoteAddr`. This app currently has no user sign-in, so anonymous users on one public IP share an allowance. Client-supplied user IDs and forwarding headers are not trusted by the admission service. Behind a proxy, configure the trusted proxy/container to resolve the real client address and prevent direct requests from supplying trusted forwarding metadata; otherwise all users may share the proxy's allowance. Anonymous IP limits are abuse friction, not an account-level guarantee. Limits and active admission are enforced in the database across instances; the duplicate-waiter bounds are per instance.

The old commit-generation entry point delegates to this same explicit path; saved legacy analyses remain readable. Migration `V12__ai_request_admission.sql` adds coordination and quota indexes without deleting saved explanations.

Run the PostgreSQL integration tests against a disposable database (each test creates and drops its own schema):

```sh
AI_TEST_DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/test_db \
AI_TEST_DATABASE_USER=test_user ./mvnw -Dtest=AiRequestAdmissionTest test
```

Without `AI_TEST_DATABASE_URL`, those integration tests are skipped. Other AI unit tests run normally.

### Local repository retrieval for file explanations

`AiRepositoryContext` adds related code to file snapshot/change/evolution evidence before the existing single Gemini generation. It resolves relative JavaScript/TypeScript modules, Java package imports, and Python modules against the selected Git tree, and searches source names and symbol references for definition, caller, and test candidates. This is lexical retrieval, not a compiler-resolved call graph. Import aliases, reflection, dynamic dispatch, overloaded symbols, and language-specific module resolution may remain unresolved. Prompts require those limits to be disclosed and request `path:Lnumber` references to supplied evidence.

Retrieval reads Git blobs at the requested SHA, never the working tree or current branch head. It examines at most 4,000 tree entries and 80 source files, reads at most 16,000 bytes per file, and includes at most six numbered snippets within 12,000 additional UTF-8 bytes. Vendor/build directories, generated artifacts, binary files, symlinks, and submodules are excluded from candidate retrieval. A process-wide cache retains up to 256 bounded file reads keyed by repository and immutable blob ID; unchanged contents can be reused across historical commits. Search and snippet coverage remain partial and are labeled in the evidence.

For change and evolution explanations, related context is labeled as applying only at the selected revision. The model must not use it to assert earlier behavior. A file deleted at the selected revision has no related-code retrieval for that path; its existing patch/history evidence remains available.

File analyses use a `relationships-v1` cache profile suffix. Existing cached records are preserved; improved file analyses are generated only when explicitly requested and then cached under the new profile. Commit explanations and cached categories keep their existing profiles. Retrieval uses no extra Gemini or embedding calls and adds no framework dependency. LangChain4j could wrap this retriever if semantic retrieval or reranking is introduced later.

### Larger categorization batches

A categorization call now handles up to 24 uncategorized commits, stopping earlier when their combined evidence would exceed 48,000 UTF-8 bytes. Per-commit evidence is bounded to 2,400 bytes and includes the message, overall counts, metadata across up to 12 files, and additions/deletions sampled across up to six nonbinary files. Source/test changes precede dependency lockfiles and generated noise. Large unchanged-context sections no longer consume the patch evidence budget. Sampling and omissions are explicit.

Categorization receives an 8,192-token output allowance; explanations retain 2,400. Responses must contain exactly the selected SHAs, without missing/duplicate entries, with summaries up to 300 characters and at most six tags per commit. Validation happens before saving any generated entries. Each successful batch is cached; the existing frontend continues with the next batch until complete, pausing on rolling-minute admission limits. Daily exhaustion and ordinary busy/provider errors stop it. Every generated batch still counts toward global and individual allowances; a quota-denied request consumes no AI attempt. At most three consecutive minute-limit waits are allowed before stopping with a saved-progress message. Stop/navigation cancels further requests, and no background job is created. Saved classifications and compatible explanations continue to avoid new generation calls. Batching does not bypass model or individual quotas.

AI requests now send explicit explanation or categorization JSON schemas through Gemini's `responseJsonSchema` setting. Response handling joins non-thought text parts, accepts a complete outer JSON fence, and rejects truncated responses, extra JSON values, or malformed/non-object output. Application field validation still runs before persistence. Parsing failures produce a short retry message instead of exposing Jackson diagnostics or generated source in the UI; they do not trigger automatic retries or persist an invalid analysis.

Categorization pacing regression tests run with `npm run test:categorization` in `frontend` (Node.js with built-in TypeScript stripping, such as Node 24). They cover 119 commits resuming after a pause at 72, cancellation/navigation, bounded waits, delayed browser timers, and hard failures. PostgreSQL admission tests cover retry metadata across backend instances, preservation of usage counts, and recovery after the rolling window expires.

### Default-first free-model fallback

`GEMINI_MODEL` remains the preferred model for both explanations and categorization. `GEMINI_FALLBACK_MODELS` configures additional routes in priority order, using comma-separated `model:RPM:input-TPM:RPD` entries. An empty value disables fallback. Only explicit configured IDs are used; the application never searches for random models or creates API keys/projects.

The Cottage project's free-tier dashboard was inspected for these routes. These are project-specific observations, not universal Gemini quotas:

| Priority/model | Dashboard RPM / input TPM / RPD | Application RPM / input TPM / RPD |
| --- | --- | --- |
| Gemini 3.5 Flash Lite (preferred) | 15 / 250000 / 500 | 14 / 225000 / 480 |
| Gemini 3.1 Flash Lite | 15 / 250000 / 500 | 14 / 225000 / 480 |
| Gemini 3.8 Flash | 5 / 250000 / 20 | 4 / 225000 / 18 |
| Gemini 3.6 Flash | 5 / 250000 / 20 | 4 / 225000 / 18 |

The configured aggregate ceilings are 36 starts/minute and 996 attempts/day; token, individual, active-request, and availability limits can reduce actual throughput. All workloads can use all routes. Selection starts with the preferred model on every generation and skips routes with known exhausted minute/day/token budgets or active cooldowns. A short database transaction checks the individual allowance and reserves one model's capacity atomically across instances. No database connection is held during the outbound request.

If Google reports an unanticipated 429 (for example, because of calls outside GitLapse), structured quota feedback is persisted for that model. Daily exhaustion is remembered until the next Pacific midnight; temporary exhaustion honors Retry-After/RetryInfo or defaults to one minute. The request can then try the next eligible route. Each route is tried at most once per request, and the whole generation chain has a 90-second deadline. Malformed answers, safety blocks, authentication/configuration errors, and timeouts do not trigger model hopping. A 503 marks that model temporarily unavailable for subsequent requests but does not retry the current failed generation on another route.

The application can pre-check its own recorded attempts, not Google's real-time quota usage by unrelated clients. An initial unexpected 429 remains possible; subsequent requests skip the learned exhausted model. Counting and token reservation are conservative, including failed attempts. No extra generation calls are made to probe availability. Daily and individual exhaustion remain explicit user-facing errors; when all remaining capacity is blocked by rolling-minute limits, the existing categorization countdown applies.

Migration `V13__ai_model_routing.sql` stores the actual `generation_model` for new cached results and the cooldown reason. Cache profiles and deduplication remain stable across fallback selection, so switching models reuses existing results rather than forcing regeneration. Older cache rows are preserved with null provenance. Classification derived from a saved explanation uses no new generation and may also have null provenance.
