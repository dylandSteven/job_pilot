# JobPilot

Personal job application assistant for internships and jobs in Toulouse. Cheap code does the bulk
work, LLMs only where quality matters, and every submission is approved by a human.

**Status: Module 1 (stages 1-2): ingest + rule filter. No AI tokens spent.**

```
Gmail alerts ──► parsers (Indeed / Hellowork / Jooble) ──► dedup ──► rules.yaml filter ──► PostgreSQL ──► GET /api/offers
```

## Run it

Requirements: Java 21, Maven 3.9+, Docker.

```bash
docker compose up -d                 # PostgreSQL 17 on localhost:5432
mvn test                             # unit tests + end-to-end test on H2
mvn spring-boot:run                  # API on http://localhost:8080
```

With Gmail disabled (the default) the app starts and the API works, but ingestion has no mail source.

## Gmail setup (one time, about 10 minutes)

1. [Google Cloud Console](https://console.cloud.google.com/) → new project `jobpilot`.
2. *APIs & Services → Library* → enable **Gmail API**.
3. *OAuth consent screen* → External, Testing mode, add your own Gmail address as a test user.
4. *Credentials → Create credentials → OAuth client ID → Desktop app*. Download the JSON to
   `~/.jobpilot/credentials.json`. **Never commit it** (it is in `.gitignore`).
5. Run with Gmail on:
   ```bash
   mvn spring-boot:run -Dspring-boot.run.arguments="--jobpilot.gmail.enabled=true"
   ```
6. `curl -X POST localhost:8080/api/ingest/run`. The first time, a browser opens for consent.
   The refresh token is stored in `~/.jobpilot/tokens`.

Only the **read-only** scope (`gmail.readonly`) is requested. JobPilot cannot send, delete or modify mail.

Tip: make a Gmail filter that labels alerts `job-alerts`, then set
`jobpilot.gmail.query: "label:job-alerts newer_than:3d"`.

## API

| Method | Path | What |
| --- | --- | --- |
| `POST` | `/api/ingest/run` | Fetch new alert emails, parse, filter, store. Returns an `IngestionReport`. |
| `GET` | `/api/offers?days=1` | Today's candidates (offers that passed the filter). |
| `GET` | `/api/offers?days=7&passedOnly=false` | Everything, with the rejection reasons. Useful to tune the rules. |

Daily run: set `jobpilot.ingest.scheduled: true` (cron `0 0 8 * * *`, Europe/Paris).

## Tuning the filter

Edit `config/rules.yaml`. Matching is case- and accent-insensitive and works on whole words
("java" does not match "javascript"). The filter **rejects only on positive evidence**: an
unknown contract type or location passes, so the stage-3 scorer can decide later.
`RuleFilterTest` runs against the real file, so it tells you when a rule change rejects
something it shouldn't.

## When a parser finds nothing

Job boards change their email templates. The `IngestionReport.unparsedEmails` count and a WARN
log line tell you when it happens. To fix it:

1. Set `jobpilot.gmail.dump-dir: email-dumps` and run ingestion. Raw HTML lands in `email-dumps/`
   (git-ignored).
2. Copy one email into `src/test/resources/emails/`, add a case to `AlertParserTest`.
3. Adjust the `JOB_LINK` / `JOB_ID` patterns in the board's parser until the test passes.

The current fixtures are **synthetic** (modeled on the boards' layouts). Replacing them with real
dumps should be the first thing done after connecting Gmail.

## Layout

```
config/rules.yaml                 stage-2 rules (edit freely)
src/main/java/com/dyland/jobpilot
  ingest/                         MailSource, IngestionService, dedup, URL cleaning, scheduler
  ingest/gmail/                   Gmail API mail source (read-only OAuth)
  ingest/parser/                  one parser per job board, shared "link card" strategy
  filter/                         RuleFilter, rules.yaml loader, text normalisation
  offer/                          Offer entity + repository, contract detection
  llm/                            LlmRouter interface (local → Haiku → Sonnet), implemented in week 2
  web/                            REST API
src/main/resources/db/migration   Flyway SQL
```

## Next

- **France Travail "Offres d'emploi" API** as a second `MailSource`-like ingester (needs an app on
  francetravail.io for client credentials).
- **Week 2:** `LlmRouter` implementation (Ollama first, Haiku fallback), `verdict` table, strict JSON
  schema, Angular dashboard.

## Guardrails

- No credentials in code or prompts. OAuth secrets and tokens live in `~/.jobpilot/`.
- No LinkedIn scraping. LinkedIn is used only through its job-alert emails.
- Human approval before any submission or email (modules 4-5).
- Never invent experience: profile facts will come only from `profile.yaml`.
