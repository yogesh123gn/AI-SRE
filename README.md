# AI Incident Copilot

Turns each Prometheus alert into 2–3 verified root-cause hypotheses with a suggested mitigation, using Loki logs, Prometheus metrics, recent deploys and runbooks. Design: `AI Incident Copilot — Build Guide (Architecture, HLD, LLD).docx`. Fault catalog: [docs/fault-catalog.md](docs/fault-catalog.md).

Status: **M0–M2 done**: fault catalog, demo environment, and copilot alert intake (webhook → Kafka → idempotent incidents in Postgres, change events). Diagnosis (runbooks, LLM) arrives in M3–M4.

## Low-RAM setup (7 GB machines)

- OpenAI is the default LLM; Ollama is optional (`--profile ollama`, added in M2).
- One shared Postgres (pgvector image) for every database; small JVM heaps; Grafana optional.
- Recommended: cap Docker Desktop's VM in `%UserProfile%\.wslconfig`, then run `wsl --shutdown` and restart Docker Desktop:

  ```ini
  [wsl2]
  memory=4GB
  swap=4GB
  ```

## Run the demo environment (M1)

```bash
mvn -q package -DskipTests                       # builds demo/*/target/app.jar
cd deploy
docker compose --profile demo up -d --build      # services, Toxiproxy, Prometheus, Alertmanager, Loki, loadgen
docker compose --profile grafana up -d           # optional: Grafana on :3000
```

| UI | URL |
|---|---|
| Prometheus alerts | http://localhost:9090/alerts |
| Alertmanager | http://localhost:9093 |
| Grafana (optional) | http://localhost:3000 → Dashboards → Demo services |
| Loki (API) | http://localhost:3100/loki/api/v1/labels |

## Run the copilot (M2)

```bash
cd deploy && docker compose --profile copilot-infra up -d && cd ..   # Kafka (native image, ~150 MB)
mvn -q -pl copilot package -DskipTests
java -Xmx384m -XX:+UseSerialGC -jar copilot/target/copilot.jar      # on the host, port 8080
```

Config lives in `copilot/src/main/resources/copilot.yml`; override it with `./copilot.yml` or `COPILOT_CONFIG=/path/copilot.yml`. Secrets come from env vars (`WEBHOOK_SECRET`, later `OPENAI_API_KEY`).

| Endpoint | Purpose |
|---|---|
| `POST /api/alerts/alertmanager` | Alertmanager webhook (`Authorization: Bearer $WEBHOOK_SECRET`) |
| `POST /api/changes` | Record a deploy/config change (`deploy.sh` calls it) |
| `GET /api/incidents[?status=OPEN]`, `GET /api/incidents/{id}` | Incidents; detail shows alert deliveries and recent changes on the service and its dependencies |

Tests (`mvn -pl copilot test`) start Postgres and Kafka with Testcontainers and cover the duplicate/replay/race/bad-payload rows of the failure table.

## Inject faults (Git Bash, from `deploy/`)

```bash
scripts/fault-db-down.sh payments                # HighErrorRate on payments + orders
scripts/fault-slow-downstream.sh                 # orders -> payments latency
scripts/fault-pool-exhaustion.sh                 # tiny Hikari pool + slow DB on payments
scripts/deploy.sh payments-service v2-npe DEMO_FAULT_MODE=npe
scripts/deploy.sh orders-service v2-badconfig PAYMENTS_URL=http://payments-service:9999
scripts/reset.sh                                 # undo everything
```

Alertmanager forwards alerts to `http://host.docker.internal:8080/api/alerts/alertmanager` (the copilot, run on the host from M2). Until then those deliveries fail and are retried, which is expected. The shared webhook secret is in `deploy/alertmanager/webhook-secret` (dev default `change-me`; change it for any real install).
