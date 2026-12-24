# GAUM Saga: Ground Aircraft for Unscheduled Maintenance (design)

**Status:** designed, not implemented (A3 WP1 b). Rows marked *must* are requirements on the SFO steps
for GAUM to be safe. Sequence diagram: `diagrams/8-gaum-choreography.mmd`.

When an unscheduled maintenance record is created for an aircraft instance, the aircraft becomes `GROUNDED`, every
future flight operation assigned to it is cancelled (no reassignment) and the airport slots of those operations are
released. There is no coordinator: each service reacts to the domain events of the others on the topic exchange
`aisafe.events`, as the services already do for replication in A2.

## Events

All events go through the transactional outbox of their publisher (the same mechanism as today), carry an `eventId`
for deduplication and the `gaumId` of the saga, and propagate the W3C trace context in the AMQP headers, so that the
whole saga is one trace in Jaeger and one `sagaId` in the logs (the `gaumId` is put in the `sagaId` MDC field).

| Event (routing key) | Publisher | Consumers | Payload (besides `eventId`, `gaumId`, `occurredAt`) |
|---|---|---|---|
| `aircraft.grounded` | Aircraft & Maintenance | Flight Operations | `registration`, `maintenanceId`, `groundedAt` |
| `flight.cancelled` (existing, `reason = GROUNDED`) | Flight Operations | Airports & Routes, Aircraft & Maintenance, FlightOps read models | existing fields + `sfoSagaId`, `reason` |
| `airport.slot.released` | Airports & Routes | Airports replicas (read models), observability | `sfoSagaId`, `airportIata`, `slotHour` |
| `aircraft.returned.to.service` | Aircraft & Maintenance | Flight Operations (read models only) | `registration`, `maintenanceId` |

`flight.cancelled` already exists. The design adds two fields: `reason`, so consumers can tell a grounding from a
cancellation requested by a user, and `sfoSagaId`, because Airports & Routes keys each departure slot by the SFO
saga that reserved it. Both are additive: the current consumers ignore unknown fields
(`@JsonIgnoreProperties(ignoreUnknown = true)`), so no event version bump is needed.

## Local transactions per service

| Step | Service | Triggered by | Local transaction | Publishes | Type |
|---|---|---|---|---|---|
| L1 | Aircraft & Maintenance | `POST` unscheduled maintenance | Append to the aircraft event stream, with the expected version: `MaintenanceRecorded`, `AircraftGrounded`, and `ReservationReleased` for each reservation after `groundedAt` | `aircraft.grounded` | **pivot** |
| L2 | Flight Operations | `aircraft.grounded` | Every `PENDING` or `SCHEDULED` operation of that aircraft departing after `groundedAt` becomes `CANCELLED` (reason `GROUNDED`), in one transaction | one `flight.cancelled` per operation | retriable |
| L3 | Airports & Routes | `flight.cancelled` with `reason = GROUNDED` | Release the departure slot reserved by `sfoSagaId` (`DepartureSlotReservation` goes to `RELEASED`) | `airport.slot.released` | retriable |
| (L4) | Aircraft & Maintenance | `flight.cancelled` | Release the reservation of that flight: already done in L1, so it only confirms (idempotent) | none | retriable |

**Why L1 is the pivot.** Grounding is a safety decision taken by a maintenance engineer. Once it is recorded, the
rest of the saga must go forward. Undoing it automatically because a slot could not be released would let a
grounded aircraft fly. L1 releases the aircraft's own reservations in the same append: the aircraft service owns
them, so it does not need to wait for Flight Operations.

**Why L2 and L3 are retriable and have no compensation.** Cancelling an operation and releasing a slot can always
succeed eventually: they do not depend on any business condition that could reject them. A failure is technical
(database or broker down), so the answer is retry, then DLQ and reprocessing (`docs/dlq-reprocessing.md`), not
compensation. Both steps are idempotent:

- L2 skips operations that are already `CANCELLED`;
- L3 releasing an already released slot changes nothing;
- duplicated messages are dropped by `eventId`.

## Compensations

| Step | Compensation | When |
|---|---|---|
| L1 | `AircraftReturnedToService` appended to the stream, publishing `aircraft.returned.to.service` | only by an explicit operator decision (the maintenance record was created by mistake, or the maintenance is done) |
| L2 | none: cancelled operations are **not** reinstated; the planner schedules them again with new SFO Sagas, which check slots, turnaround and maintenance again | - |
| L3 | none: the slot may already have been given to another flight; a rescheduled operation reserves a new one in its SFO Saga | - |

## Interaction with SFO Sagas in progress (lack of isolation)

| Situation | What happens | Countermeasure |
|---|---|---|
| SFO Saga reaches T3 after L1 | T3 must refuse an aircraft that is `GROUNDED`; the SFO Saga compensates T2 (slot released) and T1 | semantic lock: the `GROUNDED` state of the aggregate |
| SFO Saga passed T3 before L1 but has not done T4 | L2 cancels the `PENDING` operation; before T4 the orchestrator must re-read the operation; finding it `CANCELLED`, it compensates T2 instead of scheduling | re-reading values before the pivot of the SFO Saga |
| L3 arrives before the T2 command of that SFO Saga (out-of-order delivery) | the late T2 command is rejected with "Saga already compensated" and reserves nothing (implemented in Airports & Routes) | idempotency record per saga |
| Two engineers ground the same aircraft at the same time | only one append wins the expected stream version; the second gets a conflict and sees the aircraft already `GROUNDED` | optimistic concurrency on the event stream |

## Completion and monitoring

A choreography has no single place that knows when the saga has finished. Instead:

- every event and log line carries the `gaumId`, and the trace context flows through the AMQP headers, so the
  whole saga appears as one trace in Jaeger and can be filtered by `sagaId` in Loki;
- metrics: `gaum.started` (Aircraft & Maintenance), `gaum.flights.cancelled` (Flight Operations) and
  `gaum.slots.released` (Airports & Routes);
- a message stuck in a DLQ is the only way the saga can stop half-way, and it is visible in the queue depth panel.

## Orchestration (SFO) versus choreography (GAUM)

| | SFO: orchestrated | GAUM: choreographed |
|---|---|---|
| Nature of the request | a **request** that may be refused (route inactive, no slot, aircraft busy, rule R2) | a **fact** that has already happened and cannot be refused |
| Outcome | success or compensation in reverse order (T3, T2, T1) | always goes forward after the pivot; failures are retried |
| Who needs the result | the user waits for `SCHEDULED` or `REJECTED` | nobody waits; the engineer only records the maintenance |
| Shape | linear, 1 operation, 3 participants, ordered steps | fan-out: 1 grounding gives N cancellations and N slot releases |
| Saga state | persisted by the orchestrator (resume or compensate after a restart) | spread over the participants' own data; no saga table |
| Coupling | orchestrator knows every participant and their commands | each service only knows the events it reacts to; a new consumer (e.g. crew notification) needs no change in the publisher |
| Visibility | one state machine shows where each saga is | needs correlation (`gaumId`, traces) to follow it |

**Why each style fits its case.** SFO needs a decision that spans three services and can fail at T2 or T3. When it
fails, the earlier steps must be undone in a precise order, with timeouts, and the user expects one answer.
That logic belongs in one place, the orchestrator, with persisted state.

GAUM has no decision to make after the grounding: every later step must simply happen, as many times as there are
affected flights, and none of them can veto the others. A coordinator would add a central component and a saga
table without making any decision. Domain events let each service apply its own consequence of the grounding, and
they fit the event-driven style the services already use.
