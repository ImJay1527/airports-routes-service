# Failure experiments (A3 WP3)

Both experiments are automated in the flight-operations-service repository and run on the system deployed by its
`./k8s/deploy.sh` (namespace `aisafe`, with the observability stack of `k8s/observability/`):

```bash
python3 k8s/experiments.py participant   # Experiment 1
python3 k8s/experiments.py airports      # Experiment 2 (F3)
```

Each script measures the steady state, injects the fault, checks its hypothesis (exit code 1 if it does not hold),
always starts the stopped service again, and writes what it observed, with UTC times, saga ids and trace ids, to
`evidence/`. Take the Grafana and Jaeger captures right after each run: Jaeger keeps traces in memory and loses them
if it restarts.

**Steady state** (measured by both scripts before the fault): 5 SFO sagas started through the API all end
`SCHEDULED`, and the queries of Flight Operations answer `200` without the `X-Data-Stale` header. In Grafana
("AISafe overview"): saga counters with started equal to completed, queue depth close to 0, no breaker open, p95
below 500 ms.

---

## Experiment 1: a participant stops in the middle of an SFO saga

**Participant stopped:** Aircraft & Maintenance (step T3), deployment `aircraft-maintenance-service` with 2
replicas.

**Hypothesis.** Stopping one instance goes unnoticed, because the other one handles its commands. With no instance
at all, the sagas wait in `AWAITING_T3` (the command waits in a durable queue) and end by themselves when an
instance is back. In both cases no aircraft is reserved twice and no flight stays `PENDING`.

**Faults injected by the script.**

| Fault | What the script does | What it checks |
|---|---|---|
| A: one instance killed while sagas run | starts 20 sagas for the same aircraft, one every 0.25 s, and force-deletes one of the two pods after the 7th | all 20 are accepted and end `SCHEDULED`; the aircraft is reserved once per saga |
| B: no instance for 40 s | scales the deployment to 0, starts 5 sagas, waits 40 s, scales back to 2 | the 5 sagas are accepted and wait in `AWAITING_T3`; 40 s later they still wait (nothing lost or given up); after the restart they end `SCHEDULED` by themselves, with no double reservation |

**Captures to take.** Grafana: saga counters and the depth of the T3 command queue during fault B. Jaeger: the
trace of one saga that waited in fault B (its T3 span starts only after the restart). Loki: the log lines of that
saga by `sagaId`.

**Observed.** *(to fill in from `evidence/`)*

**Evidence.** *(to fill in: fault timestamps, sagaId and traceId of a saga that waited, captures)*

---

## Experiment 2 (F3): complete unavailability of Airports & Routes for 2 minutes

**Service stopped:** Airports & Routes, deployment `airports-routes-service` with 2 replicas, scaled to 0 for
120 s.

**Hypothesis.**

- The queries of Flight Operations go on answering `200` with the last known data, marked with the header
  `X-Data-Stale: airports-routes-service`.
- New SFO sagas are refused with `503` (with `Retry-After`) and leave no flight behind.
- The circuit breaker `airports-routes` of Flight Operations opens, and the alert `CircuitBreakerOpen` fires after
  1 minute open.
- When the service is back, everything returns to normal without anybody doing anything.

**What the script does and checks.** It queries and tries to start a saga every second during the outage, and every
2 s while the service starts again. It checks:

- every query during the outage answers `200`;
- after the first 15 s (the time Flight Operations needs to notice), the queries are marked stale;
- every new saga is refused with `503`, and the number of flights does not change;
- the system goes back to normal by itself, and the sagas accepted afterwards end.

Shortly before the end of the outage, it also records the breaker state and the alerts from Prometheus.

**Captures to take.** Grafana: the open-breakers panel and the request and error rates of Flight Operations during
the outage. Prometheus (*Alerts* page): `CircuitBreakerOpen` pending, then firing, then resolved. To see it firing
for longer than the script's 2 minutes, keep the service down for about 4 minutes. Example of a stale response,
with its headers.

**Observed.** *(to fill in from `evidence/`)*

**Evidence.** *(to fill in: outage start and end, breaker state and alerts recorded by the script, captures)*
