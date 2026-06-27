# Architecture Decision Records — ZipRun Reactive Reassignment Engine

> Each ADR follows **Context → Options → Decision → Tradeoffs**. The first four cover the questions the brief calls out (§9); the rest record other load-bearing design choices made during the build. Read in order — later ADRs reference earlier ones.

---

## ADR-001 · Where routing logic lives, and why there

**Context.** The recommendation contract is invoked from two places: the synchronous HTTP `POST /orders/{id}/suggest` endpoint and the async re-planning listener triggered by `AgentWentOfflineEvent`. The two callers should produce **identical** suggestion semantics — same strategy, same candidate filtering, same persistence — but they differ in execution context (HTTP thread vs `@Async` executor) and in trigger reason (`INITIAL` vs `AGENT_OFFLINE`).

**Options considered.**
1. Each caller owns its own strategy resolution + candidate filtering + persistence path. Risk: divergence over time.
2. Put the logic in a service class with one `suggest()` method both callers use. Strategy resolution happens *inside* the service.
3. Put logic into the strategy itself, callers just pass an order and trigger.

**Decision.** Option (2): a single `RoutingService.suggest(order, triggerContext)` that:
- Resolves the active strategy **per call** from `RoutingConfig` (mutable holder — see ADR-002).
- Builds the candidate list (filter OFFLINE / current holder / failed agent; bump projected load — see ADR-006).
- Calls `RoutingStrategy.recommend(...)`.
- Persists a `ReassignmentSuggestion` with the right `triggerReason`.

Strategies themselves are pure functions of `(order, candidates, ctx) → List<Recommendation>`. They never persist, never query, never know about transactions.

**Tradeoffs.**
- The two callers share *all* their logic — adding a sprint-2 candidate filter (capacity, zone) touches one method, not two.
- Strategies stay small and unit-testable in isolation.
- Cost: one more level of indirection between controller and strategy. Worth it.

---

## ADR-002 · How strategy switchability works, and the alternatives

**Context.** Brief requires that flipping between `rule-based` and `ai` does **not** need a restart. Sprint 2 will add a `ZoneAffinityStrategy`; the same switch must apply to it.

**Options considered.**
1. `@Value("${routing.active-strategy}")` injected into `RoutingService` at construction. ❌ Requires restart to change.
2. Spring `@Profile`s — `routing-rule-based` and `routing-ai` profiles. ❌ Same restart problem.
3. Spring Cloud Config + `@RefreshScope`. ❌ Pulls in a dependency we don't need; refresh latency is unbounded.
4. DB-backed toggle table read on every call. ✅ Durable across restarts but every `/suggest` pays a row-read.
5. Mutable in-memory holder bean (`volatile String activeStrategy`), seeded from a property at startup, writable via an admin endpoint. ✅ Free at read time, free to flip.

**Decision.** Option (5). `RoutingConfig` is a `@Component` with a `volatile` field. `RoutingService` reads it **per call**, never injects it into strategies. `PATCH /admin/routing/strategy {"name":"ai"}` flips it. `StrategyRegistry` collects all `RoutingStrategy` beans by `name()` so adding a new one is just `implements RoutingStrategy` + `@Component`.

**Tradeoffs.**
- No restart, no extra infrastructure, no I/O on the hot path.
- Cost: state isn't durable across JVM restarts. For sprint 1 that's fine; if we need persistence later, change the seed source from `@Value` to a DB read (one line). We did not need it.
- The setter is unauthenticated. Acceptable for a hackathon admin endpoint; in production it would sit behind the same auth as the ops UI.

---

## ADR-003 · How the system handles an unavailable LLM

**Context.** The AI strategy must keep the system correct when Ollama is missing, slow, returning garbage, or hallucinating agent ids. None of these failures may stall the agentic loop or block the PATCH response. The brief is explicit: **"keep AI off the critical path."**

**Failure modes covered.**

| Failure | Detection | Handling |
|---|---|---|
| Ollama not running | HTTP connect refused, `HttpClient` throws | `CallLLM` → `LlmException` → strategy falls back to rule-based, `WARN ai.fallback` logged |
| Ollama slow / hung | `llm.timeout-ms` (default 45s; first-call cold-load can take 30s on macOS) | Same fall-back + log |
| Non-2xx HTTP from Ollama | Status check | Same |
| Empty `response` field | Check after parse | Same |
| Unparseable JSON | Jackson throws | Same |
| **Hallucinated agent id** (LLM invents `AGT-007`) | Built a `Set<String>` from the actual candidate list, validated before persisting | Same fall-back path — LLMs invent IDs constantly, this is the biggest single source of "AI ran but produced nonsense" |
| Missing/invalid confidence | Default 0.5; clamp to [0, 1] | Soft-clean, no fallback |
| LLM picks a non-optimal but valid agent | Compare chosen load vs minimum load in candidate set | Suggestion still produced (operator decides), `WARN ai.suboptimal` logged so the UI's Logs panel makes it visible |

**Off-critical-path guarantee.** The async re-plan listener calls `routing.suggest()` from a separate executor thread. The PATCH `/agents/{id}/status` response returns in ~70ms regardless of how long the LLM takes. For the synchronous `/suggest` endpoint, the wait is bounded by `llm.timeout-ms`, and on timeout the rule-based fallback returns a deterministic answer.

**Decision.** AI is layered *on top of* rule-based, not in place of it. `AiRoutingStrategy` holds a reference to `RuleBasedStrategy` and falls back to it on every failure mode above. Rule-based itself is dependency-free and deterministic, so the system is **always** able to produce a suggestion.

**Tradeoffs.**
- Latency floor when AI succeeds: 2–3s warm, 10–30s cold. That's why the UI shows a banner + per-row spinner.
- The fallback path is silent to ops (they just see a suggestion). The visibility lives in the log panel — `WARN ai.fallback` is colour-coded amber. Acceptable given the UI is for *taking action*, not for *debugging the AI*.
- We never *retry* the LLM. A retry inside the strategy would compound the latency; the next OFFLINE event or the next `/suggest` call is the natural retry. (Defensible — if a model returned garbage once, it's likely to do so again for the same prompt.)

---

## ADR-004 · How the agentic loop is triggered and kept off the request path

**Context.** When an agent flips OFFLINE we need to (1) acknowledge the PATCH immediately so the ops UI stays responsive and (2) reliably run the re-plan work to completion. The work touches the DB and may take several seconds when AI is active.

**Options considered.**

| Option | Pros | Cons |
|---|---|---|
| **Scheduled poller** — cron-style task scans for offline agents every N seconds | Simple, idempotent | Wakes up when nothing has happened; latency = poll interval; the brief explicitly rejects this: *"the loop fires because state changed, not because a timer ticked"* |
| **Synchronous in the PATCH handler** | Easiest to reason about | Blocks the response for the entire loop — for AI, that's 10s+ |
| **Manual queue (in-memory or DB)** + worker | Survives restarts (DB option) | Yet another moving part for sprint 1 |
| **Spring event + `@Async` listener** | Triggered by state change, off the request thread, in-process | Async exceptions don't propagate to the caller |
| **Spring `@TransactionalEventListener(AFTER_COMMIT)` + `@Async`** | All of the above + guarantees the OFFLINE write committed before we observe the system | Slightly more annotations |

**Decision.** `@TransactionalEventListener(AFTER_COMMIT) + @Async` on `ReassignmentEventListener.onAgentOffline(...)`.

```java
@Async
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
public void onAgentOffline(AgentWentOfflineEvent event) { ... }
```

Why `AFTER_COMMIT`: a bare `@Async @EventListener` could fire before the OFFLINE write commits, so the listener might query the agent and see stale state. After-commit guarantees the visible-state contract — by the time the listener runs, every other thread can see the OFFLINE status.

Why `@Async`: keeps us off the Tomcat request thread. PATCH returns in ~70ms whether the loop takes 50ms (rule-based) or 30s (cold-load AI).

**Tradeoffs.**
- If the JVM dies mid-loop, in-flight suggestions are lost. Acceptable for sprint 1; the next operator-triggered event or restart would re-fire.
- Spring's default async executor is a `SimpleAsyncTaskExecutor` (unbounded thread-per-task). Fine for our load (one offline event = one short-lived task). For production we'd configure a bounded pool.
- Exceptions inside the listener don't surface to the caller. Mitigated by per-order try/catch and explicit `log.error("loop.error ...")` lines that appear in the UI's Logs panel.

---

## ADR-005 · Single-writer rule for `Agent.activeOrderCount`

**Context.** `activeOrderCount` is a denormalised counter. The risk: two code paths mutate it ad-hoc and they silently disagree with the underlying order rows. That's *exactly* the silent-wrong-decision failure mode the system exists to remove.

**Options the brief calls out.**
(a) Derive on read — treat the column as a cache, `count(*)` of active orders per agent on every read.
(b) Single-writer mutation — only the assignment / reassignment transition writes it; all other code paths are read-only.

**Decision.** Option (b). `AssignmentService` is the *only* file in the codebase permitted to write `activeOrderCount` or `status` on an `Agent`. It exposes four methods:

- `createAndAssign(order, agentId)` — initial assignment.
- `reassignOrder(orderId, newAgentId)` — accepted suggestion.
- `changeAgentStatus(agentId, status)` — agent state machine, publishes OFFLINE event.
- `markPending(orderId)` — order → REASSIGNMENT_PENDING (does NOT touch counts; the offline agent still nominally holds the order until ops accepts).

Every controller and listener routes mutations through this class.

**Why not (a).** The re-planning loop reads `activeOrderCount` for every candidate on every recommendation call. With (a), each call does N `count(*)` queries. With (b), it's a column read. For the sprint we care most about the loop being snappy under AI latency budget.

**Tradeoffs.**
- If anything *outside* `AssignmentService` mutates the counter, the cache drifts. The seed (`data.sql`) is the only direct write; it's hand-reconciled with the order rows (see comments in `data.sql`).
- "OFFLINE is sticky" — when `reassignOrder` decrements the previous holder's count, the single writer checks `if (status != OFFLINE)` before promoting them to AVAILABLE/BUSY. Stops a UI race where an offline agent briefly looks online as their orders drain off.

---

## ADR-006 · Projected-load self-balancing in the recovery loop

**Context — discovered while testing T-4.** With the natural implementation, when three orders are stranded by an OFFLINE event the loop would assign **all three to the same lowest-id available agent**. The reason: the loop iterates sequentially over stranded orders and each iteration queries the same DB. Since the persisted `activeOrderCount` doesn't change until ops *accepts* a suggestion, the strategy sees identical state every iteration. Deterministic tie-break by id ⇒ same pick every time.

The brief's §10 demo explicitly expects the three stranded orders to **split across the two free agents** ("recommending Rahul and Kiran"). So this was a real bug, not just a quality issue.

**Options considered.**

1. Have the strategy maintain in-memory state between calls within a loop run. ❌ Couples the strategy to the loop's iteration model.
2. Snapshot the roster once, mutate the in-memory copies. ❌ Same coupling; only works if the strategy and the loop agree on snapshot semantics.
3. Make `candidatesFor()` return **detached `Agent` copies** with their load bumped by the count of already-`PENDING` AGENT_OFFLINE suggestions targeting them. ✅ The strategy stays pure; each iteration sees the cumulative effect of prior iterations.

**Decision.** Option (3). `RoutingService.candidatesFor()` queries pending AGENT_OFFLINE suggestions grouped by `recommendedAgentId`, then builds a detached `Agent` per candidate where `activeOrderCount = persisted + projected`. JPA-managed entities are never mutated.

```java
Map<String, Long> projected = suggestions
    .findByStatusAndTriggerReason(PENDING, AGENT_OFFLINE)
    .stream()
    .map(ReassignmentSuggestion::getRecommendedAgentId)
    .filter(Objects::nonNull)
    .collect(groupingBy(id -> id, counting()));
```

**Why only AGENT_OFFLINE pendings, not INITIAL ones.** `INITIAL` is a manual ops affordance — repeated `/suggest` calls would otherwise skew the recovery routing in surprising ways. AGENT_OFFLINE pendings represent committed planned redistribution, which is exactly what we want to anticipate.

**Tradeoffs.**
- Anchoring effect on AI: the LLM sees a roster with the bumped load and reasons about it. Verified in the live test — the model's third suggestion mentioned "Rahul Verma, with only 1 active order…" though the DB has Rahul at 0. The 1 was projected, and the model reasoned correctly.
- The fallback path (rule-based) gets the same benefit for free — it sorts by `activeOrderCount` ascending, and the bumped values mean the next-best agent floats to the top naturally.
- If ops rejects a suggestion, the projection remains until the suggestion is explicitly rejected (status flips PENDING → REJECTED). That's correct — until ops decides, the projection should stand.

---

## ADR-007 · The extensibility seam for sprint 2

**Context.** Sprint 2 will add at least one new strategy (`ZoneAffinityStrategy` — orders prefer agents in the same zone) and possibly more (capacity-aware, SLA-aware). The brief asks us to **show where this plugs in, not just claim it's extensible.**

**The seam.**

```
1. New file: routing/ZoneAffinityStrategy.java implements RoutingStrategy
   @Component
   public class ZoneAffinityStrategy implements RoutingStrategy {
       public String name() { return "zone-affinity"; }
       public List<Recommendation> recommend(Order o, List<Agent> c, TriggerContext ctx) {
           // ... use o.getZone() and a.getZone() (already nullable columns from sprint 1)
       }
   }

2. That's the only change. Spring picks it up. StrategyRegistry indexes it by name.
   Flip via: PATCH /admin/routing/strategy {"name": "zone-affinity"}

3. NOT changed: RoutingService, RuleBasedStrategy, AiRoutingStrategy,
   OrderController, ReassignmentEventListener, RoutingConfig.
```

The nullable seam columns (`zone`, `weightClass`, `slaDeadline`, `maxCapacity`) already exist on `Order` and `Agent`. They cost nothing today; the migration to populate them ships separately when sprint 2 starts.

**Composability hint.** If sprint 2 wants "AI + zone preference," the cleanest pattern is a *composite* strategy: a `RoutingStrategy` that wraps two others and merges their rankings. The contract supports it — the candidate list comes in, an ordered recommendation list comes out. No interface change needed.

---

## ADR-008 · Deliberate exclusions (priority rationale, not time excuse)

| Excluded | Why |
|---|---|
| **Full dispatch board across all order statuses** | A visibility enhancement, not a correctness requirement. The agentic loop is correctness — if it doesn't work nothing else matters. We shipped the floor view (REASSIGNMENT_PENDING + roster) instead. |
| **Auto-accept** of high-confidence suggestions | Brief is explicit: "ops always makes the final call; the system never auto-assigns." This is a trust constraint — if we erode it for "good" suggestions, we've removed the human in the loop that the brief preserves. Same boundary as why we *never* short-circuit the PATCH response with an LLM call. |
| **Recovery of orders already physically picked up** by the offline agent | The rider literally has the package. This is a hand-off problem, not a routing problem. Routing can pick a new holder, but the physical transfer is out of scope. If we'd built it, we'd be modelling a real-world transaction we don't have an interface for. |
| **Scheduled poller** as a backup to the event mechanism | A poller masks event-publication bugs by eventually catching up. We'd rather see those bugs surface immediately than have them hidden by a 30-second poll. |
| **WebSockets / SSE** for the UI | Polling at 1.5–4s is fine for the floor and dropped connections are louder than a tick. We added an `/orders/{id}/suggest/stream` SSE endpoint as a *bonus* path (still TODO), but it's additive, not load-bearing. |
| **Durable persistence of `RoutingConfig.activeStrategy`** across JVM restarts | We seed from `routing.active-strategy=rule-based` on every boot. If durability becomes necessary, change one line to read from the DB instead. We did not need it for sprint 1. |
| **Multi-tenant / multi-city** support | Out of scope for a single ZipRun city's ops floor. The schema accommodates it (no city-level constraints), but the loop, polling, and UI are city-scoped. |

The pattern: *we built the smallest thing that proves the loop works end-to-end, and made the seams for the next layer explicit.*
