# ZipRun Reactive Reassignment Engine — High-Level Design

> One-line pitch: when an agent goes offline mid-shift, the system **observes the failure, reasons about the stranded orders, and queues AI-backed reassignment suggestions for ops** — no spreadsheets, no scheduled polling, no auto-assignment.

---

## 1. Problem and scope

City delivery agents are assigned orders at the start of a shift. The failure mode is **mid-shift unavailability** — a sick day, a flat tyre, a phone dying. Today an ops manager spots it, opens a spreadsheet, and rebalances by hand. Slow, attention-dependent, silent when nobody is watching.

**What we built (sprint 1):** the reactive reassignment loop only. Agent goes OFFLINE → loop fires → suggestions appear on the ops UI → ops accepts or rejects → single writer commits the reassignment.

**Deliberately out of scope** (left as nullable seams in the schema): zones, capacity, weight class, SLA deadlines, full dispatch board.

---

## 2. System context

```mermaid
flowchart LR
    Ops["Ops Floor<br/>(React UI, polling)"]
    Backend["Spring Boot<br/>:8081"]
    DB[(H2 in-memory<br/>swap for Postgres later)]
    LLM["Ollama<br/>:11434<br/>llama3.1:8b"]

    Ops <--> |HTTP poll 1.5-4s| Backend
    Backend <--> DB
    Backend -.async, with timeout + fallback.-> LLM
```

| Surface | Tech | Notes |
|---|---|---|
| Backend | Spring Boot 3.x, Java 17 | `@Async` + `@TransactionalEventListener(AFTER_COMMIT)` is the heart of the loop |
| Persistence | JPA + H2 (in-memory) | One `application.properties` flip swaps to Postgres |
| LLM | Ollama (local) `llama3.1:8b` | Pluggable — `llm.base-url` + `llm.model` env-level swap |
| UI | React 18 + Vite + TypeScript | Polls; switches to faster cadence while the loop is busy |

---

## 3. Component overview

```mermaid
flowchart TB
    subgraph Web["web/  (controllers)"]
        OC[OrderController]
        AC[AgentController]
        SC[SuggestionController]
        AdC[AdminController]
        LC[LogController]
        LSC[LoopStatusController]
    end

    subgraph Service["service/"]
        AS[AssignmentService<br/>SINGLE WRITER for<br/>activeOrderCount + status]
    end

    subgraph Routing["routing/"]
        RS[RoutingService<br/>strategy resolved per call]
        SR[StrategyRegistry]
        RC[RoutingConfig<br/>volatile active name]
        RB[RuleBasedStrategy]
        AI[AiRoutingStrategy]
        CL[CallLLM<br/>Ollama HTTP shim]
        TC[TriggerContext + Recommendation]
    end

    subgraph Loop["loop/"]
        EL[ReassignmentEventListener<br/>@Async @TransactionalEventListener]
        LP[LoopProgressTracker<br/>UI affordance]
        IL[InMemoryLogTail<br/>Logback ring buffer]
    end

    subgraph Domain["domain/ + repo/"]
        EN[Order / Agent / ReassignmentSuggestion]
        RP[JPA repositories]
    end

    OC --> AS
    OC --> RS
    AC --> AS
    SC --> AS
    AdC --> RC
    AdC --> SR
    AS -.publishes AgentWentOfflineEvent.-> EL
    EL --> RS
    EL --> AS
    EL --> LP
    LSC --> LP
    LC --> IL
    RS --> SR
    SR --> RB
    SR --> AI
    AI --> CL
    AI -.fallback on any failure.-> RB
    RS --> RP
    AS --> RP
```

---

## 4. Domain model and state machines

### Entities

```
Order                          Agent                       ReassignmentSuggestion
─────                          ─────                       ──────────────────────
id (string, ORD-XXX)           id (string, AGT-XXX)        id (uuid)
description                    name                        orderId
assignedAgentId  ──┐           activeOrderCount◀──┐        recommendedAgentId
status (enum)      │           status (enum)      │        confidence (0..1)
createdAt          │           zone* nullable     │        reasoning (LLM verbatim)
zone* nullable     │           maxCapacity* null  │        status (enum)
weightClass* null  │                              │        triggerReason (enum)
slaDeadline* null  │                              │        createdAt
                   └───────────► FK ◀─────────────┘
                                                  *single-writer rule
                                                  see ADR-005
```

(`*` columns are sprint-2 seams — nullable on purpose.)

### Order lifecycle

```mermaid
stateDiagram-v2
    [*] --> ASSIGNED : POST /orders
    ASSIGNED --> REASSIGNMENT_PENDING : agent goes offline / async loop
    REASSIGNED --> REASSIGNMENT_PENDING : new holder goes offline (re-replan)
    REASSIGNMENT_PENDING --> REASSIGNED : ops accepts suggestion
    REASSIGNMENT_PENDING --> REASSIGNMENT_PENDING : ops rejects (stays pending)
    ASSIGNED --> DELIVERED : delivered
    REASSIGNED --> DELIVERED : delivered
```

> Both `ASSIGNED` **and** `REASSIGNED` are re-plannable inputs. If an agent who already picked up someone else's recovered order then goes offline themselves, the order strands again and the loop must catch it. (Discovered while testing T-4 with Kiran; see ADR-006.)

### Agent lifecycle

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE
    AVAILABLE --> BUSY : load > 0
    BUSY --> AVAILABLE : load == 0
    AVAILABLE --> OFFLINE : PATCH /agents/{id}/status
    BUSY --> OFFLINE : PATCH /agents/{id}/status
    OFFLINE --> AVAILABLE : PATCH /agents/{id}/status
    note right of OFFLINE
        OFFLINE is "sticky" — reassigning
        away from an offline agent does
        NOT promote them to AVAILABLE.
        Only an explicit PATCH does.
    end note
```

### Suggestion lifecycle

```
PENDING ──accept──▶ ACCEPTED   (reassigns order, single-writer updates both agents)
PENDING ──reject──▶ REJECTED   (order stays REASSIGNMENT_PENDING)
```

`triggerReason` is the **load-bearing field** that threads through the system:
- `INITIAL` — created from `POST /orders/{id}/suggest`. Renders as a blue **Manual** badge in the UI.
- `AGENT_OFFLINE` — created by the async loop. Renders as a purple **Agentic** badge. *This is what makes the loop visible.*

---

## 5. The agentic loop — sequence diagram

```mermaid
sequenceDiagram
    autonumber
    actor Ops
    participant UI as React UI
    participant API as PATCH /agents/{id}/status
    participant AS as AssignmentService
    participant Bus as ApplicationEventPublisher
    participant EL as ReassignmentEventListener<br/>(async, after-commit)
    participant RS as RoutingService
    participant Strat as RoutingStrategy<br/>(rule-based OR ai)
    participant LLM as Ollama
    participant DB as H2

    Ops->>UI: click "Offline" on AGT-005
    UI->>API: PATCH {status: OFFLINE}
    API->>AS: changeAgentStatus(AGT-005, OFFLINE)
    AS->>DB: UPDATE agents SET status=OFFLINE
    AS->>Bus: publish AgentWentOfflineEvent
    API-->>UI: 200 OK  (returns immediately, no LLM wait)

    Note over EL: Spring delivers AFTER_COMMIT, on async executor
    Bus-->>EL: AgentWentOfflineEvent
    EL->>DB: findByAssignedAgentId(AGT-005, [ASSIGNED, REASSIGNED, REASSIGNMENT_PENDING])
    DB-->>EL: 3 stranded orders

    loop for each stranded order
        EL->>EL: dedup? PENDING+AGENT_OFFLINE exists?
        EL->>AS: markPending(orderId)
        EL->>RS: suggest(order, agentOffline(failedId, count))
        RS->>RS: resolve active strategy per-call
        RS->>RS: candidatesFor(): filter OFFLINE/holder/failed<br/>bump by pending-AGENT_OFFLINE projected load
        RS->>Strat: recommend(order, sortedCandidates, ctx)
        alt ai
            Strat->>LLM: HTTP POST /api/generate (8-45s timeout)
            LLM-->>Strat: {"agentId":"...", "confidence":..., "reasoning":"..."}
            Strat->>Strat: validate agentId ∈ candidates
        else rule-based
            Strat->>Strat: sort by load asc, deterministic
        end
        Strat-->>RS: List<Recommendation>
        RS->>DB: INSERT ReassignmentSuggestion (PENDING)
    end

    UI->>API: GET /loop/status (every 1.5s while busy)
    UI->>API: GET /suggestions (every 1.5s while busy)
    Note over UI: Banner stays up + 🤖 reasoning tag<br/>until loop.end clears LoopProgressTracker
```

### Why the loop self-balances

If three orders are stranded, the naive approach picks the same lowest-id agent each time because the DB load doesn't change until ops accepts. The fix: when building the candidate list, **project** each agent's load by the count of already-`PENDING` AGENT_OFFLINE suggestions targeting them. Once the first suggestion goes out to Rahul, his projected load goes up by 1, so the next iteration sees Kiran as the lower-load option. See ADR-006.

---

## 6. Strategy contract and the extensibility seam

```mermaid
classDiagram
    class RoutingStrategy {
        <<interface>>
        +name() String
        +recommend(Order, List~Agent~, TriggerContext) List~Recommendation~
    }
    class RuleBasedStrategy {
        +name() = "rule-based"
    }
    class AiRoutingStrategy {
        -CallLLM llm
        -RuleBasedStrategy fallback
        +name() = "ai"
    }
    class ZoneAffinityStrategy {
        <<sprint-2>>
        +name() = "zone-affinity"
    }

    RoutingStrategy <|.. RuleBasedStrategy
    RoutingStrategy <|.. AiRoutingStrategy
    RoutingStrategy <|.. ZoneAffinityStrategy

    AiRoutingStrategy --> RuleBasedStrategy : fallback on failure

    class StrategyRegistry {
        -Map~String, RoutingStrategy~ byName
        +resolve(name) RoutingStrategy
    }
    class RoutingConfig {
        -volatile String activeStrategy
        +set/getActiveStrategy()
    }
    class RoutingService {
        +suggest(order, ctx) ReassignmentSuggestion
    }
    StrategyRegistry --> RoutingStrategy : collects all beans
    RoutingService --> StrategyRegistry : resolve per call
    RoutingService --> RoutingConfig : read active name per call
```

**The seam for sprint 2:** create `ZoneAffinityStrategy implements RoutingStrategy`, annotate `@Component`, set `name() = "zone-affinity"`. Spring picks it up, `StrategyRegistry` indexes it, ops flips it via `PATCH /admin/routing/strategy` with no restart. **Zero code changes to existing strategies, `RoutingService`, controllers, or the listener.**

---

## 7. Endpoint catalogue

| Method | Path | Purpose |
|---|---|---|
| POST | `/orders` | Create a pre-assigned order (morning manual assignment) |
| GET | `/orders?status=...` | List orders, optionally filtered |
| POST | `/orders/{id}/suggest` | Manual `INITIAL`-trigger suggestion (synchronous; bounded by `llm.timeout-ms`) |
| GET | `/agents` | List the roster |
| PATCH | `/agents/{id}/status` | Flip status. OFFLINE returns immediately + fires the async loop |
| GET | `/suggestions?status=...` | List suggestions |
| PATCH | `/suggestions/{id}` | Accept (reassigns + single-writer updates loads) or reject |
| GET | `/admin/routing/strategy` | Show active + known strategies |
| PATCH | `/admin/routing/strategy` | Flip active strategy at runtime |
| GET | `/loop/status` | UI affordance — which agents currently have a re-plan loop in flight |
| GET | `/logs?since=N&limit=M` | Tail the in-memory ring buffer for the UI's Logs panel |

---

## 8. UI behaviour (the floor)

```
┌──────────────────────────────────────────────────────────────────────────────┐
│ ZipRun Ops   Strategy: [rule-based ▾]   ● polling every 4s    ☰ Logs        │
├──────────────────────────────────────────────────────────────────────────────┤
│ ╔══ 🤖 AI reasoning stranded orders for Deepak Mehta… ════════════════════╗  │  ← banner
│ ╚══════════════════════════════════════════════════════════════════════════╝  │   (shown while
├───────────────────┬──────────────────────────────────────────────────────────┤    loop busy)
│ Agents            │ Pending suggestions (3)                                   │
│ ─────────         │ ─────────                                                 │
│ Priya BUSY [Off]  │ ┌────────────────────────────────────────────────────┐   │
│ Rahul AVAIL[Off]  │ │ ORD-004  Documents…              [🤖 Agentic]      │   │
│ Ananya BUSY[Off]  │ │ Was held by Deepak Mehta                            │   │
│ Kiran AVAIL[Off]  │ │ Recommended  Kiran Nair  ████░░ 85%                 │   │
│ Deepak ⟳ reason…  │ │ ┃ "Lowest load and available status"  ← verbatim   │   │
│         OFFLINE   │ │   [Accept]   [Reject]                               │   │
│                   │ └────────────────────────────────────────────────────┘   │
└───────────────────┴──────────────────────────────────────────────────────────┘
                                                                              ▲
┌── Logs panel (dark, fixed bottom, toggle via ☰ Logs) ──────────────────────┘
│ 13:00:14 INFO  h.p.l.ReassignmentEventListener   loop.start agent=AGT-005 stranded=3
│ 13:00:14 DEBUG h.p.r.AiRoutingStrategy           ai.prompt order=ORD-004 prompt=...
│ 13:00:17 DEBUG h.p.r.AiRoutingStrategy           ai.response order=ORD-004 raw={"agentId":...}
│ 13:00:21 INFO  h.p.l.ReassignmentEventListener   loop.end agent=AGT-005 created=3 skipped=0
```

**Polling cadence is adaptive:** 4s idle, 1.5s while `LoopProgressTracker` reports a busy agent. The header line shows which mode you're in.

**Optimistic UI:** the moment you click "Offline", a 12s optimistic flag is set so the banner and per-row tag appear *before* the first server poll catches the busy state. The server's real `/loop/status` then takes over and extends the indicator for as long as the loop is actually running.

---

## 9. Resilience design

| Failure mode | What happens |
|---|---|
| Ollama down / connect-refused | `CallLLM` throws, `AiRoutingStrategy` falls back to rule-based, `WARN ai.fallback` logged |
| LLM hallucinates an `agentId` not in the candidate set | Validation rejects it, fallback to rule-based + warning logged |
| LLM response unparseable | Same path |
| LLM call exceeds `llm.timeout-ms` | HTTP timeout → same path |
| LLM picks a higher-load agent than necessary | Suggestion still produced (operator decides), `WARN ai.suboptimal` logged so the UI's log panel surfaces it |
| Every other agent is OFFLINE | Suggestion persisted with `recommendedAgentId=null`, reasoning *"No eligible agent — escalate manually"* → UI shows red **Escalation** badge with Accept button disabled |
| Same OFFLINE event re-fires (PATCH twice) | `AssignmentService` short-circuits if `previous == OFFLINE` |
| Loop legitimately re-runs (AVAILABLE→OFFLINE) on same orders | `ReassignmentEventListener` dedups by `(orderId, PENDING, AGENT_OFFLINE)` and skips |
| One order throws inside the loop | Per-order try/catch + independent transactions — other orders still get their suggestions |

---

## 10. What's intentionally absent from sprint 1

- **Zones / capacity / SLA / weight class** — schema seams exist (nullable columns) but no logic.
- **Auto-assignment** — the system *never* commits a reassignment without ops accepting. By design.
- **Recovery of orders already physically picked up** by the offline agent (the rider literally has the package). Out of routing scope — physical hand-off problem.
- **Full dispatch board** — visibility enhancement, not a correctness requirement. Deferred so the agentic loop ships clean.
- **WebSockets / SSE for the floor UI** — polling is fine for the floor, and dropped connections are noisier than a 1.5s tick.

See `ADR.md` for the *why* behind each of these.
