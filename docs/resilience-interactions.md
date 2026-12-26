# Resilience: interactions, failure modes and patterns (A3 WP3)

Group 8 values from Table 1, mandatory for the calls from Flight Operations to Airports & Routes:

| Parameter | Formula | G = 8 |
|---|---|---|
| Retry, maximum attempts | 2 + (G mod 3) = 2 + 2 | **4** |
| Circuit breaker, failure rate threshold | 40 + 5 × (G mod 5) = 40 + 15 | **55%** |
| Circuit breaker, sliding window | 10 + G | **18 calls** |
| Timeout | 800 + 50 × (G mod 4) = 800 + 0 | **800 ms** |

With these values the breaker opens when at least 10 of the last 18 calls fail (10/18 = 55.6%).

Patterns are applied per interaction, according to what can go wrong in it. A retry only goes on idempotent
requests, and only for faults that a second attempt can fix: I/O errors, timeouts and 5xx. A 4xx is an answer,
so it is neither retried nor counted as a failure by the breaker.

## Synchronous interactions (HTTP)

| # | Interaction | Failure modes | Patterns and values | Rationale | Owner |
|---|---|---|---|---|---|
| S1 | Flight Operations → Airports & Routes, `GET /internal/routes/{id}`, `GET /internal/airports/{iata}` | replica down or restarting; slow replica; 5xx; all replicas down (F3) | Timeout **800 ms**; Retry **4 attempts**, exponential backoff with jitter (GET, idempotent); one Circuit breaker **55% / 18 calls** for the whole service (`airports-routes`); Fallback: the query side answers with the last known data marked stale (header `X-Data-Stale: airports-routes-service`), the command side refuses new SFO Sagas (503) | values mandated by Table 1; graceful degradation required by WP3 | José |
| S2 | Flight Operations → Aircraft & Maintenance, `GET /internal/aircraft/{registration}` | same as S1 | Timeout, retry with backoff and jitter, circuit breaker, stale fallback on the query side (values chosen by the owner) | same failure modes as S1 | José |
| S3 | Flight Operations → Flight Operations peers (`/internal/flights/**`) | peer down; slow peer | Circuit breaker per peer; retry **only** on GET (a POST/PATCH may already have been applied) | a retry of a non-idempotent write could apply it twice | José |
| S4 | Airports & Routes → Airports & Routes peers, `GET /internal/airports/{iata}`, `GET /internal/routes/{id}` (local miss) | peer down; slow peer; 5xx | Timeout **800 ms** per attempt; Retry **2 attempts** (initial 100 ms, ×2, jitter 0.5); Circuit breaker per peer **50% / 10 calls**, minimum 5 calls, **10 s** open, 2 calls half-open; Fallback: next peer, then 404 | the user is already waiting for a local miss, and there are other peers to try: one quick retry is enough, and an open breaker skips a dead peer at once. Same timeout as S1 for consistency | Afonso |
| S5 | Airports & Routes → Keycloak token endpoint (client credentials) | Keycloak down or slow | Token cached until 30 s before `expires_in`; no retry inside the call | while the cached token is valid, Keycloak being down does not affect service-to-service calls | Afonso (the other services: their owners) |
| S6 | Every resource server → Keycloak JWKS endpoint | Keycloak down | Signing keys cached by the JWT decoder (Spring Security / Nimbus); Keycloak is contacted again only to refresh that cache | a short Keycloak outage does not stop token validation | each service |

## Asynchronous interactions (AMQP, exchange `aisafe.events`)

| # | Interaction | Failure modes | Patterns and values | Rationale | Owner |
|---|---|---|---|---|---|
| A1 | Every service → broker: publishing events, saga commands and replies | broker down; lost confirm; crash between DB commit and publish | Transactional outbox (same DB transaction as the change); dispatcher every **1 s**, batch of 50, publisher confirms with **5 s** timeout; a row is deleted only after the confirm, else retried on the next run | no event is lost or published for a rolled-back change (at-least-once) | each service |
| A2 | Airports replica events (`airports.events.<instance>`, bindings `airport.#`, `route.#`) | consumer exception (e.g. airport not yet present); malformed JSON; replica down for long | Retry **3 attempts**, then DLQ `airports.events.dlq`; malformed JSON straight to the DLQ; queue TTL **24 h** and max length **1000** with dead-lettering; inspect and reprocess procedure (`dlq-reprocessing.md`) | a message that cannot succeed must not block the queue; one queue per replica keeps each replica's backlog while it is down | Afonso |
| A3 | SFO T2 commands (`saga.sfo.t2.commands`, shared by the replicas) | replica crashes while processing; duplicated delivery; compensation overtakes the command; DB down | Competing consumers (another replica takes an unacked command); idempotency record per `eventId` (a duplicate gets the same reply again); a command after its compensation is rejected; Retry **3 attempts**, then DLQ `saga.sfo.t2.dlq` | at-least-once delivery requires idempotent participants; a shared queue lets any replica continue the saga | Afonso |
| A4 | SFO T3 commands (Aircraft & Maintenance) | same as A3 | idempotency, retry then DLQ (values chosen by the owner) | same as A3 | André |
| A5 | SFO replies to the orchestrator (`saga.sfo.replies`) | duplicated or out-of-order replies; orchestrator replica restarts | Retry **3 attempts** (0.5 s, 1 s), then `saga.sfo.replies.dlq`; saga state persisted, so another orchestrator replica resumes or compensates | the orchestrator must survive its own restarts in the middle of a saga | José |

## Bulkhead

The Airports & Routes service keeps unrelated work apart, so that a flood in one kind of work cannot starve the
others:

- replica events (A2) and saga commands (A3) have separate queues and separate listener containers, with their own
  consumer threads;
- the outbox dispatcher (A1) runs on its own thread (`airports-outbox-dispatcher`), away from the HTTP request
  threads;
- each peer (S4) has its own circuit breaker, so one dead peer does not affect the calls to the others.
