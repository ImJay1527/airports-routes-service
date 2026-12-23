# Central observability (A3 WP2)

One stack for the whole system, in the `aisafe` namespace:

| Component | Service | What for |
|---|---|---|
| Prometheus | `prometheus:9090` | metrics of every annotated pod, queue depth from RabbitMQ, the 3 alerts |
| Loki + Promtail | `loki:3100` | JSON logs of every pod in `aisafe` (Promtail runs on each node) |
| Jaeger | `jaeger:4318` (OTLP/HTTP), `jaeger:16686` (UI) | distributed traces |
| Grafana | `grafana:3000` | dashboard "AISafe overview"; Prometheus, Loki and Jaeger data sources |

## Deploy

```bash
cp secret.template.yaml secret.yaml   # set the Grafana admin password; secret.yaml is not committed
kubectl apply -f secret.yaml
kubectl apply -f jaeger.yaml -f prometheus.yaml -f loki.yaml -f grafana.yaml
kubectl -n aisafe port-forward svc/grafana 3000      # Grafana, user admin
kubectl -n aisafe port-forward svc/prometheus 9090   # Prometheus: Status > Targets, Alerts
kubectl -n aisafe port-forward svc/jaeger 16686      # Jaeger UI
```

## What each service has to provide

1. **Pod annotations**, so Prometheus scrapes it:

   ```yaml
   prometheus.io/scrape: "true"
   prometheus.io/path: "/actuator/prometheus"
   prometheus.io/port: "<http port>"
   prometheus.io/scheme: "https"   # or http
   ```

2. **Traces** to `MANAGEMENT_OTLP_TRACING_ENDPOINT=http://jaeger:4318/v1/traces`.
3. **Logs**: one JSON object per line on stdout, with `level`, `traceId` and `sagaId` fields (empty when there
   is none). Promtail keeps `level`, `app`, `pod` and `container` as labels.
4. **Metric names** used by the dashboard and the alerts:

   | Metric (Micrometer name) | Type | From |
   |---|---|---|
   | `http.server.requests` | timer with histogram buckets (`management.metrics.distribution.percentiles-histogram.http.server.requests=true`) | every service (Spring Boot) |
   | `resilience4j.circuitbreaker.state` | gauge | every service using Resilience4j (`resilience4j-spring-boot3` + actuator) |
   | `sfo.saga.started`, `sfo.saga.completed`, `sfo.saga.compensated` | counters | Flight Operations (SFO Saga orchestrator) |
   | `sfo.saga.duration` | timer with histogram buckets | Flight Operations, from start to completion or end of compensation |

5. **Queue depth** comes from RabbitMQ itself: the `rabbitmq_prometheus` plugin on port 15692 of the
   `rabbitmq` Service (`rabbitmq-plugins enable rabbitmq_prometheus`).

## Alerts (prometheus.yaml, `alerts.yml`)

| Alert | Expression (summary) | For |
|---|---|---|
| `SagaCompensationRateHigh` | compensated / started over 5 min > 5% | - |
| `CircuitBreakerOpen` | any `resilience4j_circuitbreaker_state{state="open"}` = 1 | 1 min |
| `HighP95Latency` | p95 of `http_server_requests` per service (actuator excluded) > 500 ms | 2 min |

Firing alerts show in Prometheus (Alerts page) and can be shown in Grafana (Alerting > Alert rules, data source
Prometheus).
