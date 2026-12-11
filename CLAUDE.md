# JobPilot: notes for Claude Code

- Java 21, Spring Boot 3.5, Maven, PostgreSQL via `docker compose`, Flyway migrations (never edit an
  applied migration; add `V<n>__*.sql`). JPA runs with `ddl-auto: validate`.
- Run `mvn test` before saying something works. Tests use H2 in PostgreSQL mode (`test` profile).
- Pipeline stages and costs are in the project doc: stages 1-2 must never call an LLM.
  LLM access goes only through `llm.LlmRouter`, which picks the cheapest tier that can do the job.
- Parsers: one class per board extending `LinkCardAlertParser`. Every parser change needs a fixture
  in `src/test/resources/emails/` and a case in `AlertParserTest`.
- Filter rules live in `config/rules.yaml`, not in code. Reject only on positive evidence.
- Guardrails: Gmail scope stays read-only; no credentials in code, prompts or the repo; no LinkedIn
  scraping; never submit an application or send an email without the user's explicit approval;
  never invent profile facts (they come only from `profile.yaml`).
