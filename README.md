# Bot

The Aquatic community Discord bot: a Kotlin service (JDA, Ktor, PostgreSQL) that runs as one container. This repository is the skeleton: configuration, ordered startup and shutdown, Discord login with guild slash commands, health endpoints, database migrations and a job scheduler. Features (product registry, license sync, tickets, showcase) plug into the seams described below.

## Quick start

1. Copy `.env.example` to `.env` and fill in `DISCORD_TOKEN`, `DISCORD_GUILD_ID` and `DATABASE_PASSWORD` (the other database values are set by `compose.yaml`).
2. Invite the bot to your guild with the `bot` and `applications.commands` scopes.
3. Run `docker compose up --build`.
4. In the guild, `/health` (needs the Manage Server permission) answers privately with the gateway ping, readiness, uptime and version.

## Configuration

Environment variables only. A missing or invalid value stops the start with exit code 2 and a list of the offending variable names; values are never printed. `.env` is git-ignored and never enters the Docker build context.

| Variable | Required | Meaning |
| --- | --- | --- |
| `DISCORD_TOKEN` | yes | Bot token from the Discord developer portal |
| `DISCORD_GUILD_ID` | yes | The community guild; commands are registered for it only |
| `DATABASE_URL` | yes | `jdbc:postgresql://host:port/database`, without credentials and without `socketTimeout` in the URL (use `DATABASE_SOCKET_TIMEOUT_SECONDS`) |
| `DATABASE_USER` | yes | Database user |
| `DATABASE_PASSWORD` | yes | Database password |
| `HTTP_HOST` | no | Bind address of the HTTP server, default `0.0.0.0` |
| `HTTP_PORT` | no | HTTP port, default `8080` |
| `DATABASE_POOL_SIZE` | no | Connection pool size 1 to 50, default `5` |
| `DATABASE_SOCKET_TIMEOUT_SECONDS` | no | Seconds a database connection may wait for the server before the call fails (pgjdbc `socketTimeout`), 1 to 3600, default `30`; a statement that legitimately runs longer, such as a large migration, needs a higher value |
| `LOG_LEVEL` | no | `TRACE`, `DEBUG`, `INFO`, `WARN` or `ERROR` (case-insensitive), default `INFO`; empty means the default, anything else stops the start |
| `PANEL_BASE_URL` | with the panel | Public origin of the staff panel, `https://panel.example` (no path); plain `http` only for `localhost` |
| `DISCORD_CLIENT_ID` | with the panel | OAuth2 client id of the Discord application |
| `DISCORD_CLIENT_SECRET` | with the panel | OAuth2 client secret of the Discord application |
| `PANEL_ROLE_PERMISSIONS` | with the panel | Staff roles, `roleId:permission,permission;roleId:*`; at most 50 roles, `*` means every permission, keys below |
| `PANEL_TRUST_PROXY` | no | `true` when a reverse proxy puts the client address into `X-Forwarded-For` (the last entry is used), default `false`; required behind a reverse proxy; used only to tell visitors apart for the login rate limit |

The four panel variables work as a group: none set means no panel, a partly set group stops the start naming the missing variables.

The bot requests no privileged gateway intent (JDA always adds the unprivileged `GUILDS` one). A feature that needs `GUILD_MEMBERS` (for example a role reconciler) must add the intent in code and enable it in the developer portal.

## Health

- `GET /health/live` answers 200 while the process runs.
- `GET /health/ready` answers 200 when the database and the Discord gateway are healthy, otherwise 503 with the names of the failing probes. The container healthcheck uses it.

## Staff panel

A server-rendered web panel under `/panel` for staff, off unless the panel variables are set. Staff sign in with Discord; what they may do follows their guild roles.

1. In the Discord developer portal create (or reuse) an application and add the redirect URI `<PANEL_BASE_URL>/panel/auth/callback`. Put its client id and secret into `DISCORD_CLIENT_ID` and `DISCORD_CLIENT_SECRET`. The login asks for the `identify` scope only and does not send `prompt`, so Discord's default consent applies (it skips the screen for a user who already authorised the application).
2. Set `PANEL_ROLE_PERMISSIONS`, for example `111111111111111111:dashboard.view;222222222222222222:*`. Permission keys: `dashboard.view` (the dashboard) and `sessions.manage` (list and end panel sessions). A member holding no listed role cannot sign in; the bot learns roles by asking Discord, so no privileged intent is needed.
3. Terminate TLS at a reverse proxy and point it at `HTTP_PORT`. Session cookies are `Secure`, so the panel needs https (except on `localhost`). Behind a proxy set `PANEL_TRUST_PROXY=true`: without it every visitor is keyed as the proxy's address and shares one login rate limit (the bot logs a warning at start when the base URL is https and the setting is off). The setting trusts exactly one proxy hop, the last `X-Forwarded-For` entry, so the proxy must overwrite or append to that header, and `HTTP_PORT` must be reachable from the proxy only (`HTTP_HOST` defaults to `0.0.0.0`; bind it to the proxy's network or firewall the port), otherwise a client could send the header itself. IPv6 clients are limited per /64. `PANEL_BASE_URL` is lowercased and its default port (443 for https, 80 for http) dropped, so it matches the `Origin` browsers send.

Security model:

- Login uses OAuth2 with a single-use `state` bound to the browser by a cookie; the post-login redirect only goes to a `/panel` path. A callback whose state is not the browser's own does not consume or clear the pending login. PKCE is not used: the application is a confidential client (the code is only redeemed with the client secret) and the state is bound to the cookie and single use. The residual risk is an authorization code leaked through the redirect being redeemed elsewhere, which needs the client secret; this has not been checked against a live Discord application.
- Ending a session in the panel does not stop that person signing in again: remove their staff role first, then end the session (or wait up to 5 minutes for the role re-check).
- Logout lands on a static signed-out page (`/panel/signed-out`) that links to the login; it never starts the Discord flow by itself.
- Sessions live in memory (a restart logs everyone out): random 256-bit cookie (`__Host-` prefix, `Secure`, `HttpOnly`, `SameSite=Lax`), 30 minutes idle, 8 hours absolute, at most 5 per user. Roles are re-checked every 5 minutes, so leaving the guild ends the session, losing a role removes that role's permissions, and losing every mapped staff role ends the session; a role lookup that takes longer than 10 seconds counts as Discord not answering. While Discord cannot answer, the panel answers 503 instead of trusting the session, and retries at most every 15 seconds per session; logout still works then.
- Every state-changing request needs the session's CSRF token, and its `Origin` must match the base URL whenever the browser sends one. Every route names the permission it needs.
- Responses carry a strict content security policy (no inline script or style), `nosniff`, `no-referrer`, `no-store`, and HSTS when the base URL is https. Error pages show only an incident id.
- Login and callback are limited to 10 requests per minute per client each (an IPv6 client is one /64), and 300 per minute for both together: when the 300 are used up, every visitor gets a 429 until the minute ends.
- Every login, denied login, logout, denied permission, rejected CSRF check, ended session and state-changing action goes through the `PanelAuditTrail` interface with the actor, roles, action, outcome and path, never a token. The default implementation writes one log line each; `BotApplication` passes it to `Panel`, and the audit log feature (BOT-7) plugs in there.

## Layout

```
src/main/kotlin/gg/aquatic/bot
  Main.kt            entry point: config, start, exit code
  app/               BotApplication (composition root), Lifecycle, Service
  config/            environment to BotConfig, validation
  discord/           DiscordService: login, guild command sync, gateway probe
  command/           SlashCommand, CommandRegistry, HealthCommand
  http/              HttpServer, HttpRoutes, HealthRoutes
  health/            HealthCheck and its probes
  persistence/       Database (Hikari + Exposed), Migrations
  schedule/          ScheduledJob, JobScheduler
  panel/             staff panel: Panel, PanelRoutes, PanelScreen; auth/, session/, audit/, web/, screen/
src/main/resources/db/migration   SQL migrations
src/main/resources/panel/static   panel stylesheet and the vendored htmx script
```

Services start in order (database, panel, HTTP, Discord, scheduler) and stop in reverse on SIGTERM, each under its own time limit, inside Docker's default 10 second grace. A failing or hanging stop never blocks the rest, and a failed start releases what already started.

## Extending

`BotApplication` is the one place that lists everything; a feature appends to its lists.

- **Slash command**: implement `SlashCommand` and `register` it on the `CommandRegistry`. Names are unique (a duplicate fails at startup). A command that throws answers the user with an ephemeral error. Answer within three seconds, or defer.
- **HTTP route**: implement `HttpRoutes` and add it to the routes list. For a webhook (for example a marketplace) verify the signature over the raw body before parsing it, compare in constant time, and limit the body size.
- **Scheduled job**: implement `ScheduledJob` (`interval` is a fixed delay after each run, so runs never overlap) and add it to the jobs list. A failing run is logged and the job runs again.
- **Panel screen**: implement `PanelScreen`, register its routes with `page` (GET) or `action` (POST) giving the `Permission` each needs (add a key to `Permission` and to the docs above for a new one), and add it to the screens in `Panel`. The routing runs the session, CSRF and permission checks before the handler, audits every action, and rejects a duplicate method and path at startup. Panel HTML contains no inline script or style.
- **Database**: all JDBC goes through `Database.transaction`, which runs a plain (non-suspending) block on a dispatcher as wide as the pool, so a transaction can never hold a connection while suspended. Never call blocking JDBC from a JDA or Ktor thread, and never `complete()` a JDA request inside a coroutine; use `await()`.

## Migrations

Schema changes are SQL files in `src/main/resources/db/migration`, named `V<n>__<description>.sql` and applied at startup by [exposed-shift](https://github.com/MrLarkyy/exposed-shift). A merged migration is immutable (checksums are verified). The bot refuses to start against a database that holds a migration newer than the build.

## Tests

```
./gradlew test             unit tests, no Docker
./gradlew integrationTest  tests tagged integration; need Docker (Testcontainers, postgres:18-alpine)
```

Tests are selected by the [TestImpact](https://github.com/Aquatic-gg/TestImpact) Gradle plugin: the default mode `auto` runs only the tests affected by the change. For a full run use `./gradlew test -PtestImpact=full` (or `TEST_IMPACT=full`); CI always does.

## CI

`.github/workflows/ci.yml` runs on pull requests and pushes to `master` with read-only permissions and no secrets: `./gradlew build integrationTest` with the full test selection, then `docker build`.

## License

Apache License 2.0, see `LICENSE`. Copyright 2026 Aquatic.

Third-party: the panel serves [htmx](https://htmx.org) 2.0.11 (`src/main/resources/panel/static/htmx.min.js`, unmodified) under the 0BSD licence.
