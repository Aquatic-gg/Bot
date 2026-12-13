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

The bot requests one privileged gateway intent, `GUILD_MEMBERS` (for member joins and for finding who holds a product role). Enable **Server Members Intent** in the developer portal under Bot, Privileged Gateway Intents. Without it Discord refuses the login and the bot stops at start with an error naming the Server Members Intent. Members are not cached; the bot reads them from Discord when needed.

## Health

- `GET /health/live` answers 200 while the process runs.
- `GET /health/ready` answers 200 when the database and the Discord gateway are healthy, otherwise 503 with the names of the failing probes. The container healthcheck uses it.

## Audit

Every staff-initiated or system change is recorded in the `audit_log` table in the same transaction as the change (`AuditedTransactions.write`); a write that records no entry is rolled back. Staff with the Manage Server permission query it with `/audit product slug:` (archived products too), `/audit license id:` and `/audit user user:` (private answer, newest entries, oldest first, with the count of older ones not shown).

- **Append-only**: a database trigger refuses `UPDATE` and `TRUNCATE`, and `DELETE` outside the retention function. The bot has no code path that changes or removes an entry. The database owner can still disable triggers, so the guarantee holds against the bot, not against the operator.
- **Retention**: with `AUDIT_RETENTION_DAYS` set, a daily job calls `audit_log_purge(days)`, the only way to delete entries; it removes whole entries older than the horizon and refuses less than 30 days. Unset, nothing is scheduled and entries are kept forever.
- **Personal data**: people appear as a pseudonymous subject id; the Discord id lives only in the `subjects` table, so erasing a person means clearing that one column and the history stays intact (the actor then shows as `erased`). Snapshots never hold a Discord id. The reason text is free text kept immutably: staff must not put personal data in it.

## Products

Staff with the Manage Server permission manage the catalog; every answer is private and every write is audited with the invoking member and a required `reason` (3 to 500 characters).

- `/product add slug name reason [role] [category] [version-source] [supported-versions]`
- `/product edit slug reason [new-slug] [name] [role] [category] [version-source] [supported-versions] [clear]`: only the given fields change; `clear` empties one of role, category, version-source or supported-versions. An edit that changes nothing is refused.
- `/product remove slug reason`: archives the product.
- `/product list`: every product, archived ones included, cut to one message with a count of those left out.
- `/product listing set slug marketplace url price currency reason` and `/product listing remove slug marketplace reason`: one listing per marketplace (BuiltByBit, SpigotMC, Polymart); the URL must be https on that marketplace, the price 0 to 10000 with at most two decimals, the currency USD or EUR.

A product role cannot be @everyone, a role managed by an integration, a role above the bot, or a role another product already uses. The ticket category must be a category channel.

The **public read model** (`ProductCatalog.publicProducts`, `ProductView`) exposes the slug, name, status, listings, version source and supported versions only, never Discord ids or timestamps; the **admin model** (`Product`, `/product list`) adds the role, ticket category, id and timestamps. **Archiving** keeps the row, its listings, its history and (later) its licenses: an archived product stays in the admin list and in `/audit product`, is marked archived in the public read model, and cannot be archived twice.

## Licenses and roles

Discord roles are a projection of the licenses: a member holds a product role exactly while an active, unsuspended, unexpired license of that product names them (and the customer role while they hold any). The bot adds and removes only product roles and the customer role, never any other role.

- A change to a license, and a member joining the guild, reconciles that member shortly after the change commits. A full pass runs every `RECONCILE_INTERVAL_MINUTES` over every license holder and every member holding a product role, so a role edited by hand is reverted at the next pass.
- Role changes are paced at five per second; a member who left the guild is skipped, and a failure for one member is logged and never stops the others. If the database cannot be read, no role is removed.
- The bot's own role must sit above every product role and the customer role, otherwise Discord refuses the change; the refusal is logged.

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
  http/              HttpServer, HttpRoutes, HealthRoutes
  health/            HealthCheck and its probes
  persistence/       Database (Hikari + Exposed), Migrations
  schedule/          ScheduledJob, JobScheduler
src/main/resources/db/migration   SQL migrations
```

Services start in order (database, HTTP, Discord, role reconciler, scheduler) and stop in reverse on SIGTERM, each under its own time limit, inside Docker's default 10 second grace. A failing or hanging stop never blocks the rest, and a failed start releases what already started.

## Extending

`BotApplication` is the one place that lists everything; a feature appends to its lists.

- **Slash command**: implement `SlashCommand` and `register` it on the `CommandRegistry`. Names are unique (a duplicate fails at startup). A command that throws answers the user with an ephemeral error. Answer within three seconds, or defer.
- **HTTP route**: implement `HttpRoutes` and add it to the routes list. For a webhook (for example a marketplace) verify the signature over the raw body before parsing it, compare in constant time, and limit the body size.
- **Scheduled job**: implement `ScheduledJob` (`interval` is a fixed delay after each run, so runs never overlap) and add it to the jobs list. A failing run is logged and the job runs again.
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
