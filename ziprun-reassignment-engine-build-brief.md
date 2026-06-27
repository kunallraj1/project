# ZipRun — Reactive Reassignment Engine: Build Brief

> Hand this file to Claude (or Claude Code) as the working spec. Build it **task by task** in the order T-1 → T-6. After finishing each task, write the matching ADR entry while the reasoning is fresh, then move on. Don't build sprint 2/3 features — only leave the seams for them.

You are a senior backend engineer building a Spring Boot + React system. Favour clean state machines, a small number of well-named seams, and correctness over feature breadth. When a decision has alternatives, pick one, implement it, and note the tradeoff for the ADR.

---

## 1. Context

ZipRun runs city delivery agents. Orders are manually assigned at the start of a shift. The problem is mid-shift failure: an agent calls in sick, a bike breaks down, someone goes unavailable while holding orders. Today an ops manager notices, opens a spreadsheet, and reassigns by hand — slow, attention-dependent, and it fails silently when nobody is watching.

We are building the **reactive reassignment loop only**. When an agent goes offline, the system spots the affected orders, runs routing, and queues AI-backed reassignment suggestions for ops to approve — without anyone clicking a button. Ops always makes the final call; the system never auto-assigns.

Out of scope this sprint (leave seams, don't build): zones, capacity constraints, weight classes, SLA deadlines, full dispatch board.

---

## 2. Tech stack

- **Backend:** Spring Boot 3, Java 17+, Spring Data JPA, H2 in-memory DB (fast to seed/run; swappable for Postgres via config).
- **Async:** Spring `ApplicationEventPublisher` + `@EventListener` + `@Async`. Not a scheduled poller — the loop fires because state changed, not because a timer ticked.
- **LLM:** use the provided `callLLM(String prompt)` utility (Addendum B — Gemini/Groq/Ollama wire format). Prompt construction, parsing, validation, and fallback are ours to write.
- **Frontend:** React 18 + Vite. Polling for updates (no websockets needed for the floor).

---

## 3. Domain model (T-1)

Model the **state machines first**; the transitions matter more than the field list. Use enums for every status. Add nullable placeholder fields for sprint 2 now — a nullable column costs nothing today; a migration costs a sprint.

### Order
| field | type | notes |
|---|---|---|
| id | string | e.g. `ORD-001` |
| description | string | free text |
| assignedAgentId | string (FK → Agent) | current holder |
| status | enum | see machine below |
| createdAt | timestamp | |
| zone | string, **nullable** | sprint-2 seam |
| weightClass | string, **nullable** | sprint-2 seam |
| slaDeadline | timestamp, **nullable** | sprint-2 seam |

Order status machine:
```
ASSIGNED ──agentOffline / suggest──▶ REASSIGNMENT_PENDING ──suggestion accepted──▶ REASSIGNED
REASSIGNED / ASSIGNED ──delivered──▶ DELIVERED
```
Only `ASSIGNED` (and `REASSIGNMENT_PENDING` for the offline agent) orders are candidates for re-planning.

### Agent
| field | type | notes |
|---|---|---|
| id | string | e.g. `AGT-001` |
| name | string | |
| activeOrderCount | int | **see single-writer rule below** |
| status | enum | `AVAILABLE`, `BUSY`, `OFFLINE` |
| zone | string, **nullable** | sprint-2 seam |
| maxCapacity | int, **nullable** | sprint-2 seam |

Agent status machine:
```
OFFLINE ──comeOnline──▶ AVAILABLE ──takes orders──▶ BUSY
BUSY ──load freed──▶ AVAILABLE
AVAILABLE / BUSY ──goOffline──▶ OFFLINE   ← this transition fires the agentic loop
```

**Single-writer rule for `activeOrderCount`:** the count must never be edited ad-hoc. Either (a) derive it on read (`count(*)` of active orders for the agent) and treat the column as a cache, or (b) let only the assignment/reassignment transition mutate it. A denormalized counter that silently disagrees with the order table produces exactly the quiet wrong decision this system exists to remove. State which option you chose in the ADR. (The seed in §8 is corrected to agree with the order rows.)

### ReassignmentSuggestion
This entity threads through everything — design it carefully.
| field | type | notes |
|---|---|---|
| id | string/uuid | |
| orderId | string (FK) | |
| recommendedAgentId | string (FK) | the proposed new holder |
| confidence | double 0.0–1.0 | |
| reasoning | string | plain-English, AI verbatim — ops reads this |
| status | enum | `PENDING` → `ACCEPTED` \| `REJECTED` |
| triggerReason | enum | `INITIAL` \| `AGENT_OFFLINE` |
| createdAt | timestamp | |

`triggerReason` is the thread connecting the domain model → the agentic loop (T-4) → the re-plan badge in the UI (T-5). Get it in from the start.

### Endpoints (T-1)
- `POST /orders` — create an order pre-assigned to an agent (simulates morning manual assignment). Body: `{ "description": "...", "assignedAgentId": "AGT-002" }` → returns the created order.
- `GET /orders?status=REASSIGNMENT_PENDING` — list orders, filterable by status.
- `PATCH /agents/{id}/status` — body `{ "status": "OFFLINE" }`. **Returns immediately**; setting `OFFLINE` fires the async loop (T-4).
- `PATCH /suggestions/{id}` — body `{ "status": "ACCEPTED" }` or `{ "status": "REJECTED" }`. On `ACCEPTED`: reassign the order to `recommendedAgentId`, set order → `REASSIGNED`, adjust both agents' counts/status via the single writer. On `REJECTED`: mark the suggestion rejected; order stays `REASSIGNMENT_PENDING`.

---

## 4. Pluggable routing engine (T-2)

The challenge is **replaceability**, not the picking logic. Sprint 2 adds a `ZoneAffinityStrategy`; adding it should mean *implementing the contract and registering it — nothing else*.

### Contract
```java
interface RoutingStrategy {
    String name(); // "rule-based", "ai"
    List<Recommendation> recommend(Order order,
                                   List<Agent> availableAgents,
                                   TriggerContext context);
}

record Recommendation(String agentId, double confidence, String reasoning) {}
// TriggerContext carries: triggerReason (INITIAL|AGENT_OFFLINE),
// and for offline: failedAgentId + strandedOrderCount.
```
Returns an **ordered** list, best first. Top element is the recommendation; the rest are alternatives.

### RuleBasedStrategy
Recommend the `AVAILABLE` agent carrying the **fewest active orders**. Deterministic, no external deps, and the fallback when AI is unavailable. Sort candidates ascending by `activeOrderCount`; reasoning is templated (e.g. *"Rahul Verma has the lightest load (0 active orders) among available agents."*). Confidence is a simple documented heuristic, e.g. higher when the chosen agent's load is clearly below the alternatives.

### Runtime switchability — required, no restart
- Hold both strategies in a `StrategyRegistry` keyed by `name()`.
- Resolve the active strategy **per call** from a mutable config holder (e.g. a `RoutingConfig` bean reading a value you can flip), **not** from a constructor-injected `@Value` — that would need a restart.
- Expose the flip (config property + a small admin setter, or env-backed refreshable property). The mechanism + alternatives is an ADR entry.

### One interface, two callers
The contract is called from (1) the HTTP suggest endpoint and (2) the async loop. Factor strategy-resolution + persistence into one `RoutingService.suggest(order, triggerReason)` that both callers use unmodified.

- `POST /orders/{id}/suggest` — run the active strategy, persist a `ReassignmentSuggestion` (`triggerReason = INITIAL` for a manual call), return it.

---

## 5. AI routing strategy (T-3)

The AI implementation of the contract: call the LLM, validate, use it or fall back gracefully.

### Give the model what it needs
- Order details.
- A snapshot of **all available agents** with current load.
- The trigger context — `INITIAL` (first assignment) vs `AGENT_OFFLINE` (recovery). These are genuinely different situations; the model must know which it's in.

### Two prompts, not one
- **Initial prompt:** pick the best agent for this order from the roster.
- **Re-plan prompt:** state what happened — *which* agent went offline, *how many* orders are now stranded, and that this is a recovery. If the two prompts are the same document with one field added, the model isn't getting the context. Both prompts come up in the walkthrough — make them meaningfully different.

### Expected output
Recommended agent identifier, confidence (0–1), and a plain-English explanation an ops person can act on. Store the reasoning verbatim and display it verbatim in the UI.

### Guardrails (get these right)
- **Validate the returned agent id** against the actual available-agent list — LLMs hallucinate ids. Invalid → fall back.
- **Handle timeouts, quota errors, unparseable responses** → fall back to rule-based and **log what happened**.
- **Keep AI off the critical path:** the `PATCH /agents/{id}/status` response must never wait on the LLM (the loop is async). For the explicit `/suggest` endpoint, wrap the call with a timeout and the same rule-based fallback.

### Bonus (+5)
`POST /orders/{id}/suggest/stream` — stream the LLM reasoning token-by-token over Server-Sent Events so ops sees the AI thinking before the suggestion lands.

---

## 6. Agentic re-planning loop (T-4)

The heart of the system — observe → reason → act → checkpoint. Nobody clicks a button.

**Trigger:** when `PATCH /agents/{id}/status` sets an agent `OFFLINE`, publish a domain event and return immediately. An `@Async @EventListener` (or async handler off `ApplicationEventPublisher`) does the work.

**Handler steps:**
1. Find all orders currently assigned to the offline agent in a re-plannable state.
2. For each, move the order to `REASSIGNMENT_PENDING` and run the **active** strategy via `RoutingService`.
3. Create a `ReassignmentSuggestion` with `triggerReason = AGENT_OFFLINE`.

**Must get right:**
- The PATCH endpoint returns immediately — re-planning is fully async, never blocks the response.
- Suggestions surface on the UI's next poll — ops does nothing to see them.
- **Dedup / idempotency:** if a `PENDING` suggestion with `triggerReason = AGENT_OFFLINE` already exists for an order, skip creating another. The same agent flipping offline twice must not produce duplicates. Key the guard on order + triggerReason.
- **No silent drops:** if the AI strategy fails during async re-planning, fall back to rule-based and surface the suggestion anyway.
- **Edge — no eligible candidate:** if every other agent is offline/at capacity, don't recommend an over-loaded agent. Surface the order as pending-without-recommendation (or an escalation flag) so ops sees it. Worth a test and an ADR mention.

---

## 7. Ops interface (T-5)

React 18. Doesn't need to be pretty — it must be usable and must show the agentic loop working end-to-end (especially the re-plan badge appearing after an agent goes offline).

**Floor (ship this):**
- List of orders in `REASSIGNMENT_PENDING`, each with its current suggestion inline: recommended agent, confidence score, and the AI reasoning **verbatim**.
- Accept / Reject buttons wired to `PATCH /suggestions/{id}`.
- A visual **badge** distinguishing `AGENT_OFFLINE` (agentic) from `INITIAL` (manual) suggestions — this is what makes the loop visible.
- An agent list showing `AVAILABLE` / `BUSY` / `OFFLINE`, clearly differentiated.
- Polling (every ~3–5s) or a manual refresh button — suggestions appear without a page reload.
- Loading states and sensible error handling (these are baseline engineering, not extras).

**Ceiling (only if backend is solid and time remains):** full dispatch board across all statuses; per-order SLA countdown with green/amber/red; agent load visualisation; zone-aware roster. A clean floor beats an ambitious ceiling that cost backend correctness — document the call.

---

## 8. Seed data (corrected)

Use this to seed H2 on startup. The counts are reconciled with the order rows (original had `AGT-001`=2 and `AGT-003`=1, both undercounts). Two agents — Rahul and Kiran — are left free to absorb a reassignment.

```sql
INSERT INTO agents (id, name, active_order_count, status) VALUES
  ('AGT-001', 'Priya Sharma',  3, 'BUSY'),       -- ORD-001, ORD-002, ORD-008
  ('AGT-002', 'Rahul Verma',   0, 'AVAILABLE'),
  ('AGT-003', 'Ananya Iyer',   2, 'BUSY'),        -- ORD-003, ORD-007
  ('AGT-004', 'Kiran Nair',    0, 'AVAILABLE'),
  ('AGT-005', 'Deepak Mehta',  3, 'BUSY');        -- ORD-004, ORD-005, ORD-006

INSERT INTO orders (id, description, assigned_agent_id, status, created_at) VALUES
  ('ORD-001', 'Electronics — Koramangala to Indiranagar', 'AGT-001', 'ASSIGNED', NOW()),
  ('ORD-002', 'Groceries — HSR Layout to BTM',            'AGT-001', 'ASSIGNED', NOW()),
  ('ORD-003', 'Pharma — Whitefield to Marathahalli',      'AGT-003', 'ASSIGNED', NOW()),
  ('ORD-004', 'Documents — MG Road to Jayanagar',         'AGT-005', 'ASSIGNED', NOW()),
  ('ORD-005', 'Food — Bellandur to Electronic City',      'AGT-005', 'ASSIGNED', NOW()),
  ('ORD-006', 'Apparel — Malleshwaram to Rajajinagar',    'AGT-005', 'ASSIGNED', NOW()),
  ('ORD-007', 'Books — Banashankari to JP Nagar',         'AGT-003', 'ASSIGNED', NOW()),
  ('ORD-008', 'Hardware — Peenya to Yeshwanthpur',        'AGT-001', 'ASSIGNED', NOW());
```

---

## 9. ADR (T-6) — write four entries, Context → Options → Decision → Tradeoffs

1. **Where routing logic lives, and why there.**
2. **How strategy switchability works, and the alternatives** (mutable config holder vs `@Value`/profiles vs DB toggle).
3. **How the system handles an unavailable LLM** (validate-id + timeout/quota/parse failure → rule-based fallback + logging).
4. **How the agentic loop is triggered and kept off the request path** (event + `@Async` vs scheduled poller; why event wins).

Two high-weight additions:
- **Extensibility:** pick one sprint-2/3 item (e.g. `ZoneAffinityStrategy`) and point to the *actual* extension seam in code — the `RoutingStrategy` contract + `StrategyRegistry`. Show where, don't just claim "it's extensible."
- **Deliberate exclusions:** what you chose not to build and why, as priority rationale not time excuse. Good candidates: full dispatch board (a visibility enhancement, deferred because the agentic loop is a correctness requirement); recovery of orders already picked up by the offline agent (a physical hand-off problem, out of this sprint's routing scope).

---

## 10. End-to-end demo to verify the build

1. `POST /orders` → create an order pre-assigned to `AGT-002`.
2. `POST /orders/{id}/suggest` → returns a `PENDING` suggestion, `triggerReason = INITIAL`.
3. `PATCH /agents/AGT-005/status {"status":"OFFLINE"}` → returns immediately.
4. Within a poll cycle, three `AGENT_OFFLINE` suggestions appear for ORD-004/005/006, recommending Rahul and Kiran (capacity scoring splits the three across the two free agents).
5. In the UI, the offline re-plans show the agentic **badge**; accept one → order goes `REASSIGNED`, the new agent's count/status update, reasoning shown verbatim.
6. Flip `AGT-005` offline again → no duplicate suggestions (dedup holds).

---

## Build rules (do / don't)

**Do:** model enums + transitions first; use one `RoutingService` for both callers; resolve active strategy per-call from mutable config; validate LLM agent ids; fall back to rule-based on any AI failure and log it; keep the PATCH-status response non-blocking; dedup offline suggestions; write each ADR entry right after the decision.

**Don't:** build zones/capacity/SLA/weight logic (only nullable seams); auto-assign without ops approval; block the request thread on the LLM; mutate `activeOrderCount` ad-hoc outside the single writer; use a scheduled poller as the loop trigger; paraphrase or summarise the AI reasoning in the UI (show it verbatim).
