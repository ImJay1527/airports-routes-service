# AISafe Flight Management System: C4 model of the Airports & Routes service

**Component**: `airports-routes-service`
**Course**: Sistemas Distribuídos (LETI-SIDIS 2026/27), ISEP, group 8
**Author**: Afonso Sobreiro (1241013)
**State**: Assignment 3

**Contents:** [Level 1: Context](#level-1-system-context) | [Level 2: Containers](#level-2-containers) |
[Level 3: Components](#level-3-components-inside-an-instance) | [Deployment](#deployment-view-kubernetes-k3s) |
[Dynamic views](#dynamic-views)

The views follow the C4 model (Simon Brown), with dynamic scenarios as the "+1" of Kruchten's 4+1 view model. Mermaid
sources of the sequence diagrams are also kept in [`diagrams/`](diagrams).

---

## Level 1: System context

```mermaid
flowchart TB
    classDef person fill:#08427b,stroke:#052e56,color:#fff;
    classDef system fill:#1168bd,stroke:#0b4884,color:#fff;
    classDef ext fill:#6b7280,stroke:#374151,color:#fff;

    planner["Flight planner<br/>[Person, role FLIGHT_PLANNER]<br/>Schedules flights, reads airports and routes"]:::person
    admin["Administrator<br/>[Person, role ADMIN]<br/>Maintains airports, runways, certifications and routes"]:::person
    auditor["Auditor<br/>[Person, role AUDITOR]<br/>Reads everything, changes nothing"]:::person
    ops["Operator<br/>[Person]<br/>Watches dashboards and alerts, reprocesses dead letters"]:::person

    aisafe["AISafe Flight Management System<br/>[Software system]<br/>Flights, fleet and maintenance, airports and routes"]:::system
    keycloak["Keycloak<br/>[Identity provider, realm aisafe]<br/>Issues the tokens of users and services"]:::ext
    obs["Observability stack<br/>[Prometheus, Loki, Jaeger, Grafana]"]:::ext

    planner -->|"HTTPS, Keycloak token"| aisafe
    admin -->|"HTTPS, Keycloak token"| aisafe
    auditor -->|"HTTPS, Keycloak token"| aisafe
    planner & admin & auditor -->|"log in"| keycloak
    aisafe -->|"keys (JWKS), Client Credentials"| keycloak
    aisafe -->|"metrics, JSON logs, traces"| obs
    ops --> obs
```

---

## Level 2: Containers

Three services, each the owner of its data, talking over HTTPS (synchronous queries) and RabbitMQ (domain events and
the SFO Saga). Every replica of a service is the same container image.

```mermaid
flowchart TB
    classDef person fill:#08427b,stroke:#052e56,color:#fff;
    classDef container fill:#438dd5,stroke:#2e6295,color:#fff;
    classDef mine fill:#1d4ed8,stroke:#1e3a8a,color:#fff;
    classDef db fill:#2e6295,stroke:#11365c,color:#fff;
    classDef infra fill:#6b7280,stroke:#374151,color:#fff;

    users["Users<br/>[Person]"]:::person

    subgraph AR["airports-routes-service (this component)"]
        ar1["replica 1<br/>[Spring Boot 3, Java 21]"]:::mine
        ar2["replica 2<br/>[Spring Boot 3, Java 21]"]:::mine
        ardb[("airports-db<br/>[PostgreSQL 16]<br/>airports, routes, slots, outbox")]:::db
        ar1 <-->|"peer forwarding on a local miss<br/>HTTPS + mTLS, service token"| ar2
        ar1 --- ardb
        ar2 --- ardb
    end

    subgraph FO["flight-operations-service"]
        fo["replicas<br/>SFO orchestrator, CQRS"]:::container
    end
    subgraph AM["aircraft-maintenance-service"]
        am["replicas<br/>SFO step T3"]:::container
    end

    rabbit["RabbitMQ<br/>[AMQPS, TLS 1.3]<br/>exchange aisafe.events, DLX aisafe.dlx"]:::infra
    keycloak["Keycloak<br/>realm aisafe"]:::infra
    obs["Prometheus, Loki, Jaeger, Grafana"]:::infra

    users -->|"HTTPS /api/**, user token"| ar1
    users -->|"HTTPS /api/**"| fo
    fo -->|"GET /internal/routes/{id}, /internal/airports/{iata}<br/>HTTPS + mTLS (CN=flightops), service token<br/>timeout 800 ms, retry 4, CB 55% / 18"| ar1
    fo -->|"saga.sfo.t2.command / compensate"| rabbit
    rabbit -->|"saga.sfo.t2.commands (shared queue)"| AR
    AR -->|"saga.sfo.t2.reply, airport.*, route.* (outbox)"| rabbit
    rabbit -->|"airports.events.&lt;instance&gt;"| AR
    AR -->|"JWKS, Client Credentials"| keycloak
    AR -.->|"/actuator/prometheus, stdout JSON, OTLP"| obs
    fo <--> rabbit
    am <--> rabbit
```

| Container | Technology | Responsibility |
|---|---|---|
| airports-routes-service replica | Spring Boot 3.3, Java 21 | REST API, `/internal/**` for the other services, SFO step T2, replica events |
| airports-db | PostgreSQL 16 (H2 in development) | one database shared by the replicas in Kubernetes; one per replica with docker compose |
| RabbitMQ | AMQPS on 5671 | domain events, saga commands and replies, dead-letter queues |
| Keycloak | realm `aisafe` | tokens of users and services (RS256), roles `ADMIN`, `FLIGHT_PLANNER`, `MAINTENANCE_ENGINEER`, `AUDITOR`, `SERVICE` |

---

## Level 3: Components inside an instance

```mermaid
flowchart TB
    classDef filter fill:#d97706,stroke:#92400e,color:#fff;
    classDef ctrl fill:#1168bd,stroke:#0b4884,color:#fff;
    classDef svc fill:#2563eb,stroke:#1d4ed8,color:#fff;
    classDef msg fill:#7c3aed,stroke:#5b21b6,color:#fff;
    classDef repo fill:#475569,stroke:#1e293b,color:#fff;

    subgraph Instance["airports-routes-service instance"]
        subgraph Chain["HTTP filter chain"]
            direction LR
            fTrace["RequestTracingFilter<br/>X-Request-Id, MDC"]:::filter
            fMtls["InternalMtlsFilter<br/>/internal/** needs CN flightops or airports"]:::filter
            fAuth["Keycloak resource server<br/>(AuthTokenFilter without oauth2)"]:::filter
            fAudit["AuditLogFilter"]:::filter
            fTrace --> fMtls --> fAuth --> fAudit
        end

        subgraph Api["REST"]
            cAirport["AirportController<br/>/api/airports/**"]:::ctrl
            cRoute["FlightRouteController<br/>/api/flight-routes/**"]:::ctrl
            cInternal["InternalAirportsRoutesController<br/>/internal/** (role SERVICE)"]:::ctrl
            cDlq["DeadLetterController<br/>/api/admin/dlq/{queue}"]:::ctrl
        end

        subgraph Cqrs["CQRS"]
            cmd["Airport / FlightRoute CommandHandlers"]:::svc
            qry["Airport / FlightRoute QueryServices"]:::svc
        end

        subgraph Saga["SFO step T2"]
            t2l["SfoSagaT2Listener<br/>saga.sfo.t2.commands"]:::msg
            t2s["SfoSagaT2Service<br/>route, airports, rule R2, idempotency"]:::svc
            slots["DepartureSlotService<br/>row lock per airport"]:::svc
        end

        subgraph Messaging["Messaging"]
            outbox["OutboxService + OutboxDispatcher<br/>FOR UPDATE SKIP LOCKED, publisher confirms"]:::msg
            replica["ReplicaEventListener<br/>airports.events.&lt;instance&gt;"]:::msg
            dlq["DeadLetterService<br/>inspect, reprocess (x-death)"]:::msg
        end

        peer["HttpPeerClient<br/>Resilience4j retry + circuit breaker per peer, 800 ms"]:::svc
        tokens["ServiceTokenSource<br/>Client Credentials, cached token"]:::svc

        repos[("Repositories (JPA)<br/>Airport, FlightRoute, DepartureSlotReservation,<br/>ProcessedSagaCommand, OutboxEvent")]:::repo
    end

    Chain --> Api
    cAirport & cRoute --> cmd & qry
    cInternal --> qry
    cInternal -->|"local miss"| peer
    peer --> tokens
    cDlq --> dlq
    cmd --> outbox
    t2l --> t2s --> slots
    t2s -->|"reply in the same transaction"| outbox
    cmd & qry & t2s & slots & outbox & replica --> repos
```

---

## Deployment view: Kubernetes (k3s)

All of it in the namespace `aisafe`, deployed by `k8s/deploy.sh` of flight-operations-service with the manifests of
this repository.

```mermaid
flowchart TB
    classDef pod fill:#0284c7,stroke:#0369a1,color:#fff;
    classDef db fill:#16a34a,stroke:#15803d,color:#fff;
    classDef cfg fill:#ea580c,stroke:#c2410c,color:#fff;
    classDef infra fill:#6b7280,stroke:#374151,color:#fff;

    subgraph NS["namespace aisafe"]
        svc["Service airports-routes-service<br/>:8082 HTTPS"]
        subgraph Dep["Deployment airports-routes-service (2 replicas)"]
            p1["pod 1<br/>non-root (uid 10001)<br/>startup, readiness, liveness probes"]:::pod
            p2["pod 2"]:::pod
        end
        db[("StatefulSet airports-db<br/>PostgreSQL 16, volume")]:::db
        cm["ConfigMap airports-routes-config<br/>profiles postgres,tls,amqps,oauth2,json-logs"]:::cfg
        sec["Secrets airports-routes-secrets,<br/>airports-tls-certs (airports.p12, truststore.p12)"]:::cfg
        rabbit["rabbitmq (AMQPS)"]:::infra
        kc["keycloak"]:::infra
        prom["prometheus"]:::infra
        loki["loki + promtail (DaemonSet)"]:::infra
        jaeger["jaeger"]:::infra
        graf["grafana"]:::infra
        fo["flight-operations-service pods"]:::infra
    end

    fo -->|"HTTPS + mTLS"| svc
    svc --> p1 & p2
    p1 & p2 --> db
    p1 & p2 --> rabbit
    p1 & p2 --> kc
    cm & sec -.-> p1 & p2
    prom -->|"scrape /actuator/prometheus"| p1 & p2
    loki -->|"pod logs"| p1 & p2
    p1 & p2 -->|"OTLP traces"| jaeger
    graf --> prom & loki & jaeger
```

- The pod name is the instance name: it names the pod's event queue (`airports.events.<pod>`, which expires 10 minutes
  after the pod is gone) and tags its metrics and logs.
- With one shared database every replica seeds the whole catalog (`SEED_ALL_PARTITIONS`), and the outbox dispatchers
  of the replicas take different rows (`FOR UPDATE SKIP LOCKED`).
- Development: `docker compose` (one PostgreSQL per replica) or `scripts/run-local.sh` (H2).

---

## Dynamic views

### 1. Query with a local miss: peer forwarding with resilience

```mermaid
sequenceDiagram
    autonumber
    participant FO as flight-operations-service
    participant AR1 as airports replica 1
    participant AR2 as airports replica 2

    FO->>AR1: GET /internal/airports/FAO<br/>mTLS (CN=flightops), service token
    Note over AR1: InternalMtlsFilter checks the certificate,<br/>the token must have role SERVICE
    AR1->>AR1: local lookup: miss
    AR1->>AR2: GET /internal/airports/FAO<br/>mTLS (CN=airports), X-Forwarded-From: replica 1
    alt replica 2 answers within 800 ms
        AR2-->>AR1: 200 AirportInfo
        AR1-->>FO: 200 AirportInfo (X-Data-Source: peer)
    else timeout or 5xx
        Note over AR1: retry once (backoff with jitter),<br/>the peer's circuit breaker counts the failure,<br/>when open, the peer is skipped at once
        AR1-->>FO: 404 (no peer had it)
    end
```

A request that already carries `X-Forwarded-From` is never forwarded again, so forwarding cannot loop.

### 2. SFO Saga, step T2 and its compensation

The orchestrator (Flight Operations) sends commands through RabbitMQ; any replica can take a command from the shared
queue.

```mermaid
sequenceDiagram
    autonumber
    participant O as SFO orchestrator (Flight Operations)
    participant MQ as RabbitMQ
    participant AR as airports replica
    participant DB as airports-db

    O->>MQ: ReserveSlot (saga.sfo.t2.command), sagaId, eventId
    MQ->>AR: saga.sfo.t2.commands
    AR->>DB: already processed this eventId? (idempotency)
    alt new command
        AR->>DB: route active, airports open, rule R2,<br/>lock the airport row, reserve the slot
        AR->>DB: same transaction: idempotency record + reply in the outbox
        AR-->>MQ: reply RESERVED or REJECTED (saga.sfo.t2.reply)
    else duplicate
        AR-->>MQ: the same reply again
    end
    MQ-->>O: T2 reply

    opt a later step fails, or the flight is cancelled (also by GAUM)
        O->>MQ: ReleaseSlot (saga.sfo.t2.compensate)
        MQ->>AR: saga.sfo.t2.commands
        AR->>DB: free the slot, record the compensation
        AR-->>MQ: reply RELEASED
        Note over AR: a ReserveSlot of this saga that arrives after its<br/>compensation is REJECTED ("Saga already compensated")
    end
```

A command that keeps failing goes to `saga.sfo.t2.dlq` after 3 attempts (see
[`dlq-reprocessing.md`](dlq-reprocessing.md)).

### 3. GAUM Saga (choreography, design)

Aircraft & Maintenance publishes `aircraft.grounded`, Flight Operations cancels the aircraft's future flights and
publishes `flight.cancelled`, and the SFO orchestrator releases what each flight reserved (`ReleaseAircraft`, then
`ReleaseSlot` as in view 2). Sequence diagram: [`diagrams/8-gaum-choreography.mmd`](diagrams/8-gaum-choreography.mmd);
design and alternatives: [`gaum-choreographed-saga.md`](gaum-choreographed-saga.md).
