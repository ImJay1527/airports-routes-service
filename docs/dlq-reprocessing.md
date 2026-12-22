# Dead-letter queues: inspect and reprocess

A message ends in a dead-letter queue (DLQ) when the listener gives up on it:

- after 3 attempts (Spring AMQP retry) for a processing error, for example a `route.created` event whose
  airport does not exist on this replica, or the database being down;
- at once for a malformed message (invalid JSON, a T2 command without `sagaId` or `eventId`);
- when it waits longer than the queue TTL (24 h) or the replica queue goes over 1000 messages.

| DLQ | Fed by | Original queue(s) |
|---|---|---|
| `airports.events.dlq` | replica event queues (DLX `aisafe.dlx`) | `airports.events.<instance>`, one per replica |
| `saga.sfo.t2.dlq` | SFO Saga T2 command queue (DLX `aisafe.dlx`) | `saga.sfo.t2.commands` |

RabbitMQ adds an `x-death` header when it dead-letters a message, with the queue it came from, the original
routing key, the reason (`rejected`, `expired`, `maxlen`) and a count. Reprocessing uses that header to send the
message back to exactly that queue through the default exchange, so a replica event is not delivered again to
every replica.

## Procedure

Both endpoints need an access token with the `ADMIN` role (Keycloak realm `aisafe`, e.g. `admin.user`) and
accept only the two DLQs above (any other queue gives 404).

1. **See that something is there.** Grafana / RabbitMQ management UI: message count of the DLQ above 0.
2. **Inspect** (nothing is consumed: the messages are read and put back):

   ```bash
   curl -H "Authorization: Bearer $TOKEN" \
     "$AIRPORTS/api/admin/dlq/airports.events.dlq?limit=20"
   ```

   Each entry shows `eventId`, `eventType`, `originalQueue`, `originalRoutingKey`, `reason`, `deathCount` and
   the `payload`. Use the `eventId` to find the failure in the logs (Loki: `{app="airports-routes-service"} |=
   "<eventId>"`) and the trace in Jaeger.
3. **Fix the cause first.** Reprocessing a message whose cause is still there only sends it round the retries
   and back to the DLQ (for example: create the missing airport on that replica, or wait for the database).
4. **Reprocess:**

   ```bash
   curl -X POST -H "Authorization: Bearer $TOKEN" \
     "$AIRPORTS/api/admin/dlq/airports.events.dlq/reprocess?limit=100"
   # {"queue":"airports.events.dlq","reprocessed":1}
   ```

   Each message is removed from the DLQ only after the broker confirms the republish (publisher confirms). If
   the broker fails in the middle, the message stays in the DLQ and the call fails; it can be repeated.
5. **Check:** the DLQ count is back to 0 and the replica holds the data (e.g. `GET /api/flight-routes/<routeId>`
   answers with `X-Data-Source: local`).

Reprocessing is safe to repeat: replica events are applied idempotently (an existing route is not created twice)
and T2 commands are deduplicated by `eventId` (a repeated command gets the reply it got the first time).

For `saga.sfo.t2.dlq`, look up the `sagaId` in Flight Operations before reprocessing. If that saga was already
compensated, do **not** reprocess its T2 command: the compensation found no slot to release, so the late command
would reserve a slot that nothing releases. Drop that message instead (RabbitMQ management UI, queue
`saga.sfo.t2.dlq`, *Get messages* with *Reject requeue false*; the DLQ has no DLX, so it is discarded).
