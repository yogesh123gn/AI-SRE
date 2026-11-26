# AI Incident Copilot

Turns each Prometheus alert into 2–3 verified root-cause hypotheses with a suggested mitigation, using Loki logs, Prometheus metrics, recent deploys and runbooks. Design: `AI Incident Copilot — Build Guide (Architecture, HLD, LLD).docx`. Fault catalog: [docs/fault-catalog.md](docs/fault-catalog.md).

Status: **M0 (fault catalog) and M1 (demo environment)** are in place. The copilot itself starts at M2.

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
