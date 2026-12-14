# Mail Agent

[![CI](https://github.com/perecollet/mail_agent/actions/workflows/ci.yml/badge.svg)](https://github.com/perecollet/mail_agent/actions/workflows/ci.yml)

A personal email agent for a homelab: it indexes several IMAP accounts into
PostgreSQL and answers natural-language questions over Telegram, using Claude
with tools that **only query the database**. It never sends, moves, flags or
deletes email.

All five phases are implemented and deployed with Docker Compose: see
[project status](#project-status).

## What it does

Example questions it answers:

- *"Did anyone reply to the email I sent on Monday about the ACME job offer?"*
- *"Find my electricity bill from August"* → answers and offers the PDF for download
- *"What important emails did I get today?"* / *"Summarize my day"*
- *"Who hasn't replied to me this week?"*

It replies in whatever language you write in (Spanish, Catalan or English).

## Architecture

```mermaid
flowchart LR
    subgraph accounts["IMAP accounts"]
        G[Gmail]
        I[iCloud]
        M[Movistar]
    end

    subgraph homelab["Homelab · Docker Compose"]
        S["Synchronizer<br/>every 15 min · no AI"]
        DB[("PostgreSQL<br/>full-text + trigrams")]
        A["Agent<br/>tool-use loop"]
        T["Telegram bot<br/>long polling"]
    end

    C["Claude API<br/>Haiku"]
    U((User))

    G & I & M -- "read-only IMAP<br/>(EXAMINE, BODY.PEEK)" --> S
    S --> DB
    A -- "5 read-only<br/>tools" --> DB
    A <--> C
    T <--> A
    U <--> T
    T -. "attachments on demand<br/>(bypassing Claude)" .-> S
```

Three components in a single Spring Boot service:

1. **Synchronizer** — reads the INBOX and Sent folders of each account in
   read-only mode and stores them in Postgres incrementally (UID/UIDVALIDITY)
   and idempotently. It cleans up HTML, strips quoted replies and signatures,
   extracts text from PDF attachments and reconciles deletions once a day.
2. **Agent** — a hand-written tool-use loop on top of Anthropic's official
   Java SDK, with an iteration cap, a daily budget, and token and cost
   tracking per request.
3. **Telegram bot** — the user interface, with a chat ID allowlist, persisted
   conversation history, buttons to view emails and download attachments, and
   commands: `/reset` (new conversation), `/coste` (API spend today and this
   month), `/estado` (last sync per folder and errors) and `/help`.

### Agent tools

| Tool | Purpose |
|---|---|
| `search_emails` | Search by sender, recipient, subject, full text, dates, direction, unread status and attachments |
| `get_email` | Full email (without quotes or signature) plus its attachment list |
| `get_thread` | Thread rebuilt from `Message-ID` / `In-Reply-To` / `References`, even across accounts |
| `find_unanswered` | Sent emails that nobody has replied to yet |
| `get_day_digest` | Material to summarize a day: totals, important emails, and the rest grouped by sender |

The definitions (JSON Schema) live in
[`src/main/resources/agent/tools`](src/main/resources/agent/tools).

## Security

Anyone can write an email, so the design assumes that **any email may contain
a prompt injection** and limits what an attacker could achieve:

- **Read-only end to end.** IMAP folders are opened `READ_ONLY` and bodies are
  fetched with `BODY.PEEK`. The agent has no tool that writes anything: it
  queries Postgres, never IMAP directly.
- **Protected senders.** Emails from excluded domains (banks, healthcare…) are
  indexed, but their content is **never sent to Claude**: the model only sees
  an ID and a date, and the user opens them with a button that reads straight
  from the database.
- **No exfiltration channel.** Replies are sent as plain text with link
  previews disabled, so a URL produced by an injection cannot leak data to a
  third party.
- **Validated references.** The model can only offer emails or attachments
  that a tool returned within that same request.
- **Not exposed to the internet.** The bot uses long polling (no open ports)
  and only answers allowlisted chat IDs; any other access goes through
  WireGuard.
- **Cost limits.** A maximum number of iterations per question and a daily
  budget in dollars; every run is audited along with its tool calls.

## Running it

Everything runs with Docker Compose: the app and its own PostgreSQL 17, with
**no ports published** (the bot uses long polling).

```bash
cp .env.example .env && chmod 600 .env   # then fill in the values below
docker compose up -d --build
docker compose logs -f mail-agent        # the first sync starts 10 s after boot
```

The minimum to fill in `.env`: `POSTGRES_PASSWORD`, one
`MAILAGENT_ACCOUNTS_<n>_*` block per IMAP account (with an app-specific
password), `ANTHROPIC_API_KEY`, `TELEGRAM_BOT_TOKEN` (a dedicated bot from
@BotFather) and `MAILAGENT_TELEGRAM_ALLOWED_CHAT_IDS`. Everything else has a
default in `application.yaml` and is documented in
[`.env.example`](.env.example).

The image is multi-stage and runs as a non-root user; Postgres sits on an
internal network that only the app can reach, and only receives the database
variables from `.env`. The index lives in the `pgdata` volume
(`docker compose down -v` deletes it). Details in
[`docs/design.md` §13](docs/design.md#13-deployment-phase-5).

For development, see [`CLAUDE.md`](CLAUDE.md): `./mvnw verify` runs all
tests (Docker required) and `./mvnw spring-boot:run` runs the app against a
local database.

## Observability

The app exports Prometheus metrics at `/actuator/prometheus` (port 8080, never
published), every series tagged `application="mail-agent"`:

- **Sync:** cycle duration per account (histogram), messages fetched, errors by
  reason, last successful sync, emails removed by reconciliation.
- **Agent:** questions by outcome, tokens by direction, cost in USD, iterations
  per question, tool calls by tool and outcome, Claude API latency (histogram)
  and today's remaining budget.
- **Telegram:** updates by result.
- **JVM** and process metrics from Micrometer.

No metric carries email content, addresses, chat ids or message text, so
protected senders cannot be inferred. Exact names, tags and privacy rules are in
[`docs/design.md` §14](docs/design.md#14-observability).

Prometheus and Grafana live in the homelab, not in this repo. A scrape job:

```yaml
scrape_configs:
  - job_name: mail-agent
    metrics_path: /actuator/prometheus
    scrape_interval: 30s
    static_configs:
      - targets: ["mail-agent:8080"]
```

`mail-agent:8080` only resolves on the Compose project's `egress` network
(`mail-agent_egress`): the app is attached only to `db` (internal, Postgres
only) and `egress`, and publishes no ports. Attach Prometheus to
`mail-agent_egress` as an external network from the homelab's own Compose file;
this repo does not change networks or ports. Keep the endpoint unpublished: it
exposes cost and usage figures.

**Dashboard.** Import [`docs/grafana/mail-agent.json`](docs/grafana/mail-agent.json)
in Grafana (Dashboards → New → Import). It expects a Prometheus datasource with
uid `prometheus` (edit the uid in the file if yours differs) and has rows for
sync, agent, Telegram and the JVM, with an `account` filter.

<!-- TODO: add the screenshot once the dashboard has run against real data.
![Grafana dashboard](docs/images/grafana-dashboard.png) -->

## Testing

```bash
./mvnw test     # unit tests, including the ArchUnit rules
./mvnw verify   # + integration tests (Docker required)
```

- **Unit tests** cover the domain without Spring (normalization, reply
  stripping, privacy and importance policies, cost calculation, citation
  validation) and the agent loop against a mocked `LlmClient`: the real Claude
  API is never called.
- **Integration tests** run the real SQL against PostgreSQL 17 with
  Testcontainers and the IMAP adapter against GreenMail, and check that the
  server is left untouched (no `\Seen` flag set, nothing deleted).
- **ArchUnit** enforces the hexagonal boundaries and that only the IMAP adapter
  may touch Jakarta Mail, and only read-only.
- **CI** runs `./mvnw verify` on every pull request with GitHub Actions.

## Project status

| Phase | Scope | Status |
|---|---|---|
| 1 · Design | Schema, sync algorithm, tool definitions, security model | ✅ |
| 2 · Synchronizer | Incremental read-only IMAP sync, flags refresh, daily reconciliation, HTML/PDF text extraction | ✅ |
| 3 · Agent | Mail queries, five tools, tool-use loop with iteration cap and daily budget, JPA audit of runs and tool calls, protected senders | ✅ |
| 4 · Telegram | Bot with allowlist, commands, buttons to view emails and download attachments | ✅ |
| 5 · Deployment | Dockerfile, Docker Compose with an internal database network, CI | ✅ |

Known limitations:

- Only INBOX and the Sent folder are indexed (configurable per account).
- A reply without `In-Reply-To` / `References` headers is not linked to its
  thread, so that email stays "unanswered".
- Built for personal use: only allowlisted chats are answered, and questions
  are processed one at a time.

## Tech stack

| | |
|---|---|
| Language & framework | Java 25 · Spring Boot 4.1 |
| Persistence | PostgreSQL 17 (`unaccent`, `pg_trgm`, tsvector) · Flyway · `JdbcClient` |
| Email | Eclipse Angus Mail (Jakarta Mail) · Jsoup · Apache PDFBox |
| AI | Anthropic Java SDK · Claude Haiku 4.5 (configurable) |
| Interface | TelegramBots (long polling) |
| Testing | JUnit 5 · Mockito · AssertJ · Testcontainers · GreenMail · ArchUnit |
| Deployment | Docker · Docker Compose |
| Observability | Spring Boot Actuator · Micrometer · Prometheus · Grafana |

## Design

Lightweight hexagonal architecture in a single Maven module with four bounded
contexts:

```
dev.perecollet.mailagent
├── mail/       queries over the indexed mailbox (what the tools use)
├── sync/       IMAP → Postgres ingestion
├── agent/      tool-use loop, conversations and cost tracking
└── telegram/   user interface
```

Each context separates `domain` (framework-free), `application` (use cases and
ports) and `adapter`. Dependency rules are enforced with ArchUnit.

Design decisions, the database schema and how each component works are
explained in [`docs/design.md`](docs/design.md).

## License

[MIT](LICENSE)
