# GitLapse Oracle VM deployment

GitLapse runs continuously on the Oracle Ubuntu ARM64 VM with Nginx, OpenJDK 25,
PostgreSQL, and a systemd backend service. GitHub Actions deploys only pushes to
the `deploy` branch. A restricted SSH installer receives that exact commit, builds
both applications as a sandboxed user on the VM, runs tests, and restarts the backend
after a successful build. Ansible provisions infrastructure separately with the owner key.
The older Docker Compose and Caddy files are not used by this workflow.

## Production branch and automatic deployment

Push or merge a ready commit into `deploy`, then push that branch to GitHub:

```bash
git switch deploy
git merge dev
git push origin deploy
```

The workflow `.github/workflows/deploy.yml` checks out the pushed commit, uploads
only application source to the fixed VM installer, runs `npm ci` and the
production frontend build on the VM, then runs Maven `clean verify` on the VM.
It saves the artifacts in a new release directory, backs up PostgreSQL, switches
the active release, restarts the backend, and verifies the public website/API.
The old app remains running during builds. The backend restart causes a brief
interruption. Builds or tests failing before activation leave the old release
running. Failed activation checks restore the previous application release.

Both the workflow trigger and the deployment job require `refs/heads/deploy`;
pushes to `dev`, `main`, and other branches do not deploy. GitHub concurrency
serializes production runs without cancelling an active deployment.

GitHub Actions needs one secret, `ORACLE_SSH_PRIVATE_KEY`, in the repository's
`production` environment (or as a repository Actions secret). Use the dedicated
GitLapse deployment key; the personal passphrase-protected Oracle key stays local.
The dedicated public key connects only as `gitlapse-deploy`, with a forced command
and forwarding/PTY disabled. It can invoke only the root-owned release installer
and encrypted-backup export/confirmation helpers. It has no administrator shell,
no arbitrary sudo, and no access to production environment files. Builds execute
as the separate `gitlapse-build` user in systemd sandboxes; production runs as
`gitlapse`. The personal `ubuntu` administrator key stays available for maintenance.

The verified VM SSH host key is pinned in `deploy/ansible/known_hosts`. If the VM
is replaced, verify its new host key independently before changing that file.
Do not replace this with an unverified `ssh-keyscan` during a workflow run.

`https://gitlapse.dev/deployment.json` records the current release ID, source
branch, full commit, deployment time, and GitHub Actions run URL. The workflow
checks that the live commit matches the pushed SHA. Application secrets, database
data, and Git clones stay on the VM; they are not copied from development or
replaced during a release. GitHub Actions is not the process keeping the site up:
systemd keeps it running even when no workflow is active or the Mac is off.

## Current setup

- SSH account: `ubuntu@168.138.91.25`.
- Frontend: `/opt/gitlapse/current/frontend`, served by Nginx.
- Backend: `/opt/gitlapse/current/backend.jar`, managed by `gitlapse.service`.
- Backend listens on `127.0.0.1:8080`; PostgreSQL listens on `127.0.0.1:5432`.
- Persistent clones: `/var/lib/gitlapse/repositories`.
- Secrets: `/etc/gitlapse/backend.env`, readable by root, loaded by systemd.
- Database password: generated once on the server in `/etc/gitlapse/db-password`.
- Backups: age-encrypted database/configuration archives in `/var/backups/gitlapse`.
  Daily timer at 04:10 UTC, seven days local retention. The daily GitHub workflow
  exports ciphertext at 04:40 UTC, with seven artifacts retained for seven days
  and a hard 10 MiB upload limit. No decryption key is stored on the VM or GitHub.
- Host firewall allows 22, 80, and 443, preserving Oracle image rules.
- Automatic security updates are enabled. Reboots are handled explicitly.
- Frontend builds use the checksum-verified official Node.js 24.18.1 ARM64 runtime.

The Java 25 requirement follows from the installed RefactoringMiner 3.1.6
dependency: its Java 23 class files cannot be read by Java 21. Both the VM
build and backend runtime use Java 25.

Verified on 23 November 2026: the frontend production build and backend Maven
verification passed (38 tests, no failures, one skipped). Flyway migrations V1
through V10 succeeded. A backup restored successfully into a temporary database.
After installing Ubuntu updates and rebooting into kernel `7.0.0-1017-oracle`,
Nginx, PostgreSQL, and GitLapse started automatically; `/home` and `/health`
responded successfully through Nginx. The Oracle-side network rules were subsequently opened, and `gitlapse.dev` was registered with Cloudflare Registrar.

## Repeat deployment from the Mac

Unlock the SSH key in the local SSH agent first. Verify the VM host key through
a trusted channel and keep SSH host-key checking enabled.

Create a private inventory outside version control:

```ini
[oracle]
node-01 ansible_host=168.138.91.25 ansible_user=ubuntu ansible_python_interpreter=/usr/bin/python3
```

Run from the project root:

```bash
bash deploy/deploy-native.bash /absolute/path/to/inventory.ini
```

The script uploads backend `pom.xml` and `src` plus frontend source. Both builds
and backend tests run on the VM. Local `.env` files, dependencies, build output,
SSH keys, and GitHub private keys are excluded. For dirty application working
copies, the deployment manifest leaves `source_commit` null rather than claiming
an exact commit. Normal GitHub Actions releases always have an exact source SHA.
Failed post-deployment health checks restore the previous release if one exists.
The first release has no earlier release to restore.

The native playbook now defaults to the purchased domain `gitlapse.dev`.
Override it with `-e public_hostname=...` when needed. A command-line extra
variable overrides that default; an inventory variable does not override a play variable.

## Domain and HTTPS configuration

Current production status: `https://gitlapse.dev` is live. Cloudflare proxying is
enabled for the root A record, SSL/TLS is Full (strict), and the origin uses a
Let’s Encrypt certificate. Public frontend and backend health checks passed
through Cloudflare. Certificate expiry is 22 February 2027; the automatic renewal
simulation passed. The backend allowed origin is `https://gitlapse.dev`.

The following records the setup procedure for future rebuilds:

1. Domain registration is complete: `gitlapse.dev` through Cloudflare Registrar.
2. Confirm the Oracle public IP is reserved or arrange a stable public IP.
3. Add stateful Oracle ingress TCP rules from `0.0.0.0/0` to destination ports
   80 and 443, with source ports All. Do not expose 8080 or 5432.
4. Create DNS `A @ 168.138.91.25`. If using Cloudflare, start with DNS only so
   visitors connect directly to the Oracle VM.
5. Set the Nginx hostname through the native playbook, verify public DNS and HTTP,
   then obtain the certificate:

```bash
sudo certbot certonly --webroot -w /var/www/letsencrypt -d gitlapse.dev
```

6. Rerun `native.yml` with `-e public_hostname=gitlapse.dev`. The template detects
   the certificate, configures HTTPS and HTTP redirects, and retains the ACME
   challenge path for renewals.
7. The playbook sets `FRONTEND_ORIGIN=https://gitlapse.dev` when the certificate
   exists and restarts the deployed backend if the origin changes. Run
   `sudo certbot renew --dry-run --no-random-sleep-on-renew` and verify the site.
8. The provisioning playbook installs a Certbot deploy hook to validate and reload
   Nginx after certificate renewal; confirm `certbot.timer` remains enabled.

After the origin certificate and HTTPS work, enable the Cloudflare proxy (orange
cloud) and use SSL/TLS Full (strict) mode. Both the visitor-to-Cloudflare and
Cloudflare-to-Oracle connections will use HTTPS. The `.dev` TLD is HSTS preloaded;
browsers require working HTTPS before the site will load.

Do not request certificates until domain ownership and DNS are confirmed.
For release health checks after HTTPS is enabled, pass
`-e health_base_url=https://gitlapse.dev` to `native-release.yml`.

## Private preview access and integration credentials

The production preview uses temporary HTTP Basic authentication while application
login and per-user repository authorization are not implemented. The password hash
is stored on the VM in `/etc/nginx/gitlapse.htpasswd` as root:www-data with mode
0640. The plaintext password is delivered separately in a protected local file;
it is never committed or stored in GitHub Actions. Do not share this preview
password: anyone who has it can use the configured GitHub App's repository access.

Nginx requires preview credentials for the website and API. Loopback requests are
allowed so deployment checks can verify the frontend without copying the preview
password into CI. `/health`, `/deployment.json`, certificate challenge files, and
the exact GitHub webhook route remain public. Webhook requests still require a
valid HMAC signature checked by the backend. API responses use private, no-store
caching. The release playbook verifies the frontend over HTTPS directly against
127.0.0.1 using the real hostname and a validated certificate; it does not disable
TLS verification.

Production GitHub App and Gemini values live in `/etc/gitlapse/backend.env`, owned
by root with mode 0600. Ansible creates this environment only if it is absent,
so later deployments preserve these settings. The deploy/.env.production file
belongs to the older Docker deployment and is not used by the native workflow.

To configure AI from a local environment file:

```bash
node deploy/configure-integrations.mjs --env-file /absolute/path/to/backend/.env
```

To configure both GitHub App and AI values, after private preview protection is
active:

```bash
node deploy/configure-integrations.mjs --env-file /absolute/path/to/backend/.env --with-github
```

The helper verifies the App ID against the private key, discovers the App slug,
and transfers only GITHUB, GEMINI, and AI integration settings over encrypted SSH
stdin. It preserves the database credentials and the generated production webhook
secret, handles multiline PEM values, restarts the backend, and checks that the
running process loaded the values exactly. It restores the previous environment
if the restart/configuration check fails. Secrets are not printed or included in
process arguments. `--check` validates the helper's remote script and SSH quoting
without touching production.

The GitHub App homepage is `https://gitlapse.dev`, its post-installation Setup URL
is `https://gitlapse.dev/github/setup`, and its webhook is
`https://gitlapse.dev/api/webhooks/github`. GitHub's webhook secret must match the
VM's production secret. This App is also used by local development, so its single
webhook and installation return URL now point to production instead of ngrok or
localhost.

Environment values for newer AI admission/model-routing features can be present
before that code is deployed; they do not make uncommitted features available.
Only committed code successfully deployed by Actions runs in production.

## Moving beyond the private preview

Replace the shared preview gate with application login and per-user installation
and repository ownership checks before opening private-repository features to
other users. Removing the password file and rerunning native.yml removes the
temporary gate; do that only after replacement access controls are verified.

## Operations

```bash
sudo systemctl status gitlapse nginx postgresql
sudo journalctl -u gitlapse -n 100 --no-pager
curl -fsS http://127.0.0.1:8080/health
sudo nginx -t
sudo systemctl restart gitlapse
sudo /usr/local/sbin/gitlapse-backup
```

Run `native-maintenance.yml` during a maintenance window to apply package upgrades,
reboot when Ubuntu requires it, and check service recovery.

For rollback, use `sudo ln -sfn /opt/gitlapse/releases/PREVIOUS_RELEASE /opt/gitlapse/current`
and restart `gitlapse`. Review database migration compatibility before rollback;
application rollback does not undo database migrations.

Restore backups into a separate test database first. Never overwrite a production
database as a routine check. The initial deployment verified a full dump/restore
in a temporary database and confirmed all ten migration records were restored.


## Security limits and browser policy

Nginx applies 20 API requests/second/IP (burst 80), 30 writes/minute/IP (burst 10),
and six import writes/minute/IP (burst two). Limits return JSON 429 and Retry-After.
There are 20 simultaneous API connections/IP and 60 across the site. Cloudflare's
published networks alone are trusted to provide CF-Connecting-IP. Other connections
use their actual source IP. Nginx overwrites forwarding headers; Tomcat trusts only
loopback. These anonymous IP budgets are shared by people behind the same NAT.

The app allows 100 registered repositories, two active Git syncs, 256 MiB per local
bare repository, 120 seconds per transfer, and a 2 GiB free disk reserve. GitHub's
reported repository size is checked before new imports. JGit progress cancellation
checks actual disk usage during transfers; it is a safety check rather than a strict
filesystem quota. Existing oversized clones remain on disk but cannot continue fetching.
Environment overrides are documented in application.properties. The database trigger
in migration V15 caps active refactoring jobs at 10,000 globally / 2,000 per repository.
Completed results do not consume queue slots. Quota rows live in resource_limits.
Large backfills can partially fill the queue, then return 429; repeat after work finishes.

All Nginx locations retain CSP, HSTS, nosniff, anti-framing, referrer and permissions
policies, including errors/assets/API responses. CSP permits inline styles required
by React/charts, but scripts must come from the same origin. It disallows objects,
framing, inline scripts and eval. The production frontend must be browser-tested
when adding new resource origins.

## Developer health and notifications

The monitor runs outside Spring every two minutes. It checks backend/NGINX/PostgreSQL,
HTTP health, disk space, backup age and off-VM confirmation, TLS expiry within 14 days,
and bursts of SSH failures. Detailed status and events are root-only under
/var/lib/gitlapse-ops. The public /ops-health.json exposes only a health boolean,
check timestamp and alert count, never credentials, paths, logs or repository data.

The dashboard runs continuously on 127.0.0.1:9091 with systemd automatic restart.
Its permanent URL is https://gitlapse.dev/developer/, protected by a separate Nginx
Basic Auth credential file, /etc/nginx/gitlapse-developer.htpasswd (root:www-data 0640).
The developer credentials are saved on the owner's Mac outside the repository in
`~/.codex/visualizations/2026/11/23/01a20a7a-1dc7-7ab2-aba7-baf766b26521/gitlapse-developer-access.txt`.
The HTML, JavaScript and status routes all require developer authentication. App
routes remain public. Missing credentials disable the public developer route (404).
Only HTTPS exposes this route; the underlying port 9091 remains loopback-only.

Optional SSH-only access also remains available. From the Mac:

```sh
ssh -N -L 9091:127.0.0.1:9091 ubuntu@168.138.91.25
```

Then open http://localhost:9091. The localhost URL works only while that tunnel is
connected; the permanent HTTPS developer URL works independently of the Mac. The dashboard is static and can still show monitor status
when Spring is down. It cannot work if the entire VM is unreachable.

The default branch is `main`. Only the availability and backup workflow definitions
are mirrored there to register schedules/dispatches; app releases still come from
`deploy`. The availability workflow checks the public site and monitor every
15 minutes, with retries. A failure creates a failed Actions run, delivered using
GitHub account Actions notification preferences (web/email; failed workflows only).
These preferences were verified enabled. Scheduled workflow delivery can be delayed;
GitHub may disable schedules after 60 days of inactivity in public repositories.
This is a free best-effort monitor, not an instant or guaranteed paging service.
MFA enrollment for GitHub, Cloudflare and Oracle was explicitly deferred by the owner.
The deploy branch blocks force pushes and deletion, applies to administrators, and
requires no reviewers or pull requests. Normal pushes/merges remain available.

## Recovery procedure

The recovery key is on the owner's Mac, outside the repository:
`~/.codex/visualizations/2026/11/23/01a20a7a-1dc7-7ab2-aba7-baf766b26521/gitlapse-recovery/recovery-key.txt`.
Keep an additional secure offline/password-manager copy. Without this key, the
ciphertext cannot be restored. Never add the private key to GitHub or the VM.

Download a gitlapse-encrypted-recovery artifact from Actions, unzip it locally, and:

```sh
umask 077
age --decrypt -i /path/to/recovery-key.txt -o recovery.tar gitlapse-recovery.tar.age
mkdir recovery
# Extract only on a private local disk; the archive contains live credentials.
tar -xf recovery.tar -C recovery
pg_restore --list recovery/database.dump
```

The archive contains a PostgreSQL custom dump, backend.env, db-password, release.json,
and the Nginx site configuration. Restore the dump into a separate scratch database
first, validate schema/repository records, then plan production restoration. Never
automatically overwrite the live DB. Infrastructure is recreated from this repository;
the app release is identified by release.json. Git clones are regenerated from GitHub
on the next sync; original remote repositories must still be accessible. Daily backup
recovery can lose changes since the last successful copy. An app/VM restart alone
does not erase PostgreSQL data. Local older unencrypted dumps are retained only for
their existing seven-day window; new backups are encrypted.

Infrastructure changes (SSH/Nginx/installers/timers) require the personal admin key:
`ansible-playbook -i /path/to/inventory.ini deploy/ansible/native.yml`.
The Actions key deliberately cannot change its own privileged installer or sudo rules.
