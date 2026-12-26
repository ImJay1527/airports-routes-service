# Airports & Routes Service

AISafe Flight Management System, **Airports & Routes** service (SIDIS 2026/2027, group 8, Assignment 3).
**Student**: Afonso Sobreiro (1241013)

Airports (runways, terminals, aircraft model certifications, operational status) and flight routes, replicated
between instances, and step **T2** of the SFO Saga (route and airport checks, rule R2, departure slot reservation).

---

## 1. What the service does

| Area | Summary | Details |
|---|---|---|
| Domain | Airports, runways, certifications, flight routes and routing strategies (REST, HATEOAS) | [`docs/openapi.json`](docs/openapi.json) |
| Contracts with the other services | `GET /internal/airports/{iata}`, `GET /internal/routes/{id}`, SFO T2 commands and replies | [`docs/service-contracts.md`](docs/service-contracts.md) |
| Replication (A1/A2) | Several instances; a local miss is forwarded to the peers (unicast, `X-Forwarded-From` stops loops); CQRS with a transactional outbox and domain events on RabbitMQ | [`docs/architecture.md`](docs/architecture.md) |
| SFO Saga step T2 (A3 WP1) | `ReserveSlot` / `ReleaseSlot` on the queue `saga.sfo.t2.commands` shared by the replicas; idempotent per `eventId`; a command after its compensation is rejected; replies through the outbox | [`docs/service-contracts.md`](docs/service-contracts.md) |
| GAUM Saga (A3 WP1) | Choreographed design (Aircraft & Maintenance grounds, Flight Operations cancels, the SFO orchestrator releases) | [`docs/gaum-choreographed-saga.md`](docs/gaum-choreographed-saga.md) |
| Central observability (A3 WP2) | Prometheus (3 alerts), Loki + Promtail, Jaeger, Grafana dashboard for the whole system; JSON logs with `traceId` and `sagaId` | [`k8s/observability/README.md`](k8s/observability/README.md) |
| Resilience (A3 WP3) | Resilience4j circuit breaker and retry per peer, timeouts, DLQ inspect and reprocess, failure experiments | [`docs/resilience-interactions.md`](docs/resilience-interactions.md), [`docs/dlq-reprocessing.md`](docs/dlq-reprocessing.md), [`docs/failure-experiments.md`](docs/failure-experiments.md) |
| Security (A3 WP4) | Keycloak resource server (realm `aisafe`), Client Credentials for its own calls, mutual TLS on `/internal/**`, TLS 1.3, AMQPS, no secret in the repository | [`docs/architecture.md`](docs/architecture.md#7-security-architecture--rbac-matrix) |
| Delivery (A3 WP5) | Kubernetes (k3s) manifests, GitHub Actions pipeline, Pact provider verification, Backstage `catalog-info.yaml` | [`k8s/`](k8s), [`.github/workflows/ci.yml`](.github/workflows/ci.yml) |

Architecture: [`docs/architecture.md`](docs/architecture.md) and the C4 model in [`docs/C4-Model.md`](docs/C4-Model.md).

---

## 2. Running the service

No secret has a default value. Set them in the environment or in `.env` (ignored by Git): `JWT_SECRET` (the same in
the three services), `SSL_PASSWORD` (keystores in `certs/`), `RABBITMQ_PASSWORD` and `DB_PASSWORD` when used.

```bash
./scripts/generate-dev-certs.sh   # certs/: copies the PKI of flight-operations-service if it exists, else makes one
```

### Kubernetes (k3s), the whole system

The three services are deployed together by `k8s/deploy.sh` of flight-operations-service, which uses
[`k8s/deployment.yaml`](k8s/deployment.yaml) (Deployment with 2 replicas), [`k8s/airports-db.yaml`](k8s/airports-db.yaml)
(the PostgreSQL shared by the replicas), [`k8s/configmap.yaml`](k8s/configmap.yaml) and the observability stack in
[`k8s/observability/`](k8s/observability). Profiles there: `postgres,tls,amqps,oauth2,json-logs`.

### Locally

```bash
./scripts/run-local.sh            # 2 instances (:8082, :8092), in-memory H2
./scripts/run-local.sh -n 3       # 3 instances (:8082, :8092, :8102)
./scripts/run-local.sh --tls      # HTTPS, TLS 1.3, mutual TLS on /internal/**
docker compose up --build         # 2 instances, one PostgreSQL each, RabbitMQ
```

---

## 3. Tests

```bash
./mvnw verify                     # needs Docker (Testcontainers)
```

78 tests, run by the pipeline on every push. Besides the unit and domain tests:

- **Messaging**: real RabbitMQ and PostgreSQL in Testcontainers (outbox, CQRS replication, DLQ reprocessing,
  `FOR UPDATE SKIP LOCKED` between dispatchers, AMQPS with a certificate made by the test).
- **Saga T2**: idempotency, compensation, a command after its compensation, through a real broker.
- **Resilience**: retry and circuit breaker per peer against a peer that fails or is slow.
- **Security**: Keycloak tokens (signature, issuer, audience, expiry, roles), AUDITOR read only, TLS 1.3, mutual TLS
  on a real HTTPS port.
- **Contracts**: Pact provider verification of the Flight Operations consumer contract
  ([`src/test/resources/pacts`](src/test/resources/pacts)); `docs/openapi.json` must match the running API
  (regenerate with `./mvnw test -Dtest=OpenApiContractTest -DupdateOpenApi=true`).
- **Operations**: JSON logs with `traceId` and `sagaId`, Prometheus metrics, readiness probe, tracing.

Postman: [`postman/`](postman) (HTTP and HTTPS environments; over HTTPS the `/internal/**` requests need
`certs/airports.p12` as client certificate).

---

## 4. Pipeline

[`.github/workflows/ci.yml`](.github/workflows/ci.yml): validates the Kubernetes manifests (kubeconform), runs
`./mvnw verify`, builds the image and checks it does not run as root. On `main` it publishes the image to
`ghcr.io/imjay1527/airports-routes-service` (tags: commit SHA and `latest`).
