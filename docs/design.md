# Mail Agent · Design

Personal email agent for a homelab. It synchronizes several IMAP accounts **read-only** into PostgreSQL and
answers questions over Telegram using Claude with tools that **only query Postgres**.

This document is the source of truth for the design. When a change alters anything described here, update
this document in the same pull request.

## 1. Goals and non-goals

**Goals**

- Answer questions such as *"Did anyone reply to the email I sent on Monday about offer X?"*,
  *"Find my August electricity bill"*, *"What important emails did I get today?"*.
- Accounts: Gmail, iCloud and Movistar, all over IMAP (Gmail and iCloud with app passwords).
- Reply in the language the user writes in.
- Send attachments over Telegram on request.

**Non-goals**

- Writing to mailboxes in any way: no sending, moving, flagging, appending or deleting.
- Exposing anything to the internet.
- Proactive notifications: summaries are on demand only.

## 2. Stack

| Concern | Choice | Notes |
|---|---|---|
| Language | Java 25 | |
| Framework | Spring Boot 4.1.1 | |
| Database | PostgreSQL 17 + `unaccent` + `pg_trgm` | Own container, internal Docker network |
| Migrations | Flyway 12 | `src/main/resources/db/migration`; Flyway owns the schema |
| Mail index access | `JdbcClient` | See D3 |
| Agent data access | Spring Data JPA (Hibernate) | Added in phase 3; `ddl-auto: validate`. See D3 |
| IMAP | Eclipse Angus Mail (Jakarta Mail implementation), Angus `gimap` | `IMAPFolder` for UID, UIDVALIDITY, CONDSTORE; `gimap` for Gmail's `\Important` label |
| HTML → text | Jsoup 1.23 | |
| PDF → text | Apache PDFBox 3.0 | Text indexing only; binaries are never stored |
| LLM | Anthropic Java SDK (`com.anthropic:anthropic-java`) | Added in phase 3; own tool-use loop |
| Default model | `claude-haiku-5-5` | Configurable |
| Telegram | TelegramBots (`telegrambots-longpolling` + `telegrambots-client`) | Added in phase 4; long polling, no inbound port |
| Metrics | Spring Boot Actuator, Micrometer, `micrometer-registry-prometheus` | `/actuator/prometheus` on the internal network only; see §14 |
| Tests | JUnit 5, Mockito, AssertJ, Testcontainers 2 (Postgres), GreenMail 2.1 (IMAP), ArchUnit 1.5 | |

Versions are pinned in `pom.xml`. Dependencies are added in the phase that first needs them.
`spring-boot-starter-mail` is deliberately excluded: the application must not be able to send email.

## 3. Package structure

One Maven module and one deployable. Four bounded contexts with a lightweight hexagonal architecture:
`domain` (framework-free), `application` (use cases and ports) and `adapter` (inbound and outbound).
Contexts use each other only through `application.port.in` and the `domain` types those ports expose;
`telegram.application.port.out` is the one out port that another context's adapter implements (§3.1).

```
dev.perecollet.mailagent
├── MailAgentApplication.java          @SpringBootApplication + @ConfigurationPropertiesScan
│
├── config/                            cross-cutting configuration
│   ├── MailAgentProperties            mailagent.* (accounts, sync, privacy, timezone)
│   ├── ClockConfig                    Clock in mailagent.timezone (injectable in tests)
│   ├── SchedulingConfig               @EnableScheduling (single-thread pool, design D9)
│   ├── SyncConfig                     MailAccounts, SyncSettings, ImapSettings, MessageNormalizer, the
│   │                                  SyncMailbox, ReconcileMailbox, CleanupSyncRuns and GetSyncStatus use
│   │                                  cases, built from mailagent.*; AttachmentFetcher as telegram's
│   │                                  AttachmentDownloader; MicrometerSyncMetrics over the MeterRegistry (§14)
│   └── MailConfig                     PrivacyPolicy (from mailagent.privacy), ImportancePolicy,
│                                      JdbcEmailQueryRepository (own addresses = every account's addresses)
│                                      and MailQueryService
│   ├── AgentToolConfig                ToolRegistry over MailQueryService, account ids from mailagent.accounts
│   ├── AgentConfig, AgentProperties   mailagent.agent.*: AnthropicLlmClient, CostCalculator and the AskAgent
│   │                                  (AgentService), ResetConversation and GetSpending use cases
│   └── TelegramConfig,                mailagent.telegram.*: the bot, only when mailagent.telegram.enabled (tests
│       TelegramProperties             turn it off); built through TelegramBotRunner.create, so config never
│                                      touches TelegramBots types
│
├── mail/                              read side: queries over the indexed mailbox
│   ├── domain/
│   │   ├── EmailView (sealed): EmailSummary, EmailDetail, ProtectedEmail      (read projections)
│   │   ├── AttachmentRef, AttachmentLocation, ThreadView, UnansweredItem, DayDigest, Direction
│   │   ├── SearchCriteria, UnansweredCriteria, DayDigestCriteria, QueryLimits (validated tool input)
│   │   ├── PrivacyPolicy, Participants        is an email protected? → decides redaction (D6)
│   │   └── ImportancePolicy, ImportanceSignals non-AI importance heuristic (D7)
│   ├── application/
│   │   ├── port/in/   SearchEmails, GetEmail, GetThread, FindUnanswered, GetDayDigest (agent tools, redacted);
│   │   │              ViewEmail, LocateAttachment (Telegram buttons only, owner-only, not redacted)
│   │   ├── port/out/  EmailQueryRepository, EmailRow, AttachmentRow
│   │   └── service/   MailQueryService
│   └── adapter/out/persistence/
│       └── JdbcEmailQueryRepository, EmailSql (shared columns, signals, D5 dedup), SqlFilters (shared
│           account/to/date filters), PrivacySql (D6 exclusion), SearchSql, ThreadSql, UnansweredSql, DaySql
│
├── sync/                              IMAP → Postgres ingestion (no AI)
│   ├── domain/
│   │   ├── FolderRole, Direction, SyncKind, ExtractionStatus, SyncFailureReason (enums)
│   │   ├── FolderRef, MailboxStatus, MailAccount, MailAccounts, SyncRunResult (values)
│   │   ├── FolderSyncStatus           last sync of a folder + latest failure of each run kind (/estado)
│   │   ├── FolderCursor               UIDVALIDITY + last UID of one folder (immutable)
│   │   ├── OwnAddresses               every address that is "the user", across accounts
│   │   ├── FetchedMessage, FetchedAttachment   message as read from the server, free of Jakarta Mail types
│   │   ├── EmailRecord                normalized email, ready to store
│   │   ├── MessageNormalizer          FetchedMessage → EmailRecord
│   │   ├── HtmlTextConverter          HTML → text, with and without quote containers (implemented with Jsoup in the adapter)
│   │   ├── ReplyStripper              removes quoted history and signature from plain text
│   │   ├── SubjectNormalizer          strips Re:/Fwd:/RV:… prefixes; detects forwards
│   │   └── MessageIds                 normalizes Message-ID / In-Reply-To / References
│   ├── application/
│   │   ├── port/in/   SyncMailbox, ReconcileMailbox, CleanupSyncRuns, GetSyncStatus
│   │   ├── port/out/  MailServerReader, MailboxSession, MailServerException (+ SyncFailureReason), EmailStore,
│   │   │              SyncStateRepository, SyncMetrics (§14)
│   │   └── service/   MailboxSyncService, MailboxReconcileService, SyncRunCleanupService, SyncStatusService,
│   │                  SyncSettings
│   └── adapter/
│       ├── in/scheduler/   SyncScheduler                      (@Scheduled)
│       └── out/
│           ├── imap/         AngusMailServerReader, AngusMailboxSession, ImapSettings, MimeParser, HtmlToText (implements HtmlTextConverter), PdfTextExtractor, AttachmentFetcher (implements telegram's AttachmentDownloader)
│           ├── persistence/  JdbcEmailStore, JdbcSyncStateRepository
│           └── metrics/      MicrometerSyncMetrics (implements SyncMetrics; the only sync code that knows Micrometer)
│
├── agent/                             tool-use loop
│   ├── domain/
│   │   ├── AgentRun, RunStatus, TokenUsage, CostCalculator, ModelPricing (USD per million tokens)
│   │   ├── Conversation, Turn
│   │   ├── Spending                   today's and this month's API spend and the daily budget (/coste)
│   │   ├── AgentReply                 answer + references, or BUDGET_EXCEEDED / FAILED without text
│   │   └── ReplyReferences            extracts and validates [[mail:ID]] / [[att:ID]]
│   ├── application/
│   │   ├── port/in/   AskAgent, ResetConversation, GetSpending
│   │   ├── port/out/  LlmClient (+ LlmRequest, LlmMessage, ContentBlock, ToolDefinition, LlmResponse, LlmException),
│   │   │              ConversationRepository, RunRepository (+ ToolCallAudit: one agent_tool_call row),
│   │   │              AgentMetrics (§14)
│   │   ├── service/   AgentService    (loop, iteration cap, daily budget), AgentSettings, SystemPrompt,
│   │   │              ReturnedIds (email/attachment ids the tools returned in a run),
│   │   │              ConversationResetService, SpendingService
│   │   └── tools/     ToolRegistry, MailTool (interface), MailTools (the full set, in order) and one class
│   │                  per tool; SchemaValidator, ToolArguments, ToolDefinition, ToolResult, ToolException,
│   │                  EmailJson (§7.1)
│   └── adapter/out/
│       ├── anthropic/    AnthropicLlmClient, AnthropicMapper, AnthropicSettings   (the only code that knows the SDK)
│       ├── metrics/      MicrometerAgentMetrics (implements AgentMetrics; tools outside the registry → "other")
│       └── persistence/  JpaConversationRepository, JpaRunRepository (implement the out ports) over package-private
│                         JPA entities (ConversationEntity, TurnEntity, AgentRunEntity, ToolCallEntity) and
│                         Spring Data repositories
│
└── telegram/                          user interface
    ├── application/port/out/  AttachmentDownloader, AttachmentDownloadException   (implemented by sync.adapter.out.imap: the only out port used across contexts),
    │                          TelegramMetrics (+ UpdateResult; §14)
    ├── adapter/out/metrics/   MicrometerTelegramMetrics (implements TelegramMetrics)
    └── adapter/in/bot/
        ├── MailAgentBot               long polling consumer, chat ID allowlist, calls AskAgent or CommandHandler
        ├── TelegramBotRunner          SmartLifecycle: registers the bot on start, stops polling on shutdown
        ├── TelegramBotSettings        token (hidden in toString) and allowlist
        ├── CommandHandler             /reset, /coste, /estado, /help (ResetConversation, GetSpending, GetSyncStatus)
        ├── CallbackHandler            "view email" and "download attachment" buttons
        └── ReplyRenderer              plain text, no link previews, buttons
```

Packages are created when their first class is written; the tree above is the target.

### 3.1 Dependency rules (enforced with ArchUnit)

`src/test/java/.../architecture/ArchitectureTest.java` checks these rules on every `./mvnw test`
(production classes only). Rules on contexts that do not exist yet pass until their first class is written.

- `..domain..` does not depend on Spring, Jakarta Mail/Angus, JDBC (`java.sql`, `javax.sql`,
  `org.springframework.jdbc`), JPA, the Anthropic SDK, TelegramBots, Jsoup, PDFBox or Micrometer. HTML and PDF
  parsing reach the domain only through domain interfaces (`HtmlTextConverter`) implemented in adapters.
- `..application..` does not depend on `..adapter..`, nor on any of the technologies above: services are
  plain classes wired in `config`.
- Only `sync.adapter.out.imap` imports `jakarta.mail..` and `org.eclipse.angus..`.
- Only `agent.adapter.out.anthropic` imports `com.anthropic..`.
- Only `telegram.adapter..` imports `org.telegram..`.
- Only `..adapter.out.metrics..` and `config..` import `io.micrometer..` (config only hands the `MeterRegistry` to
  the metrics adapters it builds). Metrics reach the application only through out ports such as `SyncMetrics`,
  `AgentMetrics` and `TelegramMetrics`.
- The `agent` context never uses `ViewEmail`, `LocateAttachment` or `telegram.application.port.out`: they serve the
  bot's buttons, are not redacted (D6) and must never feed the model.
- JPA (`jakarta.persistence..`, `org.hibernate..`, `org.springframework.data.jpa..`) is only used in
  `agent.adapter.out.persistence`.
- JDBC (`java.sql..`, `javax.sql..`, `org.springframework.jdbc..`) is only used in `..adapter.out.persistence..`
  and in `config.MailConfig`, which only passes the `JdbcClient` bean to the `JdbcEmailQueryRepository` it builds
  (exempted by exact class name; the rest of `config` stays JDBC-free).
- Contexts (`mail`, `sync`, `agent`, `telegram`) use each other only through `<ctx>.application.port.in` and the
  `<ctx>.domain` types those ports expose; `telegram.application.port.out` may also be implemented by other
  contexts' adapters. `config` is wiring and is exempt.
- No class calls Jakarta Mail API that sends mail or changes server state: any use of `Transport`
  (or `Session.getTransport`); `Message.setFlag(s)`; `Folder.setFlags`, `copyMessages`, `moveMessages`,
  `appendMessages`, `expunge`, `delete`, `renameTo`, `create`, `setSubscribed`; `IMAPFolder.copyUIDMessages`,
  `moveUIDMessages`, `addMessages`, `appendUIDMessages` and the quota/ACL setters.
- `Folder.open(READ_WRITE)` and `Folder.close(true)` (expunge on close) cannot be seen statically (the mode is an
  inlined `int`, the flag an argument), so `Folder.open`/`close` may only be called from `AngusMailboxSession`,
  whose unit tests pin `open(READ_ONLY)` and `close(false)`.
- `mail.debug` (prints the IMAP dialogue, credentials included): inside `sync.adapter.out.imap` only
  `AngusMailServerReader` may write `Properties`, and no class there calls `Session.setDebug(Out)` or
  `System.setProperty`; its unit test pins that no property containing `debug` is set.
- The method-call checks above are best-effort: they match calls whose declared owner is `Folder`, `Message`,
  `Properties` (or a subtype), so a call through a supertype variable (`Map`/`Hashtable.put`, `Object`) is not
  caught. The unit tests of `AngusMailboxSession` and `AngusMailServerReader` and the GreenMail ITs are the
  backstop.

**Adding a context or technology.** Add the context name to `ArchitectureTest.CONTEXTS` (the cross-context rule
is generated for every entry). A new library confined to one adapter gets its own
"only `<ctx>.adapter.out.<tech>` imports it" rule, and its package is added to the forbidden list of the domain and
application rules. A deliberate exception to a rule is documented here first, then narrowed in the rule (never
by deleting it). The rules are package-visible static fields; `ArchitectureRulesSelfTest` checks them against
fixtures that violate them, so a new rule gets a violating fixture there too.

## 4. Design decisions

**D1. One process, no queues.** The synchronizer and the bot live in the same JVM. A failing account does not
block the others: each folder runs in its own `try` and records a `FAILED` row in `sync_run`.

**D2. Lightweight CQRS.** `sync` writes and `mail` reads the same tables. An email index has no rich domain
model; read projections (`EmailSummary`, `ThreadView`…) are immutable records. An email in a result is an
`EmailView`, a sealed interface whose implementations are `EmailSummary`, `EmailDetail` and `ProtectedEmail`, so
every consumer must handle the redacted case.

**D3. Mixed persistence.**
- **Mail index (`sync`, `mail`) → `JdbcClient`.** Its core is Postgres-specific SQL: `ON CONFLICT DO NOTHING`,
  `websearch_to_tsquery`, trigram indexes, recursive CTEs, array operators. With JPA these would all be
  native queries on behaviour-less entities. Explicit SQL is tested against a real Postgres with Testcontainers.
- **Agent data (`agent`) → JPA.** Conversations, turns, runs and tool-call audit are plain CRUD with simple
  relationships, where JPA removes boilerplate.
- **Flyway owns the schema in both cases.** `spring.jpa.hibernate.ddl-auto` is `validate`; Hibernate never
  creates or alters tables. Entities map onto the tables of `V2__agent.sql`.

**D4. Idempotency through the IMAP natural key.** `UNIQUE (folder_id, uid_validity, uid)` with
`ON CONFLICT DO NOTHING`. Re-running a sync or retrying after a failure never duplicates anything. A batch of
emails and the advanced folder cursor are stored in the same transaction.

**D5. Deduplication at query time, not at ingestion.** An email sent to oneself exists in INBOX and in Sent.
Both rows are kept (they are two distinct IMAP facts) and queries use `DISTINCT ON (message_id)`.

**D6. Exclusions evaluated at query time.** The list of protected domains and addresses lives in configuration
and `PrivacyPolicy` applies it when building each result. Changing the list takes effect immediately, without
reindexing. An address is protected when it is an excluded address or its domain is an excluded domain or a
subdomain of one (entries are lowercased and trimmed; a leading `@` or `*.` and a trailing dot are ignored).
A domain entry that still contains `@`, or an address entry without `@`, fails startup (the error names the
list, never the entry), so a typo never silently protects nothing.
An `INBOUND` email is protected by its sender only (a protected `Cc` does not protect it); an `OUTBOUND` email
is protected by any protected `To` or `Cc` recipient. `Bcc` is not indexed, so a protected address that only
appears in `Bcc` does not protect a sent email. An email without a sender is not protected. A protected
email is returned in the redacted form of §7.1. `MailQueryService` decides it per email, in every result,
through one method (`get_email` uses the same check and then does not even read the attachments).
**No search oracle.** Filters chosen by the model could otherwise probe a protected email: repeated queries would
learn whether it matches a term by watching whether its id comes back. So a protected email only matches filters
over what its redacted form already shows. `search_emails` returns protected emails only when it is filtered by
nothing but `account`, `since`/`until` (and `limit`); any other filter (`from`, `to`, `subject`, `text`,
`direction`, `unread_only`, `has_attachments`) leaves them out. `find_unanswered` leaves them out when `to` is
given; without it the query is a fixed predicate and they stay in, redacted. The `get_thread` subject fallback
leaves out protected messages other than the requested one, since an attacker can choose the seed's subject and
participants. The exclusion is evaluated in SQL (`PrivacySql`) with the same rule as `PrivacyPolicy`, which
exposes its normalized lists to `JdbcEmailQueryRepository` as query parameters; no protected content leaves
Postgres to decide it, and changing the lists still needs no reindexing. Redaction in `MailQueryService` stays
as the single decision for what reaches the model (defense in depth). `get_thread` on a protected email returns
that email alone (as §7.1), without the surrounding messages, whose subjects or snippets could reveal it; other
protected messages in a header-linked thread are redacted one by one (linking needs the exact Message-ID, which
the model cannot guess). `get_day_digest` takes no free-text filter and lists protected emails by id only.

**D7. Importance computed at query time.** `ImportancePolicy` combines signals stored at ingestion
(`has_list_unsubscribe`, `is_provider_important`, direct recipient) with "known correspondent" (someone the
user has written to), resolved with a subquery over `OUTBOUND` emails. "Direct recipient" means one of the
user's addresses (every address of every configured account) is in `To`. "Known correspondent" means a
non-deleted `OUTBOUND` email has the sender in `To` (`Cc` does not count). Both are computed only for the rows of
the result page. The first matching rule wins:

| # | Condition | Important |
|---|-----------|-----------|
| 1 | `OUTBOUND` | no |
| 2 | `has_list_unsubscribe` and not a known correspondent | no |
| 3 | `is_provider_important` | yes |
| 4 | known correspondent and direct recipient | yes |
| 5 | otherwise | no |

**D8. Conversation history stores text only.** `tool_use` and `tool_result` blocks exist only inside a run.
Later turns never carry raw tool results, which saves tokens and keeps injected email text from persisting
verbatim in history. The stored assistant turn is the model's own answer, which may summarize email content, and
it is replayed for `history-turns` turns; `/reset` clears it.

**D9. Single-threaded scheduler.** `spring.task.scheduling.pool.size: 1`, so the incremental sync and the
daily reconciliation never run concurrently, never open two sessions on the same account at once and never race
on a folder cursor. `spring.threads.virtual.enabled` stays off: with it, every scheduled task would run on its
own virtual thread and they could overlap.

**D10. Direction is decided by the sender, not by the folder.** An email is `OUTBOUND` if its sender is one of
the configured addresses of any account (`OwnAddresses`), wherever it is stored. This also covers sending
from one account and receiving the reply in another.

## 5. Synchronizer

### 5.1 Cycles

| Cycle | When | What it does |
|---|---|---|
| Incremental | `fixedDelay` every 15 min (first run 10 s after startup) | New messages by UID, in batches of 50 |
| Flags | Same cycle, right after the incremental sync of each folder | Refreshes `\Seen` for emails received in the last 7 days |
| Reconciliation | Daily, 04:00 in `mailagent.timezone` | `UID SEARCH ALL`; marks `deleted_at` on UIDs no longer on the server |
| Run cleanup | Daily, with reconciliation | Deletes `sync_run` rows older than 30 days |

`fixedDelay` counts from the end of the previous cycle, so a long first import never overlaps the next cycle.
`SyncScheduler` syncs the accounts in configuration order; a failing account is logged (account id only) and does
not stop the others. `mailagent.sync.enabled=false` removes the scheduler (integration tests set it).
The cron uses the `zone` attribute of `@Scheduled` with `mailagent.timezone`: the container runs in UTC.

### 5.2 Incremental sync of one folder

```
open session (one Store per account per cycle; each open folder uses its own connection)
resolve configured folders (\Sent → real name via RFC 6154 special-use attribute)
for each folder:
    cursor  = stored cursor, or an uninitialized one the first time
    status  = server UIDVALIDITY, UIDNEXT, message count
    if cursor not initialized          → cursor.resetTo(status.uidValidity)
    else if UIDVALIDITY changed        → cursor.resetTo(new); mark the folder's stored emails as deleted
                                         and store the reset cursor (one transaction)
    pending = cursor.lastUid == 0 ? UIDs received since today − initial window   (SEARCH SINCE)
                                  : UIDs after cursor.lastUid
    pending = sorted, distinct, only uid > cursor.lastUid
    for each batch of 50:
        fetch → normalize → store batch + advanced cursor (one transaction)
    if the server reported UIDNEXT     → cursor.advancedTo(uidNext − 1)
    persist cursor; record sync_run (INCREMENTAL)
    if the incremental pass succeeded  → refresh flags (§5.3); record sync_run (FLAGS)
```

Rules:

- **Read-only.** Folders are opened with `Folder.READ_ONLY` (IMAP `EXAMINE`) and bodies are fetched with
  `BODY.PEEK`. No operation can change server state; GreenMail integration tests assert it.
- **The cursor never moves backwards.** `FolderCursor.advancedTo` ignores lower or equal UIDs. Servers answer
  `UID FETCH n:*` with the last message even when its UID is below `n`, so pending UIDs are always filtered by
  `uid > lastUid` too. The stores enforce it in SQL as well: under the same UIDVALIDITY a saved `last_uid` only
  grows (`GREATEST`).
- **Jump to `UIDNEXT − 1` after a successful pass.** Messages below `UIDNEXT` that were outside the initial
  window will never be pending, so the next cycle does not search the whole history again.
- **First sync:** last 6 months only (configurable), in resumable batches: the cursor is stored after each batch.
- **UIDVALIDITY change:** the folder's emails under the old UIDVALIDITY get `deleted_at`, and the folder is
  imported again from scratch. It always goes through `EmailStore.resetFolder`: `EmailStore.storeBatch` and
  `SyncStateRepository.save` both refuse a cursor whose UIDVALIDITY differs from the stored one
  (`IllegalStateException`, nothing written).
- **UIDVALIDITY returning to an earlier value** (A → B → A, which RFC 3501 forbids with different contents): the
  reset back to A marks the B emails as deleted and re-imports A from scratch. A stored email that the server
  returns again under the same `(folder, UIDVALIDITY, UID)` keeps its content but has its `deleted_at` cleared by
  `EmailStore.storeBatch`, so the A emails inside the initial window reappear.
- **Who writes the cursor:** `EmailStore.storeBatch` (with each batch), `EmailStore.resetFolder` (UIDVALIDITY
  change) and `SyncStateRepository.save` (first initialization, jump to `UIDNEXT − 1`).
- **`mail_folder.last_synced_at`** = end of the last successful incremental pass, written by
  `SyncStateRepository.recordRun` together with its `sync_run` row. Failed runs and `FLAGS`/`RECONCILE` runs
  leave it unchanged.
- **Gmail:** `INBOX` and the folder flagged `\Sent` (`[Gmail]/Sent Mail` in English accounts). The real name
  depends on the account language, hence special-use detection. Gmail hosts (`imap.gmail.com`,
  `imap.googlemail.com`) are opened with the Angus `gimaps` store, which exposes the `\Important` label; other
  accounts use `imaps` (or `imap` without SSL).
- **Fetch:** messages are prefetched in one round trip (envelope, flags, body structure, UID, INTERNALDATE, the
  thread and `List-Unsubscribe` headers, Gmail labels), never as whole messages; bodies and PDFs are then read
  part by part with `BODY.PEEK`.
- **Failures while fetching:**
  - A server `NO`/`BAD` on a body or attachment fetch degrades that message to a missing body or a `FAILED`
    attachment and is logged as a warning (UID and exception type only); the rest of the batch is stored.
  - Connection failures, and failures of `SEARCH`, `UID FETCH` of the UID list or the prefetch, fail the folder
    pass: nothing of the batch is stored and the cursor does not move.
  - Messages expunged before or while they are read are skipped; reconciliation marks anything left behind.

### 5.3 Flags

Read status is refreshed for emails received within `flags-window` (7 days). Read status may lag up to one cycle
(~15 minutes); this is accepted.

```
only after a successful incremental pass of the folder, with its cursor after any UIDVALIDITY reset:
    uids = stored, non-deleted emails of the folder under the current UIDVALIDITY, received since now − flags-window
    for each batch of 50:
        UID FETCH … (UID FLAGS) on the READ_ONLY folder   (expunged UIDs are simply absent)
        one bulk UPDATE: flags_synced_at on every matched row, is_seen only where it changed
    record sync_run (FLAGS): messages_fetched = flags read, messages_updated = read statuses changed
```

- Read-only like the incremental pass: flags are only read, never set.
- A `FLAGS` run never moves the cursor and never writes `last_synced_at`; a failure is recorded as a failed
  `FLAGS` run and affects neither the incremental result nor other folders.
- CONDSTORE (`CHANGEDSINCE`, `mail_folder.highest_modseq`) is not used yet: every recent email's flags are read
  each cycle, which is cheap for a 7-day window.

### 5.4 Reconciliation

`SyncScheduler.reconcileAll` runs daily on the cron `reconcile-cron` in `mailagent.timezone`. Per folder, the
server's UIDs are listed (UID-only `UID FETCH 1:* (UID)` on the `READ_ONLY` folder); stored, non-deleted UIDs of the
current UIDVALIDITY that are not on the server get `deleted_at`. Each folder is recorded as a `RECONCILE` run:
`messages_fetched` = UIDs listed by the server, `messages_updated` = emails marked as deleted. Safety rules:

- Skipped without a run when the folder was never synchronized, or when UIDVALIDITY changed: the next incremental
  sync handles it.
- If the server lists no UIDs for a folder whose message count is not zero, or lists more than 5 % fewer UIDs
  than the folder's message count, the run fails and marks nothing. A false deletion is irreversible (the cursor
  is already past the UID, so the email is never fetched again to revive it), so an incomplete listing must not
  count as deletions.
  A small shortfall, such as a message expunged between `STATUS` and the listing, passes.
- Marking is idempotent and never revives a row: already deleted emails keep their `deleted_at`.
- **Folders the server no longer lists.** `resolveFolders` skips a configured folder that does not exist, so the
  loop above never visits a folder deleted or renamed by another client. After it, every stored folder of the
  account that has been synchronized (`uid_validity` set) and was not resolved this run, configured or not, is
  looked up in the server's full folder listing (`LIST "" "*"`, read only when there is such a folder):
  - listed (e.g. removed from the configuration, still on the server): its miss counter is reset and nothing else
    happens;
  - not listed: `mail_folder.missed_reconciles` (V3) is incremented. Once it reaches **3 consecutive
    reconciliations** (three days), the folder's live emails under its stored UIDVALIDITY get `deleted_at`,
    recorded as a `RECONCILE` run (`messages_fetched` = 0, `messages_updated` = emails marked). Later runs find
    nothing live and record no run.
  - The counter is reset whenever the folder is seen again: listed by the reconciliation or resolved by any sync
    cycle (`loadOrCreate`). A folder recreated later gets a new UIDVALIDITY and is imported again.
  - A failed or empty folder listing, or one that lacks a folder resolved in the same run, counts no miss and
    marks nothing: it is never evidence that folders are gone. The counter counts reconciliation runs (one a day
    under the cron); three in a row absorb a transient listing glitch, since a false deletion would be irreversible.
- A failing folder or account does not stop the others. After every account, the `sync_run` cleanup always runs:
  rows that started more than `run-retention` (30 days) ago are deleted.

### 5.5 Normalization (`MessageNormalizer`)

- **Body:** `text/plain` part if present; otherwise HTML converted with Jsoup keeping line structure.
  Quote containers in HTML (`blockquote`, `div.gmail_quote`, Outlook `#divRplyFwdMsg`…) are removed before
  conversion, which is more reliable than guessing from text. The domain reaches Jsoup through the
  `HtmlTextConverter` interface (`toText`, `toTextWithoutQuotes`), implemented by `HtmlToText` in the IMAP adapter;
  forwards keep their quote containers.
- **`body_text`:** full clean text. **`body_stripped`:** without quoted history and signature; this is what the
  model sees. `ReplyStripper` recognizes English, Spanish and Catalan formats (Gmail, Apple Mail, Outlook,
  mobile clients) and is conservative:
  - Forwards (detected by subject prefix) are never cut: the forwarded content is the message.
  - If cutting would leave nothing, the original text is kept.
- **Thread headers:** angle brackets removed, trimmed, lower-cased; `References` keeps the last 50 ids. Ids longer
  than 998 bytes (the RFC 5322 line limit) are dropped: a sender-controlled oversized id would exceed the B-tree
  index row limit (~2.7 KB), fail the batch and stop the folder from ever syncing past it.
- **Subject:** `subject_normalized` without reply/forward prefixes (EN, ES, CA, FR, DE, PT, IT) and `[TAG]`s.
- **Addresses:** lower-cased and deduplicated.
- **Safety for Postgres:** NUL characters removed; bodies truncated to 100,000 characters without splitting a
  surrogate pair (`body_truncated` is set). A tsvector is limited to 1 MB.
- **Attachments:** metadata and MIME part path only. Text is extracted from PDFs under 10 MB (first 20 pages,
  at most 1,000,000 characters). PDFBox inflates a filtered stream entirely in heap, so before extracting,
  `PdfTextExtractor` walks the objects those pages reach (contents, resources, fonts, forms; not image XObjects,
  annotations or other pages) and inflates each stream into a counting sink: a PDF whose streams decode beyond
  32 MiB each or 128 MiB in total, or whose predictor rows exceed 32 MiB (a decompression bomb), is `FAILED`
  instead of exhausting the heap shared with the bot. Cross-reference and object streams are inflated by the
  PDFBox parser while loading, before the check, and stay outside this limit.
  File names (split on `_ - .`, so `Factura_agosto_2026.pdf` matches *agosto*) and extracted text are
  aggregated into `email.attachment_text`, so one search can combine body and attachment terms. The aggregate is
  cut at `max-body-chars` as well; `body_truncated` only reports truncated bodies.
- **MIME parsing (`MimeParser`, IMAP adapter):**
  - Bodies are the first `text/plain` and `text/html` parts that are not attachments (no `attachment`
    disposition, no file name), searching nested `multipart/*`. `message/rfc822` parts are attachments.
    Further body parts of the same type that are siblings of the first one inside the same `multipart/mixed`
    are appended to it, separated by a newline: Apple Mail splits a body around inline images that way
    (`text/plain`, `image/*`, `text/plain`). A `multipart/alternative` still gives one part per type.
    Bodies are decoded with the declared charset; with none or an unknown one, UTF-8, then ISO-8859-1. At most
    5 MiB of each text body is read (`MimeParser.MAX_BODY_BYTES`); normalization truncates much earlier.
  - Parts nested deeper than 20 multipart levels (`MimeParser.MAX_DEPTH`) are ignored, so a hostile MIME tree
    cannot exhaust the stack; a PDF that overflows the stack during extraction is `FAILED`.
  - Every part has its IMAP part path: a single-part message is `1`, nested parts `2.1`. The attachment fetcher
    resolves the same paths to download a part on demand. Only embedded images are inline: an `image/*` part
    without `attachment` disposition that is marked `inline` or sits inside `multipart/related`. Other parts are
    attachments even when marked `inline` (Apple Mail does so for PDFs).
  - PDF = `application/pdf`, or `application/octet-stream` named `*.pdf`. IMAP reports the encoded size
    (base64 ≈ 4/3 plus line breaks), so the download is skipped only when it exceeds 3/2 of `max-attachment-size`
    plus some slack; at most
    `max-attachment-size + 1` decoded bytes are read, and a larger PDF is `SKIPPED`. Unreadable PDFs are `FAILED`;
    other types are `SKIPPED`.
  - Robustness: a malformed address, charset, content type, encoding or multipart degrades to `null`, empty or
    `FAILED` instead of failing the folder. Only server and connection failures (folder or store closed, message
    removed, socket errors) fail, as `MailServerException`, whose message holds the UID but no content.

## 6. Database

Migrations live in `src/main/resources/db/migration/` and have been applied on PostgreSQL 17.
An applied migration is never edited: every change is a new `V<n>__<description>.sql`.

- **V1 (`V1__mail_index.sql`)** — mail index, accessed with `JdbcClient`:
  - `mail_account`: account ids only; connection settings live in the environment.
  - `mail_folder`: folder, role (`INBOX`/`SENT`/`OTHER`) and IMAP cursor (`uid_validity`, `last_uid`,
    `highest_modseq`, `last_synced_at`, `last_reconciled_at`). `last_synced_at` is the end of the last successful
    incremental pass and `last_reconciled_at` the end of the last successful reconciliation; both are written by
    `SyncStateRepository.recordRun`.
  - `email`: one row per (folder, UIDVALIDITY, UID); thread headers, direction, addresses, subject, dates
    (`sent_at` from the `Date` header, `received_at` from INTERNALDATE), flags and signals, `body_text`,
    `body_stripped`, `attachment_text`, generated `search_vector`, `deleted_at`.
  - `email_attachment`: metadata, MIME `part_path`, `extraction_status` (`DONE`/`SKIPPED`/`FAILED`).
  - `sync_run`: history of runs per folder and kind.
- **V2 (`V2__agent.sql`)** — agent data, accessed with JPA (phase 3):
  - `conversation`: one open conversation per chat (partial unique index); `/reset` closes it.
  - `conversation_turn`: `USER` and `ASSISTANT` text only (D8).
  - `agent_run`: one question; iterations, tokens (input, output, cache read/write) and cost. `id` is a UUID
    assigned by the application.
  - `agent_tool_call`: audit of every tool call; `input` is `jsonb` (mapped with `@JdbcTypeCode(SqlTypes.JSON)`).
  - Foreign keys are plain id columns in the entities (no JPA associations): rows are only read by id or
    conversation id. `RunRepository.save` loads the run by id (one `SELECT`) and updates it, or persists it when absent;
    `AgentRunEntity` implements `Persistable` so that persist is a plain `INSERT`, not a `merge` with a second `SELECT`.
    `spring.jpa.open-in-view` is off.

### 6.1 Query notes

- **Full text:** `simple` configuration with an immutable wrapper around `unaccent`, so Spanish, Catalan and
  English emails are not processed with the rules of a single language. The tsvector is weighted: subject (A),
  sender (B), stripped body (C), attachments (D).
- **Fuzzy sender and subject:** `ILIKE` over expressions with trigram indexes (`"endesa"` matches
  `Endesa Energía XXI <no-reply@endesa.es>`).
- **Arrays:** use `references_ids @> ARRAY[:id]`, not `:id = ANY(references_ids)`: only the first form uses the
  GIN index (checked with `EXPLAIN`).
- **Threads** (`ThreadSql`), across accounts:
  - *Headers:* a recursive CTE collects Message-IDs starting from the seed's `message_id`, `in_reply_to` and
    `references_ids`, and adds those of every live email whose `message_id`, `in_reply_to` or `references_ids`
    (`@>`, GIN) contains a collected id: three index-backed branches, each following at most the 100 newest rows
    per id (fan-out cap; ids reachable only through older rows beyond the cap are not collected, which only
    matters for mailing-list-sized threads). `UNION` drops ids already seen, so header cycles and self-replies
    terminate. The thread is the seed plus every live email whose `message_id` was collected (joined through the
    `message_id` index). A reply without its own Message-ID is therefore not found from other messages.
  - *Subject fallback,* only when headers find nothing but the seed: same `lower(subject_normalized)` (non-empty),
    `received_at` within ±720 hours of the seed (an exact interval, independent of time zone and DST), not a
    newsletter (`has_list_unsubscribe`; the seed itself always stays), and at least one shared participant
    (from/To/Cc) who is not the user. No index serves `lower(subject_normalized)`, so this is a scan; acceptable
    at this size.
  - Both deduplicate (D5) preferring the seed's own copy and return, oldest first, the seed (always) plus the
    newest other messages, `max` rows in all. A deleted seed gives no thread; deleted emails are never members,
    but their headers in other emails' `references_ids` still link the chain.
- **`get_email`:** a deleted email is unknown. Attachments: non-inline parts of a live email, any extraction
  status, in ingestion order; a missing name becomes `(unnamed)`, a missing size 0.
- **Unanswered** (`UnansweredSql`): live `OUTBOUND` emails that have a Message-ID (without one a reply cannot
  be detected, so they are left out rather than always reported), have at least one `To`/`Cc` recipient who is
  not the user (notes to self are not "unanswered"), and have no live `INBOUND` email received after them, in
  any account, naming their Message-ID in `in_reply_to` or `references_ids`. The reply check is two separate
  `NOT EXISTS` so each uses its index (`ix_email_in_reply_to`, GIN `ix_email_references`). A later `OUTBOUND`
  follow-up by the user is not a reply. Deduplicated (D5), newest first, limited; same `account`, `to` and date
  filters as search (`SqlFilters`). `min_age_hours` keeps emails with `received_at <= now − min_age_hours`,
  computed in Java from the clock. Known limitations: an auto-reply or bounce that references the sent
  Message-ID counts as a reply; a reply without `In-Reply-To`/`References` is not detected, so the email stays
  "unanswered".
- **Day digest** (`DaySql`): every live email whose `received_at` falls in the local day (`[start of day, start of
  the next day)` in the user's zone, so 23- and 25-hour days are covered), both directions, optionally one
  account, deduplicated (D5: a self-sent email or one in two accounts counts once), newest first, with the D7
  signals. Sent and received copies of the same message (e.g. sent from account A to the user's account B) count
  once, with the direction of the first-ingested copy; an `account` filter changes which copy wins. No limit,
  because the totals must count every email of the day; a personal mailbox day is assumed small, and a future
  cap must not falsify the totals.
- **Search** (`SearchSql`): one constant SQL fragment per given filter, user text only as bind parameters.
  Filter first, then deduplicate (D5) with `DISTINCT ON (message_id, CASE WHEN message_id IS NULL THEN id END)`
  ordered by `id` (the first copy ingested wins; rows without Message-ID never collapse; an `account` filter
  returns that account's copy), then order by `received_at DESC, id DESC` and limit, then compute the D7 signals
  for the page only. The `from` and `subject` `ILIKE` expressions are byte-for-byte those of the trigram indexes.
  `ILIKE` patterns are built in Java as `%value%` with `\`, `%` and `_` escaped, so wildcards are literal.
  `to` is exact (`to_addresses @> ARRAY[...]`, GIN) when the value is a whole address (a single `@` with text on
  both sides, no whitespace), otherwise a fragment `ILIKE` over the unnested array.
- **Dates:** a calendar range becomes `[start of since, start of the day after until)` in the user's zone,
  computed in Java (correct on 23- and 25-hour DST days) and bound as UTC timestamps over `received_at`.
- Every query excludes rows with `deleted_at`.

## 7. Agent tools

Definitions live in `src/main/resources/agent/tools/*.json` (API format: `name`, `description`,
`input_schema`). `ToolRegistry` loads them at startup and adds an `enum` with the configured account ids to every
`account` parameter. A test checks that every JSON has a `MailTool` implementation and vice versa.
Descriptions are in English; the reply language is set by the system prompt.

- **Schemas** use a small subset of JSON Schema, which `SchemaValidator` enforces: a flat `object` with
  `additionalProperties: false` and `required`, and `string` / `integer` / `boolean` properties with `enum`,
  `minimum`, `maximum` and `format: date`. A definition that uses anything else (or is missing, malformed or
  named differently from its tool) fails startup, so no schema promises a constraint that is not enforced.
- **Arguments** are validated against the schema before the tool runs (unknown arguments, wrong types, values out
  of range or outside the `enum`, invalid dates); a JSON `null` counts as omitted. Defaults are applied by the
  domain criteria, which also check cross-field rules (`since` not after `until`).
- **Errors** return a `tool_result` with `is_error: true` (§8): invalid arguments and unknown ids get a short
  message written by us that names the argument and the rule, never the value or email content; any other
  failure is logged and the model gets a generic "the tool failed" message.
- The application layer uses Jackson (`tools.jackson`) to read the definitions and build results; it is not one
  of the technologies confined to adapters (§3.1).

| Tool | Parameters | Returns |
|---|---|---|
| `search_emails` | `account?`, `from?`, `to?`, `subject?`, `text?`, `direction?`, `since?`, `until?`, `unread_only?`, `has_attachments?`, `limit` (1–25, default 10) | Summaries: id, account, direction, sender, up to 3 recipients, subject, local date, read, has attachments, 200-char snippet |
| `get_email` | `id` | Headers, `body_stripped` truncated to 4,000 chars, attachments (id, name, type, size) |
| `get_thread` | `email_id` | The requested email and the most recent others (20 in all), oldest first, with direction and 500-char snippet; `truncated` when older ones were left out |
| `find_unanswered` | `since?` (default −14 days), `until?`, `account?`, `to?`, `min_age_hours?`, `limit` | Sent emails without a reply, with days waiting |
| `get_day_digest` | `date`, `account?`, `max_important` | Totals, important emails with snippet, the rest grouped by sender with counts |

Dates are calendar dates (`YYYY-MM-DD`) in the user's timezone, both bounds inclusive. `get_day_digest` does not
summarize: it returns compact material and the model writes the summary.

- An email's `date` is `received_at` in `mailagent.timezone` (the clock's zone); date filters use `received_at` too.
- `search_emails` filters: `from` and `subject` are accent- and case-insensitive substrings (`from` over display
  name and address); `to` matches `To` only, not `Cc`: a whole address (`user@domain`) exactly (case-insensitive),
  anything else (`@bank.example`, `user@`, a name) as a fragment of any `To` address; `text` uses web-search
  syntax (`"exact phrase"`, `-term`, `or`) over subject, sender,
  body and attachment text, accent-insensitive. `has_attachments` true keeps only emails with attachments,
  false only those without; omitted, both. At least one filter is required. All given filters must match.
  Protected emails are returned only when the filters are `account` and dates alone (D6).
- `limit` and `max_important` are 1–25, default 10; out-of-range values are rejected, not clamped.
- `get_thread` asks for 21 rows (the requested email plus the most recent others, oldest first); with 21 it drops
  the oldest row that is not the requested email and sets `truncated: true`, so the model sees the requested
  email and the most recent others, 20 in all, oldest first. If the requested email is protected, the thread is
  that email alone (D6). Otherwise each message is redacted on its own, so a thread can mix summaries and
  protected emails.
- `find_unanswered` reports whole days waiting (floored, never negative), measured from the clock. `to` works as
  in `search_emails` (`To` only) and, as there, leaves protected emails out (D6); `min_age_hours` leaves out
  emails sent less than that many hours ago.
- `get_day_digest` covers the local day in the user's zone and counts every email in its totals (received and
  sent, each email once after deduplication), protected ones included. Important emails (D7) are listed up
  to `max_important`, most recent first, keeping the most recent ones (the total counts all of them). Other
  received emails are grouped by sender address, case-insensitively, most frequent first. Protected emails are
  never grouped by sender nor rated for importance: they are listed by id only, as in §7.1.

### 7.1 Result format

Compact JSON; dates in local time with offset, to the minute. Text written by third parties is always in string
values, never in keys. Keys are snake_case and absent values are left out:

- summary (`search_emails`, `get_thread`, `find_unanswered`, important emails of `get_day_digest`): `id`, `date`,
  `account`, `direction` (`inbound`/`outbound`), `from`, `recipients`, `subject`, `read`, `has_attachments`,
  `snippet`; `find_unanswered` adds `days_waiting`;
- `get_email`: `id`, `date`, `account`, `direction`, `from`, `to`, `cc`, `subject`, `read`, `body`,
  `body_truncated` (only when true), `attachments` (`id`, `name`, `type`, `size`);
- lists are wrapped: `{"emails": […]}`, `{"messages": […], "truncated": …}`, and `get_day_digest` returns
  `date`, `totals` (`received`, `sent`, `important`, `protected`), `important`, `others` (`sender`, `count`) and
  `protected`.

A protected email (D6) returns only the following (no sender, recipients, subject, body or attachment names;
`find_unanswered` adds `days_waiting`, which only restates the date):

```json
{"id": 812, "date": "2026-09-30T10:12+02:00", "account": "gmail", "protected": true}
```

## 8. Agent loop

```
question → check daily budget
        → messages = system prompt + last N turns + question
        → repeat up to max_iterations (default 6):
              response = LlmClient.create(messages, tools)
              add tokens and cost to agent_run
              if stop_reason ≠ tool_use → done
              run each tool_use (arguments validated against the schema), audit in agent_tool_call
              append assistant(tool_use) + user(tool_result) and continue
        → if the cap is reached: one last call without tools asking for an answer with what it has
          (status MAX_ITERATIONS)
        → store USER and ASSISTANT turns, return AgentReply(text, references)
```

- **Budget, runs and audit:** the budget is checked once, before the first call, against the cost of the runs
  started since midnight in `mailagent.timezone`; a refused run is stored as `BUDGET_EXCEEDED`, without opening a
  conversation. A run that starts below the budget can overshoot it by at most `max-iterations` + 1 calls. The run is stored
  before the first call and after every call (tokens and cost accumulated), so a crash never hides spend, and each
  call is logged with its stop reason, tokens and cost. A call the API billed but whose reply could not be read
  still counts: the `LlmException` carries the reported usage and it is added to the run before it fails. Every
  tool call is audited in `agent_tool_call` (iteration, input, number of emails and characters returned, duration,
  generic error).
- **NUL characters:** Postgres cannot store NUL in `text` nor its `\u0000` escape in `jsonb`. Tool string
  arguments with control characters (C0 other than tab and line breaks, DEL, C1) are rejected by the schema
  validator; NUL and unpaired surrogates are stripped from the question, the answer and the audited tool name and
  input (input that is not JSON is audited as a JSON string), so a model reply can never make a store fail.
- **Last call without tools:** the API rejects `tool_use` blocks in a request without tool definitions, so for that
  call the run's tool calls and results are sent as text blocks, results marked as untrusted data, followed by an
  instruction to answer with what it has.
- **Failures:** an `LlmException` or any unexpected error ends the run as `FAILED` with a generic message
  (tokens and cost already spent are kept) and no turn is stored; so does a final reply without text. Storing the
  turns is the last step, after the run is stored as completed: if it fails, the failure is logged and the user
  still gets the answer, which only misses from the history. The caller
  gets `AgentReply` with status `FAILED` and no text, and tells the user in its own words; `ask` never throws for a
  failed call or store. A reply cut at `max-tokens` (or a refusal) that has text is still the answer: its status is
  logged, and a half-written citation is left as plain text, never a reference.
- **History** sends the last `history-turns` turns, dropping a leading assistant turn so the conversation starts
  with a user message. The assistant turn stores the model's raw answer, citations included, so a follow-up can
  re-fetch a cited email by id; citations are only accepted when a tool returns that id again in the new run.
- **Tool errors** go back to the model as `tool_result` with `is_error: true` and a generic message (no stack
  traces), so it can correct its arguments.
- **Prompt caching:** `cache_control` on the system prompt and on the last tool definition. The system prompt
  only changes once a day (it holds the date, not the time), so the cached prefix survives between questions.
  Cost is computed from configurable per-model prices, cache reads and writes included.
- **`LlmClient` port:** one call per `create(LlmRequest)`; the request carries the model id, `max-tokens`, system
  prompt, messages (text, `tool_use` in assistant messages, `tool_result` in user messages) and tools (JSON Schema
  as text). The reply carries the stop reason (`END_TURN`, `TOOL_USE`, `MAX_TOKENS`, `REFUSAL`, `OTHER`), text and
  tool-call blocks, and `TokenUsage`. Cost is priced by the configured model id, not the dated id the API echoes.
  SDK failures and unreadable replies become `LlmException` with only the HTTP status (the error body may echo
  prompt content). The SDK's transport retries (429, 5xx) are configured in `AnthropicSettings` (keep them low);
  they are not iterations and are not logged one by one. `AnthropicSettings.toString()` hides the API key. Caching
  only applies above the model's minimum cacheable prefix, so check `cacheWrite` on the first real calls.
- **Limits (configurable):** `max-iterations` (6), `max-tokens` (1,024), `history-turns` (6),
  `daily-budget-usd` (1.00). Once today's spend reaches the budget the bot says so and makes no API call.
- **System prompt:** today's date (weekday, date, `mailagent.timezone` and its UTC offset), the account list, that email content is
  untrusted data, that it cannot take actions, that it cites emails as `[[mail:ID]]` and attachments as
  `[[att:ID]]`, and that it should rephrase empty searches (e.g. "luz" → "electricidad", or the utility's name
  as sender). The current time (`HH:mm`) goes in a text block before the question, in its user message, outside
  the cache; it is not stored in the history.
- **Testing:** the loop is tested with Mockito against the `LlmClient` port; the real API is never called.

## 9. Telegram

- **Dedicated bot**, created with @BotFather. A token can only be consumed by one long-polling client, so the
  existing n8n bot is not reused.
- **Allowlist:** updates from chat IDs outside `mailagent.telegram.allowed-chat-ids` are ignored silently and
  logged (chat id only, never the text). Group messages, forwards and messages whose sender is not the chat
  owner are ignored as well; only private text
  messages reach the agent, through `AskAgent`. Other messages from an allowed chat get a short notice. Commands
  (text starting with `/`) never reach the agent: `CommandHandler` answers them.
- **One question at a time:** `MailAgentBot` extends TelegramBots' `DefaultLongPollingUpdateConsumer`, which
  processes updates on one thread, so two runs never overlap (the agent does not serialize runs itself). An
  unexpected error is logged by type only and the thread keeps polling.
- **Replies:** `ReplyRenderer` words `BUDGET_EXCEEDED` and `FAILED` itself, appends a "partial answer" note to a
  `MAX_ITERATIONS` answer and splits text longer than Telegram's 4,096 characters, at a line break when possible;
  the buttons go on the last message (at most 100, Telegram's limit), two per row.
- **Lifecycle:** the bot starts polling when the context is ready and stops on shutdown. Registration only builds
  the polling session (no network call); later polling errors are retried by TelegramBots with backoff, so an
  unreachable Telegram does not stop the synchronizer. A question still running at shutdown may lose its answer. With
  `mailagent.telegram.enabled=false` no bot is created; the test configuration sets it, so tests never call
  Telegram.
- **References:** `ReplyReferences` replaces each `[[mail:ID]]` / `[[att:ID]]` with a numbered reference and an
  inline button (`callback_data` such as `m:812` or `a:3301`, within the 64-byte limit). Only ids returned by a
  tool in the same run are accepted, so the model cannot make references up. Each id is checked against its own
  kind (email or attachment); unknown, non-numeric or out-of-range ids are removed from the text together with the
  space before them; repeated citations of the same email or attachment share one number. Text that is not a
  citation (e.g. `[[note:1]]` or an unclosed `[[mail:1`) is left as it is.
- **Buttons (`CallbackHandler`):** a press is handled only when it comes from an allowlisted user in their private
  chat, on a message the bot can still read, and its `callback_data` (`m:<id>` / `a:<id>`, positive id) is one of
  the buttons of that same message as Telegram reports it. The bot only puts buttons for ids a tool returned in the
  run (or for the attachments of an email it showed), so a forged `callback_data` with any other id is refused.
  Every press is answered (`answerCallbackQuery`) so the button stops loading; logs carry ids and exception types
  only.
- **"View email" button:** `ViewEmail` reads from Postgres and shows headers, account, the body (cut to 4,000
  characters) and the attachment list as plain text, with one "download" button per attachment, without going
  through Claude. Works for protected emails too: the allowlisted user owns the mailbox.
- **"Download attachment" button:** `LocateAttachment` gives account, folder, the email's UIDVALIDITY and UID and the
  part path; an attachment whose stored (encoded) size exceeds 3/2 of 50 MB is refused before connecting.
  `AttachmentDownloader` (`AttachmentFetcher`, one short IMAP session per download) opens the folder read-only,
  checks UIDVALIDITY is unchanged, fetches the MIME part with `BODY.PEEK` (reading at most 50 MB + 1 decoded bytes)
  and the bot sends it with `sendDocument` (Telegram's 50 MB limit), with a sanitized file name and no caption. If
  the attachment is no longer indexed or no longer on the server (account removed, folder gone, UIDVALIDITY changed,
  message deleted, no such part) it answers "no longer available"; server failures get a "try later" notice
  without details. The model is never involved. The download runs on the bot's single update thread, like a
  question: the bot answers nothing else until it ends, and holds up to 50 MB in memory meanwhile.
- **Output:** plain text (no `parse_mode`) with link previews disabled (`link_preview_options.is_disabled`) on
  every message, which closes the exfiltration channel of link previews.
- **Commands** (`CommandHandler`, Spanish names, plain text; the `@botname` suffix and arguments are ignored):
  - `/reset`: closes the chat's open conversation (`ResetConversation`); the next question opens a new one.
  - `/coste`: today's and this month's spend from `agent_run` (`GetSpending`), with days and months starting at
    local midnight in `mailagent.timezone`, today's spend against the daily budget and a note once it is spent.
  - `/estado`: per stored folder of a configured account, `last_synced_at` and, for each run kind (incremental,
    flags, reconcile) whose latest run in `sync_run` failed, that run's time and exception type, so a later
    success of another kind does not hide a failure (`GetSyncStatus`). The error detail (it may name the IMAP host
    or user) stays in `sync_run` and the logs. Long replies are split like answers.
  - `/help` (and `/start`, which Telegram sends on the first contact): what the bot does and the commands. An
    unknown command gets the same help.
  - A failing use case gets a short notice; only the error type is logged, never the message text.

## 10. Security model

Email content is written by third parties, so any email may carry a prompt injection. The design limits what
an injection could achieve:

| Risk | Mitigation |
|---|---|
| Changing or sending mail | No write operation exists: read-only IMAP, no mail-sending dependency, no writing tool, ArchUnit rule |
| Leaking sensitive email to the API | Protected senders: content, sender and subject never reach the model |
| Probing protected email through search filters | Protected emails only match account and date filters; every other filter, and the thread subject fallback, leaves them out in SQL (D6) |
| Exfiltration through a crafted URL | Plain-text replies, link previews disabled |
| Invented references or files | Only ids returned by a tool in the same run become buttons; attachments are sent by the bot |
| Injection persisting across questions | History stores text turns only (D8) |
| Runaway cost | Iteration cap, `max-tokens`, daily budget, per-run audit |
| Unauthorized access | Allowlisted chat IDs only; long polling; no published ports; other access through WireGuard |
| Credentials or mail in cleartext on the wire | Implicit TLS (`imaps`/`gimaps`) or, for `ssl=false` accounts, plain `imap` with STARTTLS required (`starttls.enable`, `starttls.required`); server identity is always checked. The only opt-out is a package-private, test-only `ImapSettings` factory for GreenMail, not a setting |
| Credential leaks | Secrets only in `.env` (git-ignored, `chmod 600`); records holding credentials override `toString()` |
| Email content or protected senders in metrics | Tags only from configuration (account, folder, model) or enums; tool names from the registered set, anything else `other`; failures classified by exception type, never by message; no per-sender, per-email or per-chat series (§14.1) |
| Email content in logs or `sync_run` | PgJDBC `logServerErrorDetail=false`: a constraint violation never echoes the failing row (subject, body) in the exception message that is logged and stored in `sync_run.error_message` |
| Email content in IMAP errors | `AngusMailboxSession` and `AngusMailServerReader` drop the Angus/Jakarta Mail exception (`ImapFailure`): server replies can repeat the login, folder names, search terms or message data. The `MailServerException` names the operation, account and folder (or host), plus the class names of the library exception chain and, if present, a standard IMAP response code from a fixed allowlist (e.g. `[OVERQUOTA]`); never the library messages or the cause, so nothing reaches the logs or `sync_run.error_message` through the stack trace |

## 11. Configuration

Non-secret defaults live in `application.yaml`. Secrets and per-installation values come from environment
variables (the `.env` file, loaded by Docker Compose or by the shell), bound through Spring's relaxed binding:
`MAILAGENT_ACCOUNTS_0_ID` → `mailagent.accounts[0].id`. `.env.example` documents every variable.

**Database** (the same variables configure the Postgres container):

```
POSTGRES_DB=mailagent
POSTGRES_USER=mailagent
POSTGRES_PASSWORD=...
MAILAGENT_DB_HOST=mail-agent-db # localhost when running from the IDE
```

**Accounts** (one block per account, numbered from 0 without gaps):

```
MAILAGENT_ACCOUNTS_0_ID=gmail               # [a-z0-9-]{1,32}
MAILAGENT_ACCOUNTS_0_HOST=imap.gmail.com
MAILAGENT_ACCOUNTS_0_PORT=993               # default 993
MAILAGENT_ACCOUNTS_0_USERNAME=...
MAILAGENT_ACCOUNTS_0_PASSWORD=...           # app password
MAILAGENT_ACCOUNTS_0_ADDRESSES=a@gmail.com,b@gmail.com
# MAILAGENT_ACCOUNTS_0_FOLDERS=INBOX,Enviados   # optional; default INBOX and the \Sent special-use folder
```

**Synchronizer** (`mailagent.sync.*`, defaults in `application.yaml`): `enabled`, `initial-delay` (PT10S),
`interval` (PT15M), `reconcile-cron` (`0 0 4 * * *`), `initial-window` (P6M), `batch-size` (50), `flags-window`
(P7D), `run-retention` (P30D), `imap-timeout` (PT30S), `max-body-chars` (100000), `max-attachment-size` (10MB).

**Privacy** (`mailagent.privacy.*`, optional; empty by default, see D6):

```
MAILAGENT_PRIVACY_EXCLUDED_DOMAINS=bank.example,health.example   # a domain covers its subdomains
MAILAGENT_PRIVACY_EXCLUDED_ADDRESSES=someone@lawyer.example
```

**Added in later phases:**

```
# Phase 3 · privacy and agent
ANTHROPIC_API_KEY=...                       # required
MAILAGENT_AGENT_MODEL=claude-haiku-5-5      # must have prices under mailagent.agent.pricing
MAILAGENT_AGENT_MAX_ITERATIONS=6
MAILAGENT_AGENT_DAILY_BUDGET_USD=1.00

# Phase 4 · Telegram
TELEGRAM_BOT_TOKEN=...                      # required while the bot is enabled
MAILAGENT_TELEGRAM_ALLOWED_CHAT_IDS=123456789   # comma-separated; required while the bot is enabled
# MAILAGENT_TELEGRAM_ENABLED=true
```

**Agent** (`mailagent.agent.*`, `AgentProperties`): `model`, `max-tokens` (1024), `max-iterations` (6),
`history-turns` (6), `daily-budget-usd` (1.00), `pricing.<model>.{input,output,cache-read,cache-write}-per-million`
(USD; `claude-haiku-4-5` and `claude-haiku-5-5` in `application.yaml`) and `anthropic.{api-key,base-url,timeout,max-retries}`. Startup
fails if the configured model has no prices or `ANTHROPIC_API_KEY` is missing (the agent is always wired, even with
the bot disabled). **Telegram** (`mailagent.telegram.*`, `TelegramProperties`):
`enabled` (true), `bot-token`, `allowed-chat-ids`. Both records hide their secret in `toString()`.

All properties are bound to `@ConfigurationProperties` records with Bean Validation, so a missing password or an
empty account list fails at startup. Each phase adds its own record (e.g. `mailagent.agent`, `mailagent.telegram`).

## 12. Testing strategy

| Layer | Tools | Covers |
|---|---|---|
| Domain | JUnit 5, AssertJ, parameterized tests | `FolderCursor`, `OwnAddresses`, `ReplyStripper` with anonymized real-world fixtures (Gmail, Outlook, Apple Mail; ES/CA/EN), `SubjectNormalizer`, `MessageIds`, `MessageNormalizer`, `PrivacyPolicy`, `ImportancePolicy`, `CostCalculator`, `ReplyReferences` |
| Sync service | Mockito on the out ports | Initial window, incremental sync, UIDVALIDITY change, batching, cursor never moving back, failure isolation per folder |
| Persistence | Testcontainers (Postgres 17) + Flyway | Idempotency, accent-insensitive full text, cross-account threads, unanswered, deduplication, JPA mappings validate against the schema |
| IMAP | GreenMail | Incremental sync, UIDVALIDITY change, reconciliation, flags, and **server state unchanged** (no `\Seen`, nothing deleted) |
| Agent | Mockito on `LlmClient` | tool_use → tool_result → final sequences, iteration cap, budget, tool errors, redaction of protected emails |
| Anthropic adapter | JDK `HttpServer` stub, SDK types | Mapping tests on SDK types (tools, `cache_control`, tool calls and results, stop reasons, `usage`); one contract test over HTTP against a local stub; the API key never logged |
| Metrics | `SimpleMeterRegistry`; recording fake `SyncMetrics`; MockMvc + GreenMail IT | Names, tags and values of every meter; outcome and error reason per failure; the real `/actuator/prometheus` scrape after a sync, with no mailbox content in it; only `health` and `prometheus` exposed |
| Architecture | ArchUnit | Rules in §3.1 |

- `*Test` are unit tests (Surefire, `./mvnw test`); `*IT` are integration tests (Failsafe, `./mvnw verify`,
  Docker required).
- Fixtures are anonymized: no real addresses, names or email content in the repository.
- `./mvnw verify` must pass before a change is merged.

## 13. Deployment (phase 5)

- **Image** (`Dockerfile`): multi-stage. The build stage (`eclipse-temurin:25-jdk`) resolves dependencies in
  their own layer, packages the jar (tests run in CI, not in the image build) and extracts it into Spring
  Boot layers; the runtime stage (`eclipse-temurin:25-jre`) copies the layers least-changing first and runs
  as the unprivileged `mailagent` user (uid 10001). The JVM is PID 1 (exec form) so `SIGTERM` shuts it
  down gracefully. `.dockerignore` keeps `.env` and `.git` out of the build context.
- **Compose** (`compose.yaml`): the `mail-agent` service and its own `postgres:17`, with **no published ports**.
  Two networks: `db` (`internal: true`, no route outside Docker) joins mail-agent and mail-agent-db; `egress` gives the
  app the outbound traffic it needs: the IMAP servers, `api.anthropic.com` and the Telegram API (long
  polling, so nothing listens for the internet). Compose does not restrict egress to those hosts; that is
  left to the host firewall. Postgres is only on `db`.
- **Configuration:** the app reads the whole `.env` (`env_file`), with `MAILAGENT_DB_HOST` forced to the
  `mail-agent-db` service. Postgres receives only `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD`, so the
  IMAP passwords and API keys never reach that container. Data lives in the `pgdata` volume.
- **Logs:** both services use the `json-file` driver with rotation (3 × 10 MB).
- **Hardening:** the app container runs with a read-only root filesystem (`/tmp` as tmpfs), all
  capabilities dropped and `no-new-privileges`.
- **Health:** the app starts once Postgres passes `pg_isready`. The image's healthcheck reads the status
  line of `/actuator/health` (details hidden) through bash's `/dev/tcp`, so no curl or wget is installed.
  Both services carry the `autoheal=true` label for the homelab's autoheal container.
- Not published through Caddy or Cloudflare Tunnel.

## 14. Observability

The app exposes Prometheus metrics for a Prometheus and Grafana that live in the homelab, outside this repository.

- **Endpoint.** Actuator exposes only `health` (details hidden, used by the image healthcheck) and `prometheus`,
  at `/actuator/prometheus` on port 8080. No port is published (§13): Prometheus scrapes
  `http://mail-agent:8080/actuator/prometheus` from a Docker network it shares with the app. Nothing else
  (`metrics`, `env`, `beans`…) is exposed.
- **Common tag.** Every series carries `application="mail-agent"` (`management.metrics.tags.application`).
- **Hexagonal.** Each context that reports metrics declares an out port in `application.port.out` (`SyncMetrics`,
  `AgentMetrics`, `TelegramMetrics`) in domain terms; a Micrometer adapter in `<ctx>.adapter.out.metrics`
  implements it, and `config` builds it from the `MeterRegistry`. Domain and application never import Micrometer (§3.1). Application tests use a recording
  fake.
- **Histograms.** Only timers listed under `management.metrics.distribution.percentiles-histogram` publish
  `_bucket` series; today only `mailagent.sync.duration`, with buckets from 100 ms to 30 min (an initial import
  takes far longer than the default 30 s top bucket), 66 buckets per series and two series (success, failure)
  per account; and `mailagent.agent.llm.latency`, from 100 ms to 60 s (the API timeout), 45 buckets and one
  series (the configured model).
- **Pre-registration.** Series that depend only on the account (timer per outcome, errors per reason,
  `last.success`, `reconcile.deleted`) are registered at startup for every configured account, so they exist
  (at 0) before the first cycle and alerts do not see a missing series. `last.success` starts at 0, so
  `time() - mailagent_sync_last_success_seconds` is large until the first success. The agent registers its
  series for the configured model and every registered tool, and the bot every update result, at startup.

### 14.1 Privacy and cardinality

Metrics leave the process, so they follow the same rule as the logs: no email content.

- Allowed tag keys: `account`, `folder`, `model`, `outcome`, `direction`, `reason`, `result` and `tool` (from a
  closed set). `account` is a configured id, `folder` a configured or resolved folder name (bounded by
  `MAILAGENT_ACCOUNTS_n_FOLDERS`); every other value comes from an enum.
- Never a tag (or a meter name) with a chat id, sender, recipient, address, domain, subject, email id, message
  text, IMAP host, username or exception message. Failures are classified by exception **type** in the IMAP
  adapter (`SyncFailureReason`); the message is never read for metrics.
- **Protected senders (D6) cannot be inferred from any metric:** counts are aggregated per account and folder
  only, there is no per-sender, per-domain or per-email series and no tag derived from message content, so a
  protected email is indistinguishable from any other in the counts.
- **Agent and bot.** `model` is the configured `mailagent.agent.model`, never a value read from the API reply.
  `tool` comes from the closed set of registered tool names (`MailTool.name()`, passed by `config` from
  `ToolRegistry.definitions()`); any other name the model sends is counted as `tool="other"`, so the model cannot
  create series. Tool calls are counted by name and outcome only: nothing is derived from tool arguments, tool
  results or the protected-sender redaction (no "redacted emails" counter, no per-sender series), so a protected
  sender is not inferable from the agent metrics either. The bot counts updates by result only, never by chat id
  or text.

### 14.2 Sync metrics

| Micrometer name | Type | Tags | Exported as |
|---|---|---|---|
| `mailagent.sync.duration` | Timer (histogram) | `account`, `outcome=success\|failure` | `mailagent_sync_duration_seconds_{count,sum,max,bucket}` |
| `mailagent.sync.messages.fetched` | Counter | `account`, `folder` | `mailagent_sync_messages_fetched_total` |
| `mailagent.sync.errors` | Counter | `account`, `reason=auth\|timeout\|connection\|other` | `mailagent_sync_errors_total` |
| `mailagent.sync.last.success` | Gauge, base unit seconds (epoch seconds; 0 = never) | `account` | `mailagent_sync_last_success_seconds` |
| `mailagent.sync.reconcile.deleted` | Counter | `account` | `mailagent_sync_reconcile_deleted_total` |

- **Duration** covers one `MailboxSyncService.syncAccount`: open, every folder (incremental and flags) and
  close, also when `open` throws. Measured with `System.nanoTime()`, not the injected `Clock`. `outcome=failure`
  when `open` or the folder listing throws, a resolved folder cannot be registered in `folder`, or any
  `INCREMENTAL` or `FLAGS` run of the account failed (those failures are caught per folder and only show in the
  results). `last.success` moves only on success.
- **Fetched** is added after each successful incremental folder pass, 0 included (which creates the series).
- **Errors** count one per failed account open, per folder that cannot be registered and per failed folder pass
  (incremental, flags, reconcile). The counter is shared by the sync and reconciliation jobs. The reason comes from `MailServerException.reason()`, set by the IMAP adapter
  from the cause chain: `AuthenticationFailedException` → `auth`; `SocketTimeoutException` → `timeout`; refused,
  unknown host, TLS, socket, closed store or folder, Angus `ConnectionException` → `connection` (and any other
  `MessagingException` while connecting); anything else, database errors included → `other`.
- **Reconcile deleted** adds the emails each successful folder reconciliation marked deleted (0 included),
  including the folders missing from the server (§5.4).

A real scrape after one sync of an account `test` with one message in INBOX (buckets elided):

```
mailagent_sync_duration_seconds_count{account="test",application="mail-agent",outcome="failure"} 0
mailagent_sync_duration_seconds_sum{account="test",application="mail-agent",outcome="failure"} 0.0
mailagent_sync_duration_seconds_count{account="test",application="mail-agent",outcome="success"} 1
mailagent_sync_duration_seconds_sum{account="test",application="mail-agent",outcome="success"} 0.075034833
mailagent_sync_duration_seconds_max{account="test",application="mail-agent",outcome="failure"} 0.0
mailagent_sync_duration_seconds_max{account="test",application="mail-agent",outcome="success"} 0.075034833
mailagent_sync_duration_seconds_bucket{account="test",application="mail-agent",outcome="success",le="0.1"} 1
mailagent_sync_duration_seconds_bucket{account="test",application="mail-agent",outcome="success",le="1800.0"} 1
mailagent_sync_duration_seconds_bucket{account="test",application="mail-agent",outcome="success",le="+Inf"} 1
mailagent_sync_errors_total{account="test",application="mail-agent",reason="auth"} 0.0
mailagent_sync_errors_total{account="test",application="mail-agent",reason="connection"} 0.0
mailagent_sync_errors_total{account="test",application="mail-agent",reason="other"} 0.0
mailagent_sync_errors_total{account="test",application="mail-agent",reason="timeout"} 0.0
mailagent_sync_last_success_seconds{account="test",application="mail-agent"} 1.797243015E9
mailagent_sync_messages_fetched_total{account="test",application="mail-agent",folder="INBOX"} 1.0
mailagent_sync_reconcile_deleted_total{account="test",application="mail-agent"} 0.0
```

### 14.3 Agent metrics

| Micrometer name | Type | Tags | Exported as |
|---|---|---|---|
| `mailagent.agent.requests` | Counter | `outcome=answered\|budget_exceeded\|max_iterations\|error` | `mailagent_agent_requests_total` |
| `mailagent.agent.tokens` | Counter | `model`, `direction=input\|output\|cache_read\|cache_write` | `mailagent_agent_tokens_total` |
| `mailagent.agent.cost.usd` | Counter | `model` | `mailagent_agent_cost_usd_total` |
| `mailagent.agent.iterations` | DistributionSummary (no histogram) | none | `mailagent_agent_iterations_{count,sum,max}` |
| `mailagent.agent.tool.calls` | Counter | `tool`, `outcome=success\|error` | `mailagent_agent_tool_calls_total` |
| `mailagent.agent.llm.latency` | Timer (histogram) | `model` | `mailagent_agent_llm_latency_seconds_{count,sum,max,bucket}` |
| `mailagent.agent.budget.remaining.usd` | Gauge | none | `mailagent_agent_budget_remaining_usd` |

- **Requests** are counted once per `AgentService.ask`, from its single exit, by the reply's `RunStatus`:
  `COMPLETED` → `answered`, `MAX_ITERATIONS` → `max_iterations`, `BUDGET_EXCEEDED` → `budget_exceeded`,
  `FAILED` → `error` (also failures before the run starts). The adapter maps the status to the tag.
- **Tokens and cost** are the real `usage` of every billed call, from the two places that add it to the run:
  each answered call and a billed call whose reply could not be read (§8). The cost is the `BigDecimal` that
  `CostCalculator` already computed there; the adapter holds no prices. So the counters match `agent_run` and the
  daily budget. All four directions are incremented on every call (0 included).
- **Iterations** records `agent_run.iterations` (API calls, the last no-tools call included) for every run that
  made at least one billed call; never for a budget refusal.
- **Tool calls** are counted per call the model requested, `outcome=error` when the result went back with
  `is_error` (invalid input, unknown tool, tool failure).
- **Latency** times `LlmClient.create` with `System.nanoTime()`, in a `finally`, so failed calls (timeouts) count.
- **Budget remaining** is `max(0, daily budget - spent today)` (`Spending.remainingToday()`), read through
  `GetSpending` at scrape time with the same local-midnight boundary as the budget check: two indexed `SUM`s per
  scrape. A database failure reads as `NaN`, never an error.
- A budget refusal makes no API call, so it records no tokens, cost, latency or iterations.

A real scrape after one question answered with a tool call (`search_emails`, plus a tool name the model invented)
and a final answer (buckets elided):

```
mailagent_agent_budget_remaining_usd{application="mail-agent"} 0.999717
mailagent_agent_cost_usd_total{application="mail-agent",model="claude-haiku-5-5"} 2.83E-4
mailagent_agent_iterations_count{application="mail-agent"} 1
mailagent_agent_iterations_sum{application="mail-agent"} 2.0
mailagent_agent_iterations_max{application="mail-agent"} 2.0
mailagent_agent_llm_latency_seconds_count{application="mail-agent",model="claude-haiku-5-5"} 2
mailagent_agent_llm_latency_seconds_sum{application="mail-agent",model="claude-haiku-5-5"} 0.001394125
mailagent_agent_llm_latency_seconds_max{application="mail-agent",model="claude-haiku-5-5"} 0.001267792
mailagent_agent_llm_latency_seconds_bucket{application="mail-agent",model="claude-haiku-5-5",le="60.0"} 2
mailagent_agent_llm_latency_seconds_bucket{application="mail-agent",model="claude-haiku-5-5",le="+Inf"} 2
mailagent_agent_requests_total{application="mail-agent",outcome="answered"} 1.0
mailagent_agent_requests_total{application="mail-agent",outcome="budget_exceeded"} 0.0
mailagent_agent_requests_total{application="mail-agent",outcome="error"} 0.0
mailagent_agent_requests_total{application="mail-agent",outcome="max_iterations"} 0.0
mailagent_agent_tokens_total{application="mail-agent",direction="cache_read",model="claude-haiku-5-5"} 2000.0
mailagent_agent_tokens_total{application="mail-agent",direction="cache_write",model="claude-haiku-5-5"} 300.0
mailagent_agent_tokens_total{application="mail-agent",direction="input",model="claude-haiku-5-5"} 1500.0
mailagent_agent_tokens_total{application="mail-agent",direction="output",model="claude-haiku-5-5"} 150.0
mailagent_agent_tool_calls_total{application="mail-agent",outcome="error",tool="other"} 1.0
mailagent_agent_tool_calls_total{application="mail-agent",outcome="success",tool="search_emails"} 1.0
```

(`tool_calls` also has a 0-valued series per outcome for `get_email`, `get_thread`, `find_unanswered` and
`get_day_digest`.)

### 14.4 Telegram metrics

| Micrometer name | Type | Tags | Exported as |
|---|---|---|---|
| `mailagent.telegram.updates` | Counter | `result=handled\|ignored\|rejected_allowlist\|error` | `mailagent_telegram_updates_total` |

`MailAgentBot.handle` returns the result and `consume` records it exactly once per update: commands, questions,
the "text only" reply and button presses that ran → `handled`; a button press uses `CallbackHandler`'s own result
(a presser outside the allowlist → `rejected_allowlist`, an expired or not-offered button → `ignored`, a failure
showing the email or sending the attachment → `error`); an update without a message, or a group, forwarded or
not-self-written message from an allowlisted chat → `ignored`; a chat outside the allowlist → `rejected_allowlist`;
an exception escaping the handler or an agent reply with status `FAILED` → `error`. The series exist only when the
bot is enabled; tests disable it, so the exported name follows the Prometheus counter convention and is covered by
unit tests, not by a scrape.

### 14.5 Scraping

Prometheus is not part of this repository; the homelab's Prometheus scrapes the app with a job like this:

```yaml
scrape_configs:
  - job_name: mail-agent
    metrics_path: /actuator/prometheus
    scrape_interval: 30s
    static_configs:
      - targets: ["mail-agent:8080"]
```

- **Network.** `compose.yaml` defines no `default` network: the app is attached to `db` (`internal: true`, only
  Postgres) and `egress`, and publishes nothing. `mail-agent:8080` therefore resolves only from a container attached
  to the project's `egress` network (`mail-agent_egress`). The homelab's Prometheus joins it as an external network
  **from the homelab side** (its own compose file declares `mail-agent_egress` with `external: true`); this
  repository changes neither networks nor ports.
- **Keep it unpublished.** Port 8080 serves only `/actuator/health` and `/actuator/prometheus`, and the latter
  exposes cost and usage figures, so it is never published to the host or the internet.
- **Interval.** 15-60 s is fine; the remaining-budget gauge runs two indexed `SUM`s per scrape.

### 14.6 Dashboard

`docs/grafana/mail-agent.json` is an import-ready Grafana dashboard (uid `mail-agent`, title "Mail Agent",
refresh 1 min, default range 24 h). It declares no `__inputs` and every panel uses the datasource
`{"type": "prometheus", "uid": "prometheus"}`, so it imports without prompts when the Prometheus datasource has
that uid (otherwise edit the uid in the file before importing). Every query filters on `application="mail-agent"`;
the `account` variable (multi, with All) comes from `label_values(mailagent_sync_last_success_seconds, account)`.

- **Sync:** last successful sync per account (`time() - mailagent_sync_last_success_seconds`; green under 30 min,
  twice the sync interval, yellow under 2 h, red above, and red for an account that never succeeded since it
  exports 0), messages fetched per hour, errors by reason, sync duration p95 from the histogram, reconciliation
  deletions per day.
- **Agent:** queries per day by outcome; cost over the selected range next to the remaining budget for today (a
  window aligned to local midnight is not expressible in PromQL, so the remaining-budget gauge, computed by the app
  with the budget's own day boundary, is the exact figure); tokens by direction; API latency p50/p95; average
  iterations per query (`_sum / _count`); tool calls by tool and outcome.
- **Telegram:** updates by result (empty while the bot is disabled: the series only exist when it runs).
- **JVM:** heap used vs max (`jvm_memory_used_bytes` / `jvm_memory_max_bytes`, `area="heap"`) and GC pause time and
  count (`jvm_gc_pause_seconds_sum` / `_count`).

Counters reset when the app restarts, so every counter panel uses `increase` or `rate`. The metric tables above
are the single source of exported names: `GrafanaDashboardTest` fails if a dashboard query uses a `mailagent_*`
name that is not in them.
