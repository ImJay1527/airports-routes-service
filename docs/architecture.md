# Airports & Routes Service – Architecture & Distributed Design Document
**Course**: Sistemas Distribuídos (LETI-SIDIS 2026/2027) – ISEP  
**Professor**: Orlando Sousa  
**Student**: Afonso Sobreiro (1241013)  
**Assigned Service**: `airports-routes-service`  
**Transversal Responsibility**: Component Cloning, Active Replication, P2P Unicast Query Forwarding & Zero SPOF  
**State**: Assignment 3. Sections 1 to 9 record the design of Assignments 1 and 2 (with notes where Assignment 3 changed it); [section 10](#10-assignment-3-sagas-observability-resilience-security-and-kubernetes) adds Assignment 3. The current C4 views are in [`C4-Model.md`](C4-Model.md).

**Contents:** [1. Executive Summary](#1-executive-summary--domain-driven-segregation) | [2. Theoretical Foundations](#2-theoretical-foundations-of-distributed-systems) | [3. FURPS+ Quality](#3-architectural-drivers-furps--isoiec-25010-quality-model) | [4. ADRs](#4-key-architectural-decision-records-adrs) | [5. C4+1 Views](#5-c41-architectural-views) | [6. Performance & Latency](#6-performance--latency-model) | [7. Security](#7-security-architecture--rbac-matrix) | [8. Verification](#8-verification--automated-test-coverage) | [9. Assignment 2](#9-assignment-2-cqrs-asynchronous-amqp-broker-rabbitmq--transactional-outbox) | [10. Assignment 3](#10-assignment-3-sagas-observability-resilience-security-and-kubernetes)

---

## 1. Executive Summary & Domain-Driven Segregation

The AISafe air traffic safety and flight scheduling system, originally designed as a monolithic Spring Boot application in PSOFT, has been re-architected and decomposed into three autonomous, domain-aligned microservices (Eric Evans, *Domain-Driven Design*). In Assignment 1 they communicated only through synchronous HTTP/REST; since Assignment 2 domain events, and since Assignment 3 the SFO Saga, go through RabbitMQ:

1. **`airports-routes-service`** (Afonso Sobreiro - 1241013 - This Component):
   Has sole bounded context authority over airport infrastructure, runways, aircraft model certifications for runways, flight route topologies, waypoint/geographic coordinates, and distance/flight time routing strategies.
   - Cluster ports: `8082` (Instance 1), `8092` (Instance 2), `8102` (Instance 3).
2. **`aircraft-maintenance-service`** (André - 1240567):
   Manages aircraft models, physical aircraft fleet status, maintenance templates, checklists, and ongoing maintenance work orders.
   - Cluster ports: `8081` (Instance 1), `8091` (Instance 2), `8101` (Instance 3).
3. **`flight-operations-service`** (José / Jay - 1240624):
   Coordinates commercial flight scheduling, aircraft assignment to routes, flight dispatching and operational dashboards; it is the orchestrator of the SFO Saga. Users logged in on it until Assignment 2; since Assignment 3 Keycloak issues every token.
   - Cluster ports: `8083` (Instance 1), `8093` (Instance 2), `8103` (Instance 3).

### Database-per-Service Pattern
To guarantee spatial and temporal decoupling, the service strictly enforces the **Database-per-Service** pattern. No microservice is permitted to access database tables or connections owned by another microservice. Cross-service references exist exclusively via stable domain business identifiers (`iataCode`, `routeId`, `aircraftRegistration`). Each replica maintains an isolated database schema (H2 for unit/integration testing and fast bootstrapping; dedicated PostgreSQL 16 instances in containerized deployments). In Kubernetes (Assignment 3) the replicas of this service share one PostgreSQL database owned by it ([ADR-6](#adr-6-shared-slot-store-across-replicas-and-row-lock-per-airport-assignment-3-sfo-step-t2)); the boundary with the other services is unchanged.

---

## 2. Theoretical Foundations of Distributed Systems

The architectural decisions of the `airports-routes-service` are grounded in established distributed systems theory:

### 2.1 The 8 Fallacies of Distributed Computing (Peter Deutsch & James Gosling)
In monolithic systems, in-process method calls execute in shared memory with guaranteed delivery, sub-microsecond latency, and shared transactional contexts. Decomposing into microservices exposes the system to the 8 Fallacies of Distributed Computing:

1. **The network is reliable:**
   * *Mitigation:* Network calls between replicas and across services are treated as inherently prone to partition or packet loss. The `HttpPeerClient` configures strict connect and read timeouts (1500 ms). Unreachable peers trigger graceful degradation (`Optional.empty()`) and return semantic HTTP `404 Not Found` rather than hanging indefinitely.
2. **Latency is zero:**
   * *Mitigation:* A **Local-First** query resolution policy ensures that queries for local resources execute with zero network hops (~2 ms). Remote peer hops are only incurred on local misses, with lineage recorded in the `X-Data-Source: peer` header.
3. **Bandwidth is infinite:**
   * *Mitigation:* Payloads exchanged over inter-service boundaries are tailored DTO records (`AirportInfo`, `RouteInfo`) containing only the attributes required by the contract, avoiding large entity graph serialization.
4. **The network is secure:**
   * *Mitigation:* Zero-Trust perimeter. Every request must present a valid, cryptographically signed JWT token (HMAC-SHA256). In addition, **TLS 1.3 encryption in transit** protects all traffic from eavesdropping and tampering. Inter-service endpoints (`/internal/**`) are locked down to callers holding `ROLE_SERVICE`.
5. **Topology does not change:**
   * *Mitigation:* Peer topology is decoupled from application code and injected via environment variables (`PEERS`, `PORT`, `INSTANCE_NAME`), enabling dynamic horizontal scaling without code recompilation.
6. **There is only one administrator:**
   * *Mitigation:* Each service owns its deployment pipeline, configuration lifecycle, and database schema migrations independently.
7. **Transport cost is zero:**
   * *Mitigation:* High-frequency internal lookups are kept lean. Forwarding is invoked only once per query, with cycle detection terminating recursive forwarding immediately.
8. **The network is homogeneous:**
   * *Mitigation:* All communication adheres to standard HTTP/REST semantics and JSON payload formats across heterogeneous container environments (Temurin 21 JVM, Alpine Linux, PostgreSQL).

### 2.2 CAP Theorem & PACELC Trade-Off Analysis (Eric Brewer & Daniel Abadi)
Under Eric Brewer's CAP Theorem, distributed data systems experiencing network partitions ($P$) must choose between Consistency ($C$) and Availability ($A$):
* **AP Selection for Airport & Route Catalogs:**
  Airport runway configurations, navigational coordinates, and flight route catalogs represent reference master data characterized by high read throughput and low write frequency. In aviation operations, an Air Traffic Controller or Flight Dispatcher querying route distance or airport elevation must receive an immediate answer. Blocking operations during transient network splits would halt flight departures. Consequently, `airports-routes-service` chooses **Availability and Partition Tolerance (AP)**.
* **PACELC Classification:**
  Under the PACELC extension: if there is a **P**artition, trade **A**vailability over **C**onsistency; **E**lse, trade **L**atency over **C**onsistency (**PA/EL**). Queries prioritize low latency via local databases and direct peer unicast, accepting eventual consistency across replicas.

---

## 3. Architectural Drivers: FURPS+ & ISO/IEC 25010 Quality Model

The architecture addresses functional and non-functional requirements categorized under **FURPS+** and mapped to the **ISO/IEC 25010** software quality standard:

| Quality Category | ISO 25010 Characteristic | Architectural Implementation & Quality Driver |
| :--- | :--- | :--- |
| **Functionality (F)** | Functional Suitability | CRUD for airports and flight routes; validation of aircraft model certifications; distance and flight time calculations (Great Circle / Euclidean); internal query contracts (`/internal/airports/{iata}`, `/internal/routes/{id}`). |
| **Reliability (R)** | Fault Tolerance & Recoverability | **Active Component Cloning**: Multi-instance replication (`airports-1`, `airports-2`, `airports-3`). **Unicast Forwarding**: Queries forward across peers on local misses. **Cycle Prevention**: `X-Forwarded-From` stops infinite loops. Strict timeouts (1500 ms) prevent cascading thread exhaustion. |
| **Performance (P)** | Performance Efficiency | Local-first retrieval with zero network hops for local shards (~2 ms); low latency peer lookups (<25 ms); connection pooling via HikariCP; lightweight DTO serialization. |
| **Security (S+)** | Security & Confidentiality | Stateless JWT-based authentication (HS256). Strict separation of public API (`/api/**` requiring `ATCC` or `BACKOFFICE_OPERATOR`) and private internal API (`/internal/**` requiring `SERVICE` role). **TLS 1.3 encryption in transit** with dedicated Dev CA. |
| **Supportability (S+)** | Maintainability & Modularity | Spring Boot 3 modular design; Clean Architecture separating domain entities, services, and presentation; Docker readiness; automated MockMvc unit and integration tests (100% pass rate). |
| **Observability (+)** | Analysability | Distributed correlation IDs (`X-Request-Id`) propagated across all inter-service and peer requests, populated into SLF4J MDC; instance identification via `X-Instance`; data source tracking via `X-Data-Source: local\|peer`. |

---

## 4. Key Architectural Decision Records (ADRs)

### ADR-1: Commands Only (No Asynchronous Events)
* **Status**: Superseded. Accepted for Assignment 1 (Slide 882); replaced in Assignment 2 by domain events through RabbitMQ and a transactional outbox (section 9), and in Assignment 3 by the SFO Saga over AMQP (section 10).
* **Context**: While modern microservices often leverage asynchronous event brokers (e.g., Apache Kafka, RabbitMQ), Assignment 1 guidelines explicitly restrict system communication to commands.
* **Decision**: All inter-service and inter-instance communications rely **exclusively on synchronous HTTP/REST commands**. No event queues, message brokers, or transactional outboxes are utilized.
* **Consequence**: Data consistency and inter-service coordination must be handled synchronously through resilient HTTP queries and command compensations.

### ADR-2: Component Cloning & Data Partitioning
* **Status**: Accepted; in Kubernetes refined by ADR-6 (one database shared by the replicas).
* **Context**: The service must support high availability and horizontal scaling without a shared database bottleneck.
* **Decision**: Deploy multiple autonomous clones (`airports-1`, `airports-2`, `airports-3`), each with its own persistent store. Data partitions reside natively on specific clones (e.g., `BCN` on instance 1, `FAO` on instance 2).
* **Consequence**: Clones collaborate via unicast peer queries to transparently resolve resources stored on peer replicas.

### ADR-3: Unicast Peer Forwarding with Loop Prevention
* **Status**: Accepted.
* **Context**: A client or caller (e.g., Flight Operations) may query any available instance clone. If the queried clone experiences a local data miss, it must query peers without causing infinite request amplification loops.
* **Decision**: The queried clone executes a **Unicast HTTP GET** to its configured peer list (`airports.peers`).
  * If found on a peer, the result is returned to the client with `X-Data-Source: peer`.
  * To prevent ping-pong cycles and infinite loops, forwarded requests include the header `X-Forwarded-From: <selfName>`. If an instance receives a request containing `X-Forwarded-From`, it only queries its local database and **never** forwards further.
  * If both local and peer lookups miss, a definitive `404 Not Found` is returned ($hop \le 1$).

### ADR-4: CAP Theorem & Consistency Model (AP Alignment)
* **Status**: Accepted.
* **Context**: Network partitions can isolate service instances.
* **Decision**: Align with **AP (Availability and Partition Tolerance)**. Airport catalogs and route topologies are read-dominated and have low volatility. Serving available catalog data even under network degradation is preferred over blocking air traffic control operations.

### ADR-5: TLS 1.3 Encryption in Transit & Zero-Trust Dev PKI
* **Status**: Accepted; extended in Assignment 3 by ADR-8 (mutual TLS on `/internal/**`, AMQPS).
* **Context**: Plain HTTP exposes credentials, service tokens, and route data to packet interception in multi-container and bridged networks.
* **Decision**: Enforce **TLS 1.3** across all public and internal endpoints using Spring Boot 3.3 SSL Bundles. A shared development PKI (`AISafe Dev CA`) issues keystores (`certs/airports.p12`) and truststores (`certs/truststore.p12`), ensuring mutual cryptographic trust between `airports-routes-service`, `aircraft-maintenance-service`, and `flight-operations-service`.

### ADR-6: Shared Slot Store Across Replicas and Row Lock per Airport (Assignment 3, SFO step T2)
* **Status**: Accepted (refinement of the database-per-instance approach of ADR-2, as done for the Aircraft event store).
* **Context**: In step T2 of the SFO Saga the service reserves a departure slot, and each airport accepts a limited number of departures per hour. T2 commands are consumed from a queue shared by all replicas, so two sagas competing for the last slot of the same hour may be handled by different replicas at the same moment. With one database per replica, each replica would count only its own reservations and both sagas would succeed.
* **Decision**:
  * In Kubernetes, all replicas of `airports-routes-service` use one PostgreSQL database owned by this service. The Database-per-Service boundary with `flight-operations-service` and `aircraft-maintenance-service` is kept.
  * A slot is a `DepartureSlotReservation` row (one per saga, unique `saga_id`) for the departure airport and the UTC hour of the departure (assumption: slots are counted in UTC hours, and only the departure airport holds a slot, as the statement says "a departure slot").
  * Before counting the reservations of that hour, the transaction locks the airport row (`SELECT ... FOR UPDATE`). A second saga for the same airport waits until the first one commits, then sees its reservation.
  * The compensation (`ReleaseSlot`) marks the reservation as `RELEASED`; it is idempotent.
* **Alternatives Considered**: (1) Optimistic locking with a per-hour counter row: no waiting, but the first reservation of an hour needs an insert race to be handled and conflicts need retries. (2) A unique constraint per (airport, hour, slot number): enforces capacity in the database, but makes changing the capacity harder. (3) Keeping per-replica databases and routing all T2 commands of an airport to one replica: adds a single point of failure per airport.
* **Consequence**: Reservations at the same airport are serialised (they are short transactions, so contention is low); reservations at different airports do not block each other. `DepartureSlotServiceTest.concurrentSagasNeverExceedCapacity` shows 8 concurrent sagas getting exactly the 2 slots of a full hour; without the lock all 8 succeed. Docker Compose still runs one database per replica for development; the shared database applies to the Kubernetes deployment.

---

## 5. C4+1 Architectural Views

The system architecture is structured according to Philippe Kruchten's **4+1 View Model** (IEEE Software, 1995) combined with Simon Brown's **C4 model**. The current (Assignment 3) diagrams are in [`C4-Model.md`](C4-Model.md); the views below show the Assignment 1 and 2 design (per-replica databases, Docker Compose, shared-secret tokens and the roles of that time).

```
                  +-----------------------------------+
                  |         4+1 View Model            |
                  +-----------------------------------+
                                    |
          +-------------------------+-------------------------+
          |                         |                         |
   [Logical View]            [Process View]            [Deployment View]
   C4 Level 2 Container      Dynamic Scenarios (+1)     Physical/Virtual Nodes
   C4 Level 3 Component      Forwarding & Sagas         Ports & Network IPs
```

### 5.1 View 1: Logical View (C4 Level 2 & Level 3)

#### 5.1.1 C4 Level 2: Container Diagram (System Distributed Topology)
Visualizes domain boundaries, container instances, port allocations, and inter-service queries:

```mermaid
%% C4 Level 2 - Container Diagram
flowchart TB
    classDef person fill:#08427b,stroke:#052e56,color:#fff;
    classDef container fill:#438dd5,stroke:#2e6295,color:#fff;
    classDef db fill:#2e6295,stroke:#11365c,color:#fff,shape:cylinder;

    Users[("ATCC Officers & Backoffice Operators<br/>[Person]")]:::person

    subgraph AISafe["AISafe Distributed Architecture (Zero SPOF & Database-per-Replica)"]
        subgraph AR_Cluster["airports-routes-service (This Component)"]
            ar1["airports-1<br/>[Container: Spring Boot 3]<br/>Port :8082"]:::container
            ar2["airports-2<br/>[Container: Spring Boot 3]<br/>Port :8092"]:::container
            ar3["airports-3<br/>[Container: Spring Boot 3]<br/>Port :8102"]:::container
            db_ar1[("airports-db-1<br/>[PostgreSQL 16 / H2]<br/>Port :5432")]:::db
            db_ar2[("airports-db-2<br/>[PostgreSQL 16 / H2]<br/>Port :5435")]:::db
            db_ar3[("airports-db-3<br/>[PostgreSQL 16 / H2]<br/>Port :5436")]:::db
            ar1 --- db_ar1
            ar2 --- db_ar2
            ar3 --- db_ar3
            ar1 <-->|"P2P Forwarding (TLS 1.3)"| ar2
            ar2 <-->|"P2P Forwarding (TLS 1.3)"| ar3
            ar1 <-->|"P2P Forwarding (TLS 1.3)"| ar3
        end

        subgraph FO_Cluster["flight-operations-service"]
            fo1["flightops-1<br/>[Container: Spring Boot 3]<br/>Port :8083"]:::container
            fo2["flightops-2<br/>[Container: Spring Boot 3]<br/>Port :8093"]:::container
            db_fo[("flightops-db<br/>[PostgreSQL 16 / H2]")]:::db
            fo1 --- db_fo
            fo2 --- db_fo
        end

        subgraph AM_Cluster["aircraft-maintenance-service"]
            am1["aircraft-1<br/>[Container: Spring Boot 3]<br/>Port :8081"]:::container
            am2["aircraft-2<br/>[Container: Spring Boot 3]<br/>Port :8091"]:::container
            db_am[("aircraft-db<br/>[PostgreSQL 16 / H2]")]:::db
            am1 --- db_am
            am2 --- db_am
        end
    end

    Users -->|"HTTPS / REST + User JWT"| ar1
    Users -->|"HTTPS / REST + User JWT"| fo1
    Users -->|"HTTPS / REST + User JWT"| am1

    fo1 -->|"Inter-Service Query (TLS 1.3)<br/>GET /internal/airports/{iata}<br/>GET /internal/routes/{id}<br/>(Role: SERVICE)"| ar1
    fo1 -->|"Inter-Service Query (TLS 1.3)<br/>GET /internal/aircraft/{reg}<br/>(Role: SERVICE)"| am1
```

#### 5.1.2 C4 Level 3: Component Diagram (Inside an `airports-routes-service` Instance)
Details internal layering, security filters, controllers, domain services, peer client, and repositories:

```mermaid
%% C4 Level 3 - Component Diagram
flowchart TB
    classDef filter fill:#d97706,stroke:#92400e,color:#fff;
    classDef ctrl fill:#1168bd,stroke:#0b4884,color:#fff;
    classDef svc fill:#2563eb,stroke:#1d4ed8,color:#fff;
    classDef repo fill:#475569,stroke:#1e293b,color:#fff;
    classDef db fill:#1e3a8a,stroke:#172554,color:#fff,shape:cylinder;

    dbEngine[("Isolated DB<br/>[H2 / PostgreSQL 16]")]:::db

    subgraph Instance["airports-routes-service Instance"]
        subgraph Pipeline["Filter Chain (Ordered)"]
            direction LR
            fTrace["RequestTracingFilter<br/>(Order: HIGHEST)<br/>X-Request-Id, X-Instance, MDC"]:::filter
            fAuth["AuthTokenFilter<br/>JWT parsing & validation"]:::filter
            fAudit["AuditLogFilter<br/>Non-repudiation audit logging"]:::filter
            fTrace --> fAuth --> fAudit
        end

        subgraph Controllers["REST Presentation Layer"]
            direction TB
            cInternal["InternalAirportsRoutesController<br/>Handles /internal/airports/{iata} & /internal/routes/{id}<br/>Enforces SERVICE role & P2P forwarding"]:::ctrl
            cAirport["AirportController<br/>Handles /api/airports/**<br/>Roles: ATCC, BACKOFFICE_OPERATOR"]:::ctrl
            cRoute["FlightRouteController<br/>Handles /api/flight-routes/**<br/>Roles: ATCC, BACKOFFICE_OPERATOR"]:::ctrl
        end

        subgraph Core["Domain Services & Peer Coordination"]
            direction TB
            sAirport["AirportService<br/>Airport lifecycle & certifications"]:::svc
            sRoute["FlightRouteService<br/>Route topology & runway constraints"]:::svc
            sPeer["HttpPeerClient<br/>Unicast HTTPS GET with TLS 1.3 & timeouts"]:::svc
            cfgCluster["ClusterConfig<br/>Self identity & Peer URLs"]:::svc
        end

        subgraph Repos["Data Access Layer (Spring Data JPA)"]
            direction LR
            rAirport[("AirportRepository")]:::repo
            rRoute[("FlightRouteRepository")]:::repo
        end
    end

    Pipeline --> Controllers

    cInternal --> rAirport
    cInternal --> rRoute
    cInternal --> sPeer
    sPeer --> cfgCluster
    sPeer -->|"Unicast HTTPS GET (TLS 1.3)<br/>X-Forwarded-From / SERVICE JWT"| extPeer(["Peer Replica Instance"])

    cAirport --> sAirport
    cRoute --> sRoute

    sAirport --> rAirport
    sRoute --> rRoute
    sRoute --> rAirport

    rAirport --- dbEngine
    rRoute --- dbEngine
```

---

### 5.2 View 2: Process View (The "+1" Dynamic Distributed Scenarios)

#### Scenario 2.1: Request Routing & Unicast Peer Forwarding with Failure Handling
When a query misses the local partition, the instance forwards the request to peer replicas via Unicast HTTPS:

```mermaid
%% Sequence Diagram: P2P Query Forwarding
sequenceDiagram
    autonumber
    participant Caller as Calling Client (Flight Operations / Postman)
    participant AR1 as airports-1 (Port 8082)
    participant DB1 as Database 1 (Local Shard)
    participant AR2 as airports-2 (Port 8092)
    participant DB2 as Database 2 (Remote Shard)

    Caller->>AR1: GET /internal/airports/FAO<br/>Authorization: Bearer <SERVICE JWT><br/>X-Request-Id: req-101
    
    Note over AR1: 1. RequestTracingFilter sets MDC & X-Instance: instance1
    Note over AR1: 2. Query local database
    AR1->>DB1: findByIataCode_Code("FAO")
    DB1-->>AR1: Optional.empty() (Local Miss)

    Note over AR1: 3. Verify X-Forwarded-From is absent.<br/>Invoke HttpPeerClient.fetchAirportFromPeers()
    AR1->>AR2: GET /internal/airports/FAO (TLS 1.3)<br/>Authorization: Bearer <SERVICE JWT><br/>X-Forwarded-From: instance1<br/>X-Request-Id: req-101

    Note over AR2: 4. AR2 checks local database
    AR2->>DB2: findByIataCode_Code("FAO")
    DB2-->>AR2: Airport(FAO, Faro, Gago Coutinho, runways=[...])
    AR2-->>AR1: 200 OK + AirportInfo JSON<br/>X-Data-Source: local<br/>X-Instance: instance2

    Note over AR1: 5. Attach provenance header X-Data-Source: peer
    AR1-->>Caller: 200 OK + AirportInfo JSON<br/>X-Data-Source: peer<br/>X-Instance: instance1<br/>X-Request-Id: req-101
```

#### Scenario 2.2: Distributed Loop Prevention (Cycle Breaking)
Proves that circular forwarding queries terminate immediately at the first hop ($hop \le 1$):

```mermaid
%% Sequence Diagram: Loop Prevention
sequenceDiagram
    autonumber
    participant AR2 as airports-2 (Calling Peer)
    participant AR1 as airports-1 (Receiving Peer)
    participant DB1 as Database 1 (Local Shard)

    Note over AR2,AR1: AR2 forwards a request for non-existent airport "NONEXISTENT"
    AR2->>AR1: GET /internal/airports/NONEXISTENT (TLS 1.3)<br/>Authorization: Bearer <SERVICE JWT><br/>X-Forwarded-From: instance2<br/>X-Request-Id: req-202

    AR1->>DB1: findByIataCode_Code("NONEXISTENT")
    DB1-->>AR1: Optional.empty() (Local Miss)

    Note over AR1: Loop Prevention Check:<br/>X-Forwarded-From header is present ("instance2").<br/>CRITICAL: Do NOT query any peer. Stop propagation immediately.

    AR1-->>AR2: 404 Not Found<br/>X-Instance: instance1<br/>X-Request-Id: req-202
```

#### Scenario 2.3: Distributed Flight Booking Saga with Precondition Verifications
Synchronous command coordination across microservices during commercial flight creation:

```mermaid
%% Sequence Diagram: Inter-Service Saga
sequenceDiagram
    autonumber
    actor Dispatcher as ATCC Dispatcher
    participant FO as flight-operations-service
    participant AR as airports-routes-service
    participant AM as aircraft-maintenance-service

    Dispatcher->>FO: POST /api/flights (routeId, aircraftReg, departureTime)
    activate FO
    
    Note over FO: Step 1: Validate Route & Airport Feasibility
    FO->>AR: GET /internal/routes/{routeId} (TLS 1.3)
    activate AR
    AR-->>FO: 200 OK (RouteInfo: origin=OPO, dest=LIS, distance=277km)
    deactivate AR

    Note over FO: Step 2: Validate Aircraft Availability & Capacity
    FO->>AM: GET /internal/aircraft/{reg} (TLS 1.3)
    activate AM
    AM-->>FO: 200 OK (AircraftInfo: status=AVAILABLE, range=6300km)
    deactivate AM

    Note over FO: Step 3: Local Flight Registration
    FO->>FO: Create ScheduledFlight entity in local DB
    
    alt All preconditions met
        FO-->>Dispatcher: 201 Created (Flight Details)
    else Precondition fails (e.g. aircraft under maintenance)
        FO-->>Dispatcher: 409 Conflict / 400 Bad Request
    end
    deactivate FO
```

---

### 5.3 View 3: Deployment View (Docker Container Orchestration)

Details the multi-instance deployment architecture using Docker Compose, showing listening ports, isolated PostgreSQL databases, persistent volumes, and shared PKI certificates:

```mermaid
%% C4 Level 4 - Deployment Diagram
flowchart TB
    classDef client fill:#334155,stroke:#1e293b,color:#fff;
    classDef app fill:#0284c7,stroke:#0369a1,color:#fff;
    classDef db fill:#16a34a,stroke:#15803d,color:#fff;
    classDef vol fill:#ea580c,stroke:#c2410c,color:#fff,stroke-dasharray: 5 5;

    clientNode["Client Application / Postman / Flight Operations"]:::client

    subgraph DockerHost["Docker Host Environment (Linux Bridge 172.20.0.0/16)"]
        subgraph AppCluster["Application Tier (Eclipse Temurin 21)"]
            inst1["Container: airports-1<br/>Port: 8082<br/>Exposed: 8082:8082<br/>Profile: instance1,tls,postgres"]:::app
            inst2["Container: airports-2<br/>Port: 8082<br/>Exposed: 8092:8082<br/>Profile: instance2,tls,postgres"]:::app
            inst3["Container: airports-3<br/>Port: 8082<br/>Exposed: 8102:8082<br/>Profile: instance3,tls,postgres"]:::app
        end

        subgraph DBCluster["Persistence Tier (PostgreSQL 16 Alpine)"]
            db1[("Container: airports-db-1<br/>Port: 5432<br/>Exposed: 5432:5432<br/>Healthcheck: pg_isready")]:::db
            db2[("Container: airports-db-2<br/>Port: 5432<br/>Exposed: 5435:5432<br/>Healthcheck: pg_isready")]:::db
            db3[("Container: airports-db-3<br/>Port: 5432<br/>Exposed: 5436:5432<br/>Healthcheck: pg_isready")]:::db
        end

        subgraph VolumeTier["Persistent Named Volumes"]
            v1[("Volume: airports-db-1-data<br/>Mount: /var/lib/postgresql/data")]:::vol
            v2[("Volume: airports-db-2-data<br/>Mount: /var/lib/postgresql/data")]:::vol
            v3[("Volume: airports-db-3-data<br/>Mount: /var/lib/postgresql/data")]:::vol
        end

        subgraph CertsVolume["PKI Shared Certificates"]
            vc[("Volume: ./certs<br/>Mount: /certs:ro")]:::vol
        end
    end

    clientNode -->|"HTTPS GET :8082"| inst1
    clientNode -->|"HTTPS GET :8092"| inst2
    clientNode -->|"HTTPS GET :8102"| inst3

    inst1 <-->|"P2P Forwarding (TLS 1.3)"| inst2
    inst2 <-->|"P2P Forwarding (TLS 1.3)"| inst3
    inst1 <-->|"P2P Forwarding (TLS 1.3)"| inst3

    inst1 -->|"JDBC: postgresql://airports-db-1:5432/airports"| db1
    inst2 -->|"JDBC: postgresql://airports-db-2:5432/airports"| db2
    inst3 -->|"JDBC: postgresql://airports-db-3:5432/airports"| db3

    db1 --- v1
    db2 --- v2
    db3 --- v3

    inst1 --- vc
    inst2 --- vc
    inst3 --- vc
```

---

## 6. Performance & Latency Model

The latency characteristics of request handling within the cluster reflect the Local-First architectural driver:

| Request Path | Network Hops | Typical Latency | Notes |
| :--- | :--- | :--- | :--- |
| **Local Hit** | 0 inter-service hops | ~2 – 5 ms | Resource served directly from local PostgreSQL / H2 index. Header `X-Data-Source: local`. |
| **Peer Unicast Hop** | 1 inter-replica hop | ~15 – 25 ms | Incurred only on local miss. Unicast HTTPS GET to peer clone. Header `X-Data-Source: peer`. |
| **Loop Fast-Fail** | 0 additional hops | ~1 – 2 ms | Terminated immediately upon detecting `X-Forwarded-From`. Returns HTTP 404 without cascading. |
| **Peer Timeout Bound**| 1 inter-replica hop | 800 ms per attempt, 2 attempts | Since Assignment 3: Resilience4j retry and a circuit breaker per peer (ADR-7); an open breaker skips the peer at once. |

---

## 7. Security Architecture & RBAC Matrix

### 7.1 Authentication & Token Format
* **Assignment 3, profile `oauth2` (Kubernetes)**: Keycloak (realm `aisafe`) issues every token. The service is an OAuth2 resource server and checks the RS256 signature (JWKS, cached), the issuer, the audience `aisafe-services` and the expiry locally. Its own calls to other replicas use a token of the client `airports-routes-service` obtained with the Client Credentials grant (role `SERVICE`, cached until shortly before it expires).
* **Without `oauth2`** (development, tests): the Assignment 2 tokens, HMAC-SHA256 with the key `JWT_SECRET`, the same in the three services. It has no default value.

### 7.2 Role-Based Access Control (RBAC) Matrix

| Endpoint | HTTP Method | Role Required | Description |
| :--- | :--- | :--- | :--- |
Keycloak roles (Assignment 3). The Assignment 2 names `ATCC` and `BACKOFFICE_OPERATOR` are still accepted for the shared-secret tokens.

| Endpoint | HTTP Method | Role Required | Description |
| :--- | :--- | :--- | :--- |
| `/api/airports/**`, `/api/flight-routes/**` | `GET` | `ADMIN`, `FLIGHT_PLANNER`, `AUDITOR` | Search and view airports, runways, certifications and routes (statistics and export: `ADMIN`, `AUDITOR`). |
| `/api/airports/**` | `POST`, `PUT`, `PATCH` | `ADMIN` (certifications also `FLIGHT_PLANNER`) | Create and change airports. `AUDITOR` is read only. |
| `/api/flight-routes/**` | `POST`, `PUT`, `PATCH` | `ADMIN`, `FLIGHT_PLANNER` | Create, change and deactivate routes. |
| `/api/admin/dlq/**` | `GET`, `POST` | `ADMIN` | Inspect and reprocess dead letters ([`dlq-reprocessing.md`](dlq-reprocessing.md)). |
| `/internal/**` | `GET` | `SERVICE` **and** a client certificate `CN=flightops` or `CN=airports` (profile `tls`) | Service-to-service only. A user token gets 403; a service token without the certificate gets 403 too. |
| `/actuator/health/**`, `/actuator/prometheus`, `/v3/api-docs` | `GET` | public | Probes, Prometheus scraping, API description. |

### 7.3 TLS 1.3 Encryption in Transit & PKI Infrastructure
* **Development PKI (`scripts/generate-dev-certs.sh`)**:
  - A shared development Certificate Authority (`AISafe Dev CA`) issues PKCS#12 keystores (`certs/airports.p12`) and truststores (`certs/truststore.p12`).
  - Subject Alternative Names (SAN) cover `localhost`, `127.0.0.1`, `airports`, and replica hostnames `airports-1`, `airports-2`, `airports-3`.
* **Spring Boot 3.3 SSL Bundles**:
  - Configured via the `tls` profile in `src/main/resources/application-tls.properties`.
  - Inbound server connections strictly enforce `TLSv1.3`.
  - Outbound peer queries via `HttpPeerClient` use a custom `JdkClientHttpRequestFactory` configured with the client truststore bundle, rejecting untrusted certificates.
* **Mutual TLS (Assignment 3)**: the server asks every client for a certificate (`client-auth=want`) and accepts only certificates signed by the AISafe CA. `InternalMtlsFilter` requires one on `/internal/**`, issued to Flight Operations (`CN=flightops`) or another replica (`CN=airports`); other paths need none, because users and Prometheus have no certificate. The client bundle presents `airports.p12`, so peer forwarding keeps working.
* **AMQPS (Assignment 3)**: the connection to RabbitMQ uses TLS 1.3 on port 5671 (profile `amqps`) with the same truststore.
* **Secrets**: no password or key has a default in the repository. Kubernetes reads them from Secrets (templates only are committed), development from `.env`; `scripts/generate-dev-certs.sh` needs `SSL_PASSWORD`.

---

## 8. Verification & Automated Test Coverage

The solution is verified by a suite of automated unit, integration, and security tests:

| Test Class / Method | Objective | Verification Method |
| :--- | :--- | :--- |
| `testLocalHitDoesNotForwardToPeer` | Ensure local data is served directly with zero inter-instance overhead. | MockMvc GET `/internal/airports/LIS`. Asserts status 200, header `X-Data-Source: local`, and `verify(peerClient, never())`. |
| `testLocalMissForwardsToPeerAndReturnsAggregatedResult` | Validate unicast forwarding across cloned components when data resides on peer. | MockMvc GET `/internal/airports/FAO` with mocked peer hit. Asserts status 200, header `X-Data-Source: peer`. |
| `testLoopPreventionWhenAlreadyForwarded` | Prove that circular query loops cannot occur in multi-instance topologies. | MockMvc GET with header `X-Forwarded-From: airports-2`. Asserts status 404 and `verify(peerClient, never())`. |
| `testLocalMissAndPeerMissReturnsNotFound` | Confirm definitive 404 when no clone in the cluster holds the resource. | MockMvc GET `/internal/airports/NONEXISTENT`. Asserts status 404 after single peer query. |
| `testRouteForwardingWhenMissingLocally` | Validate unicast forwarding for flight routes. | MockMvc GET `/internal/routes/route-opo-fao`. Asserts status 200, header `X-Data-Source: peer`. |
| `testInternalForbiddenForNonServiceUser` | Enforce inter-service security boundary. | MockMvc GET with user token lacking `ROLE_SERVICE`. Asserts status 403 Forbidden. |
| `testInternalAllowedForServiceUser` | Verify authorized service queries succeed. | MockMvc GET with `ROLE_SERVICE`. Asserts status 200 OK. |
| `sslBundlesLoadedWithTls13Protocols` | Validate TLS 1.3 protocol requirement on server and client bundles. | AssertJ inspection of `SslBundles` under `tls` profile. |
| `httpsEndpointAnswersWhenClientTrustsDevCa` | Validate successful end-to-end HTTPS handshake and actuator response. | JDK HttpClient with client bundle SSLContext GET `https://localhost:{port}/actuator/health`. |
| `plainHttpClientFailsHandshakeOnHttpsPort` | Ensure untrusted or non-TLS requests are rejected. | Untrusted HttpClient handshake failure assertion. |

Assignment 3 added tests for the SFO step T2, resilience per peer, DLQ reprocessing, `FOR UPDATE SKIP LOCKED`, Keycloak tokens, mutual TLS, AMQPS, JSON logs, metrics and tracing, the Pact provider contract and the committed OpenAPI document; the list is in the [README](../README.md#3-tests). The GitHub Actions pipeline runs all of them on every push.

### Verification Artifacts
1. **JUnit Test Suite**: Passing automated test suite (`./mvnw test`), including Transactional Outbox integration, CQRS event replication, Testcontainers real RabbitMQ broker integration, and TLS 1.3 enforcement.
2. **Interactive CLI Cluster Demonstration**: `./scripts/demo-cluster.sh` (HTTP) and `./scripts/demo-cluster.sh --tls` (HTTPS TLS 1.3), verifying all 8 live distributed scenarios.
3. **Newman / Postman Suite**: Passing assertions across `postman/airports-routes.postman_collection.json` covering public API, internal forwarding, security, and CQRS queries.

---

## 9. Assignment 2: CQRS, Asynchronous AMQP Broker (RabbitMQ) & Transactional Outbox

In Assignment 2, the `airports-routes-service` enhances its architecture from synchronous HTTP-only forwarding to an advanced distributed system powered by **Command-Query Responsibility Segregation (CQRS)**, **Transactional Outbox Pattern**, and **Asynchronous Event-Driven Messaging (AMQP / RabbitMQ)**.

### 9.1 CQRS Architectural Pattern (Command vs. Query Segregation)
To eliminate bottlenecks and optimize read and write operations independently:

1. **Command Side (Write Model)**:
   - Handlers: `AirportCommandHandler`, `FlightRouteCommandHandler`.
   - Domain Commands: `CreateAirportCommand`, `UpdateAirportStatusCommand`, `AddAirportCertificationCommand`, `UpdateAirportDetailsCommand`, `ImportAirportsCommand`, `CreateFlightRouteCommand`, `UpdateFlightRouteCommand`, `DeactivateFlightRouteCommand`.
   - Responsibilities: Validates business invariants within the aggregate boundary, persists to PostgreSQL with strict optimistic locking (`@Version`), and enqueues domain events to the Transactional Outbox table (`outbox_events`).
2. **Query Side (Read Model / Projections)**:
   - Services: `AirportQueryService`, `FlightRouteQueryService`.
   - Responsibilities: Serves public and internal queries without write locks, providing low-latency projections, pagination, and HATEOAS HAL representations.
   - Controllers (`AirportController`, `FlightRouteController`) delegate 100% of read queries to the query services.

### 9.2 Transactional Outbox Pattern & Resilience
To prevent phantom events on transaction rollback and eliminate event loss during message broker downtime:
* **Outbox Table (`outbox_events`)**: Events are persisted in the same ACID database transaction as the business entity changes via `OutboxService.enqueue(...)`.
* **Outbox Dispatcher (`OutboxDispatcher`)**: Background asynchronous daemon thread wakes up immediately on transaction `afterCommit` or runs on a scheduled interval. It dispatches pending events with AMQP publisher confirms (`waitForConfirmsOrDie`) and deletes confirmed rows to prevent unbounded table growth.

### 9.3 Asynchronous AMQP Message Broker (RabbitMQ) Topology
* **Broker Container**: RabbitMQ 3 (`rabbitmq:3-management`) with standard cluster credentials (`guest/guest`).
* **Topic Exchange**: `aisafe.events` (Topic Exchange, durable).
* **Dead Letter Exchange (DLX)**: `aisafe.dlx` bound to Dead Letter Queue `airports.events.dlq`.
* **Replica Queues**: Each replica instance binds a dedicated durable queue (`airports.events.${instanceName}`) with:
  - `x-dead-letter-exchange: aisafe.dlx`
  - `x-dead-letter-routing-key: airports.events.dlq`
  - `x-max-length: 1000`
  - `x-message-ttl: 86400000` (24h)
  - Routing bindings: `airport.#`, `route.#`.
* **Retry & Poison Message Protection**: `spring.rabbitmq.listener.simple.retry.max-attempts=3` and `default-requeue-rejected=false`. Processing exceptions bubble up to trigger retries before routing to DLQ.
* **Out-of-Order Deduplication**: `ReplicaEventListener` enforces timestamp ordering (`occurredAt`) against the database timestamp to prevent delayed events from overwriting fresh state.

---

## 10. Assignment 3: Sagas, Observability, Resilience, Security and Kubernetes

| Work package | What this service does | Details |
|---|---|---|
| WP1 Sagas | Step T2 of the orchestrated SFO Saga; design of the choreographed GAUM Saga | [`service-contracts.md`](service-contracts.md), [`gaum-choreographed-saga.md`](gaum-choreographed-saga.md) |
| WP2 Observability | Central stack for the three services: Prometheus, Loki + Promtail, Jaeger, Grafana | [`../k8s/observability/README.md`](../k8s/observability/README.md) |
| WP3 Resilience | Patterns per interaction, Resilience4j per peer, DLQ procedure, failure experiments | [`resilience-interactions.md`](resilience-interactions.md), [`dlq-reprocessing.md`](dlq-reprocessing.md), [`failure-experiments.md`](failure-experiments.md) |
| WP4 Security | Keycloak resource server, Client Credentials, mutual TLS on `/internal/**`, AMQPS, no secrets in Git | section 7 |
| WP5 Delivery | Kubernetes manifests, GitHub Actions, Pact provider, OpenAPI, Backstage catalog | [`../k8s/`](../k8s), [`../.github/workflows/ci.yml`](../.github/workflows/ci.yml) |

### ADR-7: Resilience4j retry and circuit breaker per peer
* **Status**: Accepted (WP3).
* **Context**: a local miss is forwarded to the peers while the caller waits; a dead or slow peer must not make every miss slow.
* **Decision**: each call to a peer goes through a retry (2 attempts, 100 ms doubled, jitter 0.5) around a circuit breaker of that peer (50% of 10 calls, at least 5, 10 s open, 2 calls half-open), with an 800 ms timeout. Only I/O errors, timeouts and 5xx count; a 404 is an answer. When all peers fail the caller gets 404. The calls from Flight Operations to this service use the values of Table 1 for group 8 (timeout 800 ms, 4 attempts, 55% of 18 calls), implemented on the Flight Operations side.
* **Consequence**: a dead peer costs at most two short attempts until its breaker opens, then nothing. One breaker per peer keeps the others usable (bulkhead). Evidence: `PeerResilienceTest`.

### ADR-8: Keycloak tokens and mutual TLS on `/internal/**`
* **Status**: Accepted (WP4), the same decision as in the other services.
* **Decision**: with the profile `oauth2` only Keycloak tokens are accepted (resource server, local validation with cached keys). `/internal/**` needs the role `SERVICE` and, with `tls`, a client certificate of an allowed service. A stolen service token alone is therefore not enough.
* **Alternatives**: a certificate on every path (users and Prometheus have none); token introspection on each request (every request would depend on Keycloak).
* **Consequence**: requests keep being validated while Keycloak is down; a role removed in Keycloak lasts until the token expires. Evidence: `KeycloakResourceServerTest`, `AuditorIsReadOnlyTest`, `MutualTlsTest`, `AmqpsConnectionTest`.

### ADR-9: One observability stack for the whole system
* **Status**: Accepted (WP2).
* **Decision**: Prometheus scrapes every annotated pod (HTTPS), Promtail ships the JSON logs of every pod to Loki, the services send OTLP traces to Jaeger, and Grafana shows the dashboard "AISafe overview" with three alerts. Every log line has `traceId` and `sagaId` (empty when there is none), so a saga can be followed from Grafana to Loki and Jaeger. The trace context crosses RabbitMQ in the message headers.
* **Consequence**: one place to watch the three services; the stack keeps traces in memory (Jaeger, 5000 traces), which is enough for the experiments but not for production.

### ADR-10: Kubernetes deployment with replicas sharing one database
* **Status**: Accepted (WP5), together with ADR-6.
* **Decision**: one Deployment (2 replicas, non-root, startup, readiness and liveness probes) behind one Service, and one PostgreSQL StatefulSet. Each pod seeds the whole catalog (`SEED_ALL_PARTITIONS`); its event queue is named after the pod and expires 10 minutes after the pod is gone (`REPLICA_QUEUE_EXPIRES_MS`); the outbox dispatchers of the replicas lock different rows (`FOR UPDATE SKIP LOCKED`), so an event is published by one replica only.
* **Consequence**: replicas can be added or removed without configuration per replica; the shared database is a single point of failure of this service (accepted for the assignment). Evidence: `SharedDatabaseModeTest`, `OutboxSkipLockedPostgresTest`.

### ADR-11: GAUM as a choreography that reuses the SFO compensations
* **Status**: Designed, not implemented (WP1 b).
* **Decision**: Aircraft & Maintenance publishes `aircraft.grounded`, Flight Operations cancels the aircraft's future flights, and the SFO orchestrator releases each flight's slot with the existing `ReleaseSlot` command. This service does not consume `flight.cancelled`, so a slot is released exactly once, by the saga that reserved it.
* **Details**: [`gaum-choreographed-saga.md`](gaum-choreographed-saga.md).
