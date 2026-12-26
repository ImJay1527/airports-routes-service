# GAUM Saga: Ground Aircraft for Unscheduled Maintenance (design)

**Status:** designed, not implemented (A3 WP1 b). Sequence diagram: `diagrams/8-gaum-choreography.mmd`. Rows marked
*must* are requirements on the SFO steps for GAUM to be safe.

When an unscheduled maintenance record is created for an aircraft instance, the aircraft becomes `GROUNDED`, every
future flight operation assigned to it is cancelled (no reassignment) and the airport slots of those operations are
released. There is no GAUM coordinator: Aircraft & Maintenance announces the grounding with a domain event on the
topic exchange `aisafe.events`, and Flight Operations reacts to it by cancelling the operations.

The release of the slots reuses what the system already does for **any** cancelled flight. The SFO orchestrator
consumes `flight.cancelled` and gives back what that flight's saga reserved, with the existing compensation commands
`ReleaseAircraft` and then `ReleaseSlot` (see `service-contracts.md`, "Cancelling a scheduled flight"). Airports &
Routes therefore does **not** consume `flight.cancelled` itself: each slot is released once, by the saga that
reserved it, whether the flight was cancelled by a user or by a grounding.

## Events and messages

All of them go through the transactional outbox of their publisher, carry an `eventId` for deduplication and
propagate the W3C trace context in the AMQP headers. The GAUM events also carry the `gaumId`, which goes in the
`sagaId` log field, so the grounding and its cancellations can be followed in Jaeger and Loki.

| Event / message (routing key) | Publisher | Consumers | Payload (besides `eventId`, `occurredAt`) |
|---|---|---|---|
| `aircraft.grounded` (new) | Aircraft & Maintenance | Flight Operations | `gaumId`, `registration`, `maintenanceId`, `groundedAt` |
| `flight.cancelled` (existing) | Flight Operations | SFO orchestrator (`saga.sfo.flight-cancelled`), read models | existing fields + `reason` (`GROUNDED`), `gaumId` |
| `ReleaseAircraft` command (`saga.sfo.t3.compensate`, existing) | SFO orchestrator | Aircraft & Maintenance | `sagaId` of the flight's SFO saga, `aircraftRegistration`, `flightNumber`, `reason` |
| `ReleaseSlot` command (`saga.sfo.t2.compensate`, existing) | SFO orchestrator | Airports & Routes | `sagaId` of the flight's SFO saga |
| T2 / T3 replies (existing) | participants | SFO orchestrator | result `RELEASED` |
| `aircraft.returned.to.service` (new) | Aircraft & Maintenance | Flight Operations (read models only) | `gaumId`, `registration`, `maintenanceId` |

The two fields added to `flight.cancelled` are additive. The current consumers ignore unknown fields
(`@JsonIgnoreProperties(ignoreUnknown = true)`), so no event version bump is needed.

## Local transactions per service

| Step | Service | Triggered by | Local transaction | Publishes | Type |
|---|---|---|---|---|---|
| L1 | Aircraft & Maintenance | `POST` unscheduled maintenance | Append to the aircraft event stream, with the expected version: `MaintenanceRecorded`, `AircraftGrounded` | `aircraft.grounded` | **pivot** |
| L2 | Flight Operations | `aircraft.grounded` | Every `PENDING` or `SCHEDULED` operation of that aircraft departing after `groundedAt` becomes `CANCELLED` (reason `GROUNDED`), in one transaction | one `flight.cancelled` per operation | retriable |
| L3 | Flight Operations (SFO orchestrator) | `flight.cancelled` | For the SFO saga of that flight: send `ReleaseAircraft`, and after its reply `ReleaseSlot` (existing cancellation path) | the two commands | retriable |
| L4 | Aircraft & Maintenance | `ReleaseAircraft` | Append `ReservationReleased` for that flight | T3 reply `RELEASED` | retriable |
| L5 | Airports & Routes | `ReleaseSlot` | The `DepartureSlotReservation` of that `sagaId` goes to `RELEASED` (existing T2 compensation) | T2 reply `RELEASED` | retriable |

**Why L1 is the pivot.** Grounding is a safety decision taken by a maintenance engineer. Once it is recorded, the
rest of the saga must go forward. Undoing it automatically because a slot could not be released would let a
grounded aircraft fly.

**Why L2 to L5 are retriable and have no compensation.** Cancelling an operation and releasing its reservations can
always succeed eventually: they do not depend on any business condition that could reject them. A failure is
technical (database or broker down), so the answer is retry, then DLQ and reprocessing (`docs/dlq-reprocessing.md`),
not compensation. All of them are idempotent:

- L2 skips operations that are already `CANCELLED`;
- L4 and L5 releasing something already released change nothing;
- a repeated command gets the reply it got the first time (deduplication by `eventId`).

## Compensations

| Step | Compensation | When |
|---|---|---|
| L1 | `AircraftReturnedToService` appended to the stream, publishing `aircraft.returned.to.service` | only by an explicit operator decision (the maintenance record was created by mistake, or the maintenance is done) |
| L2 | none: cancelled operations are **not** reinstated; the planner schedules them again with new SFO Sagas, which check slots, turnaround and maintenance again | - |
| L3 to L5 | none: the aircraft window or the slot may already have been given to another flight; a rescheduled operation reserves new ones in its SFO Saga | - |

## Interaction with SFO Sagas in progress (lack of isolation)

| Situation | What happens | Countermeasure |
|---|---|---|
| SFO Saga reaches T3 after L1 | T3 must refuse an aircraft that is `GROUNDED`; the SFO Saga compensates T2 (slot released) and T1 | semantic lock: the `GROUNDED` state of the aggregate |
| SFO Saga passed T3 before L1 but has not done T4 | L2 cancels the `PENDING` operation; before T4 the orchestrator must re-read the operation; finding it `CANCELLED`, it compensates T3 and T2 instead of scheduling | re-reading values before the pivot of the SFO Saga |
| `ReleaseSlot` reaches Airports & Routes before the T2 command of that saga (out-of-order delivery) | the late T2 command is rejected with "Saga already compensated" and reserves nothing (implemented in Airports & Routes) | idempotency record per saga |
| Two engineers ground the same aircraft at the same time | only one append wins the expected stream version; the second gets a conflict and sees the aircraft already `GROUNDED` | optimistic concurrency on the event stream |

## Completion and monitoring

A choreography has no single place that knows when the GAUM saga has finished. Instead:

- the `gaumId` is in `aircraft.grounded`, in every `flight.cancelled` it causes and in the log lines of L1 to L3, and
  the trace context flows through the AMQP headers; each release (L3 to L5) is also visible as the cancellation
  path of its own SFO saga;
- metrics: `gaum.started` (Aircraft & Maintenance) and `gaum.flights.cancelled` (Flight Operations), next to the
  existing saga metrics;
- a message stuck in a DLQ is the only way the saga can stop half-way, and it is visible in the queue depth panel.

## Orchestration (SFO) versus choreography (GAUM)

| | SFO: orchestrated | GAUM: choreographed |
|---|---|---|
| Nature of the request | a **request** that may be refused (route inactive, no slot, aircraft busy, rule R2) | a **fact** that has already happened and cannot be refused |
| Outcome | success or compensation in reverse order (T3, T2, T1) | always goes forward after the pivot; failures are retried |
| Who needs the result | the user waits for `SCHEDULED` or `REJECTED` | nobody waits; the engineer only records the maintenance |
| Shape | linear, 1 operation, 3 participants, ordered steps | fan-out: 1 grounding gives N cancellations |
| Saga state | persisted by the orchestrator (resume or compensate after a restart) | spread over the services' own data; no GAUM saga table |
| Coupling | orchestrator knows every participant and their commands | Aircraft & Maintenance only publishes the fact; it does not know who reacts, and a new consumer (e.g. crew notification) needs no change in it |
| Visibility | one state machine shows where each saga is | needs correlation (`gaumId`, traces) to follow it |

**Why each style fits its case.** SFO needs a decision that spans three services and can fail at T2 or T3. When it
fails, the earlier steps must be undone in a precise order, with timeouts, and the user expects one answer.
That logic belongs in one place, the orchestrator, with persisted state.

GAUM has no decision to make after the grounding: every later step must simply happen, as many times as there are
affected flights, and none of them can veto the others. A GAUM coordinator would add a central component and a
saga table without making any decision, so the grounding is announced as an event and Flight Operations reacts to
it.

The releases are the exception, and the design reuses the orchestrator for them on purpose. The reservations belong
to the SFO saga that made them, and that saga already knows how to give them back when its flight is cancelled.
Doing it there means one path for every cancellation, with no second consumer releasing the same slot.
