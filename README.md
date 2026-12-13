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
| `AUDIT_RETENTION_DAYS` | no | Days to keep audit entries, 30 to 3650; empty keeps them forever (the default), anything else stops the start |
| `RECONCILE_INTERVAL_MINUTES` | no | Minutes between full role reconciliation passes, 5 to 1440, default `60`; anything else stops the start |
| `CUSTOMER_ROLE_ID` | no | Role every license holder gets besides the product role; empty means no customer role, otherwise a positive role id |
| `PANEL_BASE_URL` | with the panel | Public origin of the staff panel, `https://panel.example` (no path); plain `http` only for `localhost` |
| `DISCORD_CLIENT_ID` | with the panel | OAuth2 client id of the Discord application |
| `DISCORD_CLIENT_SECRET` | with the panel | OAuth2 client secret of the Discord application |
| `PANEL_ROLE_PERMISSIONS` | with the panel | Staff roles, `roleId:permission,permission;roleId:*`; at most 50 roles, `*` means every permission, keys below |
| `TICKET_CHANNEL_ID` | with tickets | Text channel whose private threads hold the tickets; positive channel id |
| `TICKET_SUPPORT_ROLE_ID` | with tickets | Role mentioned in every new ticket thread; positive role id |
| `TICKET_MAX_OPEN` | no | Tickets one person may have open at once, 1 to 10, default `2` |
| `TICKET_INACTIVITY_WARN_HOURS` | no | Hours without a message before an open ticket is warned, 1 to 120, default `48` |
| `TICKET_INACTIVITY_CLOSE_HOURS` | no | Hours after the warning, without a message, before the ticket is closed, 1 to 72, default `24`; warn plus close must be under 168 |
| `TICKET_TRANSCRIPT_RETENTION_DAYS` | no | Days to keep stored transcripts, 30 to 3650; empty keeps them forever (the default) |
| `PANEL_TRUST_PROXY` | no | `true` when a reverse proxy puts the client address into `X-Forwarded-For` (the last entry is used), default `false`; required behind a reverse proxy; used only to tell visitors apart for the login rate limit |

The four panel variables work as a group: none set means no panel, a partly set group stops the start naming the missing variables. The same holds for `TICKET_CHANNEL_ID` and `TICKET_SUPPORT_ROLE_ID`: none of the `TICKET_*` variables set means no tickets, and the two required ones must come together with the optional ones. Values are never printed.

The bot requests one privileged gateway intent, `GUILD_MEMBERS` (for member joins and for finding who holds a product role). Enable **Server Members Intent** in the developer portal under Bot, Privileged Gateway Intents. Without it Discord refuses the login and the bot stops at start with an error naming the Server Members Intent. Members are not cached; the bot reads them from Discord when needed.

With tickets configured the bot also requests the `GUILD_MESSAGES` intent and a second privileged one, `MESSAGE_CONTENT`: transcripts and inactivity tracking need the text of messages in ticket threads. Enable **Message Content Intent** next to the Server Members Intent. Without it Discord refuses the login and the start error names both intents. Without ticket variables the bot requests neither.

## Health

- `GET /health/live` answers 200 while the process runs.
- `GET /health/ready` answers 200 when the database and the Discord gateway are healthy, otherwise 503 with the names of the failing probes. The container healthcheck uses it.

## Audit

Every staff-initiated or system change is recorded in the `audit_log` table in the same transaction as the change (`AuditedTransactions.write`); a write that records no entry is rolled back, except one that found nothing to change and says so. Staff with the Manage Server permission query it with `/audit product slug:` (archived products too), `/audit license id:` and `/audit user user:` (private answer, newest entries, oldest first, with the count of older ones not shown).

- **Append-only**: a database trigger refuses `UPDATE` and `TRUNCATE`, and `DELETE` unless the session sets `bot.audit_purge` inside `audit_log_purge`; the application role must not set it anywhere else. The bot has no code path that changes or removes an entry. The database owner can still disable triggers, so the guarantee holds against the bot, not against the operator.
- **Retention**: with `AUDIT_RETENTION_DAYS` set, a daily job calls `audit_log_purge(days)`, the only way to delete entries; it removes whole entries older than the horizon and refuses less than 30 days. Unset, nothing is scheduled and entries are kept forever.
- **Personal data**: people appear as a pseudonymous subject id; the Discord id lives only in the `subjects` table, so erasing a person means clearing that one column and the history stays intact (the actor then shows as `erased`). Snapshots hold no Discord user id (product role and category ids are stored). The reason text is free text kept immutably: staff must not put personal data in it.

## Products

Staff with the Manage Server permission manage the catalog; every answer is private and every write is audited with the invoking member and a required `reason` (3 to 500 characters).

- `/product add slug name reason [role] [category] [version-source] [supported-versions]`
- `/product edit slug reason [new-slug] [name] [role] [category] [version-source] [supported-versions] [clear]`: only the given fields change; `clear` empties one of role, category, version-source or supported-versions. An edit that changes nothing is refused.
- `/product remove slug reason`: archives the product.
- `/product list`: every product, archived ones included, cut to one message with a count of those left out.
- `/product listing set slug marketplace url price currency reason` and `/product listing remove slug marketplace reason`: one listing per marketplace (BuiltByBit, SpigotMC, Polymart); the URL must be https on that marketplace, the price 0 to 10000 with at most two decimals, the currency USD or EUR.

A product role cannot be @everyone, a role managed by an integration, a role above the bot, or a role another product already uses. Because a license grants it and the full pass strips it from everyone else, it must also carry no moderation power: a role with Administrator, any Manage permission, Kick, Ban, Timeout Members or Mention Everyone is refused. Whoever ties a role needs Manage Roles and a highest role above it. Changing or clearing a product's role takes the old role from everyone who holds it and gives the new one to the product's license holders shortly after the change commits. The old role is recorded as retired in the same transaction as the change; if taking it from any holder fails (Discord refuses or errors) or the bot stops first, it stays retired (managed, never granted) and every full pass retries until nobody holds it, so a restart or a Discord outage does not leave it behind. A role the bot cannot manage stays retired until it is moved below the bot or deleted. The ticket category must be a category channel.

The **public read model** (`ProductCatalog.publicProducts`, `ProductView`) exposes the slug, name, status, listings, version source and supported versions only, never Discord ids or timestamps; the **admin model** (`Product`, `/product list`) adds the role, ticket category, id and timestamps. **Archiving** keeps the row, its listings, its history and (later) its licenses: an archived product stays in the admin list and in `/audit product`, is marked archived in the public read model, and cannot be archived twice.

## FAQ

`/faq question [product] [public]` answers a frequently asked question. `question` autocompletes (at most 25 suggestions, ranked: question prefix, word prefix, anywhere in the question, then the entry id); `product` narrows the list to one product's entries or `General`. Answers are ephemeral and can never mention anyone. `public:true` posts for everyone only when the member has Manage Server; anyone else still gets a private answer plus a note.

Entries are Markdown files in `src/main/resources/faq/<id>.md`, reviewed in pull requests and shipped in the image:

```
---
product: general
question: How long until my license role appears?
---
The answer, as posted in Discord.
```

- The **id** is the file name without `.md`: lowercase letters, digits and hyphens, 3 to 64 characters. Ids are permanent: never rename or reuse one, because other features refer to an entry by it (`FaqCatalog.find(id)`).
- `product` is `general` or a product slug; `question` is one line of at most 100 characters; the answer is at most 1700 characters and must not contain `@everyone`, `@here` or a user or role mention. Both keys are required and no other key is allowed.
- A product slug that is not an active product is not an error (registry data changes at runtime): the entry is still found by its question, but its product is not offered in the `product` list.
- A bad entry (bad field, duplicate id, bad encoding) is skipped and logged as `FAQ <file>: <reason>`; the bot starts and serves the others. `BundledFaqTest` fails the build for a bad bundled entry.
- The Gradle task `faqIndex` writes `faq/index.txt` (the entry file names) into the jar, because a jar cannot be listed as a directory. Adding an entry needs no other change.
- The product list is read from the database within 2 seconds; if that fails the `product` suggestions fall back to the slugs that have entries.

## Licenses and roles

Discord roles are a projection of the licenses: a member holds a product role exactly while an active, unsuspended, unexpired license of that product names them (and the customer role while they hold any). The bot adds and removes only product roles and the customer role, never any other role.

- A change to a license, and a member joining the guild, reconciles that member shortly after the change commits. A full pass runs every `RECONCILE_INTERVAL_MINUTES` over every license holder and every member holding a product role or a retired product role, so a role edited by hand is reverted at the next pass.
- Role changes are paced at five per second; a member who left the guild is skipped, and a failure for one member is logged and never stops the others. If the database cannot be read, no role is removed.
- The bot's own role must sit above every product role and the customer role, otherwise Discord refuses the change; the refusal is logged.

## Staff panel

A server-rendered web panel under `/panel` for staff, off unless the panel variables are set. Staff sign in with Discord; what they may do follows their guild roles.

1. In the Discord developer portal create (or reuse) an application and add the redirect URI `<PANEL_BASE_URL>/panel/auth/callback`. Put its client id and secret into `DISCORD_CLIENT_ID` and `DISCORD_CLIENT_SECRET`. The login asks for the `identify` scope only and does not send `prompt`, so Discord's default consent applies: staff see the authorise screen at every sign-in.
2. Set `PANEL_ROLE_PERMISSIONS`, for example `111111111111111111:dashboard.view;222222222222222222:*`. Permission keys: `dashboard.view` (the dashboard) and `sessions.manage` (list and end panel sessions). A member holding no listed role cannot sign in; the bot learns roles by asking Discord, which needs the Server Members Intent enabled in the developer portal (see above).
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

## Tickets

Support tickets are private threads in one channel, off unless `TICKET_CHANNEL_ID` and `TICKET_SUPPORT_ROLE_ID` are set. Everything lives in Postgres, so a restart loses nothing.

Setup:

1. Enable the Message Content Intent (see above).
2. Give the bot, on the ticket channel, **View Channel**, **Create Private Threads**, **Send Messages in Threads**, **Read Message History** and **Manage Threads**. The bot checks these at start; when one is missing it logs which and nobody can open a ticket until the next start.
3. Let the support role, and any staff who answer, **View Channel** and **Manage Threads** on the channel, otherwise they cannot see private threads they were not added to. The claim and close buttons work for members with **Manage Server** or the support role; the `/ticket` command needs **Manage Server**.
4. Run `/ticket panel` in any channel: it posts the button message in the ticket channel.

Flow:

- A member presses **Open a ticket** and fills a form: the product, Minecraft version, server software, plugin version and an optional https log link. The ticket gets a private thread named `[P1]` or `[P2]` with its number and product. `[P1]` is a buyer: the person holds an active license of that product (a license shared with them counts once shared licenses are provided to the bot; none are yet); others, and holders whose license is expired or suspended, are `[P2]` (the opening message says when the license is inactive). The support role is mentioned once, in the opening message; text people type is never allowed to ping anyone.
- A person has at most `TICKET_MAX_OPEN` tickets open at once. The limit holds when two forms arrive together.
- The thread shows the reported plugin version next to the latest one when the product has a version source (`/product add ... version-source`). The source must answer an https request within 3 seconds with at most 16 KB; the result is a JSON object with `name` or `version`, or plain text whose first line is the version. A version is remembered for 30 minutes, a failure for 5. When it fails, the ticket simply has no hint.
- Staff claim and close with the buttons in the thread. Closing locks and archives the thread, stores the transcript and sends it to the opener as `ticket-<id>.txt` in a direct message with rating buttons 1 to 5. The opener can rate once; the buttons are removed after. A person whose direct messages are closed does not get the file; the transcript is kept and staff fetch it with `/ticket transcript id`.
- After `TICKET_INACTIVITY_WARN_HOURS` without a message the thread gets a warning mentioning the opener; a message from anyone (not a bot) clears it. After `TICKET_INACTIVITY_CLOSE_HOURS` more hours without one the ticket is closed like a staff close, recorded in the audit log as the system actor `ticket-inactivity`. The license marker never decides this. A ticket whose thread was deleted is closed the same way, as `ticket-thread-gone`. A job runs every 10 minutes, finishes a transcript an interrupted close still owed (only for tickets closed more than 2 minutes ago) and removes tickets that never received a thread.
- `/ticket stats [days]` (1 to 365, default 30, private): tickets opened and closed, the median and 90th percentile time to the first staff reply, and per staff member how many tickets they claimed and closed.

Data: a ticket stores the reported versions and log link, the timestamps, the rating and the transcript text. People are kept as pseudonymous subject ids, never as a Discord id (see Audit: personal data), so erasing a person means clearing the Discord id in `subjects`; the transcript table is keyed by the same subject id and can be deleted by it. The transcript holds what everyone wrote in the thread, up to 2 MB, plus attachment links. With `TICKET_TRANSCRIPT_RETENTION_DAYS` set a daily job deletes transcripts older than that; the ticket row stays. Staff claims and closes are audited with the opener as the affected subject; reading a transcript with `/ticket transcript` is not.

## Layout

```
src/main/kotlin/gg/aquatic/bot
  Main.kt            entry point: config, start, exit code
  app/               BotApplication (composition root), Lifecycle, Service
  config/            environment to BotConfig, validation
  discord/           DiscordService: login, guild command sync, member joins, gateway probe
  reconcile/         role projection: DesiredRoles, RoleReconciler, GuildRoleGateway, JDA gateway
  license/           licenses: LicenseStore
  command/           SlashCommand, CommandRegistry, StaffGate, HealthCommand
  audit/             audit log: AuditedTransactions, AuditLog, AuditCommand, AuditRetentionJob
  product/           products and listings: ProductService, ProductCatalog, ProductRules, ProductCommand
  ticket/            tickets: TicketService, TicketStore, TicketInteractions, TicketCommand, lifecycle jobs, VersionLookup
  faq/               FAQ: FaqEntry, FaqParser, FaqCatalog, FaqSearch, FaqText, FaqCommand
  http/              HttpServer, HttpRoutes, HealthRoutes
  health/            HealthCheck and its probes
  persistence/       Database (Hikari + Exposed), Migrations
  schedule/          ScheduledJob, JobScheduler
  panel/             staff panel: Panel, PanelRoutes, PanelScreen; auth/, session/, audit/, web/, screen/
src/main/resources/db/migration   SQL migrations
src/main/resources/faq            FAQ entries, one <id>.md each
src/main/resources/panel/static   panel stylesheet and the vendored htmx script
```

Services start in order (database, panel, HTTP, Discord, tickets, role reconciler, scheduler) and stop in reverse on SIGTERM, each under its own time limit, inside Docker's default 10 second grace. A failing or hanging stop never blocks the rest, and a failed start releases what already started.

## Extending

`BotApplication` is the one place that lists everything; a feature appends to its lists.

- **Slash command**: implement `SlashCommand` and `register` it on the `CommandRegistry`. Names are unique (a duplicate fails at startup). A command that throws answers the user with an ephemeral error. Answer within three seconds, or defer.
- **Autocomplete**: override `SlashCommand.complete` and mark the option `autoComplete`; the registry sends at most 25 choices and answers with none if it fails. Answer within three seconds, so bound any database read.
- **FAQ entry**: add `src/main/resources/faq/<id>.md` (see FAQ above); no code or index change.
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
