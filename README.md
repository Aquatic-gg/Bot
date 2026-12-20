# Bot

The Aquatic community Discord bot: a Kotlin service (JDA, Ktor, PostgreSQL) that runs as one container. This repository is the skeleton: configuration, ordered startup and shutdown, Discord login with guild slash commands, health endpoints, database migrations and a job scheduler. Features (product registry, license sync, tickets, showcase) plug into the seams described below.

## Quick start

1. Copy `.env.example` to `.env` and fill in `DISCORD_TOKEN`, `DISCORD_GUILD_ID`, `DATABASE_PASSWORD` and `DATABASE_MIGRATION_PASSWORD`, two different values (the other database values are set by `compose.yaml`; see Database roles and upgrade).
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
| `DATABASE_USER` | yes | Database user the bot serves as; with `DATABASE_MIGRATION_USER` set, a restricted role of 1 to 63 letters, digits and underscores that must already exist |
| `DATABASE_PASSWORD` | yes | Password of `DATABASE_USER` |
| `DATABASE_MIGRATION_USER` | no | Role that owns the schema and runs migrations; set together with `DATABASE_MIGRATION_PASSWORD` and different from `DATABASE_USER`. Unset: one role does both and the audit log is append-only against the bot only (a warning is logged) |
| `DATABASE_MIGRATION_PASSWORD` | no | Password of `DATABASE_MIGRATION_USER`; both or neither |
| `HTTP_HOST` | no | Bind address of the HTTP server, default `0.0.0.0` |
| `HTTP_PORT` | no | HTTP port, default `8080` |
| `DATABASE_POOL_SIZE` | no | Connection pool size 1 to 50, default `5` |
| `DATABASE_SOCKET_TIMEOUT_SECONDS` | no | Seconds a database connection may wait for the server before the call fails (pgjdbc `socketTimeout`), 1 to 3600, default `30`; a statement that legitimately runs longer, such as a large migration, needs a higher value |
| `LOG_LEVEL` | no | `TRACE`, `DEBUG`, `INFO`, `WARN` or `ERROR` (case-insensitive), default `INFO`; empty means the default, anything else stops the start |
| `AUDIT_RETENTION_DAYS` | no | Days to keep audit entries, 30 to 3650; empty keeps them forever (the default), anything else stops the start |
| `RECONCILE_INTERVAL_MINUTES` | no | Minutes between full role reconciliation passes, 5 to 1440, default `60`; anything else stops the start |
| `STATS_REFRESH_MINUTES` | no | Minutes between refreshes of a product's marketplace and bStats numbers, 30 to 1440, default `60`; anything else stops the start (see Product stats) |
| `GITHUB_API_TOKEN` | no | Token that lifts the GitHub rate limit for release lookups; printable ASCII, at most 256 characters; never logged |
| `VOXEL_API_KEY` | no | Voxel.shop creator API key for purchase checks and to enable the Voxel version read (the key is not sent with that public request). Keep in the secret store. Works independently of BuiltByBit. |
| `BUILTBYBIT_API_TOKEN` | no | BuiltByBit API token; without it BuiltByBit products are not refreshed (see Product stats) and BuiltByBit purchases are not verified (see Marketplace verification); never logged |
| `BUILTBYBIT_POLL_MINUTES` | no | Minutes between checks of the linked BuiltByBit purchases, 5 to 1440, default `15`; anything else stops the start (see Marketplace verification). It also paces the marketplace version job and sets its stale age (see Marketplace versions) |
| `BUILTBYBIT_AUTH_SCHEME` | no | Set `Token` for the v2 creator API. The compatibility default is `Private`. Only 1 to 20 ASCII letters are accepted. It applies to the marketplace polling, the changelog reads and the latest-version read; the v1 product stats keep `Private`. |
| `BUILTBYBIT_CLIENT_ID`, `BUILTBYBIT_CLIENT_SECRET`, `BUILTBYBIT_REDIRECT_URI` | no | Set all three for Connect BuiltByBit. Requires `BUILTBYBIT_API_TOKEN` and `VERIFY_REVIEW_CHANNEL_ID`. |
| `CUSTOMER_ROLE_ID` | no | Role every license holder gets besides the product role; empty means no customer role, otherwise a positive role id |
| `STAFF_ROLE_PERMISSIONS` | for the write API | Staff roles, `roleId:permission,permission;roleId:*`; at most 50 roles, `*` means every permission (`tickets.read`, `reviews.moderate`, `assets.read` and `assets.manage` included), keys in Write API |
| `TICKET_CHANNEL_ID` | with tickets | Text channel whose private threads hold the tickets; positive channel id |
| `HELP_FORUM_IDS` | no | Comma-separated list of up to 20 distinct Discord help forum IDs. Empty disables forum hints. |
| `TICKET_SUPPORT_ROLE_ID` | with tickets | Role mentioned in every new ticket thread; positive role id |
| `TICKET_MAX_OPEN` | no | Tickets one person may have open at once, 1 to 10, default `2` |
| `TICKET_INACTIVITY_WARN_HOURS` | no | Hours without a message before an open ticket is warned, 1 to 120, default `48` |
| `TICKET_INACTIVITY_CLOSE_HOURS` | no | Hours after the warning, without a message, before the ticket is closed, 1 to 72, default `24`; warn plus close must be under 168 |
| `TICKET_TRANSCRIPT_RETENTION_DAYS` | no | Days to keep stored transcripts, 30 to 3650; empty keeps them forever (the default) |
| `SHOWCASE_CHANNEL_ID` | no | Text channel that holds one message per active product; positive channel id, different from `TICKET_CHANNEL_ID`; empty means no showcase (see Showcase) |
| `RELEASE_CHANNEL_ID` | with the group | Text channel the release announcements go to; positive channel id, different from `TICKET_CHANNEL_ID` and `SHOWCASE_CHANNEL_ID` (checked at start); see Releases (the changelog comes from BuiltByBit when `BUILTBYBIT_API_TOKEN` is set) |
| `VERIFY_REVIEW_CHANNEL_ID` | no | Staff-only text channel that receives manual `/verify` reviews and claim conflict flags; positive channel id; empty means no `/verify` (see Verification) |
| `VERIFY_REVIEW_REMINDER_DAYS` | no | Age of a pending request at its one staff reminder, default 3 whole days, 1–365 and below the expiry age |
| `VERIFY_REVIEW_EXPIRY_DAYS` | no | Age at which an undecided request expires, default 14 whole days, 1–365 |
| `REVIEW_FEED_CHANNEL_ID` | no | Text channel that receives the BuiltByBit reviews of active products; positive channel id, different from the ticket, showcase, release and verify review channels (checked at start); needs `BUILTBYBIT_API_TOKEN`; empty means no Discord feed, the reviews are still collected for the website (see Review feed and Reviews) |
| `GITHUB_WEBHOOK_SECRET` | with the group | The secret of the GitHub webhook, 32 to 256 printable characters without whitespace; never logged |
| `API_TRUST_PROXY` | no | `true` when a reverse proxy puts the client address into `X-Forwarded-For` (the last entry is used), default `false`; required behind a reverse proxy; used only to tell API clients apart for the API rate limits. The old name `PANEL_TRUST_PROXY` is still read when this one is unset (one warning at start asks for the rename) |
| `REBUILD_HOOK_URL` | with the hook | `https://` (or `http://`) URL the bot POSTs to after a product change, without credentials in the URL |
| `REBUILD_HOOK_SECRET` | with the hook | HMAC key of the hook signature, at least 32 bytes without whitespace; never logged |
| `BOT_API_KEYS` | for the write API | Service keys of the signed write API, `id:secret;id:secret`: id 1 to 32 characters of `a-z`, `0-9` and `-`, secret in base64url of at least 32 bytes, at most 5 keys; needs `STAFF_ROLE_PERMISSIONS`; never logged (see Write API) |
| `ASSET_STORAGE_ENDPOINT`, `ASSET_STORAGE_REGION`, `ASSET_STORAGE_BUCKET`, `ASSET_STORAGE_ACCESS_KEY`, `ASSET_STORAGE_SECRET_KEY` | with the group | S3-compatible bucket of the free assets: `https` endpoint without path or credentials, region (letters, digits, dashes), bucket name, and the access key pair (printable characters, at most 256; both never logged). All five or none: a partial group stops the start naming the missing variables. None set: the catalog and grants work, uploads and downloads answer unavailable (see Free assets) |
| `ASSET_STORAGE_PATH_STYLE` | no | `true` (default) or `false`: path-style or virtual-hosted-style bucket addressing |
| `ASSET_MAX_BYTES` | no | Largest asset file, 1048576 to 2147483648 bytes, default `268435456` (256 MiB) |
| `ASSET_LINK_TTL_SECONDS` | no | Seconds a download link lives, 60 to 900, default `300` |

`REBUILD_HOOK_URL` and `REBUILD_HOOK_SECRET` work as a group: none set means no hook, one without the other stops the start naming the missing variable. `RELEASE_CHANNEL_ID` and `GITHUB_WEBHOOK_SECRET` work the same way: none set means no release announcements.

`TICKET_CHANNEL_ID` and `TICKET_SUPPORT_ROLE_ID` work as a group: none of the `TICKET_*` variables set means no tickets, and the two required ones must come together with the optional ones. Values are never printed.

Removed settings: `PANEL_BASE_URL`, `DISCORD_CLIENT_ID`, `DISCORD_CLIENT_SECRET` and `PANEL_ROLE_PERMISSIONS` are ignored with one warning at start (the warning names them, never their values). The staff mapping is read from `STAFF_ROLE_PERMISSIONS` only: with `BOT_API_KEYS` and only the old `PANEL_ROLE_PERMISSIONS` set the start is refused, naming the rename.

The bot requests one privileged gateway intent, `GUILD_MEMBERS` (for member joins and for finding who holds a product role). Enable **Server Members Intent** in the developer portal under Bot, Privileged Gateway Intents. Without it Discord refuses the login and the bot stops at start with an error naming the Server Members Intent. Members are not cached; the bot reads them from Discord when needed.

Tickets and help forums require `GUILD_MESSAGES` and the privileged `MESSAGE_CONTENT` intent. Enable **Message Content Intent** next to Server Members Intent before configuring either feature. Without both features the bot requests neither message intent.

## Health

- `GET /health/live` answers 200 while the process runs.
- `GET /health/ready` answers 200 when the database and the Discord gateway are healthy, otherwise 503 with the names of the failing probes. The container healthcheck uses it.

## Audit

Every staff-initiated or system change is recorded in the `audit_log` table in the same transaction as the change (`AuditedTransactions.write`); a write that records no entry is rolled back, except one that found nothing to change and says so. Staff with the Manage Server permission query it with `/audit product slug:` (archived products too), `/audit license id:`, `/audit review id:` and `/audit user user:` (private answer, newest entries, oldest first, with the count of older ones not shown). The signed `POST /api/v1/admin/audit/search` shows the same entries as `/audit` to the website, paged (see Punishments and audit). `/lookup user user:` (Manage Server, private answer) shows a member's licenses with their expiry, subusers given and received, active punishments and newest tickets, with hints for the matching `/audit` queries; it writes a `staff.user_lookup` entry with the path `/lookup user` and the invoking member as actor, and a failing audit write does not refuse the answer. The command is registered only while the staff audit trail runs.

- **Append-only**: a database trigger refuses `UPDATE` and `TRUNCATE`, and `DELETE` unless the session sets `bot.audit_purge` inside `audit_log_purge`; the application role must not set it anywhere else. The bot has no code path that changes or removes an entry. With `DATABASE_MIGRATION_USER` set (the compose default) the app role has no `DELETE`, `UPDATE`, `TRUNCATE` or `TRIGGER` on `audit_log`, owns nothing and cannot alter the triggers, and `audit_log_purge` is `SECURITY DEFINER`, so even a compromised bot cannot rewrite or drop entries; the owner role and the database superuser still can. Without it, the owner can still disable triggers and the guarantee holds against the bot code only.
- **Retention**: with `AUDIT_RETENTION_DAYS` set, a daily job calls `audit_log_purge(days)`, the only way to delete entries; it removes whole entries older than the horizon and refuses less than 30 days. Unset, nothing is scheduled and entries are kept forever.
- **Staff access events**: refused and denied API calls and staff reads of users, licenses, punishments, the ticket queue, reviews and the audit trail are entries with the actions `api.*` and `staff.*`, the target kind `ACCESS` (id 0) and the reason `<action> <outcome>`. The actor is the staff member, or the system source `api` when nobody is identified; the snapshot holds the outcome, the path without query and a short reason code. The write is bounded to 2 seconds for the caller; an event that missed it is in the log instead, and one whose write was only slow can end up in both. Earlier staff access rows with actions `panel.*` (target `ACCESS`) stay in the log: rows about a member show in `/audit user`; refused sign-ins (`panel.login_denied`) stay in the table only.
- **Personal data**. Audit rows identify people through pseudonymous subjects. After erasure the actor shows as `erased`. New verification snapshots omit payment references. Staff must keep personal data out of immutable reasons and snapshots. Existing entries, including any old payment references, remain until the configured purge.

## Data erasure

1. Use `/forgetme` in the community server. The bot replies privately with a request number. Give it to staff privately. Repeating the command while the request is valid returns the same number. It expires after 24 hours. The bot purges expired requests daily.
2. Staff must verify the requester, review legacy transcripts and deal separately with any copies on Discord, downloaded files, logs or backups. Older transcripts contain display names that can repeat or change. Never infer authorship from a name alone. Where a whole closed transcript must be removed after review, use `/forget-confirm transcript id:<ticket> reviewed:true`. This is irreversible and audited.
3. A different member with Manage Server uses `/forget-confirm request id:<request> member:<requester> reviewed:true`. Use the number from `/forgetme` here, not a ticket number. The command refuses an expired or mismatched request. Replies are private.
4. Active licenses including grace periods, pending or active sharing, open support or verification cases, unfinished transcript delivery and unsettled refunds can delay erasure. Resolve these first and request a new number if needed. Confirmation does not revoke entitlements.

Run one bot instance per database. The bot tracks submitted verification and ticket forms from acknowledgement through processing, as well as claim reports and transcript transfers to members or staff. If confirmation is blocked during a transfer, retry after it finishes. Retention skips a transcript being delivered and checks it again on the next run.

The service uses Discord identities to manage access, assign roles and resolve staff cases. Marketplace links, proof metadata and payment references support verification, refunds and duplicate claim checks. Erasure removes the subject's Discord mapping, scrubs closed ticket details and removes their stored verification and purchase links. Inactive license and historical sharing rows lose the erased member's identity while preserving product history and quotas. Active enforcement, including blacklist and protected payment entries, remains effective. From migration V22, an active restriction keeps the Discord ID for enforcement until pardon or the expiry sweep, then drops the record and uses the original pseudonym in the audit log. Digests of claimed payment references prevent claiming the same payment again. Erasure also deletes the member's free-asset unlock grants, last review checks and download records (see Free assets). A review check or grant still in flight when the erasure is confirmed can write a row afterwards (a residual risk; a new erasure request removes it); the audit entries of staff grants stay under the pseudonymous subject.

The bot deletes transcripts of the requester's own tickets. For other tickets it can remove individually attributed messages, including their attachment links, from transcripts created since migration V21. Author keys are SHA-256 digests of Discord IDs and stay internal. A temporary cutoff prevents an old open thread from restoring erased messages at close. It also protects against delayed API denials linking the account again. A daily job removes the marker after one day if no older thread still needs a transcript. Material written by other people, such as quotes or mentions, requires staff review.

Configure `AUDIT_RETENTION_DAYS` and `TICKET_TRANSCRIPT_RETENTION_DAYS` separately. Daily jobs enforce each configured horizon. Transcript retention ends pending delivery and removes the text when either the closure or the stored transcript is older than the horizon. Unset values leave the corresponding data in place until an applicable removal. Application logs redact long numeric identifiers. Operators control access to and retention of console output, external logs and backups. Bot database erasure cannot remove Discord messages, marketplace records or downloaded copies.

## Products

Staff with the Manage Server permission manage the catalog; every answer is private and every write is audited with the invoking member and a required `reason` (3 to 500 characters).

- `/product add slug name reason [role] [category] [version-source] [supported-versions] [bstats-id] [github-repo] [ping-role]`
- `/product edit slug reason [new-slug] [name] [role] [category] [version-source] [supported-versions] [bstats-id] [github-repo] [ping-role] [clear]`: only the given fields change; `clear` empties one of role, category, version-source, supported-versions, bstats-id, github-repo or ping-role. An edit that changes nothing is refused.
- `/product remove slug reason`: archives the product.
- `/product list`: every product, archived ones included, cut to one message with a count of those left out.
- `/product listing set slug marketplace url price currency reason` and `/product listing remove slug marketplace reason`: one listing per marketplace (BuiltByBit, SpigotMC, Polymart); the URL must be https on that marketplace, the price 0 to 10000 with at most two decimals, the currency USD or EUR.

A product role cannot be @everyone, a role managed by an integration, a role above the bot, or a role another product already uses. Because a license grants it and the full pass strips it from everyone else, it must also carry no moderation power: a role with Administrator, any Manage permission, Kick, Ban, Timeout Members or Mention Everyone is refused. Whoever ties a role needs Manage Roles and a highest role above it. Changing or clearing a product's role takes the old role from everyone who holds it and gives the new one to the product's license holders shortly after the change commits. The old role is recorded as retired in the same transaction as the change; if taking it from any holder fails (Discord refuses or errors) or the bot stops first, it stays retired (managed, never granted) and every full pass retries until nobody holds it, so a restart or a Discord outage does not leave it behind. A role the bot cannot manage stays retired until it is moved below the bot or deleted. The ticket category must be a category channel.

Three optional fields say where a product's live numbers and release news come from. `bstats-id` is the plugin id on bStats (1 to 9999999). `github-repo` is `owner/name` (a github.com URL is accepted and shortened); it is stored lower-case, and one repository belongs to one product. `ping-role` is the role members opt in to for release pings: staff pick an existing role, the bot never creates one. It is checked like a product role, and it can never be another product's role, a subuser role, a retired role or a ping role of another product; the database enforces that in both directions, so a product role cannot later become a ping role either. The reconciler never grants or takes a ping role.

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

### Expiry, grace and warnings

A license with an expiry keeps its access for the product's **grace** after it (0 to 720 hours, none by default). The database is the timer: a job runs every 30 seconds, claims each notice and each expiry in a row keyed on the license and its `expires_at`, and so neither repeats nor skips one across a restart. Holder and active subusers get one direct message at 7 days and one at 1 day before expiry (after downtime only the most urgent pending one is sent); a member with closed DMs is skipped and logged. A renewal or an extension changes `expires_at`, which arms fresh warnings and cancels a pending expiry. A message lost between its claim and its delivery is not repeated.

### `/license`

Staff (Manage Server, checked again when the command runs) manage licenses by hand; every action takes a reason of 3 to 500 characters and is recorded in the audit log with the invoking member. Answers are private.

- `/license grant user product reason [duration]`: a manual license, with `duration` such as `12h`, `30d` or `4w` (1 hour to 3650 days) a temporary one that the expiry job ends like a marketplace license. Refused while the member already has a license of the product that gives access.
- `/license revoke user product reason`: every license the member has of the product becomes revoked and staff-suspended, so no marketplace report brings it back. The subuser grants behind it end and those subusers are told by direct message.
- `/license extend user product duration reason`: moves the expiry of the member's latest active license on, from its expiry or from now once it has passed; refused for a license without expiry.
- `/license policy product reason [grace-hours] [subuser-role] [clear-subuser-role] [subuser-limit] [swap-limit] [swap-window-days]`: the per-product grace, the role subusers get (never a product role or a role of another product), how many subusers a license can have, and how many subusers a holder can remove within a window of days.

Marketplace integrations report through `LicenseSync.apply` inside their own audited write: a license staff suspended or revoked answers `Locked` and is never changed, and a revoked or refunded report ends the license with the same cascade as `/license revoke` (`LicenseCascade`). `LicenseInactiveListener` is called after the change has committed for each license that stops granting; it is the seam for marking open tickets. Delivery is at least once: a license withheld by a suspension or blacklist is announced again when it is later revoked, refunded or expires, so a listener must be idempotent.

## Subusers

A member who holds a license can share a product with other members (staff turn it on per product with `/license policy`: a subuser role and a limit above zero). A subuser gets the product's **subuser role** and nothing else: never the product role or the customer role. Any member can use `/subuser`; what they may do comes from the licenses they hold, checked again on every call. Answers are private.

- `/subuser add user product`: the caller must hold a license of the product that gives access (a subuser does not, so subusers cannot chain). The invited member must be in the server, not a bot, not a holder of the product, not blacklisted, and not already invited or a subuser; the places taken (active grants and open invitations) must be below the product's limit. The bot sends them a private message with **Accept** and **Decline** buttons; a member whose DMs are closed cannot be reached, so the invitation ends and the holder is told; when Discord only fails to answer in time, the message may still arrive, so the invitation stays open (the holder is told, and can withdraw it with `/subuser remove`). An invitation gives no access until accepted and is void after 7 days.
- `/subuser remove user product`: ends a grant or withdraws an invitation. Removing a member who had access counts against the **swap quota** (3 removals per 30 days by default, set with `/license policy`); grants that end because the license ends, and invitations never accepted, do not count. Staff can remove a subuser through the signed API (see Licenses and users): that removal is not refused for the holder's quota, but it ends the grant as removed and so counts toward the holder's later swap window; it is audited under the staff member and the subuser gets the private message "Your shared access to ... was removed by staff."
- `/subuser list`: who the caller shares with and who shares with them (open grants and live invitations only).

Accepting is one write under the license row lock: the clicker must be the invited member (the custom id is never trusted), the invitation still pending and younger than 7 days, the license still giving access (grace included), the limit holding and the member not blacklisted. Every grant ends with its license: expiry, revocation and refund end active grants and open invitations, tell the members who had access, and reconcile their roles. Suspension and blacklist of the holder only withhold the roles, which return when it lapses.

## Punishments

Staff (Manage Server, checked again when the command runs) punish and pardon members; every action takes a reason of 3 to 500 characters and is recorded in the audit log against the member. Answers are private. Yourself, bots and members with the Administrator permission cannot be punished.

- `/punish user type reason [product] [duration] [marketplace payment-ref]`: `type` is `warn`, `mute`, `ticket-ban`, `license-suspend` or `blacklist`. Without `product` it covers every product; without `duration` it lasts until pardoned. A payment (`payment-ref` is 1 to 64 letters, digits, `_` or `-`) can be named with a blacklist.
- `/pardon id reason`: ends an active punishment, by the number `/punish` answered.
- The website imposes, pardons and lists punishments through the signed API (see Punishments and audit) with the same rules and the same service as the two commands.

What each type does:

- **License suspend** and **blacklist** withhold the roles of the member's licenses (of one product, or all) and, with them, the roles of the subusers of those licenses; licenses the member only shares with others, and other members' licenses, are not touched. When the punishment is pardoned or its duration passes, the same reconcile gives the roles back, with no staff action: a job runs every 30 seconds with the expiry job, marks the punishment lapsed and reconciles the member and those subusers (access is already withheld exactly until the expiry, the job only triggers the role change).
- A **blacklist** also ends the member's pending subuser invitations, and a payment named with it is blacklisted too: `VerificationGuard.check(user, payment)` refuses a blacklisted member and a blacklisted payment, whoever presents it. `ChargebackHook.chargeback(payment, holder)` is the entry for a marketplace chargeback: a global blacklist by the system actor `chargeback`, once per payment however often it is reported. A chargeback (or staff blacklist) for a member who is already blacklisted blacklists the new payment under that blacklist, and only then is it audited; staff are told the payment was added. Pardon and lapse take the member's lock first, so a payment is never attached to a blacklist that ends meanwhile. Pardoning or lapsing a blacklist frees only the payments it holds (a payment two blacklists name stays blocked until both end). The audit entries carry the number of payments, never the payment reference, which would outlive the erasure of the person.
- **Mute** needs a duration of at most 28 days (Discord's cap). Product and global mutes share one server-wide Discord timeout. After recording a mute or a pardon, the bot updates that timeout to the latest expiry of the member's active mutes. It clears the timeout only when none remain. If the update fails, staff see the problem and the recorded change stands. The bot needs the **Moderate Members** permission and a role above the muted member's.
- **Warn** records a warning. **Ticket-ban** prevents the member from opening new tickets for the specified product, or for every product when none is specified. Neither changes roles, subuser access or existing tickets.

## Marketplace verification

A marketplace purchase gives a license, and the license follows the purchase. This is the BuiltByBit part; the member-facing `/verify` command (see Verification) uses the pieces below. It is on when `BUILTBYBIT_API_TOKEN` is set and logs "BuiltByBit verification disabled" once at start otherwise. With the token set and no purchase linked yet it sends no request.

**Setup.** Set `BUILTBYBIT_AUTH_SCHEME=Token` for v2 and supply `BUILTBYBIT_API_TOKEN` through the secret store. Supplying the token also enables polling of linked purchases, including refund handling. Leave it unset to disable verification and polling. Product stats use a separate v1 client with a fixed `Private` scheme; the latest-version read follows `BUILTBYBIT_AUTH_SCHEME`.

**Creator API.** Filters use a single comma-separated value per parameter, for example `resource_ids=42,43&buyer_ids=7,8`. Only successful, complete answers with consistent pagination and records matching all requested filters count. A foreign record or incomplete page fails the lookup or refresh without counting a missing license. License flags accept booleans and numeric 0 or 1. An explicitly inactive temporary license cannot grant access.

- Purchases (`/v2/resources/creator/purchases`, filtered by resource, buyer and transaction id) and licenses (`/v2/resources/creator/licenses`, by resource and buyer; the poll's probe asks by resource alone, one row, and its buyer is the canary of the second query), both paged (`per_page` up to 100, `data.stats.max_page`). Both need the token of the resource's creator.
- A license is permanent (`active` true or false) or temporary (`end_date`). A renewal shows as a later `end_date`.
- **No webhooks, no refund or chargeback field.** The bot polls. A refund can only be inferred from a license that disappears or turns inactive.
- NOT_VERIFIED: the unit of `end_date` (read as Unix seconds; a value that is not a plausible date in seconds makes the whole answer a failure), the unit of the `retry-after` header on a rate limit (on `api.builtbybit.com` a value over 3600 is read as milliseconds, and the pause of the shared fetcher for that host, like the wait of the poller, is kept between 1 second and 15 minutes when the answer carries a `retry-after`; an answer without one that reports `x-ratelimit-remaining: 0` and an `x-ratelimit-reset` is paused until that reset, up to one hour, and other hosts keep the standard reading in seconds up to one hour; a 429, or an error body with the code `rate_limited` or `RateLimitExceededError`, pauses the poll for that time, a minute when none is given), and whether a buyer can see the `external_tid` of their own purchase, which is the transaction id used as second factor.

**Polling.** One job (`marketplace-builtbybit`, every `BUILTBYBIT_POLL_MINUTES`, first run a minute after start) walks the linked purchases in id order, up to 10 batches of 50 per run, from a cursor stored in `marketplace_poll_state`. Each batch is one license query (followed page by page, 100 rows a page), plus, for a resource none of whose licenses the answer lists, one probe (one license of the resource, no buyer filter, the only query that asks for everyone; the buyer of that license is the canary) remembered 4 minutes and one second license query that adds the canary buyers of those resources; a resource counts a miss only when the second answer lists a license of its canary and every buyer the first answer listed, and the poll logs why when a probe or the second query failed or the second answer lacked one of them (all queries sent through the stats fetcher so its per-host pacing covers `api.builtbybit.com` once). The BuiltByBit answer is asked outside any transaction and applied, with the cursor, in one audited write. A failed request or an unparseable body changes nothing and the next run asks again. When a record of the answer cannot be read, or the answer has more than 20 pages, the batch is halved until the purchase that cannot be read stands alone; that purchase is skipped with a warning for this pass and the ones after it are still refreshed. A rate limit stores a pause that survives a restart. A purchase of a temporary license whose reported end is already past is marked `EXPIRED` and not polled again; a member who claims it again after BuiltByBit renewed it gets the newer expiry and the purchase is polled again. Refunded purchases whose blacklist the punishment store did not accept are retried every 6 hours, not at every run. BuiltByBit's `/v2/events` answered an empty list for an account holding 526 licenses (checked 2026-12-17), so it is not used and polling stays the only source.

**Renewal and refund.** A later `end_date` extends the license; an earlier one never shortens it. A purchase missing from two complete answers at least 30 minutes apart, while the end BuiltByBit last reported for it had not passed (a staff extension of the license does not move that end), is read as a refund: the license becomes `REFUNDED` (subusers lose access like on a revocation) and its payment and holder are blacklisted through the chargeback hook. A temporary license that goes missing after its end date is only expired, never blacklisted. A purchase counts a miss only when this pass proved the token sees its resource: the answer lists a license of it, or the probe returns one and the second license query, which asks the batch buyers together with that canary, lists a license of the resource (checked 2026-12-17: the probe's `total` is the true license count of the resource, and a resource the token cannot see answers 200 with an empty list, exactly like one nobody bought). An empty probe, or an empty second answer, is therefore indistinguishable from a foreign resource or a misread filter, so such a purchase counts no miss, is not changed (unless its reported end has passed, then it expires) and is logged as an error with the purchase ids, since it points at the wrong token or account rather than at refunds; a lone tracked purchase counts misses like any other. Whether BuiltByBit keeps a refunded license listed as inactive or deletes it is not verified: if it deletes it, a resource whose only license was refunded cannot be proven and its purchase is never refunded by the poll. A staff-suspended license is not changed by the poll, but its payment is still blacklisted. If the blacklist step fails the purchase stays marked and is blacklisted on a later run without a new BuiltByBit request. Removal of a license by the author on BuiltByBit looks like a refund and is treated as one; staff recover with `/pardon` and `/license`.

**Payment reference.** A BuiltByBit payment is `<resource_id>-<buyer_id>`, for example `1234-56789`. Use it with `/punish blacklist` to block a payment before it is ever claimed.

**Connect BuiltByBit.** Register an [OAuth application](https://builtbybit.com/help/developers/v2/oauth2/) with the exact HTTPS callback `https://bot.example.org/oauth/builtbybit/callback` on your domain. Configure its client ID, secret and identical redirect URI. Use the secret store. The callback accepts no configured query, fragment or credentials.

**Deployment.** Use a public HTTPS reverse proxy that allows only GET on the exact path `/oauth/builtbybit/callback` for this host. Forward the query unchanged to the single bot instance on its private HTTP port. Disable query and request body logging and tracing at every proxy. Deny every other path and method. Keep the bot port and all other Bot APIs off the public internet. Set `API_TRUST_PROXY=true` only with the trusted proxy controlling the last `X-Forwarded-For` entry. Never share authorization links or callback URLs.

For same-device testing only, the browser and bot can use plain HTTP on literal `127.0.0.1`. A remote member's browser would connect to their own device.

The private button requests only `members.self`. The user must link the same Discord account on BuiltByBit. Only the newest link works, once within five minutes. Denial, erasure or restart invalidates it. The bot checks guild membership, exchanges the code and checks the linked Discord ID before looking up active licenses for configured products. Codes, states and OAuth tokens are never saved to the database. A verified account without a qualifying license gets no access. Retry after activation or use `/verify manual`. The token endpoint requires exactly `application/x-www-form-urlencoded` without a `charset` parameter. The authorization request and token exchange both send the same configured `redirect_uri`.

**Second factor when OAuth is disabled.** The BuiltByBit buyer id is public, so a claim also needs a transaction id of that buyer: the claim is accepted only when BuiltByBit lists a purchase of that buyer, for one of the bot's BuiltByBit listings, with that transaction id. A claim that fails either part is refused without saying which. One payment links to one license; a second member claiming it is refused, and a blacklisted member or payment cannot link. `PurchaseLinks.claimantOf(payment)` names the holder of a linked payment and `PurchaseLinks.lockPayment` serialises claims of the same payment.

**Stored data.** Per linked purchase: the marketplace, the payment reference, the BuiltByBit buyer id, the product, the license, a state (`ACTIVE`, `EXPIRED`, `REFUNDED`), the end BuiltByBit last reported, the miss counter and times, and when the blacklist was applied (table `marketplace_purchases`, migration `V16`, with `marketplace_poll_state`). No BuiltByBit name or e-mail and not the transaction id are stored.

## Verification

`/verify` lets a member prove a purchase. It is off unless `VERIFY_REVIEW_CHANNEL_ID` is set (the bot logs "Verification disabled" once at start). The review channel is checked at start and again before every use and every post: if the bot cannot post in it, or everyone can read it, `/verify` stays off and nothing is posted, and once the channel is fixed it works again without a restart; each change is logged with the reason. It works in the server only, and every answer is private to the member.

- `/verify purchase <marketplace>` offers configured providers. BuiltByBit opens Connect BuiltByBit when enabled or its purchase form otherwise.
- **Voxel.shop (Polymart)** uses the existing `POLYMART` marketplace. Set a listing such as `https://voxel.shop/product/38/example` or `https://voxel.shop/resource/example.38`. Legacy polymart.org addresses with these paths still work. Use one product per resource.
- Choose your active Voxel.shop product in `/verify purchase` and repeat for each purchase. A single available product is selected automatically. The request belongs to that product and listing. If the listing changes or the product is archived, start again. Keep the private link and code to yourself. Sign in on Voxel.shop, select **Enter code** in Discord and submit once within five minutes. A new request replaces the old link. Restart or erasure clears pending links. Retry with `/verify purchase` or use `/verify manual` if verification fails.
- The [Voxel API](https://voxel.shop/wiki/api) verifies the code for this request. Only confirmed purchases matching both resource and buyer grant access. Manual and automatic claims use the same `<resource_id>-<buyer_id>` payment reference. The separate `marketplace-polymart` job uses the configured `BUILTBYBIT_POLL_MINUTES` interval and checks one purchase per request. A missing confirmation leaves access unchanged. Staff must investigate refunds manually.
- If Voxel returns HTTP 429, verification and polling share a pause across all users of the running bot. The bot accepts `Retry-After` in seconds or as an HTTP date, caps the wait at one day and defaults to one minute for missing, invalid or elapsed values.
- `/verify manual <marketplace> <product> <proof> [buyer] [note]` sends a screenshot or PDF (PNG, JPEG, WebP or PDF, up to 8 MB) to staff. Staff see a card in the review channel with Approve and Deny, each asking for a reason; an approval can carry a duration. The member gets a direct message with the outcome. `buyer` is the member's own id on the marketplace: the marketplace's provider turns it into the same payment reference its purchases use (BuiltByBit: `<resource_id>-<buyer_id>` of the product's listing), so a payment claimed on one route cannot be claimed or approved on the other, in either order. An id the provider cannot read is refused, and so is one for a marketplace without a provider or a product without a listing there (put it in the note instead); without one the review names no payment and the checks on payments cannot apply to it. A member has at most 3 pending requests (held under concurrent requests) and one per product. A decision needs the staff permission and never the member's own request; a payment blacklisted, linked to someone else or held by an approved review is refused. An approval gives a license of the marketplace without a purchase row, so the poller never takes it back, and staff revoke it with `/license`.

**Abuse limits.** Five refused claims in an hour lock the member out of `/verify` for the rest of the window (the lock-out is audited as `verify.rate_limited`, at most 20 a minute); lookups of one member are 15 seconds apart and never overlap. A marketplace that is slow, rate limited or failing is not counted against the member. The table of members is bounded (10,000); when it is full a new member is asked to try later, never let through. The limits live in memory and start over on a restart. Replies never say which part of a claim was wrong, and never name another member.

**Conflicts.** A member who names a previously claimed payment is told that the purchase cannot be claimed again and can contact staff for help. The reply never identifies the holder, discloses erasure or promises a staff notification. Staff get a flag in the review channel naming both members at most once a day per payment and claimant. The bot remembers reports in memory until a restart and logs dropped conflicts after 10,000 entries. The audit log records up to 20 `verify.claim_conflict` entries per minute. Even beyond that limit the bot checks erasure before reporting. An erased payment or a failed database check suppresses the flag. The holder's license is untouched. The BuiltByBit buyer id is public, which is why a claim also needs the transaction id (see Marketplace verification).

**Pending reviews.** With verification configured, a job checks every five minutes, starting one minute after startup. It expires up to 25 overdue requests first, then reminds staff about up to 25 younger requests, oldest first. Both ages count from submission and apply to existing requests too. The reminder names only the review number. It waits for the private channel to be available. If Discord refuses permission to send, the bot tries again on a later pass. The bot records the attempt before sending so a restart or an uncertain result such as a timeout cannot trigger a second reminder.

An expired review frees the member's slot even if its card is missing. Staff can no longer approve or deny it. The bot closes the card and privately asks the member to resubmit with a new upload. A reminder or card edit has a ten-second limit. If the edit times out, the bot still tries to notify the member. These notifications are best effort. A crash after the database commit, closed direct messages or a Discord outage can prevent delivery.

**Stored data.** A review keeps the member, marketplace, product, the payment reference the provider built from the buyer id the member typed (BuiltByBit `<resource>-<buyer>`; the typed id itself is not kept) and the note, the proof's file name, type, size and its Discord link, the reminder attempt time, the status and the staff decision (table `verification_reviews`, migrations `V17` and `V19`). The file itself is never copied, so the link is the only copy and Discord lets it expire; a review that outlives its link keeps the metadata, and the card must be judged while the link works. The reason of a decision goes to the audit log, not the table. Members are kept as pseudonymous subjects in the audit log like everywhere else.

The blacklist is checked before the decision is written, not inside it, as the purchase linker does: asking inside the write would only be final under the punishment writers' own locks, which the review service does not take, so a blacklisting committed in between does not stop that one approval. Staff can revoke the license, and a refund of the payment still blacklists it.

## Public API

Read-only, unauthenticated, no personal or license data. Only active products; an archived and an unknown slug both answer `404 {"error":"not_found"}`. Errors are `{"error":"<code>"}`. The machine-readable description is `GET /api/v1/openapi.json` (source `src/main/resources/api/openapi.json`, checked against the routes by a test).

- `GET /api/v1/products`: `{"products":[P]}` ordered by slug.
- `GET /api/v1/products/{slug}`: one `P`.
- `P` is `{"slug","name","versions":{"supported","source"},"listings":[{"marketplace","url","price":{"amountMinor","currency"}}],"marketplaceVersions":[{"marketplace","version","releasedAt","url","checkedAt","stale"}]}`; `versions` values may be `null`, listings are sorted by the lower-case marketplace key, prices are minor units. `marketplaceVersions` is the latest version a marketplace reported for a listing (see Marketplace versions): sorted by marketplace key, empty when none was read, `releasedAt` is `null` when the marketplace gave no date, `url` is always the listing page, `stale` is true when the last good read is older than three poll intervals. A website that rejects unknown fields has to accept `marketplaceVersions` first.
- `GET /api/v1/reviews`: `{"reviews":[R],"nextCursor","aggregate":A,"products":[{"slug","name","aggregate":A}]}`, the visible reviews of active products, newest first (see Reviews).
- `GET /api/v1/products/{slug}/reviews`: `{"product":{"slug","name"},"reviews":[R],"nextCursor","aggregate":A}` for one active product. `limit` 1 to 50 (default 20) and an opaque `cursor`; anything else answers `400 invalid_field`.
- `R` is `{"id","product":{"slug","name"}|null,"rating":1..5|null,"text","author"|null,"date"|null,"origin":"MARKETPLACE"|"IMPORTED","marketplace":"builtbybit"|…|null,"verifiedBuyer","sourceUrl"|null}`; `A` is `{"count","rated","average"|null,"stars":{"1".."5"}}`. `text` and `author` are untrusted plain text: escape them.
- **Caching**: strong `ETag` (SHA-256 of the body); `If-None-Match` answers `304`. `Cache-Control: public, max-age=60, stale-if-error=86400`. The bot keeps the rendered catalog for 60 seconds and drops it at once on a product write and after each version pass or refresh that stored something. The body carries each version's `checkedAt`, so the `ETag` changes with every poll that reads a listing, not only when a version changes. The review pages carry the `ETag` and `Cache-Control: public, max-age=60` (no `stale-if-error`); they are read from the database on every call, so a hidden review leaves the next answer, and a public cache keeps it at most 60 seconds.
- **Rate limit**: 120 requests per minute per client and 3000 in total, then `429` with `Retry-After`. Behind a reverse proxy set `API_TRUST_PROXY=true`, otherwise every client counts as the proxy. The setting trusts exactly one proxy hop, the last `X-Forwarded-For` entry, so the proxy must overwrite or append to that header, and `HTTP_PORT` must be reachable from the proxy only (`HTTP_HOST` defaults to `0.0.0.0`; bind it to the proxy's network or firewall the port), otherwise a client could send the header itself. IPv6 clients are limited per /64.
- The shape stays compatible once released: fields are only added, never renamed or removed.

### Rebuild hook

With `REBUILD_HOOK_URL` and `REBUILD_HOOK_SECRET` set, the bot POSTs to the URL after a committed product write so the website can refresh.

- **Request**: `POST` with `Content-Type: application/json`, body exactly `{"event":"registry.changed"}`, headers `X-Bot-Timestamp` (unix seconds) and `X-Bot-Signature` (lower-case hex HMAC-SHA256 over the text `<timestamp>\n<body>`, the key being the UTF-8 bytes of the secret).
- **Receiver**: recompute the signature over the raw body, compare in constant time, and refuse a timestamp more than a minute from its clock. The body carries no data; refetch the API.
- **Delivery**: a burst of writes is one POST (the bot waits 2 seconds after the first change); a change during a send triggers one more. 5 second timeout, up to 3 attempts with 1 s then 5 s backoff on a timeout, a connection failure, `429` or `5xx`; other statuses, redirects included, are not retried and redirects are not followed. A change that is still waiting at shutdown is dropped, so the website refreshes through its own cache expiry. Logs name the host and a status or exception class only, never the URL, secret or signature.

### Write API

Signed registry writes for the website's admin tooling, off unless `BOT_API_KEYS` is set, which needs `STAFF_ROLE_PERMISSIONS` (the staff member a call acts for is checked against that mapping). The role and ticket category of a product are not writable here, they stay with `/product`. Machine-readable description: `GET /api/v1/openapi.json`.

Set `STAFF_ROLE_PERMISSIONS`, for example `111111111111111111:products.manage;222222222222222222:*`. Permission keys: `products.manage` (manage products through the signed write API); `licenses.read` and `licenses.manage` are checked by the signed license and user routes (see Licenses and users; `licenses.manage` does not include `licenses.read`); `punishments.manage` (impose and pardon punishments) and `audit.read` (search the audit trail) are checked by the signed punishment and audit routes (see Punishments and audit); `tickets.read` (list the support ticket queue) is checked by the signed ticket queue route (see Tickets); a role mapped without it never sees the queue, and a role mapped `*` gains it with this release; `reviews.moderate` (list, hide, restore, delete and import reviews) is checked by the signed review routes (see Reviews); a role mapped without it never sees them, and a role mapped `*` gains it with this release; `assets.read` (list assets, grants and the last review checks) and `assets.manage` (create, update, archive, restore and upload assets, grant and revoke unlocks) are checked by the signed asset routes (see Free assets); no role gets them unless mapped, but a role mapped `*` gains both with this release; `dashboard.view` and `sessions.manage` are not checked by the bot, they are available to the website; `*` grants them all. The bot learns roles by asking Discord, which needs the Server Members Intent enabled in the developer portal (see above).

**Two staff definitions**: slash commands (`/audit`, `/product`, `/health`, `/lookup`) use Discord's Manage Server permission, checked by `StaffGate`; the signed API uses the guild roles in `STAFF_ROLE_PERMISSIONS`. They are not the same check, so map the same people in both: a member who can run `/product` is not thereby allowed through the signed API, and the other way round.

| Route | Body fields (besides `reason`) |
| --- | --- |
| `POST /api/v1/admin/products` | `slug`, `name` required; `versionSource`, `supportedVersions` optional (`null` or missing means none) |
| `PATCH /api/v1/admin/products/{slug}` | `slug` (rename), `name`, `versionSource`, `supportedVersions`, all optional: a missing field keeps the value, `null` clears `versionSource` and `supportedVersions`, a string sets it; `slug` and `name` cannot be `null` |
| `POST /api/v1/admin/products/{slug}/archive` | none |
| `PUT /api/v1/admin/products/{slug}/listings/{marketplace}` | `url`, `amountMinor` (integer, 0 to 1000000), `currency` (`USD` or `EUR`), all required |
| `DELETE /api/v1/admin/products/{slug}/listings/{marketplace}` | none |
| `POST /api/v1/admin/reviews/search` | no `reason`; optional filters `product` (slug), `rating`, `state`, `origin`, `limit` (1 to 50), `cursor` (see Reviews) |
| `POST /api/v1/admin/reviews/{reviewId}/hide`, `…/restore` | none |
| `DELETE /api/v1/admin/reviews/{reviewId}` | none |
| `POST /api/v1/admin/reviews/import` | `rows` (1 to 100 objects) or `csv` (text), not both (see Reviews) |
| `POST /api/v1/admin/assets/search` | `assets.read`; no `reason`; optional `product` (slug), `archived` (boolean), `kind` (`CONFIG`, `SCHEMATIC`, `RESOURCE_PACK`, `MODEL`, `OTHER`), `access` (`OPEN`, `REVIEW_LOCKED`), `limit` (1 to 50, default 20), `cursor` (see Free assets) |
| `POST /api/v1/admin/assets` | `assets.manage`; `product` (slug), `title`, `kind` (`CONFIG`, `SCHEMATIC`, `RESOURCE_PACK`, `MODEL`, `OTHER`), `access` (`OPEN`, `REVIEW_LOCKED`) required; `description`, `version` optional; `unlockMarketplace` (`BUILTBYBIT`, `SPIGOTMC`, `POLYMART`) required for `REVIEW_LOCKED` and refused for `OPEN` |
| `POST /api/v1/admin/assets/{assetId}` | `assets.manage`; `title`, `description`, `version`, `kind`, `access`, `unlockMarketplace`, all optional |
| `POST /api/v1/admin/assets/{assetId}/archive` | `assets.manage`; none |
| `POST /api/v1/admin/assets/{assetId}/restore` | `assets.manage`; none; puts an archived asset back in members' lists and downloads, file, grants and download count kept; a live asset answers `409 nothing_to_change` and writes no audit entry |
| `POST /api/v1/admin/assets/{assetId}/upload` | `assets.manage`; no `reason`; `fileName`, `size` (bytes, 1 to `ASSET_MAX_BYTES`), `sha256` (64 hex) required; answers a presigned PUT target valid for 15 minutes |
| `POST /api/v1/admin/assets/{assetId}/uploads/{uploadId}/complete` | `assets.manage`; none; the bot reads the object back and attaches it only when size and SHA-256 match |
| `POST /api/v1/admin/asset-grants/search` | `assets.read`; no `reason`; optional `userId`, `product` (slug), `asset`, `includeRevoked` (boolean), `limit` (1 to 50, default 20), `cursor`; every grant also carries `lastReviewCheck`, `{"marketplace","outcome","checkedAt"}` or `null` (the grant and revoke answers too) |
| `POST /api/v1/admin/asset-review-checks/search` | `assets.read`; no `reason`; optional `userId`, `product` (slug; unknown is `404`), `limit` (1 to 50, default 20; more is `400 invalid_field` and an `api.read_denied` entry), `cursor`; answers `{"checks":[{"userId","product","marketplace","outcome","checkedAt"}],"nextCursor"}` newest first and writes a `staff.asset_review_check_list` access entry naming the filter kinds only |
| `POST /api/v1/admin/asset-grants` | `assets.manage`; `userId`, `product` required; `asset` optional (omitted grants every locked asset of the product) |
| `POST /api/v1/admin/asset-grants/{grantId}/revoke` | `assets.manage`; none |

`{marketplace}` is `builtbybit`, `spigotmc` or `polymart` (case-insensitive); a listing URL must be `https` on that marketplace's host. A success answers `200` with the product in the shape of the public API and `Cache-Control: no-store`; the catalog cache is dropped and the rebuild hook fires as for a `/product` change.

Body: a JSON object of at most 16 KiB (512 KiB on the review import route only). Every body carries `reason`, 3 to 500 characters (it goes into the audit log); the review search is a read and takes none. A field the route does not know, a wrong type or a value the product rules refuse answers `400 invalid_field` with the field name; a body that is not a JSON object, or not valid UTF-8, answers `400 bad_request`. Slug, name, URL and version rules are the ones of `/product`.

Headers, all required:

- `X-Bot-Key`: the id of a key from `BOT_API_KEYS`.
- `X-Bot-Actor`: the Discord user id (digits) of the staff member the call acts for. The bot re-checks in Discord on every call that this member holds a role with `products.manage` in `STAFF_ROLE_PERMISSIONS` (`*` grants it); the audit log records them as the actor.
- `X-Bot-Timestamp`: unix seconds, at most 60 seconds from the bot's clock in either direction.
- `X-Bot-Signature`: lower-case hex HMAC-SHA256 of the text below.

Signing recipe. The text is six lines joined by `\n`, with no trailing newline:

```
v1
<timestamp>
<METHOD>
<path>
<actor>
<lower-case hex SHA-256 of the exact body bytes>
```

Product slugs, marketplaces and IDs in route paths always come from the matched path. Query parameters with the same names cannot change the selected resource. This applies to public reads and signed staff requests alike.

The HMAC key is the secret's bytes after base64url decoding (not the text). `<path>` is the request path exactly as sent on the wire, percent-encoding and all, without the query string; `<METHOD>` is upper case; an empty body hashes the empty string. The bot compares in constant time and remembers every accepted signature for 122 seconds (at most 10000), which outlasts the whole span in which a timestamp passes (60 seconds either side of the bot's clock, to the second), so a captured call cannot be replayed; resend with a fresh timestamp and body instead. When the replay memory is full, calls answer `503 unavailable` until entries expire. Sign the bytes you send: any re-serialisation changes the hash.

Worked example with a placeholder secret (the 32 ASCII bytes `0123456789abcdef0123456789abcdef`, base64url `MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY`, never use it): `BOT_API_KEYS=website:MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY`, calling `POST /api/v1/admin/products/aqua-crates/archive` with the body `{"reason":"Retired in favour of v2"}` (no newline), timestamp `1767225600`, actor `123456789012345678`. The body hash is `c68d71cb02c360e6557545b1a2d4bf4a8723be31f484a12bd671ab129dd14b36`, so the signed text is

```
v1
1767225600
POST
/api/v1/admin/products/aqua-crates/archive
123456789012345678
c68d71cb02c360e6557545b1a2d4bf4a8723be31f484a12bd671ab129dd14b36
```

and `X-Bot-Signature` is `7023097bf7671f1bc0f8c62b9d5f43c0309d55d4806c6a37868fdd3b229ad96c`. Check it with openssl, the text in `signed.txt` and the secret's bytes as hex: `openssl dgst -sha256 -mac HMAC -macopt hexkey:<hex of the secret bytes> signed.txt`.

Errors are `{"error":"<code>"}` (plus `"field"` for `invalid_field`):

| Status | Code | Meaning |
| --- | --- | --- |
| 400 | `bad_request` | The body is not a JSON object |
| 400 | `invalid_field` | Unknown field, wrong type or refused value; `field` names it |
| 401 | `unauthenticated` | Unknown key, bad or stale timestamp, bad actor, bad signature or replayed call; the reason is only in the audit log |
| 403 | `forbidden` | The actor is not in the guild, or has no role with `products.manage` |
| 404 | `not_found` | Unknown product. An archived product still exists for the write API: patching it, setting or removing its listings answer `200` like `/product` does; only archiving it again is `409 already_archived` |
| 404 | `listing_missing` | No listing for that marketplace to remove |
| 409 | `slug_taken` | Another product has the slug |
| 409 | `slug_locked` | The product has licenses, so its slug can no longer change |
| 409 | `already_archived` | The product is archived |
| 409 | `nothing_to_change` | The call would change nothing (also restoring an asset that is not archived) |
| 409 | `already_granting` | The member already holds a live grant of that scope (asset routes) |
| 409 | `nothing_to_revoke` | The grant is already revoked (asset routes) |
| 409 | `upload_expired` | The upload target is older than 15 minutes (asset routes) |
| 422 | `file_mismatch` | The object in the bucket has a size or SHA-256 that differs from the declared one; it is deleted and the upload fails (asset routes) |
| 422 | `file_missing` | No object in the bucket yet; the upload stays pending and can be completed again after the PUT (asset complete route) |
| 413 | `payload_too_large` | Body over 16 KiB |
| 429 | `rate_limited` | Over 30 calls a minute per client or 300 in total; `Retry-After: 60` |
| 500 | `internal` | Unexpected failure, logged with the actor |
| 503 | `discord_unavailable` | The actor's roles could not be read from Discord |
| 503 | `unavailable` | The replay memory is full |

The per-client limit (30 a minute) counts every call, signed or not, before any check; the total (300 a minute) counts only calls whose signature verified, so unsigned traffic can exhaust its own client's budget but never the website's. Behind a reverse proxy set `API_TRUST_PROXY=true`.

Rejection audit: a call refused for its signature, key, timestamp, actor or a replay writes an `api.write_rejected` entry (no actor, the route template such as `/api/v1/admin/products/{slug}`, never the path the caller sent, and a short reason code such as `bad_signature`, `stale_timestamp`, `replay`, and for a call over a budget `rate_limited` or over 16 KiB `payload_too_large`); a correctly signed call for a member without the permission writes `api.write_denied` with that member as actor (`not_staff` or `missing_permission`); the same refusal on a read route (the lookups below) writes `api.read_denied`; a caller who has left the server is `not_staff` on either, and an audit search page over the limit is `api.read_denied` `limit_exceeded` with the caller as actor. Unsigned calls cost the sender nothing, so at most 20 entries are written a minute and the rest are counted; the count is logged when the minute ends. Accepted writes are audited like `/product` changes, with the reason. Neither the secret nor the signature is ever logged or stored.

#### Permissions endpoint

`GET /api/v1/admin/permissions` tells the website which permission keys a staff member holds in Discord right now. It is signed like the write routes, with an empty body (the hash of the empty string; `<path>` is `/api/v1/admin/permissions`) and the same four headers. The member named in `X-Bot-Actor` is the one asked about, so the call is always about the person the website acts for.

A member answers `200` with `{"userId":"<id>","permissions":["dashboard.view","products.manage"]}`: the union of the keys of every mapped role, in the order of the key list. Someone who is not in the guild, or holds no mapped role, gets `"permissions":[]`. Role ids and names are never in the answer. The answer carries `Cache-Control: no-store`.

Errors: `401 unauthenticated` (unknown key, stale timestamp, bad actor, bad signature or a replay), `429 rate_limited` with `Retry-After`, `503 discord_unavailable` when the roles cannot be read, `503 unavailable` when the replay memory is full. The route has its own budget of 30 calls a minute per client and 300 in total, counted like the write routes. A refused call writes an `api.read_rejected` entry (no actor, the route, a reason code) under the same limit of 20 entries a minute as `api.write_rejected`.

Key rotation, without a gap: add the new key to `BOT_API_KEYS` next to the old (`old:...;new:...`) and restart the bot; switch the website to the new id and secret; when no call uses the old id any more, remove it and restart. Generate a secret with `openssl rand -base64 48 | tr '+/' '-_' | tr -d '=\n'`. A key leaked is rotated the same way, minus the waiting.

#### Licenses and users

Signed like the write routes (same headers, recipe, replay memory and error shapes); the permission is checked in Discord for the `X-Bot-Actor` on every call. Reads need `licenses.read`, writes `licenses.manage`; the one does not include the other (`*` grants both). Every id in a path is digits, 1 to 19 characters, above zero; `{slug}` is a product slug. Writes carry the `reason` of the other write routes and refuse unknown fields. The routes have their own budget of 30 calls a minute per client and 300 in total, per route class.

Reads carry no body (sign the empty body):

| Route | Permission |
| --- | --- |
| `GET /api/v1/admin/users/{userId}` | `licenses.read` |
| `GET /api/v1/admin/licenses/{licenseId}` | `licenses.read` |

Lists are signed `POST` searches whose filters come from the signed body only (the signature does not cover a query string, so a query string is ignored); every field optional except the `query` of the member search, no `reason`, unknown fields are `400 invalid_field`:

| Route | Permission | Body fields |
| --- | --- | --- |
| `POST /api/v1/admin/licenses/search` | `licenses.read` | `product` (slug), `state` (`active`, `suspended`, `expired`), `holder` (member id), `expiresBefore` (ISO-8601 instant, year 2000 to 2100), `sort` (`newest` default, `expiry`), `limit`, `cursor` |
| `POST /api/v1/admin/subusers/search` | `licenses.read` | `holder`, `grantee`, `product`, `limit`, `before` |
| `POST /api/v1/admin/punishments/search` | `licenses.read` | `limit`, `before` |
| `POST /api/v1/admin/users/search` | `licenses.read` | `query` (required, 3 to 32 characters) |

Member search finds up to 10 members whose Discord username, global name, nickname or id starts with `query` (a query of digits also matches ids by prefix), newest activity first (the newest of their tickets and audit entries about them; a staff read of the member is not activity). Only members the bot holds a record of are found: a guild member the bot never dealt with is not listed even though Discord knows them (use `GET /users/{id}` for such a member). The answer is `{"members":[{"id","name","avatarUrl","lastActivityAt"}]}` with `id` a string; `name` and `avatarUrl` are null for a member who left the guild or whom Discord could not be read for, and a member whose Discord id was erased is never returned. The ranking covers every matching member the bot holds; Discord answers at most 100 members for one name query, so on a very common name prefix the match list of Discord itself is cut at 100 and a member beyond it is found only with a longer query. The ranking reads the tickets and audit entries of every matching member and tickets are indexed by opener only while open (migration V8), so a short prefix on a large history is a scan of closed tickets; the route has the read rate budget of the other staff routes. A Discord failure on a name query is `503 discord_unavailable`. The query stays in the signed body, is never logged, and the read is recorded as a `staff.member_search` access naming only the kinds of match (`name`, `id`).

Writes:

| Route | Permission | Body fields (besides `reason`) |
| --- | --- | --- |
| `POST /api/v1/admin/users/{userId}/licenses/{slug}` | `licenses.manage` | `duration` optional: `1h` to `3650d`, for example `30d`; missing means no expiry |
| `POST /api/v1/admin/users/{userId}/licenses/{slug}/revoke` | `licenses.manage` | none |
| `POST /api/v1/admin/users/{userId}/licenses/{slug}/extend` | `licenses.manage` | `duration` required, same range, added to the current expiry |
| `DELETE /api/v1/admin/users/{userId}/licenses/{slug}/subusers/{subuserId}` | `licenses.manage` | none |

- **Lookup** answers `200` with `userId`, `licenses` (held licenses with product, source, status, `staffSuspended`, `expiresAt` and `granting`, which says whether it gives access now), `shared` and `received` (open subuser grants given and taken, with the other member's id), `punishments` (active ones only) and `tickets` (the newest 10 of that member). Ids are strings, times ISO-8601. A member the bot knows nothing about gets `200` with empty lists. It carries no e-mail, payment data or ticket log links. The API does not check whether `userId` is a bot. `/lookup user` shows the same lookup in Discord through the same service (see Audit).
- **License detail** answers the license, its holder and its open grants, or `404 not_found`; an unknown license leaves no access entry.
- **License list** pages all licenses: `{"licenses":[...],"nextCursor":"..."|null}`, a row is `{"licenseId","holderId","product","source","status","state","staffSuspended","expiresAt","openSubusers"}`. `state` is evaluated when the call is made: `suspended` is the license's own staff suspension (member punishments are in the punishment list), `expired` is past its expiry and not suspended, `active` gives access (a grace period is a granting rule, not an expiry); the three partition the `ACTIVE` licenses, and `revoked` and `refunded` rows appear only without a `state` filter. A row's `state` is the filter that returns it. `expiresBefore` leaves out licenses that never expire; `sort=expiry` lists the soonest expiry first and those last. `cursor` is the opaque `nextCursor` of a page of the same `sort` (another sort's cursor is `400 invalid_field` `cursor`). An unknown `product` is `404 not_found`; archived products are found. `holderId` is null once the holder was erased.
- **Subuser list** pages the open grants, newest first: `{"grants":[...],"nextBefore":"..."|null}`, a row is `{"grantId","licenseId","product","holderId","granteeId","status","since"}`. Open is what `/lookup` counts: `ACTIVE`, or `PENDING` and still within the invitation lifetime; ended or expired invitations are not listed.
- **Active punishment list** pages the punishments in force, newest first: `{"punishments":[...],"nextBefore":"..."|null}`, a row is `{"id","type","memberId","product","reason","issuer","createdAt","expiresAt"}` (`product` null for every product). Active is the rule `/punish` uses for a duplicate: not ended and not past its expiry, so pardoned, lapsed and expired ones are not listed. `reason` and `issuer` (`{"kind":"staff","userId"}`, `{"kind":"system","source"}`) are read from the entry written when the punishment was imposed and are null when it is gone; `memberId` is null once the member was erased.
- **Paging of the lists** is the audit search's: `limit` is 1 to 50 (default 25); a larger one is `400 invalid_field` with `field` `limit` and writes an `api.read_denied` entry `limit_exceeded`; `before` is the `nextBefore` of the previous page. Every page issues at most a fixed number of queries however many rows it holds (the expiry sort can read two pages of the index, and an empty page skips the follow-up reads). Ids are strings, times ISO-8601; no payment references, e-mail addresses or audit snapshot values are in a row. Each read writes a `staff.license_list`, `staff.subuser_list` or `staff.active_punishment_list` access entry naming only the kinds of filter used (`product`, `state`, `holder`, `expires_before`, `grantee`), never a value. Each state, holder and product filter has an index (migration V25; the plan test in `StaffListStoresIT` pins which), so a page reads index entries of its own filter and stops at `limit`, except that the expiry sort of a suspended or closed (revoked, refunded) state sorts all licenses of that state first. A combination of filters is served by its most selective index and the rest are checked on those rows, so a rare combination can read more rows than the page holds. The audit search by actor alone has no index.
- **Grant** creates a manual license (`200 {"license":{...}}`). `403 self_action` when `userId` is the acting staff member; `409 already_granting` when the member already has a license of the product that gives access.
- **Revoke** revokes and suspends the member's licenses of the product and ends the grants on them: `{"licensesRevoked":n,"subusersEnded":n}`; `409 nothing_to_revoke` when there is none. **Extend** answers `{"licenseId":"...","expiresAt":"..."}`; `404 no_license` without an active license, `409 no_expiry` when it never expires, `403 self_action` on the staff member's own license.
- **Remove subuser** answers `{"hadAccess":true}` (`false` for an invitation withdrawn); `404 not_subuser` when that member is no subuser of the license, `403 self_action` for the staff member's own license. See Subusers for the quota.

Audit: every write is recorded like its Discord command with the staff member as actor and the given reason (`license.create`, `license.revoke`, `license.set_expiry`, `subuser.end`). Every lookup writes a `staff.user_lookup` or `staff.license_view` access entry (a failing audit does not refuse the answer, it is logged), and a read refused for the permission writes `api.read_denied`, and a read refused for its signature, key, timestamp, actor or a replay writes `api.read_rejected`. Answers carry `Cache-Control: no-store`.

#### Listing version refresh

`POST /api/v1/admin/products/{slug}/listings/{marketplace}/refresh` (permission `products.manage`, signed like the routes above, body `{}`) reads the latest version of one listing from its marketplace now instead of waiting for the next pass of the `marketplace-versions` job. The answer is `200 {"outcome":"updated|unchanged|failed|rate_limited","marketplaceVersion":{"marketplace","version","releasedAt","checkedAt","attemptedAt","failure"}|null}`: the stored state after the read, where `failure` is a fixed code (`unauthorized`, `missing`, `unavailable`, ...) when the latest try failed and `version` still holds the last good value. Codes: `404 not_found` (unknown or archived product), `404 listing_missing`, `400 invalid_field` (unknown marketplace or body field), `503 unavailable` (the marketplace is not read: `BUILTBYBIT_API_TOKEN` or `VOXEL_API_KEY` is not set, or SpigotMC), and `429 rate_limited` with `Retry-After` when the same listing was refreshed less than 60 seconds ago; that answer is given before any marketplace is asked, so staff cannot spend the marketplace's rate limit. Two simultaneous calls for one listing cannot both pass (one is `429`), and a call that fails before a refresh completes does not start the cooldown. A refresh while the job reads the same listing reports the outcome of that read. Every refresh is recorded as the staff access `staff.listing_version_refresh` (detail `<slug>:<marketplace>:<outcome>`); a failing audit does not refuse the answer.

#### Punishments and audit

Signed like the routes above (same headers, recipe, replay memory, error shapes and budgets); the permission is checked in Discord for the `X-Bot-Actor` on every call. Ids in a path are digits, 1 to 19 characters, above zero. The website decides with the same rules and the same service (`PunishmentService`) as `/punish` and `/pardon`, so a punishment imposed here is refused exactly where the command refuses it, and writes nothing when refused.

| Route | Permission | Body |
| --- | --- | --- |
| `GET /api/v1/admin/users/{userId}/punishments` | `licenses.read` | none (sign the empty body) |
| `POST /api/v1/admin/users/{userId}/punishments` | `punishments.manage` | `reason`, `type` required; `product`, `duration`, `marketplace` with `paymentRef` optional |
| `POST /api/v1/admin/punishments/{punishmentId}/pardon` | `punishments.manage` | `reason` |
| `POST /api/v1/admin/audit/search` | `audit.read` | `userId`, `actorId`, `product`, `limit`, `before`, all optional (see below); no `reason` |

- **Punish** body fields: `type` is `WARN`, `MUTE`, `TICKET_BAN`, `LICENSE_SUSPEND` or `BLACKLIST`; `product` is a slug (every product when missing); `duration` is `1h` to `3650d` (until pardoned when missing); `marketplace` (`BUILTBYBIT`, `SPIGOTMC` or `POLYMART`) and `paymentRef` (1 to 64 letters, digits, `_` or `-`) come together and only with a blacklist. A mute needs a `duration` of at most 28 days; otherwise `400 invalid_field` with `field` `duration`. It answers `200 {"punishment":{"id","type","productId","createdAt","expiresAt","endedAt","endKind"},"subusers":n,"discord":{"applied":true,"problem":null}}`; `discord` is null for every type but a mute, and a mute whose timeout Discord refused is still stored with `"applied":false` and the reason in `problem`. A payment named with a blacklist of a member who is already blacklisted is added to it and answers `200 {"punishmentId":"...","paymentAdded":true}`.
- **Pardon** ends an active punishment like `/pardon` and answers the punishment in the same shape (`endKind` `PARDONED`). For a mute, `discord` reports the server-wide timeout update. The latest remaining mute still applies.
- **List** answers `{"userId","punishments":[...],"older":n}`: the newest 50 punishments of the member, ended ones too, newest first, each with `id`, `type`, `product` (`{"id","slug","name"}` or null), `createdAt`, `expiresAt`, `endedAt`, `endKind` (`PARDONED` or `LAPSED`), and `older` counts those beyond the 50. Payment references are never read. It writes a `staff.punishment_list` access entry about the member.
- **Audit search** reads one page of the audit trail, newest first, showing what `/audit` shows. Filters: `userId` (entries about that member, as `/audit user`), `product` (slug, archived products too) or `actorId` (entries made by that staff member); at least one is required, and `userId` with `product` is refused (`400 invalid_field`). `limit` is 1 to 50 (default 25); a larger one is `400 invalid_field` with `field` `limit` and writes an `api.read_denied` entry `limit_exceeded`. `before` is the `nextBefore` of the previous page. Every filter and the paging position come from the signed body only: the signature does not cover a query string, so a query string is ignored. A search by `actorId` alone walks the log backwards without an index, filtering by actor, so it is bounded per page by `limit` and is not indexed; a rare actor can make it read much of the retained log. The answer is `{"entries":[...],"nextBefore":"..."|null}`; a row is `{"id","occurredAt","actor","action","reason","changedKeys","target"}` where `actor` is `{"kind":"staff","userId"}`, `{"kind":"system","source"}` or null (erased), `changedKeys` names the keys that changed and never their values, and `target` is `{"kind":"PRODUCT","productId","slug"}`, `{"kind":"LICENSE","licenseId"}`, `{"kind":"USER","userId"}` (null once erased) or `{"kind":"ACCESS"}`. Snapshot values, the affected member and internal subject ids are never in the answer. The read writes a `staff.audit_read` access entry naming only the kinds of filter used (for example `user,actor`), never an id.

New errors: `409 already_active` (the member already has that punishment), `409 not_active` (pardon of an ended one), `403 protected_member` (a bot, a member with Administrator, or staff when the caller is no administrator), `403 outranked` (a mute the staff member or the bot cannot apply by role rank), `409 not_in_guild` (a mute of a member who left); yourself is `403 self_action`, an unknown member, product or punishment `404 not_found`, a payment that is already known `409 nothing_to_change`, and `503 discord_unavailable` when Discord cannot be asked about the member. Every route of the signed API, old and new, now audits a call refused by the limits too: over the per-client or total budget it writes `api.write_rejected` (or `api.read_rejected` on a read route) with the reason `rate_limited`, a body over 16 KiB `payload_too_large`, under the same cap of 20 entries a minute.

## Tickets

Support tickets are private threads in one channel, off unless `TICKET_CHANNEL_ID` and `TICKET_SUPPORT_ROLE_ID` are set. Everything lives in Postgres, so a restart loses nothing.

Setup:

1. Enable the Message Content Intent (see above).
2. Give the bot, on the ticket channel, **View Channel**, **Create Private Threads**, **Send Messages in Threads**, **Read Message History** and **Manage Threads**. The bot checks these at start; when one is missing it logs which and nobody can open a ticket until the next start.
3. Let the support role, and any staff who answer, **View Channel** and **Manage Threads** on the channel, otherwise they cannot see private threads they were not added to. The claim and close buttons work for members with **Manage Server** or the support role; the `/ticket` command needs **Manage Server**.
4. Run `/ticket panel` in any channel: it posts the button message in the ticket channel.

Flow:

- A member presses **Open a ticket** and enters the product, Minecraft version, server software, plugin version and an optional HTTPS log link. The bot creates a private thread with the priority, ticket number and product. Only the opening message mentions the support role. Text people type cannot ping anyone.
- `[P1]` applies to the holder or active subuser of a license that grants the selected product, including during its grace period. Pending invitations and ended shares do not count. Everyone else gets `[P2]`. The opening message notes when the member has a license for the product but it is inactive, such as after suspension or the end of grace.
- A person has at most `TICKET_MAX_OPEN` tickets open at once. The limit holds when two forms arrive together.
- The bot checks the member's ticket bans when the form is submitted, even if it was opened earlier. A refusal is private and creates no thread or support notification. A pardon or expiry takes effect immediately.
- When stored product stats show a higher numeric plugin release, the bot suggests an update. It compares two to four numeric parts with matching precision and ignores a leading `v`. Equal, newer, missing, ambiguous or prerelease versions produce no advice.
- Staff claim and close with the buttons in the thread. Closing locks and archives the thread, stores the transcript and sends it to the opener as `ticket-<id>.txt` in a direct message with rating buttons 1 to 5. The opener can rate once; the buttons are removed after. A person whose direct messages are closed does not get the file; the transcript is kept and staff fetch it with `/ticket transcript id`.
- After `TICKET_INACTIVITY_WARN_HOURS` without a message the thread gets a warning mentioning the opener; a message from anyone (not a bot) clears it. After `TICKET_INACTIVITY_CLOSE_HOURS` more hours without one the ticket is closed like a staff close, recorded in the audit log as the system actor `ticket-inactivity`. The license marker never decides this. A ticket whose thread was deleted is closed the same way, as `ticket-thread-gone`. A job runs every 10 minutes, finishes a transcript an interrupted close still owed (only for tickets closed more than 2 minutes ago) and removes tickets that never received a thread.
- `/ticket stats [days]` (1 to 365, default 30, private): tickets opened and closed, the median and 90th percentile time to the first staff reply, and per staff member how many tickets they claimed and closed.
- **Log analysis** combines a version prompt and matching [log rule](#extending) fixes in one Components V2 answer. The bot checks the ticket is still open before posting. Only a form link to mclo.gs is fetched. Messages may include Discord `.log` or `.txt` attachments, mclo.gs links or pasted stack traces or server logs. Limits: 2 MB, 50,000 lines, 2000 characters per line and 2 seconds of rule matching per text (up to 3 texts per message; reading the environment and stack traces is bounded by the line limits instead), at most 2 analyses running, 16 running or waiting in all and 2 per ticket thread (more are dropped, so one ticket cannot fill the queue). Only the fixed hosts `cdn.discordapp.com`, `media.discordapp.net` and `api.mclo.gs` (raw endpoint of a `mclo.gs/<id>` link) are fetched, over https and without following a redirect.

Tickets store the reported versions, software, log link, thread ID, timestamps and rating. Ticket participants are referenced through pseudonymous subjects. The transcript holds messages and attachment links up to 2 MB. With `TICKET_TRANSCRIPT_RETENTION_DAYS` set, a daily job deletes older transcripts and their author keys while keeping the ticket row. Staff claims and closes are audited with the opener as the affected subject. Reading a transcript with `/ticket transcript` is unaudited. See [Data erasure](#data-erasure) for removal on request.

Staff queue: `POST /api/v1/admin/tickets/search` (signed, `tickets.read`) lists tickets newest first for the website. Body fields, all optional: `state` (`open` default, `closed` or `any`; with `id` or `opener` and no `state` the default is `any`, every state except pending), `id` (one ticket by its number, or an empty page; an explicit `state` still applies), `opener` (Discord id of the member who opened the tickets, newest first; an unknown or erased member gives an empty page; indexed in every state by `tickets_opener_newest`, migration V28), `product` (slug, archived products too; unknown is `404`), `category` (ticket category id of the product), `assignee` (staff id who claimed it), `olderThan` (ISO-8601 instant, years 2000 to 2100), `limit` (1 to 50, default 25; more is `400 invalid_field` and an `api.read_denied` entry `limit_exceeded`) and `before` (the `nextBefore` of the previous page). Filters come from the signed body only; a query string is ignored. Tickets still waiting for their thread are never listed. `state`, `product`, `category` and `assignee` use indexes (`tickets_status_product`, `tickets_status_claimer`, migration V24), so those filters read rows in proportion to the page, also on closed tickets, which are never deleted (a `category` covering several products, and `product` or `assignee` with `state` `any`, read the newest `limit + 1` ids of each product and status from the index and then those rows, so at most products times statuses times `limit + 1` index entries); `olderThan` is not indexed and walks the ids of the state newest first until the page fills, so on closed tickets a sparse `olderThan` alone can read many rows. The answer is `{"tickets":[...],"nextBefore":"..."|null}`; a row is `{"id","opener","categoryId","product","state","assignee","openedAt","lastActivityAt","channelUrl"}` with `opener` and `assignee` as `{"userId","displayName"}` (`assignee` null while unclaimed and an object with a null `userId` when the claimer was erased, `userId` null once the member was erased, `displayName` null when Discord cannot resolve the member now). No message, transcript, attachment or log link is ever in the answer. Each read writes a `staff.ticket_list` access entry naming only the kinds of filter used (for example `state,id,assignee`), never an id. Machine-readable description: `GET /api/v1/openapi.json`.

## Help forums and member commands

Set `HELP_FORUM_IDS` to opt in public threads under specific forums in the configured guild. Grant View Channel, Read Message History and Send Messages in Threads there. Tickets can remain disabled. A crash or startup failure in a new forum post without attachments, links or recognized logs may prompt the author for a sanitized log. Follow-ups with logs use the same bounded analysis as tickets, with a separate queue. Forums never validate YAML. General chat, bots, webhooks and edits are ignored.

Automatic advice includes up to four fixes or requests, without quoting log lines, filenames, stack traces or detected values. Unknown logs stay silent. Each listener remembers 1,024 message IDs in memory. Each analysis queue suppresses repeated advice in a thread for 15 minutes within a 4,096-entry cache. Restart clears these limits.

- `/commands` lists available commands for the member. `/status` reports overall availability privately. Staff use `/health` for details.
- `/profile` privately shows your latest 10 licenses, up to 5 outgoing shares on those licenses, 5 incoming shares and 5 recent tickets. There is no profile channel. Staff retain `/lookup`.
- `/paste` accepts a complete UTF-8 `.txt` or `.log` attachment up to 128 KiB, 50,000 lines and 2,000 characters per line. Remove sensitive information yourself before submitting. Ambiguous or multiline credentials can cause rejection. Automatic redaction cannot detect every secret. The redacted draft stays in memory for two minutes, one per member and up to 32 total. Cancel, replacement or erasure clears the draft. Only explicit confirmation uploads it to **pastes.dev**, where it is **public for 90 days**. Only you receive the link. Bot data erasure cannot remove a public copy. If pastes.dev rejects the request or rate limits it, the bot tells you privately. An unconfirmed upload may already be public. The bot never retries automatically.

## YAML validation

Use `/validate product:crates version:4.2.0 path:settings.yml` with either `yaml` (paste plain YAML) or `attachment`
(a `.yml` or `.yaml` file). The reply is private and the command works even when tickets are disabled. Use the slug of
an active product and the exact installed version. For attachments the filename is the default path. For pasted text
you may omit the path if the bundle covers one file type. Supply the relative path if several directories match.
The bot accepts two commands at once and asks later callers to try again when busy.

An open private ticket checks YAML attachments against the ticket's product and reported plugin version. Logs and
configs share the three-source limit and the queue described above. Results fit in one reply in the thread. The bot
remembers the last 1,024 private thread message ids in memory to ignore duplicate deliveries. Remove secrets
before submitting a config. Validation stores no YAML and never prints values in its diagnostics. Regular ticket
transcripts still include messages and attachment links.

Send a single UTF-8 document up to 128 KiB, 50,000 lines and 2,000 characters per line or scalar. The parser allows
24 nested collections and 8,192 nodes. Keys must be unique, nonblank and at most 128 characters. Anchors, aliases,
explicit tags and truncated input are refused. A missing or ambiguous schema gives a message instead of a pass.

Mount the plugin's Waves export ZIP read-only at `/app/schemas/<slug>/<version>.zip`. For example, a Compose volume
can map `./schemas/crates-4.2.0-config-schema.zip:/app/schemas/crates/4.2.0.zip:ro`. Keep the exported files intact.
The bot reads the format 1 `index.json` and the selected `<id>.schema.json` locally. Plugin names match slugs ignoring
case, spaces and hyphens. Versions must match exactly. Only filenames support the `*` pattern in the index.
The maximum ZIP size is 4 MiB with up to 128 schemas and a 512 KiB limit per JSON document. The cache holds eight
successful selections for up to five minutes.

## Product stats

A job refreshes, for every active product, the latest version, supported Minecraft versions, rating and review count from its marketplace, and the server and player counts from bStats. The numbers are stored in `product_stats`, so a restart loses nothing and the ticket version hint reads them.

- **Sources.** The product's version source decides the marketplace: a SpigotMC resource URL (Spiget), a Modrinth project URL, a BuiltByBit resource URL or a GitHub repository or release URL; the matching API address of those providers (such as `https://api.spiget.org/v2/resources/<id>/versions/latest`) is read the same way, so a source set under the older "any https URL" contract keeps working. Modrinth's newest version is taken from the project's last 20 versions. A product with no recognised version source falls back to its `github-repo`. The URL staff typed is only parsed for the id or slug; the bot requests fixed provider hosts, never the typed address. bStats uses the product's `bstats-id`.
- **Last good value.** A failed refresh keeps the stored value, records the failure and logs one warning with the product and reason; numbers of a previous, different source are dropped. A failure is retried sooner than a success, and a `Retry-After` or rate-limit reset from a provider is honoured. A product change triggers a refresh shortly after it commits.
- **Newest version.** A GitHub release newer than the marketplace listing is shown first, so a lagging marketplace does not hide a release.
- **Ratings.** Modrinth has no ratings and GitHub none either; those fields stay empty for them.
- **Requests.** One guarded client serves every provider: allowlisted hosts, public addresses only, no automatic redirects, a size cap and a timeout, and a descriptive `User-Agent`.

**BuiltByBit is NOT_VERIFIED.** Its API documentation was not reachable when this was written, so the endpoints (`/v1/resources/{id}` and `.../versions/latest`), the `Authorization: Private <token>` header and the field names are unconfirmed against the live service. It is off unless `BUILTBYBIT_API_TOKEN` is set, and a response of an unexpected shape is recorded as a failed refresh rather than guessed at. Verify it against a real token before relying on it.

## Marketplace versions

The latest version of every listing of an active product is read from its marketplace and shown as `marketplaceVersions` in the public product (see Public API). One job (`marketplace-versions`, every `BUILTBYBIT_POLL_MINUTES`, first run 3 minutes after start plus up to a minute of jitter) reads at most 200 listings a pass, the least recently tried first, one request each, through the same per-host pacing as the other marketplace calls. The value is stored in `marketplace_versions` (migration `V23`), one row per listing.

- **Sources.** BuiltByBit (`GET /v1/resources/{id}/versions/latest`, only with `BUILTBYBIT_API_TOKEN`; the product stats use the same request, which is read with a 64 KiB cap on purpose: the answer is a few fields) and Voxel.shop (`getResourceInfo`, only with `VOXEL_API_KEY` configured). SpigotMC is not read here. A marketplace without its key is skipped, its listings show no version.
- **What a paid resource returns.** Both APIs give the version name and the release time. The download link of a paid resource is not public: BuiltByBit's needs the token and Voxel's `getDownloadURL` needs a buyer's token and expires. So the bot never stores or returns an address a marketplace sent; `url` is the listing page staff registered for the product.
- **Voxel key.** `getResourceInfo` is public data, so the request is sent without `api_key`; the key stays with the purchase checks.
- **Last good value and stale rule.** A failed read keeps the stored version and records the failure code; a rate limit writes nothing and stops that marketplace for the pass. An entry is `stale: true` when its last good read is older than three poll intervals (`3 x BUILTBYBIT_POLL_MINUTES`, no new setting); the value is kept. A version read for another resource than the listing names now (the URL changed) is not shown.
- **Failure isolation.** One listing or marketplace failing never stops the others, and a store that cannot be read gives a catalog without versions, not an error.
- **BuiltByBit is NOT_VERIFIED.** The `versions/latest` endpoint, its `data.name` and `release_date` fields and the `Authorization: Private <token>` header are unconfirmed against the live service (no token was used when this was written); an answer of another shape is recorded as a failed read. The token is never logged.
- **No new environment variables.**

## Showcase

With `SHOWCASE_CHANNEL_ID` set the bot keeps one message in that channel for every active product: an embed with the title, the latest version, the supported Minecraft versions, the rating and the server and player counts, and a link button for every buy link (SpigotMC, BuiltByBit, Polymart, with the price). The numbers come from the stored product stats.

- **Silent.** Messages are sent and edited with notifications suppressed and with every mention type switched off, so nothing pings.
- **When.** A daily job brings the channel in line, and a product change (a new product, a new price, a release) updates its message shortly after the change commits. A message whose card did not change is not touched.
- **Recreated and closed.** A message deleted by hand is posted again at the next pass. When a product is archived or leaves the registry its message is deleted.
- **Only its own.** The bot deletes only messages it posted itself that carry the footer `Aquatic showcase`; anything else in the channel, including its own unmarked messages, is left alone. The channel is not shared with the tickets: the two ids must differ, checked at start.
- **Limits.** Writes are paced at 4 per 5 seconds; a card is cut to Discord's limits (title 256, field 1024, button label 80, link 512 characters, 5 buttons) and only `https` links become buttons.
- **Permissions.** View Channel, Send Messages, Embed Links and Read Message History in the channel. A pass with a missing permission is skipped and logged, and the next pass tries again.
- **Data.** Which message belongs to which product is stored in `showcase_messages` (migration `V14`), so a restart edits the same messages. Moving to another channel posts new messages there; the old ones are not deleted.

## Review feed

With `REVIEW_FEED_CHANNEL_ID` and `BUILTBYBIT_API_TOKEN` both set, every new BuiltByBit review of an active product is posted once to that channel: an embed titled with the stars and the product name (`★★★★☆ Product`), the review text, a **Verified buyer** field when the rule below holds, the footer `Aquatic reviews · BuiltByBit #<review id>` and, for a product with exactly one BuiltByBit listing, a link button to it. Without the channel the bot logs "Review feed disabled: REVIEW_FEED_CHANNEL_ID is not set; reviews are still collected" once at start: the token alone is enough to store the reviews for the website (see Reviews), the channel only adds the Discord mirror. Without the token it logs "Review collection and feed disabled: they need BUILTBYBIT_API_TOKEN" once. A channel that equals the ticket, showcase, release or verify review channel stops the start naming the variable.

- **Polling.** One job (`review-feed`, every `BUILTBYBIT_POLL_MINUTES`, first run 2 minutes after start) asks BuiltByBit for the complete review list of each listing of an active product, through the stats fetcher, so `api.builtbybit.com` is paced once. An answer that is rate limited, failed or not complete changes nothing; a rate limit ends the pass. Two products that list the same BuiltByBit resource are asked once, for the product with the lower id, and the pass warns about it once.
- **Seeding.** The first pass of a listing posts nothing: the reviews that exist then are only remembered, so enabling the feed never floods the channel with old reviews. Only reviews that appear afterwards are posted.
- **Once.** A review is claimed in the database before it is posted and marked after. If the process dies in between, the next pass looks for the review's footer among the channel's last 100 messages, keeping the bot's, and adopts the message instead of posting again; the claim is therefore at least once only for a message older than that window or when the history cannot be read (then nothing is posted for that review in that pass). An adopted message is brought to the current card on the next pass.
- **Follows the review.** A changed text, stars or badge edits the same message. A review missing from one complete answer keeps its message; missing from two in a row, the message is deleted (and posted again if BuiltByBit lists the review again). An answer that lists none of two or more reviews the feed holds for a listing counts no miss and is logged as an error: it points at the wrong token or account, not at removals. The reviews that existed when a listing was seeded are never deleted or posted, whatever the marketplace lists later. A removed review that was claimed but never stored has its message found by the footer and deleted too.
- **Failed posts.** After five failed sends, the feed waits 24 hours from the last failure. The first complete poll that still lists the review after that delay gives it another five attempts. The feed checks the same recent message history before sending, even after a restart. If history is unavailable, the post waits. Each further set of five failures starts a new 24-hour wait.
- **Staff deletion.** A message deleted by staff is noticed when the review next needs an edit or a deletion, and that review is hidden for good: it is not posted again, even if BuiltByBit drops and lists it again.
- **Moderation.** A review that staff hid or deleted through the signed API (see Reviews) gets no new message; a message already posted in the current channel is deleted on the next pass, and restoring the review posts it again. A message that is already gone ends hidden like a staff deletion.
- **Silent.** Messages are sent and edited with notifications suppressed and every mention type off; Discord markdown in a review is escaped, control characters are removed, `@` is followed by an invisible space, and the text is cut to 3,500 characters (title 256). No text shows as "No text.".
- **Limits.** Writes go out oldest review first, then edits, then deletions, at 4 per 5 seconds and at most 30 a pass; the rest waits for the next pass.
- **Permissions.** View Channel, Send Messages, Embed Links and Read Message History. A pass with a missing permission is skipped and logged on change.
- **Verified buyer.** The badge is recomputed every pass, so it disappears when it stops holding. It shows when the reviewer's BuiltByBit member id has a license of that product that is `ACTIVE` (a license that ran out by date still counts: a past buyer) and that is linked either to a purchase of that id in state `ACTIVE` or `EXPIRED`, or to a manually approved `/verify manual` review whose payment reference equals `<resource_id>-<reviewer id>`, which needs the buyer id given with the request. A refunded purchase, a revoked or suspended license, a pending or denied review, and an approval without a buyer id give no badge. The card says only "Verified buyer": never a Discord user, license or buyer id.
- **Privacy.** The feed tables keep only the review id, the listing id, the state, the message id and a hash of the card. The review text and the reviewer's public name are kept in the `reviews` table for the website (see Reviews), never the reviewer's member id. The author's reply on BuiltByBit is not shown.
- **NOT_VERIFIED.** No live call was made. The reviews endpoint and its shape (`/v2/resources/creator/reviews`, filtered by `resource_ids`, paged like purchases, rows with `review_id`, `resource_id`, `reviewer_id`, integral `stars` 1 to 5, `message`, `created_at`), whether `reviewer_id` and a purchase's `buyer_id` are the same member id space, and whether review text carries BBCode (shown as plain text) are unconfirmed; a row of another shape makes the whole answer a failure, never an empty list. The member lookup that names a reviewer (`GET /v1/members/{id}`, the name in `data.username`) is unconfirmed as well; a name that is missing, over 64 characters or holds control characters is not stored.
- **Data.** Rows live in `review_feed_entries` and `review_feed_sources` (migration `V18`). Moving to another channel posts nothing again for known reviews; the old messages are neither edited nor deleted, and a review of one that BuiltByBit drops is only marked removed.

## Reviews

The website's reviews come from this store (table `reviews`, migration `V26`), not from the Discord feed. Two origins share it: `MARKETPLACE` reviews the BuiltByBit poll of the Review feed learned, and `IMPORTED` reviews staff uploaded. Collecting needs `BUILTBYBIT_API_TOKEN` only; `REVIEW_FEED_CHANNEL_ID` is not required. Without the feed the bot makes one review-list call per listing and poll, plus at most 10 reviewer-name lookups a pass, both through the paced stats fetcher.

- **What is stored.** Per marketplace review: the review id, the listing, the product, stars, the cleaned text (control characters other than a line break removed, line breaks as `\n`, Unicode NFC, at most 10,000 characters), the reviewer's public name, the review date, the verified-buyer badge and a link to it. The reviewer's marketplace member id, any Discord id and the purchase are never stored, so no answer can leak them. The name comes from the member lookup, up to 10 missing names per pass; until it is known `author` is `null`.
- **Not shown until it is complete.** A review the feed knew before `V26` is backfilled as a row without text and is never public until the next complete marketplace answer fills it. Archived products have no public reviews.
- **Newest first.** Order is the review date, then the id; a review without a date (an imported one that had none) lists after all dated ones. Pages are 1 to 50 reviews (default 20) with an opaque `cursor`.
- **Aggregates.** `count` is every visible review; `rated`, `average` (two decimals) and `stars` cover only the rated ones, so an unrated import does not move the average. They count exactly the reviews the pages list.
- **Delisting.** A review absent from a complete marketplace answer is delisted and leaves the public pages; if it is listed again it returns. An answer that lists none of two or more stored reviews of a listing changes nothing and is logged (a wrong token or account, not removals). An answer that is rate limited, failed or incomplete changes nothing.
- **Moderation.** Staff with `reviews.moderate` use the signed routes (see Write API); a hidden review is out of the pages and the aggregates and out of the Discord feed. Every call needs a `reason` and is audited with the staff member (target kind `REVIEW`, actions `review.hide`, `review.restore`, `review.delete`, `review.import`).
  - `POST /api/v1/admin/reviews/search`: filters `product` (slug, archived allowed, unknown `404`), `rating` 1 to 5, `state` (`VISIBLE`, `HIDDEN`, `DELETED`), `origin` (`MARKETPLACE`, `IMPORTED`), `limit` 1 to 50, `cursor`; a limit over 50 answers `400 invalid_field` and is audited as `api.read_denied`. Rows carry the public fields plus `state`, `moderation` (`at`, `userId`, `reason` or `null`), `delisted`, `contentPending` and `firstSeenAt`; `text` is `null` for a review whose text is pending or deleted. The read is a `staff.review_list` entry naming the filter kinds. Answers are `Cache-Control: no-store`.
  - `POST …/{reviewId}/hide` and `…/restore` answer `200` with the review; repeating one changes nothing and writes no entry. A deleted review answers `409 review_deleted`, an unknown id `404 not_found`. A hidden marketplace review stays hidden through later polls (a poll never touches moderation).
  - `DELETE …/{reviewId}` (reason in the body) erases the text, name, stars and link of a hidden or imported review for good; the row stays so a later poll or upload cannot bring it back, and the audit entry keeps a copy of what was there (never a buyer id). A visible marketplace review answers `409 review_visible` (hide it first); deleting a deleted review answers `200` with `alreadyDeleted: true` and writes nothing. `/audit review id:<id>` shows the history of a review.
- **Import.** `POST /api/v1/admin/reviews/import` takes `{"reason", "rows":[…]}` or `{"reason", "csv":"…"}` with 1 to 100 rows in a body of at most 512 KiB (every other signed route stays at 16 KiB). Every row is checked first; any problem answers `400 invalid_rows` with `problems` (`row` 1-based or `null`, `field`, `problem`; at most 100) and nothing is written. Otherwise one audited transaction stores the rows as `IMPORTED`, never as verified buyers, and answers `{"rows":[{"row","status","id"}]}` with `status` `created`, `existing` (the same content was stored before, so a repeat is a no-op, also across JSON and CSV) or `deleted` (staff deleted that review since; it is not stored again).

  | Field | Rule |
  | --- | --- |
  | `author` | required, 1 to 64 characters after trimming, no control characters |
  | `text` | required, 1 to 2000 characters, line breaks only as `\n` |
  | `product` | optional slug of a known product (archived allowed); absent means store-wide |
  | `rating` | optional integer 1 to 5; absent means unrated |
  | `date` | optional `YYYY-MM-DD` or an instant, from 2000-01-01 to tomorrow; absent means undated |
  | `sourceUrl` | optional `https` URL with a host, no credentials, at most 512 characters |

  An unknown key or a duplicate row is a problem. CSV is RFC 4180 (quotes, `""`, line breaks inside quotes, a BOM) with a required header line of the columns `author`, `text`, `product`, `rating`, `date`, `source_url` (any order, `author` and `text` required, an unknown or repeated column refused); the JSON key `sourceUrl` is the column `source_url`.
- **Legacy `reviews.json`.** The old site's file maps to one row each: `name` becomes `author`, `review` becomes `text`; `id`, `handle`, `avatar` and `discordUserId` are dropped (an avatar URL embeds a Discord id); `product`, `rating`, `date` and `sourceUrl` stay empty, so such a review is store-wide, unrated and undated, and lists after the dated ones. The Bot keeps one row shape: WEB-54 or a staff CSV does this conversion before the upload, and the Bot never reads the legacy file.
- **Untrusted text.** `text` and `author` come from marketplaces and uploads. The API returns them as plain text and never as markup; a client must escape them. The Discord feed escapes them separately.
- **Public cache.** The pages are cacheable for 60 seconds and share the public API's rate limit, so a hidden review can still be served from a cache for up to a minute.

## Free assets

Staff attach files (configs, schematics, resource packs, models) to a product through the signed API (see Write API); members list and download them with `/assets [product]` in the guild. Every answer of `/assets` is private (ephemeral). The bot is always on for this feature: without a storage bucket the catalog and the grants work and downloads answer that they are unavailable; without `BUILTBYBIT_API_TOKEN` every locked asset is unlocked by staff only.

- **Who sees and downloads.** A member sees only the assets of products they hold a license for in the state `ACTIVE` or `EXPIRED`; a `SUSPENDED`, `REVOKED` or `REFUNDED` license, no license, an archived asset and an asset without a file show nothing. An `OPEN` asset downloads for a member who sees it. A `REVIEW_LOCKED` asset also needs a live unlock grant. The policy is decided again from the database on every click; nothing is trusted from a button.
- **Bans.** A punishment of type `LICENSE_SUSPEND` or `BLACKLIST` does not end a license, but it blocks the assets of its product (or of every product when it names none) through the access block, so the member sees and downloads nothing until it ends. A `WARN` changes nothing.
- **Unlock.** A locked asset names the marketplace whose review unlocks it (`BUILTBYBIT`, `SPIGOTMC` or `POLYMART`). Only BuiltByBit is checked automatically: the **Check my review** button reads the BuiltByBit reviews of the product's listings (at most 5 listings) and grants the unlock when the review's author is the BuiltByBit buyer of a purchase the member linked with `/verify` for that product, in state active or expired. A member without such a purchase is told to link it with `/verify` and no marketplace call is made. For SpigotMC and Polymart, and for BuiltByBit without a token, the bot makes no marketplace call and tells the member that staff unlock it by hand (a ticket). Voxel.shop offers no per-review lookup (BOT-71), so Voxel purchases cannot unlock anything automatically; staff grant by hand. A marketplace that cannot answer (error, rate limit, more result pages than the bot reads) is reported as unavailable and never unlocks; a review that is not found is reported as not found. Each check that actually asked the marketplace is stored as the member's last check for that product and marketplace: the time and the outcome (`GRANTED`, `NOT_REVIEWED` or `LOOKUP_UNAVAILABLE`) only. A check that made no call (no linked purchase, staff-only marketplace, cooldown, no access, already unlocked) stores nothing, and a failure to store it never changes the member's answer.
- **Grants.** A grant is a record of who is unlocked, for which product (and optionally one asset), by which source (`MARKETPLACE_REVIEW` or `STAFF`), when, and for staff grants and revokes the reason and the staff member. One live grant exists per member, scope and marketplace. A staff product grant covers every locked asset of the product; a review grant covers only the locked assets of the product that are reserved for the marketplace the review was left on. Grants survive the deletion or hiding of the review: a review that is removed later does not take the unlock back. Staff revoke a grant with a reason (`POST /api/v1/admin/asset-grants/{grantId}/revoke`); the member can be unlocked again by a new check or grant. Staff see the last check on every grant (`lastReviewCheck`) and list the checks with `POST /api/v1/admin/asset-review-checks/search`; an archived asset is put back with `POST /api/v1/admin/assets/{assetId}/restore`.
- **Audit of staff reads.** Every asset search is one `staff.asset_list` row naming the filter kinds (`product`, `archived`, `kind`, `access`), so a retried read adds a row; the website should not repeat reads it does not need.
- **Rate limits.** Review checks: one per member per 5 minutes and 20 per minute overall (so the shared BuiltByBit quota is not spent by one member). Download links: 10 per member per 10 minutes and 120 per minute overall. The limiters live in memory and reset at restart.
- **Download links.** The link is a presigned `GET` of the bucket that expires after `ASSET_LINK_TTL_SECONDS` (default 5 minutes). It is delivered in an ephemeral reply and never logged. Each link is one `asset_downloads` row with a random id, and that id is signed into the URL as the query parameter `x-aquatic-download`, so a link can be traced to the member who received it without the Discord id appearing in the URL. The bucket itself serves the file; the bot does not check who uses the link, so the binding is that row, the short life and the private delivery.
- **Uploads.** `POST .../upload` answers a presigned `PUT` for exactly the declared size and SHA-256, valid for 15 minutes. After the website uploaded the file, `.../complete` makes the bot read the object back and compare size and SHA-256 itself: a mismatch deletes the object and never attaches it. A replaced file is deleted only after an hour, when every link to it has expired.
- **What is stored.** Per asset: title, description, version, kind, access, unlock marketplace, the object key, file name, size and SHA-256, a lifetime download counter and the archive time. Per grant: the fields above, never a review, its text or rating, nor a marketplace buyer reference; the `reviews` table gains nothing. Per last review check (`asset_review_checks`, one row per member, product and marketplace): the member's Discord id, the product, the marketplace, the outcome and the time, no buyer reference, listing, resource id or review. Per link: the id, the asset, the member's Discord id, mint and expiry time; rows older than 30 days are deleted. Every create, update, archive, file attach (`.../complete`), staff grant, revoke, restore and review unlock is an audit entry with target `ASSET` (id 0 for a grant of a whole product).
- **Data erasure.** Confirming an erasure deletes the member's `asset_unlock_grants`, `asset_downloads` and `asset_review_checks` rows.
- **Maintenance.** The job `asset-maintenance` runs hourly: an upload that was never completed after its 15 minutes is marked failed and its object deleted, a replaced file is deleted one hour after its replacement, and download rows older than 30 days are deleted. Storage is called outside database transactions; a delete that fails is logged and tried again on the next run.

Bucket guidance: use a private bucket with no public ACL and no public bucket policy, since every read goes through a presigned link. The access key needs read, write and delete on that bucket only. The browser uploads straight to the presigned target, so the bucket needs a CORS rule (S3 JSON): `AllowedOrigins` the exact website admin origin or origins (never `*`), `AllowedMethods` `["PUT"]`, `AllowedHeaders` `["content-type", "x-amz-checksum-sha256"]` (the headers the upload target returns; `content-length` is set by the browser and signed into the URL), `MaxAgeSeconds` for example `3600`, and no `ExposeHeaders`. The browser sends a preflight `OPTIONS` that the provider answers from this rule. Downloads are navigations to the presigned `GET` and need no CORS. The bucket should not be served through a public CDN. Do not enable object versioning without a lifecycle rule, or deleted files stay in the bucket.

Not verified against live services: the shape of the BuiltByBit reviews endpoint and that its `reviewer_id` equals the buyer reference stored on a linked purchase (the bot assumes it, like the verified-buyer badge); that the chosen S3 provider accepts the signed headers of the presigned `PUT` and the custom `x-aquatic-download` query parameter on the presigned `GET` (if a provider refuses it, drop the parameter: the binding then rests on the row, the short life and the private delivery). Run the first upload, download and review check against staging and record the result here.

## Releases

With `RELEASE_CHANNEL_ID` and `GITHUB_WEBHOOK_SECRET` set, a published GitHub release posts its changelog to the release channel and refreshes the showcase message of the product at once.

- **GitHub setup.** In the repository's webhook settings add the payload URL `https://<your host>/hooks/github`, content type `application/json`, the secret from `GITHUB_WEBHOOK_SECRET`, and select the `Releases` event only. Link the repository to a product with `/product edit github-repo:<owner/name>`; a release of a repository no active product is linked to is acknowledged and ignored.
- **What is announced.** Action `published` (or `released`, when a prerelease is promoted to a full release; the same tag is still announced once), not a draft, not a prerelease. A release created by an Actions workflow counts the same as one made by hand.
- **Signature.** `X-Hub-Signature-256` is checked as an HMAC-SHA256 of the raw body, in constant time, before anything is parsed or stored. A missing or wrong signature answers `401`, a body over 256 KiB `413`, a client over 30 requests a minute `429`.
- **Once.** The release is claimed in the database by product and tag (a leading `v` does not matter: `v1.2.0` and `1.2.0` are one release) before it is posted, so a redelivery, a replay and two webhooks for one tag post once (`200` for the repeat, `202` for the first). A claim that failed or was interrupted by a restart is retried every 5 minutes, up to 5 failed attempts. Delivery is at least once: if the process dies between the post and the stored mark, the retry can post the release a second time. A pending claim stored before that `v` rule, beside the other spelling of its tag that is already posted or dropped, is dropped at the next retry instead of being posted again.
- **Pings.** The changelog is posted as an embed with a link button to the release page. The message mentions only the product's ping role (`/product edit ping-role:<role>`) and no `@everyone`, `@here`, user or other role, whatever the changelog says. The changelog is cut to 3,500 characters, control characters are removed and `@` is followed by an invisible space.
- **Permissions.** View Channel, Send Messages and Embed Links in the release channel. A post with a missing permission is not made, counts as a failed attempt and is logged. While the bot is not connected or cannot see the channel, the release waits and no attempt is counted. A claim that reaches 5 failed attempts is logged as an error and left for a person.
- **Changelog source.** For a product with a BuiltByBit listing and `BUILTBYBIT_API_TOKEN` set (with `BUILTBYBIT_AUTH_SCHEME=Token` where the token needs it), the post carries the text of the BuiltByBit update of exactly that version (the update posted within 10 minutes of that version's release and nearer to it than to any other version, or, among the updates that belong to no version that way, one whose title names the version as a whole token: `1.2.0-beta.1` and `1.2.0.1` are not `1.2.0`, and the update of `1.2.1` titled "fixes the 1.2.0 crash" stays the changelog of `1.2.1`), converted from BBCode (at most 10 links, only `https` ones to a host of ASCII letters, digits, dots and hyphens without a port or user part, written as `[label](<address>)` or `<address>` so the address ends at its `>`; after the host an address keeps ASCII letters, digits and `-./?#=&%+,;!$`, has every other character percent-encoded, so `_` is posted as `%5F`, `*` as `%2A`, `~` as `%7E` and a later `:` as `%3A`, and a link with whitespace, a parenthesis, a square or angle bracket, a backslash, a double quote, `|`, a backtick or `@` in it, or over 300 characters once encoded, stays text, and so does a link that follows a `<` of the text or code with no space or `>` in between (one whose own label leaves such a `<` open shows the label in square brackets); images dropped; control characters removed first; outside those links an invisible space stands between `:` and `/`, between `]` and `(`, after `@` and after `<`, in code as well, so Discord links and mentions nothing else and shows no channel, timestamp, command or emoji reference, whichever way it pairs the formatting around it; `*`, `_`, `~`, `|`, brackets, backslashes and backticks of the text are escaped and show as written; a bold, italic, underline, strikethrough, spoiler or heading tag inside one of the same delimiter adds none, one with nothing in it writes nothing, and an invisible space parts its delimiter from the whitespace next to it so it still pairs; a text over 3,500 characters ends in `…` with the code, link or formatting it was cut in closed), and the button goes to the BuiltByBit listing. An update the bot fails to read or convert is logged by the class of the failure and the release is posted at once with the note below instead of a changelog. The release waits, with no attempt counted, until that update exists (the retry looks every 5 minutes; the first wait is logged at info, later ones at debug); BuiltByBit errors and rate limits wait the same way. After 24 hours from the claim it is posted once with a note that the changelog is on BuiltByBit. A product without a BuiltByBit listing, or a bot without the token, posts the GitHub text and the GitHub release link. The BuiltByBit update endpoints and field names are not verified against the live API yet; the first staging release confirms them.
- **Data.** Claims live in `release_claims` (migration `V15`).

### Release pings

Members opt in to the pings of the products they care about. `/releases` (open to every member) and the **Choose release pings** button on the menu message in the showcase channel open a private multi-select that lists every active product with a ping role, ticked for the roles the member holds; submitting it adds and removes exactly those roles. The menu message is kept by the showcase while at least one active product has a ping role and deleted when none has, so it needs `SHOWCASE_CHANNEL_ID`; `/releases` works without it.

- **Only ping roles.** The roles on offer are read from the registry on every click and submit: the ping role of an active product, at most 25. A submitted value that is not one of the roles the menu offered, or whose product was archived or lost its ping role meanwhile, is ignored and said so; no other role of the member is ever touched, and the license roles stay with the reconciler.
- **Pacing.** A member can change their pings once every 10 seconds; the role changes go through the guild role gateway behind a rate limiter (5 per second). A change Discord refuses is named in the answer and the rest still applies.
- **Permissions.** The bot needs Manage Roles, and its own role must sit above the ping roles. A ping role must be mentionable, or Discord will not ping it. A ping role that holds Administrator, any Manage permission, Kick, Ban, Timeout Members or Mention Everyone is not handed out, whatever it held when staff chose it; the member is told.

## Layout

```
src/main/kotlin/gg/aquatic/bot
  Main.kt            entry point: config, start, exit code
  app/               BotApplication (composition root), Lifecycle, Service
  config/            environment to BotConfig, validation
  discord/           DiscordService: login, guild command sync, member joins, gateway probe
  reconcile/         role projection: DesiredRoles, RoleReconciler, GuildRoleGateway, JDA gateway
  license/           licenses: LicenseStore
  punishment/        punishments: PunishmentStore (the reconciler's access blocks), VerificationGuard, ChargebackHook, PunishCommand
  marketplace/       purchase verification: MarketplaceModule, MarketplaceProvider; link/ (PurchaseLinker), store/ (PurchaseLinks), poll/ (PurchasePoller, PurchasePollJob), builtbybit/ (client, provider, license mapper), version/ (MarketplaceVersionService, job, store, readers)
  verify/            /verify: VerifyService, VerifyCommand, VerifyModals, VerifyButtons, AttemptLimiter, ClaimFlags, VerifyModule; review/ (ReviewService, ReviewStore, ReviewChannel, JdaReviewChannel, CheckedReviewChannel, ReviewOtherClaims)
  subuser/           shared licenses: SubuserService, SubuserGrantStore, SubuserCommand, SubuserButtons
  command/           SlashCommand, CommandRegistry, ButtonRegistry, SelectRegistry, StaffGate, HealthCommand
  pings/             release ping opt-in: PingRoles, PingMenuView, PingSelect, PingButton, ReleasesCommand
  audit/             audit log: AuditedTransactions, AuditLog, AuditCommand, AuditRetentionJob
  privacy/           member requests, staff confirmation, erasure and request expiry
  lookup/            UserLookup (the one read path of /lookup and the signed lookup routes), LookupCommand, LookupEmbed
  product/           products and listings: ProductService, ProductCatalog, ProductRules, ProductCommand
  ticket/            tickets: TicketService, TicketStore, TicketInteractions, TicketCommand, lifecycle jobs, VersionLookup
  stats/             product stats: StatsRefresher, StatsStore, DisplayVersion, StatsModule; source/ (Spiget, Modrinth, GitHub, BuiltByBit, bStats), fetch/ (guarded fetcher)
  showcase/          showcase channel: ShowcaseService, ShowcaseRenderer, ShowcaseMessageStore, ShowcaseJob, JdaShowcaseChannel
  release/           release announcements: ReleaseWebhookRoutes, GitHubSignature, ReleaseEventParser, ReleaseClaims, ReleaseAnnouncer, ReleaseRetryJob, JdaReleaseChannel
  reviewfeed/        BuiltByBit review collection and Discord feed: ReviewFeedService, ReviewFeedPlanner, FeedWriter, ReviewFeedRenderer, BuyerBadges, ReviewFeedJob, ReviewProvider; store/ (ReviewFeedStore), channel/ (ReviewFeedChannel, JdaReviewFeedChannel)
  reviews/           the website's reviews: Review, ReviewArchive, ReviewText; store/ (ReviewStore, ReviewCursor), moderation/ (ReviewModeration, ReviewSearch), importing/ (ImportBatch, CsvReader, ImportValidator, ImportHash, ReviewImporter)
  api/               HTTP API: read/ (catalog and review routes, cache, ETags), write/ (signed product writes), staff/ (signed lookup, license, punishment, audit and review routes), service/ (ServiceAuth, permissions endpoint), hook/ (rebuild hook), OpenApiRoutes, ApiEndpoint
  faq/               FAQ: FaqEntry, FaqParser, FaqCatalog, FaqSearch, FaqText, FaqCommand
  analysis/          AnalysisRunner (limits, queue), AnalysisReply, ValidateCommand, config/ (versioned YAML schemas), log/ (LogAnalyzer, rule parser and catalog), source/ (message sources, TextFetcher)
  http/              HttpServer, HttpRoutes, HealthRoutes
  health/            HealthCheck and its probes
  persistence/       Database (Hikari + Exposed), Migrations
  assets/            free assets: Asset, AssetPolicy, AssetStore, AssetMaintenanceJob; grant/ (AssetGrants), unlock/ (AssetUnlockService, BuiltByBitReviewLookup), download/ (AssetDownloadService), storage/ (S3AssetStorage, SigV4), command/ (`/assets`)
  schedule/          ScheduledJob, JobScheduler
  staff/             staff model of the signed API: StaffDirectory, RolePermissions, Permission; audit/ (StaffAuditTrail and its writers)
src/main/resources/db/migration   SQL migrations
src/main/resources/faq            FAQ entries, one <id>.md each
src/main/resources/log-rules      log rule files, one <name>.yml each
src/test/resources/logs           log fixtures for the analyzer tests; synthetic only, never a real customer log
```

Services start in order (database, staff audit trail, rebuild hook, HTTP, Discord, showcase, release announcer, tickets, verification, role reconciler, scheduler) and stop in reverse on SIGTERM, each under its own time limit and all together within a 9 second budget, inside Docker's default 10 second grace. The rebuild hook cancels waiting and retries at once and gives a POST already on the wire one second to be answered. A failing or hanging stop never blocks the rest (a service that would run past the budget is cut off, one after it is skipped with a warning), and a failed start releases what already started.

Staff events without a staff member (a refused API call) are written to the audit log at most 20 a minute; the rest are counted and the count is logged when the minute ends.

## Extending

`BotApplication` is the one place that lists everything; a feature appends to its lists.

- **Slash command**: implement `SlashCommand` and `register` it on the `CommandRegistry`. Names are unique (a duplicate fails at startup). A command that throws answers the user with an ephemeral error. Answer within three seconds, or defer.
- **Button**: implement `ButtonHandler` (a `prefix` of lowercase letters, digits and dashes, and `handle`) and `register` it on `CommandRegistry.buttons`. A button's custom id is `<prefix>:<payload>` (100 characters at most); an unknown prefix or a throwing handler answers the clicker privately. The payload and the clicker come from Discord: parse the payload strictly (a positive number, a known word), check that the clicker is the member the button was meant for, acknowledge within three seconds and answer ephemerally. `ButtonMessages` sends a private message carrying buttons.
- **Select menu**: implement `SelectHandler` (a `prefix` like a button's, and `handle`) and `register` it on `CommandRegistry.selects`. The custom id is `<prefix>:<payload>`, an unknown prefix or a throwing handler answers privately. The chosen values come from the client: check them against current state, never act on a value just because it was submitted, and acknowledge within three seconds.
- **Autocomplete**: override `SlashCommand.complete` and mark the option `autoComplete`; the registry sends at most 25 choices and answers with none if it fails. Answer within three seconds, so bound any database read.
- **FAQ entry**: add `src/main/resources/faq/<id>.md` (see FAQ above); no code or index change.
- **Log rule**: add a rule to a file in `src/main/resources/log-rules/<name>.yml`, a root `rules:` list of maps with exactly the keys `id` (lower-case letters, digits, dashes, 1 to 48, unique in the file), `product` (same alphabet, 1 to 32; `general` for any), `pattern` (a Java regular expression of at most 300 characters, matched against each log line; a group that repeats without bound inside a group that repeats without bound is refused), `severity` (`info`, `warning` or `error`), `explanation` and `fix` (at most 500 characters each, no `@everyone`, `@here` or `<@`). A new file needs no code: the Gradle task `logRuleIndex` lists the files in `log-rules/index.txt`. A bad rule or file is skipped and logged with its file and id, never a startup failure, and `BundledLogRulesTest` fails the build on any problem. Test fixtures in `src/test/resources/logs` must be synthetic.
- **Log analyzer**: implement `Analyzer` (`accepts` a source, `analyze` within the `Deadline`) and add it to the analyzers of the `AnalysisRunner` in `TicketModule`. YAML attachments go separately to `TicketAnalysis` for the ticket's exact version.
- **HTTP route**: implement `HttpRoutes` and add it to the routes list. For a webhook (for example a marketplace) verify the signature over the raw body before parsing it, compare in constant time, and limit the body size.
- **Scheduled job**: implement `ScheduledJob` (`interval` is a fixed delay after each run, so runs never overlap) and add it to the jobs list. A failing run is logged and the job runs again.
- **Marketplace review feed**: implement `ReviewProvider` (`marketplace`, `reviews(listing)` returning the complete list or a failure, never a partial list, and `manualPayment` when the marketplace has payment references) and add it to the providers of the `ReviewFeedService` in `BotApplication`; the collection, the feed, the badge and the channel need no change. `authorName(review)` is optional (default none) and names a reviewer for the stored review.
- **Review field or moderation action**: a new field of a review goes through `ReviewRecord`, `ReviewTable` and a migration, then `ReviewJson` and `openapi.json` (the contract test compares the schema with the emitted keys); a new moderation action is a `ReviewModeration` method over `AuditedTransactions.write` plus a route in `ReviewAdminRoutes` behind `reviews.moderate`.
- **Database**: all JDBC goes through `Database.transaction`, which runs a plain (non-suspending) block on a dispatcher as wide as the pool, so a transaction can never hold a connection while suspended. Never call blocking JDBC from a JDA or Ktor thread, and never `complete()` a JDA request inside a coroutine; use `await()`.

## Migrations

Schema changes are SQL files in `src/main/resources/db/migration`, named `V<n>__<description>.sql` and applied at startup by [exposed-shift](https://github.com/MrLarkyy/exposed-shift). A merged migration is immutable (checksums are verified). The bot refuses to start against a database that holds a migration newer than the build. `V16` adds `marketplace_purchases` and `marketplace_poll_state` (additive; see Marketplace verification). `V17` adds `verification_reviews` (additive; see Verification). `V18` adds `review_feed_entries` and `review_feed_sources` (additive; see Review feed).
`V19` adds a nullable reminder attempt time, a pending review age index and the `EXPIRED` review status.
`V20` adds erasure requests, payment digests and temporary cutoffs for transcripts. It allows historical licenses and grants to be detached from a member. `V21` adds per-message transcript storage. Existing transcript bodies remain readable and require manual review for third-party removal. `V22` lets an active restriction keep the Discord ID for enforcement until pardon or the expiry sweep (see Erasure). `V23` adds `marketplace_versions`, the last good version of each listing (additive; see Marketplace versions). `V24` adds indexes on `tickets` for the queue filters and changes no data. `V25` adds the indexes of the staff license, subuser and punishment lists and changes no data (see Licenses and users). `V26` adds `reviews` and accepts the audit target kind `REVIEW` (additive; see Reviews). It backfills one visible, text-less row per `review_feed_entries` row; none is public until the next complete marketplace answer fills it, and the feed tables are untouched.
`V27` adds `assets`, `asset_uploads`, `asset_unlock_grants` and `asset_downloads` and accepts the audit target kind `ASSET` (additive, no backfill; see Free assets).
`V29` adds `asset_review_checks` (additive, no backfill: members have no last check until their next one; see Free assets).

### Database roles and upgrade

With `DATABASE_MIGRATION_USER` and `DATABASE_MIGRATION_PASSWORD` set, that role migrates and owns every table, then grants `DATABASE_USER` data access (select, insert, update, delete, sequences; no truncate, references or trigger; no delete or update on `audit_log`; nothing on the migration history tables) at each start, so tables added by later migrations are covered. The bot then serves as `DATABASE_USER` and refuses to start if that role is a superuser, owns tables, the schema or the database, is a member of the role that owns any of them, or cannot append to `audit_log`; the message names the variable to fix. The role in `DATABASE_USER` must exist before the start.

Upgrading an install that ran as one role:

1. **Do nothing**: nothing changes, the bot keeps working as one role and logs a warning at each start.
2. **Opt in without compose**: as the current owner (it needs `CREATEROLE`) or as a superuser, `CREATE ROLE bot_app LOGIN PASSWORD '...'`. Set `DATABASE_MIGRATION_USER` and `DATABASE_MIGRATION_PASSWORD` to the current owner's credentials and `DATABASE_USER` and `DATABASE_PASSWORD` to the new role, then restart. Grants are applied at the start; the owner stays the owner.
3. **Compose with an existing volume** (the init scripts do not run again): put the old `DATABASE_PASSWORD` value into `DATABASE_MIGRATION_PASSWORD` and choose a new `DATABASE_PASSWORD`; run `docker compose up -d postgres`, then `docker compose exec postgres sh /docker-entrypoint-initdb.d/10-app-role.sh`, then `docker compose up -d`. A bot started before the role exists stops with a message naming `DATABASE_USER` and restarts until the role exists; no data changes.

A fresh compose volume creates the `bot_app` role from `docker/postgres-init/10-app-role.sh` on first start. Migration `V11` makes `audit_log_purge` run with its owner's rights, which the retention job needs once the app role has no `DELETE`; an older build refuses a database that holds it.

## Deployment

One production instance runs from the published image with [`deploy/compose.yaml`](deploy/compose.yaml): the bot, PostgreSQL and a scheduled backup. [`deploy/deploy.sh`](deploy/deploy.sh) is the only way to start it. The repository names no host, address or secret value; those live on the machine that runs the stack.

### Image

Every merge to `master` publishes `ghcr.io/aquatic-gg/bot` (workflow job `publish`, `GITHUB_TOKEN` only, never on a pull request) for `linux/amd64` and `linux/arm64`, tagged `sha-<7 characters>`, `build-<run number>` and `latest`. Deploy a `sha-` or `build-` tag, not `latest`: the script pins whatever you give it to the image digest, so what runs and what a rollback returns to is exact.

A new GHCR package may start private. Make it public once in the package settings on GitHub (the image holds no secret), or run `docker login ghcr.io` on the host with a token that has `read:packages`; the token stays in the host's credential store, never in this repository.

### Where each value lives

Values are never in the repository, the image or the compose file. The host keeps one `.env` next to `deploy/compose.yaml` (git-ignored, readable by the deploy user only, kept in the host's secret store); the stack passes it to the bot whole (`env_file`). The right column says where a value is created or looked up.

| Variables | Source of the value |
| --- | --- |
| `DISCORD_TOKEN`, `DISCORD_GUILD_ID` | Discord developer portal (Bot token) and the guild id of the community |
| `DATABASE_PASSWORD` | Chosen by the operator; also sets the password of the restricted role `bot_app` when PostgreSQL is first created |
| `DATABASE_MIGRATION_PASSWORD` | Chosen by the operator; the password of the schema owner `bot`, also used by the backup job |
| `DATABASE_URL`, `DATABASE_USER`, `DATABASE_MIGRATION_USER` | Set by `deploy/compose.yaml` (`bot` and `bot_app` inside the stack); not in `.env` |
| `HTTP_PORT` | `.env`, default `8080`; published on the loopback of the host only, the reverse proxy forwards to it |
| `HTTP_HOST`, `DATABASE_POOL_SIZE`, `DATABASE_SOCKET_TIMEOUT_SECONDS`, `LOG_LEVEL`, `AUDIT_RETENTION_DAYS`, `RECONCILE_INTERVAL_MINUTES`, `STATS_REFRESH_MINUTES`, `BUILTBYBIT_POLL_MINUTES`, `BUILTBYBIT_AUTH_SCHEME`, `TICKET_MAX_OPEN`, `TICKET_INACTIVITY_WARN_HOURS`, `TICKET_INACTIVITY_CLOSE_HOURS`, `TICKET_TRANSCRIPT_RETENTION_DAYS`, `VERIFY_REVIEW_REMINDER_DAYS`, `VERIFY_REVIEW_EXPIRY_DAYS` | `.env`, optional tuning with the defaults of the Configuration table; no secret |
| `CUSTOMER_ROLE_ID`, `TICKET_CHANNEL_ID`, `TICKET_SUPPORT_ROLE_ID`, `SHOWCASE_CHANNEL_ID`, `RELEASE_CHANNEL_ID`, `VERIFY_REVIEW_CHANNEL_ID`, `REVIEW_FEED_CHANNEL_ID`, `HELP_FORUM_IDS`, `STAFF_ROLE_PERMISSIONS` | `.env`; Discord ids from the community guild (developer mode, copy id); no secret |
| `GITHUB_API_TOKEN` | GitHub personal access token without scopes; `.env` |
| `GITHUB_WEBHOOK_SECRET` | Generated by the operator, entered in the GitHub webhook settings and in `.env` |
| `BUILTBYBIT_API_TOKEN`, `BUILTBYBIT_CLIENT_ID`, `BUILTBYBIT_CLIENT_SECRET`, `BUILTBYBIT_REDIRECT_URI`, `VOXEL_API_KEY` | The marketplace accounts' API settings; `.env` |
| `API_TRUST_PROXY` (and the old `PANEL_TRUST_PROXY`) | `.env`; `true` behind the reverse proxy |
| `BOT_API_KEYS` | Generated by the operator (`id:secret;id:secret`); every secret is also held by the website backend that signs with it |
| `ASSET_STORAGE_ACCESS_KEY`, `ASSET_STORAGE_SECRET_KEY` | An access key pair of the asset bucket, created at the storage provider with read, write and delete on that one bucket only; `.env`, kept in the host's secret store |
| `ASSET_STORAGE_ENDPOINT`, `ASSET_STORAGE_REGION`, `ASSET_STORAGE_BUCKET`, `ASSET_STORAGE_PATH_STYLE`, `ASSET_MAX_BYTES`, `ASSET_LINK_TTL_SECONDS` | `.env`; provider and bucket settings, no secret |
| `REBUILD_HOOK_URL`, `REBUILD_HOOK_SECRET` | The website's rebuild endpoint and a secret generated by the operator, held by the website as well |
| `BOT_IMAGE` | Set by `deploy.sh` for the stack; never in `.env` |
| `BACKUP_DIR`, `BACKUP_INTERVAL_HOURS`, `BACKUP_KEEP_DAYS` | `.env`, optional: where the dumps live (default the named volume `backups`; an absolute host path, owned by root because the backup container drops its capabilities, puts them in that directory), hours between dumps (24), days to keep dumps (14) |
| `COMPOSE_PROJECT_NAME` | `.env`, required: a name of its own per instance (`bot-production`) |
| `BOT_IMAGE_REPO`, `DEPLOY_WAIT_SECONDS`, `DEPLOY_PULL` | Environment of the shell that runs `deploy.sh` (image name without tag, health wait in seconds, `0` to use an image already loaded) |

Generate a secret with `openssl rand -base64 48`; a service key secret is base64url: `openssl rand -base64 48 | tr '+/' '-_' | tr -d '='`. A second instance, such as staging, is a second checkout of the repository: its own `deploy/.env` and `deploy/.state`, its own Discord token, another `HTTP_PORT` and its own `COMPOSE_PROJECT_NAME` in `.env` (for example `bot-production` and `bot-staging`). Compose would name both projects `deploy`, after the directory, and the second would replace the first's containers; `deploy.sh` refuses to run without the variable.

The `/validate` schema exports (see YAML validation) go into `deploy/schemas/<slug>/<version>.zip`; the directory is mounted read-only at `/app/schemas`.

### Reverse proxy

The bot listens on plain HTTP and the stack binds it to the loopback of the host; put a TLS reverse proxy in front and set `API_TRUST_PROXY=true`. Expose `/api/v1/products*`, `/api/v1/openapi.json` and, if wanted, `/health/*` to the public; `/api/v1/admin/*` (the signed write API) only to the website backend where the host or the proxy can restrict by address or network. Every admin request is signed and timestamped regardless, so the restriction is a second layer, not the only one.

### Deploy, health check and rollback

```
cd deploy
./deploy.sh deploy sha-1a2b3c4     # tag or full image reference
./deploy.sh status
./deploy.sh rollback               # back to the previous image
./deploy.sh restore bot-<UTC time>.dump --yes   # a file name in the backup volume, no path
```

`deploy` pulls the image, resolves its digest, takes a one-off database backup (it starts a stopped database for that; a failing backup stops the deploy, only the very first install has nothing to dump), starts the bot and waits up to `DEPLOY_WAIT_SECONDS` for its Docker health check (`/health/ready`, which needs the database and the Discord gateway). On success the digest is recorded as current and the backup job is started. If the check fails the script puts the previous image back and exits non-zero.

This is a replacement with a short downtime, not a blue-green rollout: one bot holds the Gateway session, and two versions side by side would answer every interaction twice and run migrations against a live old version. Discord interactions during the restart fail; the website keeps serving its cached catalog.

A release that carries a migration cannot be undone by a rollback of the image alone, because the bot refuses a database holding a migration newer than the build. The restart of the previous image then fails the health check too, and `deploy.sh` points at the bot log (a failed health check has other causes as well, such as a Discord outage) and names the pre-deploy dump. Recover with `./deploy.sh restore <that dump> --yes` (stops the bot, recreates the database from the dump, starts the current image); data written after the dump is lost, so look at the release's migrations before deploying it.

### Backups

The `backup` service writes `bot-<UTC time>.dump` (PostgreSQL custom format, verified readable before it is kept) to `BACKUP_DIR` at start and every `BACKUP_INTERVAL_HOURS`, deleting dumps older than `BACKUP_KEEP_DAYS` but always keeping the newest three. Its container health check turns unhealthy when the newest dump is older than twice the interval. A dump holds the whole database, personal data included: restrict the directory, and copy it off the host (a second disk or an object store) with a job of the host's own; a backup that lives only on the machine that fails is no backup.

`deploy/restore.sh <dump> [database] [--recreate]` restores a dump into an empty database, for example to check a dump without touching production. It runs in the `backup` container, which has the PostgreSQL client and the dump directory at `/backups`; `restore.sh` is mounted at `/scripts/restore.sh`. It refuses a database that already holds tables and a dump `pg_restore` cannot read; `--recreate` drops and recreates the target first, which is what `deploy.sh restore` uses on the production database.

### Rotating service keys

`BOT_API_KEYS` accepts up to 5 keys at once, each verified by its own id, so a key changes without downtime:

1. Generate a new secret and add it under a new id: `BOT_API_KEYS=old:<secret>;new:<secret>`; restart the bot (`./deploy.sh deploy <current tag>`).
2. Switch the website backend to the new id and secret; check that signed requests succeed.
3. Remove the old entry and restart the bot again; a request signed with the old id is then refused.

`REBUILD_HOOK_SECRET` is one secret on the bot's side, so rotate it from the receiver: let the website accept both the old and the new secret (try the new one, then the old), set the new secret in the bot's `.env` and restart it, then remove the old secret from the website.

## Tests

```
./gradlew test             unit tests, no Docker
./gradlew integrationTest  tests tagged integration; need Docker (Testcontainers, postgres:18-alpine)
```

Tests are selected by the [TestImpact](https://github.com/Aquatic-gg/TestImpact) Gradle plugin: the default mode `auto` runs only the tests affected by the change. For a full run use `./gradlew test -PtestImpact=full` (or `TEST_IMPACT=full`); CI always does.

## CI

`.github/workflows/ci.yml` runs on pull requests and pushes to `master` with read-only permissions and no secrets: `./gradlew build integrationTest` with the full test selection, then `docker build`.

A push to `master` (never a pull request) then publishes the image to GHCR with the `publish` job, the only one with `packages: write` (see Deployment).

## License

Apache License 2.0, see `LICENSE`. Copyright 2026 Aquatic.
