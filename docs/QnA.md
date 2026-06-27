# Anticipated Q&A — ZipRun Reactive Reassignment Engine

> Likely team / reviewer questions, grouped by concern. Each has a **suggested answer** based on what's actually in the code, plus a **Your answer / extra notes** slot for you to add domain context, war stories, or anything specific to your team's bias.

---

## 1. Architecture & design

### Q1.1 Why event-driven rather than a scheduled poller?
**Suggested answer.** A poller wakes up when nothing has happened — it adds latency proportional to the poll interval, and worse, it can *mask* event-publication bugs by eventually catching up. The brief is explicit: "the loop fires because state changed, not because a timer ticked." Spring `@TransactionalEventListener(AFTER_COMMIT) + @Async` gives us the trigger-on-state-change semantics with a one-line `@EnableAsync`, no new infrastructure. See ADR-004.

**Your answer / extra notes:**
> 

---

### Q1.2 Why both strategies behind one contract, instead of just AI?
**Suggested answer.** Three reasons:
1. Rule-based is the **deterministic fallback** when AI fails (timeout, hallucinated id, parse error, Ollama down). Without it the system could silently produce no suggestions.
2. Rule-based is the **truth oracle** during testing — we can compare AI's pick against the load-balanced answer and log `WARN ai.suboptimal` when they disagree.
3. The contract is the **sprint-2 seam** — adding `ZoneAffinityStrategy` is "implement, register, flip the switch." See ADR-007.

**Your answer / extra notes:**
> 

---

### Q1.3 What's the single-writer rule and why does it matter?
**Suggested answer.** Every mutation of `Agent.activeOrderCount` and `Agent.status` flows through `AssignmentService`. No controller, no listener, no strategy writes those fields directly. The reason is that the counter is denormalised — derived from the order rows — and a divergence between the cached counter and the true count produces *exactly* the quiet wrong decision this system exists to remove. By funnelling all writes through one class with four methods (`createAndAssign`, `reassignOrder`, `changeAgentStatus`, `markPending`), we make the surface area small and auditable. See ADR-005.

**Your answer / extra notes:**
> 

---

### Q1.4 Why H2 in-memory? Doesn't the data disappear on restart?
**Suggested answer.** Yes — that's the point for sprint 1. H2 + `data.sql` seed = a fresh, identical demo state every boot. The `application.properties` swap to Postgres is one stanza of config; the JPA code is dialect-agnostic. We didn't want demo-time disk persistence to obscure the loop's correctness, and durability is a sprint-2+ concern (we'd want migrations, backups, replication strategy — all of which is overkill for proving the agentic loop works).

**Your answer / extra notes:**
> 

---

### Q1.5 How does the system avoid duplicate suggestions when an agent's OFFLINE event fires twice?
**Suggested answer.** Two layers, intentional defence-in-depth:
1. **Event-level**: `AssignmentService.changeAgentStatus` only publishes `AgentWentOfflineEvent` when `previous != OFFLINE`. So PATCH-ing OFFLINE on an already-offline agent is a no-op.
2. **Suggestion-level**: even if the event re-fires (e.g., AVAILABLE → OFFLINE flip), the listener runs `findFirstByOrderIdAndStatusAndTriggerReason(orderId, PENDING, AGENT_OFFLINE)` for each stranded order. If a pending agentic suggestion already exists, the order is skipped and `loop.dedup` is logged.

Verified in tests: a flip-flop produces zero new suggestions; the log panel shows `loop.dedup orderId=...` lines.

**Your answer / extra notes:**
> 

---

### Q1.6 What happens if every other agent is offline / at capacity?
**Suggested answer.** The loop persists a **non-blank escalation suggestion**: `recommendedAgentId=null`, `confidence=0.0`, `reasoning="No eligible agent — every other agent is offline or unavailable. Escalate manually."` In the UI this renders as a red **Escalation** badge with the Accept button disabled — Reject is still enabled so ops can clear the queue. Crucially, **no silent drop** — ops sees the order in the pending list.

**Your answer / extra notes:**
> 

---

## 2. The AI strategy

### Q2.1 Why a local model (Ollama / llama3.1:8b) instead of a hosted API?
**Suggested answer.** For this hackathon: zero cost, zero auth setup, deterministic latency profile, and the JSON-mode is reliable. The choice is config-only — `llm.base-url` and `llm.model` are property keys. The same `CallLLM` shim works against any chat-completion-style endpoint that returns structured JSON. (We considered Gemini and Groq; they require API keys we didn't want to embed.)

**Your answer / extra notes:**
> 

---

### Q2.2 What if the LLM hallucinates an agent id that doesn't exist?
**Suggested answer.** Hardest-edged of all the AI failure modes and probably the most common in practice. The strategy builds a `Set<String>` of valid candidate ids *before* the LLM call, then validates the parsed `agentId` against it. Any non-membership ⇒ fall back to rule-based, emit `WARN ai.fallback`. The hallucinated id never reaches the DB. See ADR-003.

**Your answer / extra notes:**
> 

---

### Q2.3 What if the LLM is just slow?
**Suggested answer.** `llm.timeout-ms` (default 45000) is the upper bound. The first call after Ollama wakes up cold-loads the model (~10–30s on a Mac); subsequent warm calls are 2–3s. The PATCH `/agents/{id}/status` response **never** waits for any of this — it returns in ~70ms whether AI is fast or slow. For the synchronous `/suggest` endpoint, on timeout we get the rule-based fallback within the timeout budget.

The UI's "🤖 reasoning…" banner + per-row spinner exists *because* the AI window can be multi-second. Without those indicators the page would look frozen.

**Your answer / extra notes:**
> 

---

### Q2.4 The LLM picked a higher-load agent than it should have. Bug?
**Suggested answer.** Not a bug, but a quality issue we instrumented. The strategy now (a) sorts candidates by projected load ascending before formatting the prompt so the optimal agent appears at the top — small local models heavily anchor on list order — and (b) the prompt explicitly states the optimal pick by name and load. We also emit `WARN ai.suboptimal order=... chose=X(load=N) bestLoad=M best=Y` so any drift is visible in the Logs panel. Ops always makes the final call; the warning lets us spot patterns over time without auto-overriding the LLM.

**Your answer / extra notes:**
> 

---

### Q2.5 Why two prompts (initial vs re-plan) instead of one with a flag?
**Suggested answer.** They're genuinely different decisions. Initial assignment is "pick the best new holder from a roster." Recovery is "an agent failed, distribute their stranded orders across the remaining agents *spreading the load*." The framing for the model matters — the recovery prompt names the failed agent, includes the stranded-order count, and tells the model this is a recovery decision so it doesn't pile everything on the first candidate. If we'd used one prompt with a flag, the model would see the flag as one more field and the context wouldn't land. (Tested both; the dedicated prompts give better picks.)

**Your answer / extra notes:**
> 

---

### Q2.6 Can we swap the LLM provider or model?
**Suggested answer.** `llm.base-url`, `llm.model`, `llm.timeout-ms` are property keys. Swapping models is a config flip + an Ollama `pull`. Swapping providers (Gemini / Groq / hosted Llama / vLLM) is rewriting `CallLLM` — about 80 lines, isolated, and the contract (`String → String` for the JSON body shape) doesn't change.

**Your answer / extra notes:**
> 

---

## 3. Operational / production

### Q3.1 How would this scale to a production city?
**Suggested answer.** Three layers to think about.
1. **Single-instance throughput.** The loop is gated by LLM latency (2-3s/order). For 100s of stranded orders per offline event we'd want either (a) parallel LLM calls inside the listener or (b) batch the LLM call to recommend N at once. Sprint 1 doesn't need either.
2. **Multi-instance.** The `volatile` strategy holder is per-JVM. For multiple replicas we'd move the active-strategy flag to a shared store (DB row or Redis) — one-line config change.
3. **Persistence.** H2 → Postgres is `spring.datasource.*` config + a JPA dialect swap. JPA queries are dialect-agnostic except for the `data.sql` (the `CURRENT_TIMESTAMP` literal is portable).

**Your answer / extra notes:**
> 

---

### Q3.2 What happens if the JVM crashes mid-loop?
**Suggested answer.** Half-created suggestions stay in the DB (per-order transactions, so committed ones survive). The half-uncreated ones are lost — there's no resume queue. On restart, the next manual OFFLINE PATCH would re-fire the loop, and the suggestion-level dedup would skip the orders that already have PENDING+AGENT_OFFLINE suggestions, picking up only the missing ones. Worst-case: an operator has to re-PATCH OFFLINE on the still-offline agent. Acceptable for sprint 1; production would want a durable outbox.

**Your answer / extra notes:**
> 

---

### Q3.3 What about authentication, authorisation, audit trail?
**Suggested answer.** Out of scope for sprint 1; deliberately not added because the brief is focused on the *loop's* correctness. For production:
- All endpoints would sit behind the same SSO as the rest of the ops console.
- Suggestion acceptance/rejection would carry a `decidedBy` field on the suggestion row.
- `PATCH /admin/routing/strategy` would require an elevated role.
- `/logs` would either require auth or be removed in favour of standard log shipping (Loki/CloudWatch/etc.).

The schema is permissive enough that adding these doesn't require model changes.

**Your answer / extra notes:**
> 

---

### Q3.4 What metrics would we want in production?
**Suggested answer.**
- **Loop latency**: time from `AgentWentOfflineEvent` to `loop.end` per agent, p50/p95/p99.
- **LLM call latency**: per-call duration, fallback rate, suboptimal-pick rate.
- **Accept rate by strategy + trigger reason**: are agentic AI suggestions accepted more often than rule-based? Does that change by city?
- **Stranded-to-suggested gap**: time from agent going OFFLINE to first suggestion landing on UI — the user-perceived "did the system notice?"
- **Dedup activations**: how often re-fires happen; high counts suggest something else is flipping agents OFFLINE.

All of these are derivable from the existing log lines — `loop.start/end`, `routing.suggest`, `ai.fallback`, `ai.suboptimal`. Wiring them to Micrometer would be ~20 lines.

**Your answer / extra notes:**
> 

---

### Q3.5 What test would I write tomorrow to gain confidence?
**Suggested answer.** Two priority tests.
1. **Concurrency on the single writer.** Spin up two threads racing to accept different suggestions for orders the same offline agent held. Assert the resulting `activeOrderCount`s match the actual order rows. The `@Transactional` on `reassignOrder` covers per-call atomicity; this test verifies it under contention.
2. **Loop idempotency end-to-end.** Trigger OFFLINE, while the loop is still running flip OFFLINE → AVAILABLE → OFFLINE again. Assert exactly N suggestions exist where N = stranded order count. (The current dedup is by `(orderId, PENDING, AGENT_OFFLINE)` — would fail if the listener wasn't holding that contract.)

After those: a unit test per `AiRoutingStrategy` failure mode (timeout, hallucinated id, non-JSON, missing fields) verifying we always get a rule-based fallback result, never a thrown exception.

**Your answer / extra notes:**
> 

---

## 4. Sprint-2 and beyond

### Q4.1 How would we add a `ZoneAffinityStrategy`?
**Suggested answer.** One file: `routing/ZoneAffinityStrategy.java implements RoutingStrategy`, annotated `@Component`, `name() = "zone-affinity"`. The `zone` column already exists on both `Order` and `Agent` as a nullable seam. `StrategyRegistry` picks it up. `PATCH /admin/routing/strategy {"name":"zone-affinity"}` flips traffic. No change to `RoutingService`, `RuleBasedStrategy`, `AiRoutingStrategy`, any controller, or the listener. See ADR-007.

**Your answer / extra notes:**
> 

---

### Q4.2 Could we have an AI strategy that also respects zones?
**Suggested answer.** Two options:
1. **Single combined strategy** — write `AiZoneStrategy` that builds a prompt with both load and zone information. Heavier model dependency, but one place to evolve the prompt.
2. **Composite strategy** — write a `CompositeStrategy` that wraps two others and merges their orderings (e.g. rule-based filter for zone match, then AI rank within the filtered set). More moving parts, but each strategy stays single-purpose. The `RoutingStrategy` contract supports this without modification.

I'd default to (2) — composability beats prompt complexity over time.

**Your answer / extra notes:**
> 

---

### Q4.3 What about an agent who has already physically picked up the order when they go offline?
**Suggested answer.** Out of routing scope for sprint 1, and deliberately so. Once the rider has the package, the problem is **physical hand-off**: another rider has to meet them, take the package, and deliver it. There's no interface for that in this system, and routing can only propose new digital holders. We'd need either (a) a "package status" model layer (e.g. `PICKED_UP`, `IN_TRANSIT`, `HANDED_OFF`) or (b) treat physical recovery as a fully manual ops process. ADR-008 documents this as a deliberate exclusion.

**Your answer / extra notes:**
> 

---

### Q4.4 The brief mentions an SSE bonus for streaming LLM reasoning — why didn't we ship it?
**Suggested answer.** It's a +5 bonus, additive only (`POST /orders/{id}/suggest/stream`). It would stream tokens of the model's reasoning before the suggestion lands. We prioritised:
1. Correctness of the loop (T-4 self-balancing fix).
2. UI engagement signals (`/loop/status`, banner, optimistic flag).
3. Log viewer for debugging (you asked for this directly).

SSE for the floor adds value mostly during a *demo*; during regular ops the suggestion arriving is what matters, not watching it being typed. If we had another half-day it would be next.

**Your answer / extra notes:**
> 

---

## 5. Questions I'd want to ask your team

(Use these to flip the conversation back if reviewers stall.)

- *"What's the most common OFFLINE reason in your data — phone dead, sick, no-show? Because the recovery latency budget changes if it's a 'comes back in 5 minutes' vs 'gone for the rest of the shift.'"*
- *"How does ops currently know an agent went offline?* Right now we trigger off the manual PATCH — production would presumably hook a presence ping or a phone-app heartbeat into the same event."*
- *"Where do agent zones live today? If it's CRM-style attributes vs. live GPS, the `ZoneAffinityStrategy` shape changes."*
- *"What's the trust threshold for auto-acceptance? Brief says never, but if the org wants 'auto-accept anything > 0.95 confidence from a senior dispatcher' that's a single feature flag away."*

**Your additions:**
> 
> 
> 
