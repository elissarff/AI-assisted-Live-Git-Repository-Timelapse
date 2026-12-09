# Repository live updates

The existing sync flow remains authoritative: the GitHub App verifies signed push
webhooks and calls RepositorySyncService; the Sync repository button and the
existing scheduled poller use that same service. Its existing per-repository locks
and global Git resource limits are unchanged. The poller also catches up GitHub App
repositories every five minutes, covering missed deliveries or a busy sync.
There is no additional queue, retry subsystem, database table or migration.

After a successful sync, RepositorySyncService marks that repository's connected
WebSockets for refresh. This happens even if the default branch head is unchanged,
because a different branch could have changed or been created/deleted. Failed
syncs do not emit successful update notifications. Existing AI, refactoring and
local code-indexing hooks are preserved.

The browser connects to `/api/repositories/{repositoryKey}/live`, using WSS in
production. A message contains only type=repository.updated and repositoryId.
It re-fetches the current branches, selected branch history and metrics. Views at
the latest commit follow new commits; historical selections, playback and filters
stay in place. Deleted branches fall back to an available/default branch.
Reconnect and tab/online catch-up refresh current state; temporary refresh failures
retry with bounded delay. The existing Sync repository button remains available.

The two WebSocket classes configure the route/origin and manage bounded, thread-safe
socket sends. Connections are limited to four per IP / 64 globally, slow sends time
out, and 25-second heartbeat pings keep the reverse-proxy connection alive. Messages
are invalidations only; no source, credentials or commit messages are broadcast.
This uses the existing anonymous repository REST access model.

## GitHub App and deployment

The production App must subscribe to Push, have Contents: read, be installed on the
registered repository, and use https://gitlapse.dev/api/webhooks/github. These
settings were verified against the existing App; no new credentials were needed.
GitHub webhook requests retain the existing synchronous sync behavior. A slow/busy
sync can cause a delivery failure; existing scheduled sync provides five-minute
catch-up for App repositories, and successful syncs notify open pages.

Nginx forwards WebSocket Upgrade/Connection headers with HTTP/1.1, disables response
buffering for that route and applies separate socket connection limits. CSP permits
the site's WSS origin. Vite forwards WebSocket upgrades in local development.
Infrastructure changes use the personal administrator SSH key; normal releases use
the restricted Actions account. Code is pushed to dev, merged into deploy, and then
built/tested/restarted on the VM by the existing workflow.

## Validation

`npm --prefix frontend run test:live` covers connection catch-up, coalescing,
updates during refresh, reconnect cleanup, transient refresh failures and selection
preservation. `mvn -f backend/pom.xml verify` covers successful/failed/concurrent sync
notifications and socket admission. The real HTTP handshake test uses an isolated
PostgreSQL database with LIVE_TEST_DATABASE_URL, LIVE_TEST_DATABASE_USER and
LIVE_TEST_DATABASE_PASSWORD; it must never target production.
