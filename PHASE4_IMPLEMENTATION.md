# Explicit AI analysis

## Current workflow

AI generation is explicit. Repository sync, timeline playback, and selecting commits or files never trigger generation. The old automatic-analysis toggle is removed from the UI; its saved settings and legacy job records remain for compatibility, but sync enqueue and scheduled commit explanation generation are disabled.

- **Categorize** classifies up to eight missing commits per request. The browser requests successive batches after one explicit click and shows compact progress. Navigation or Stop ends the sequence after the active request; completed batches remain in PostgreSQL and another click resumes missing work.
- Categories come from a fixed list; tags are short strings. The timeline shows the selected commit's category and exposes category/tag filters.
- **Explain commit** uses saved detail when available, otherwise combines bounded Git evidence with prior classification and requests a detailed analysis.
- **Explain file** describes the selected text file at the selected SHA. Binary files are rejected. It is a snapshot explanation, not a file-change or evolution explanation.
- **Explain repo** describes the selected branch head using bounded paths, README content and recent commit messages/classifications. This is partial repository evidence, not an exhaustive code audit.
- Explanations open in a compact native dialog. No polling or generation occurs when the dialog is closed or history plays.

## Caching and request control

Flyway V10 adds `ai_context_results`. Results are keyed by repository, action/target, immutable SHA (and path for files), provider/model/prompt profile and evidence hash. Classification and detailed explanation are separate results. Compatible legacy commit explanations remain readable and can supply classification without another provider request. Classification alone does not replace detailed Git evidence for an explanation.

The new explicit endpoints use a PostgreSQL transaction advisory lock shared across all explicit actions. This deliberately serializes AI work to prevent overlapping cache misses and make daily quota reservation atomic across instances. Attempts are inserted into `ai_usage` before generation; expected provider/validation failures return FAILED and commit their usage reservation. Classification validates the entire batch, including exact SHA correspondence, before saving model-generated entries.

The normal daily limit is `AI_MAX_DAILY_REQUESTS=20`; zero disables new generation while allowing cached results. The key remains backend-only in `backend/.env`; `./mvnw clean spring-boot:run` loads that file through the wrapper. The model is configured using `GEMINI_MODEL`; the current default is `gemini-3.5-flash-lite`. Availability and account quotas are provider-controlled. Automatic retry/fallback for 429/503 is not implemented here.

AI remains restricted to repositories marked PUBLIC under the project's existing repository access model. Multi-user authorization remains a separate hardening requirement.

## API

Prefix: `/api/repositories/{repoKey}/ai`.

| Request | Purpose |
| --- | --- |
| `GET /categories?branch=main` | Read saved classifications for reachable commits; never generate |
| `POST /categories?branch=main` | Reuse available classifications/explanations and classify at most eight missing commits |
| `POST /explain?type=COMMIT&sha=...` | Cached or newly generated commit explanation |
| `POST /explain?type=FILE_SNAPSHOT&sha=...&path=...` | Explanation of one text file snapshot |
| `POST /explain?type=REPOSITORY&sha=...` | Repository explanation at a revision |

Generation responses return COMPLETED with `analysis`, or FAILED with a short `error`. The legacy commit Analyze endpoint delegates to the explicit service; legacy status reads remain available.

## Validation

Backend test runs and the frontend production build pass. Ten new explicit-AI tests cover cache reuse, plain JSON HTTP serialization, classification batch bounds and exact SHA validation, reuse of explanations, failed-attempt quota accounting, file and repository caches, binary/path/private-repository restrictions, and evidence bounds. Provider responses in these tests are mocked.

A temporary backend with generation disabled successfully applied V10, listed classifications for a real branch, and returned a compatible saved explanation. The browser verified compact controls, a cached explanation dialog, and file-button placement. Temporary PostgreSQL fixtures separately verified the new cache schema and advisory lock. No fresh classification/file/repository Gemini generation was performed during this implementation verification.

## Remaining scope

Time-period explanations are now implemented; see PHASE5_IMPLEMENTATION.md. File-change/evolution and commit-range explanations are now implemented as well. Embeddings, semantic search, automatic provider retries/fallback, and exhaustive repository summaries are not included. The first explanation after classification still needs a provider call unless a compatible detailed result already exists. Classification metadata and diffs are bounded, so results can be uncertain or omit details outside the supplied evidence.
