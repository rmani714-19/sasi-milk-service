# Build, test and deploy: dev and production

One codebase, two environments, one deployment procedure. What differs between dev and production is only **where**
it runs and **who must approve it**.

```mermaid
flowchart LR
  PR[Pull request] -->|CI| CI1[CI: tests, scans, lint]
  PR -->|merge| DEV[(develop)]
  DEV -->|push| P1[CI] --> I1[Build images: sha] --> D1[Deploy DEV: automatic]
  DEV -->|PR + merge| MAIN[(main)]
  MAIN -->|tag v1.4.0| G[Release gate: tag is on main]
  G --> P2[CI] --> I2[Images: reuse the ones from dev] --> A{Approval} --> D2[Deploy PRODUCTION]
```

## Branches and releases

| Git | Meaning | What happens |
|---|---|---|
| feature branch → pull request to `develop` | a change in progress | **CI** only (nothing is built or deployed) |
| push / merge to `develop` | the next version | CI, build images, **deploy to dev** automatically |
| pull request `develop` → `main` | "this is ready for production" | CI |
| tag `v1.4.0` on a commit that is on `main` | a release | CI, images (reused), **approval**, **deploy to production** |

A release is made like this:

```bash
git checkout main && git pull
git tag v1.4.0 && git push origin v1.4.0
```

Production only ever receives a commit that is on `main`, was tagged, passed CI again, and was approved by a person.
The images are named after the commit (`ghcr.io/<owner>/sms-backend:<40-hex sha>`), so the image that ran on dev is the
very one that goes to production: it is **built once and promoted**, never rebuilt.

## The workflows (`.github/workflows`)

| File | Job | Runs |
|---|---|---|
| `ci.yml` | **Quality gate**: frontend type check + build, backend unit and integration tests (every Flyway migration against a real PostgreSQL), secrets scan, infrastructure checks (compose files valid for prod and dev, production publishes only 80/443, hadolint, shellcheck, actionlint) | pull requests; called by both deploy pipelines |
| `images.yml` | **Build**: the 3 images, vulnerability scan (fails on a fixable *critical*), publish to `ghcr.io`. Reuses an image that already exists for the commit | called by both deploy pipelines |
| `_deploy.yml` | **Deploy**: package, SSH to the server, `sms update --pull` (backup, migrate, replace, health check, automatic rollback), check from outside, alert on failure | called with `environment: dev` or `production` |
| `deploy-dev.yml` | Entry point for dev | push to `develop` |
| `deploy-prod.yml` | Entry point for production, with the release gate | tag `v*.*.*` |

The deploy to a server is the same code for both environments; the **GitHub Environment** gives it the right server,
key and rules. `dependabot.yml` opens weekly pull requests to `develop` for dependency updates.

## The two environments

| | **dev** | **production** |
|---|---|---|
| Computer | its own (a spare PC, a VM, or your laptop) | its own Ubuntu computer with the static IP |
| `.env` | `SMS_ENV=dev` | `SMS_ENV=prod` |
| Created with | `./sms init --env dev --ip <ip>` | `./sms init --env prod --ip <ip>` |
| Database port | open on `127.0.0.1:5433` (pgAdmin on that computer only) | **closed**: no published port |
| Backend/API | `127.0.0.1:8080` and Swagger | **closed**: only through the web server |
| Data | test data only | real data, daily backups, off-server copy |
| Deploy | automatic | needs a reviewer's approval |
| GitHub Environment | `dev` | `production` |

`docker-compose.yml` is the whole application. `docker-compose.dev.yml` is *added by `./sms` only when
`SMS_ENV=dev`*; CI proves that production never publishes the database or the API. Keep dev and production on
**separate computers**: they would otherwise compete for ports and for one `sms` command, and a mistake in dev
could reach real data.

## One-time setup

1. **Branches.** Create `develop` from `main`. Settings → Branches: protect `main` and `develop` (require a pull
   request and the status checks *Frontend*, *Backend*, *Secrets scan*, *Infrastructure*).
2. **Environments** (Settings → Environments):
   * `dev`: no reviewers.
   * `production`: **Required reviewers** = you; deployment branches and tags = `v*`.
3. **Server, per environment.** On each computer: `sudo ./install.sh --ip <ip>` (production) or
   `./sms init --env dev --ip <ip> && ./sms update` (dev). For automatic deploys create one SSH key per environment
   and run `sudo bash deploy/server-setup.sh --no-sleep --deploy-key <that key>.pub`; set `REGISTRY=ghcr.io/<owner>`
   in that computer's `.env`.
4. **Variables and secrets.**

| Where | Kind | Name | Value |
|---|---|---|---|
| Environment `dev` and `production` | Secret | `SSH_DEPLOY_KEY` | that environment's private key |
| both | Secret | `SSH_KNOWN_HOSTS` | `ssh-keyscan <that server>` (compare with the server's host key) |
| both | Secret | `ALERT_WEBHOOK_URL` | optional; failure alerts |
| both | Variable | `DEPLOY_HOST` | that server's address |
| both | Variable | `SSH_PORT`, `HTTPS_READY` | only if not 22 / when the certificate works |
| Repository | Variable | `DEPLOY_DEV_ENABLED` | `true` when the dev server is ready |
| Repository | Variable | `DEPLOY_PROD_ENABLED` | `true` when the production server is ready |
| Repository | Variable | `DEPLOY_PLATFORM` | only for an ARM server: `linux/arm64` |

Until the two `DEPLOY_*_ENABLED` variables are `true` the pipelines still test and build, and deploy nothing.
Make the packages `ghcr.io/<owner>/sms-*` **private**, and consider making the repository private.

## Tailscale rules

With a private server (`sudo ./install.sh --tailscale`, see `DEPLOYMENT.md`) nothing is open to the internet, so the
GitHub runner **joins your tailnet for the length of a deployment** (an ephemeral node, gone afterwards) and reaches
the server over Tailscale. In the Tailscale admin console:

1. **Access controls**: add tags and rules like these (keep your own existing entries):

```json
{
  "tagOwners": { "tag:server": ["autogroup:admin"], "tag:ci": ["autogroup:admin"] },
  "acls": [
    { "action": "accept", "src": ["autogroup:member"], "dst": ["tag:server:443"] },
    { "action": "accept", "src": ["autogroup:admin"],  "dst": ["tag:server:22"] },
    { "action": "accept", "src": ["tag:ci"],           "dst": ["tag:server:22,443"] }
  ]
}
```

   Members can open the app (443); only admins can SSH; the CI runner can SSH (the deploy key is further limited to
   `deploy <sha>` and `status`) and run the health check.
2. **Settings → OAuth clients → Generate**: scope **Auth Keys: Write**, tag `tag:ci`. Store the two values as the
   secrets `TS_OAUTH_CLIENT_ID` and `TS_OAUTH_SECRET`.
3. Servers join with `--advertise-tags=tag:server` (tagged machines do not expire).
4. Set the environment variable `USE_TAILSCALE=true`, and `DEPLOY_HOST` to the server's `*.ts.net` name.

| Where | Kind | Name | Value |
|---|---|---|---|
| Environment `dev` and `production` | Secret | `TS_OAUTH_CLIENT_ID`, `TS_OAUTH_SECRET` | from the OAuth client above |
| both | Variable | `USE_TAILSCALE` | `true` |
| both | Variable | `DEPLOY_HOST` | `sms-prod.<tailnet>.ts.net` (dev: `sms-dev.<tailnet>.ts.net`) |

## Rollback and emergencies

* A failed health check rolls back by itself (`sms update`).
* Roll back by hand on the server: `sudo sms rollback`. Or release the previous good tag again with *Run workflow*.
* Database migrations only move forward. Fix a bad migration with a new one (see *Migration rule* in `DEPLOYMENT.md`).
* A critical vulnerability with no fix blocks the build. For an emergency run the workflow manually with
  *allow critical vulnerabilities*.

## What the pipeline does not do (yet)

* No frontend unit tests or lint rules exist in the project, so CI type-checks and builds the frontend.
* The rollout is a replacement, not blue/green: expect a few seconds of interruption per deploy.
* Dev and production deploy over SSH to your own computers; there are no cloud resources.
