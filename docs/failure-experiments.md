# Failure experiments (A3 WP3)

Two experiments, run in the group's k3s cluster (namespace `aisafe`) with the observability stack of
`k8s/observability/`. Each one states the hypothesis, the steady state, the injected fault, the observed behaviour
and the evidence. The *Observed* and *Evidence* sections are filled in when the experiment is run.

Load used by both: a loop that starts one SFO Saga per second through the Flight Operations API (Postman runner
or `curl` in a loop) for the whole experiment, with routes and departures spread so that most sagas succeed.

## Steady state (both experiments)

Measured in Grafana ("AISafe overview") and Prometheus during 5 minutes before the fault:

| Indicator | Expected value |
|---|---|
| sagas started vs ended (completed + compensated) | equal, within a few seconds |
| sagas left in `PENDING` | 0 |
| departure slots `RESERVED` vs operations `SCHEDULED` | equal (no slot without a flight, no flight without a slot) |
| depth of `saga.sfo.t2.commands` | close to 0 |
| messages in `airports.events.dlq` and `saga.sfo.t2.dlq` | 0 |
| p95 latency of the APIs | below 500 ms (alert `HighP95Latency` not firing) |

---

## Experiment 1: stopping a participant instance in the middle of an SFO Saga

**Participant stopped:** one replica of Airports & Routes (step T2). The T2 command queue is shared by the replicas,
and a command is acknowledged only after its local transaction commits.

**Hypothesis.** When the replica is killed while it holds T2 commands that are not yet acknowledged, the broker
gives those commands to the remaining replicas. Every saga in progress still ends (completed or compensated), no
saga stays `PENDING`, and no slot is reserved twice for the same saga. A command the killed replica had already
committed but not yet acknowledged is processed again and answered with the stored reply.

**Fault.**

```bash
kubectl -n aisafe get pods -l app=airports -o wide
date -u +%FT%TZ                                    # fault start
kubectl -n aisafe delete pod airports-0 --grace-period=0 --force
```

The StatefulSet recreates `airports-0`; the experiment ends when it is ready again.

**What to observe.**

- `saga.sfo.t2.commands`: unacked messages of the killed consumer return to *Ready* and are taken by
  `airports-1`/`airports-2`;
- logs (Loki): `{app="airports"} |= "duplicate command"` (a redelivered command that had been committed);
- for one saga that was in T2 at the fault: its trace in Jaeger (T2 span on one replica that ends without a
  reply, then a T2 span on another replica) and its log lines by `sagaId`;
- after the experiment: `RESERVED` slots equal to `SCHEDULED` operations; no saga in `PENDING`.

**Observed.** *(to fill in)*

**Evidence.** *(to fill in: fault timestamp, traceId and sagaId of a redelivered saga, Grafana captures of queue
depth and saga counters, Loki query and result)*

---

## Experiment 2 (F3): complete unavailability of Airports & Routes for 2 minutes

**Hypothesis.**

- Query side of Flight Operations: keeps answering with the last known airport and route data, marked as stale in
  a response header.
- Command side: refuses new SFO Sagas with 503 while Airports & Routes is down.
- The Flight Operations circuit breakers for Airports & Routes open (55% of 18 calls), and the alert
  `CircuitBreakerOpen` fires after 1 minute open.
- Sagas already in progress do not lose their T2 commands: the commands wait in the durable queue (depth rises)
  and are processed when the replicas come back; each saga ends completed or compensated, depending on the
  orchestrator's timeout.
- Replica events published meanwhile wait in each replica's own queue and are applied after the restart (TTL 24 h).
- After recovery: readiness probes pass, the breakers go half-open and then closed, the alert resolves, and the
  steady state is back within a few minutes. Nothing ends in a DLQ.

**Fault.**

```bash
date -u +%FT%TZ                                    # fault start
kubectl -n aisafe scale statefulset airports --replicas=0
sleep 120
kubectl -n aisafe scale statefulset airports --replicas=3
date -u +%FT%TZ                                    # fault end
kubectl -n aisafe rollout status statefulset airports
```

**What to observe.**

- HTTP status of new SFO requests during the fault (503) and the stale header on queries;
- `resilience4j_circuitbreaker_state` of Flight Operations for Airports & Routes, and the Prometheus *Alerts* page
  (pending, then firing, then resolved);
- depth of `saga.sfo.t2.commands` and of `airports.events.<instance>` during and after the fault;
- time from the end of the fault until the steady state is back.

**Observed.** *(to fill in)*

**Evidence.** *(to fill in: fault start and end timestamps, traceId of a saga that waited for T2, captures of the
breaker panel, queue depth and alert, example stale response with its headers)*
