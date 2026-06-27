package hackathon.project.routing;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import hackathon.project.domain.Agent;
import hackathon.project.domain.Order;
import hackathon.project.domain.TriggerReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AI implementation of the routing contract. Constructs a prompt, calls the LLM,
 * validates the returned agent id against the *actual* candidate list (LLMs hallucinate
 * ids), and falls back to rule-based on any failure — timeout, parse error, hallucinated id.
 *
 * INITIAL and AGENT_OFFLINE use deliberately different prompts: a fresh assignment is a
 * different decision from a recovery, and the model needs to know which it's in.
 */
@Component
public class AiRoutingStrategy implements RoutingStrategy {

    public static final String NAME = "ai";

    private static final Logger log = LoggerFactory.getLogger(AiRoutingStrategy.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CallLLM llm;
    private final RuleBasedStrategy fallback;

    public AiRoutingStrategy(CallLLM llm, RuleBasedStrategy fallback) {
        this.llm = llm;
        this.fallback = fallback;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Recommendation> recommend(Order order,
                                          List<Agent> candidates,
                                          TriggerContext context) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }

        // Sort candidates ascending by projected load — small local models heavily anchor on
        // the first item in a list, and we WANT the lowest-load agent to be visible at the top.
        // Tie-break by id for stable deterministic ordering.
        List<Agent> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingInt(Agent::getActiveOrderCount).thenComparing(Agent::getId));

        String prompt = (context != null && context.triggerReason() == TriggerReason.AGENT_OFFLINE)
                ? replanPrompt(order, sorted, context)
                : initialPrompt(order, sorted);

        log.debug("ai.prompt order={} prompt=\n{}", order.getId(), prompt);

        Recommendation parsed;
        try {
            String raw = llm.call(prompt);
            log.debug("ai.response order={} raw={}", order.getId(), raw);
            parsed = parseAndValidate(raw, sorted);
            int chosenLoad = sorted.stream()
                    .filter(a -> a.getId().equals(parsed.agentId()))
                    .findFirst().map(Agent::getActiveOrderCount).orElse(-1);
            int minLoad = sorted.get(0).getActiveOrderCount();
            if (chosenLoad > minLoad) {
                // The LLM didn't pick the lowest-load agent. Surface it loudly so it's debuggable
                // from the log panel; the suggestion still stands (operator can reject).
                log.warn("ai.suboptimal order={} chose={}(load={}) bestLoad={} best={}",
                        order.getId(), parsed.agentId(), chosenLoad, minLoad, sorted.get(0).getId());
            }
        } catch (Exception e) {
            log.warn("ai.fallback reason={} order={} trigger={}",
                    e.getMessage(), order.getId(),
                    context == null ? "INITIAL" : context.triggerReason());
            return fallback.recommend(order, candidates, context);
        }

        // Single recommendation up front; the rule-based alternatives fill out the rest
        // so RoutingService still has fallback options if ops rejects.
        List<Recommendation> tail = fallback.recommend(order, candidates, context).stream()
                .filter(r -> !r.agentId().equals(parsed.agentId()))
                .toList();

        return java.util.stream.Stream.concat(java.util.stream.Stream.of(parsed), tail.stream()).toList();
    }

    // -- prompts --------------------------------------------------------------

    private String initialPrompt(Order order, List<Agent> candidates) {
        return """
               You are dispatching a city delivery. Pick the single best agent for this order.
               This is a FRESH ASSIGNMENT — nobody has gone offline.

               Rule: LOWER ACTIVE-ORDER COUNT IS BETTER. The agents below are sorted by current
               load, lowest first. You should pick the FIRST agent unless you have a specific
               reason not to. Do not pick a higher-load agent over a lower-load one.

               Order:
                 id: %s
                 description: %s

               Agents (sorted by load — lowest first):
               %s

               Return ONLY a JSON object on a single line, no surrounding prose:
               {"agentId":"AGT-XXX","confidence":0.0,"reasoning":"<one short sentence ops can act on>"}
               """.formatted(order.getId(), order.getDescription(), formatRoster(candidates));
    }

    private String replanPrompt(Order order, List<Agent> candidates, TriggerContext ctx) {
        Agent best = candidates.get(0);
        return """
               You are dispatching a city delivery. RECOVERY decision — an agent just went offline.

               Agent %s went OFFLINE with %d orders stranded. The orders need to be redistributed
               across the remaining roster, SPREADING THE LOAD so no single agent is overloaded.

               Rule: LOWER ACTIVE-ORDER COUNT IS BETTER. The agents below are sorted by current
               load, lowest first. The optimal choice for THIS order is %s (%s) with load=%d.
               Pick that agent unless you have a compelling reason not to. Do NOT pick a
               higher-load agent over a lower-load one.

               Stranded order being recovered:
                 id: %s
                 description: %s

               Agents (sorted by load — lowest first; the offline agent is already excluded):
               %s

               Return ONLY a JSON object on a single line, no surrounding prose:
               {"agentId":"AGT-XXX","confidence":0.0,"reasoning":"<one short sentence ops can act on; mention this is a recovery>"}
               """.formatted(ctx.failedAgentId(),
                       ctx.strandedOrderCount() == null ? 1 : ctx.strandedOrderCount(),
                       best.getId(), best.getName(), best.getActiveOrderCount(),
                       order.getId(), order.getDescription(), formatRoster(candidates));
    }

    private String formatRoster(List<Agent> candidates) {
        return candidates.stream()
                .map(a -> "  - %s %s load=%d status=%s"
                        .formatted(a.getId(), a.getName(), a.getActiveOrderCount(), a.getStatus()))
                .collect(Collectors.joining("\n"));
    }

    // -- parsing + validation -------------------------------------------------

    private Recommendation parseAndValidate(String raw, List<Agent> candidates) {
        JsonNode node;
        try {
            node = MAPPER.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException("unparseable llm response: " + truncate(raw, 200));
        }

        JsonNode agentIdNode = node.get("agentId");
        if (agentIdNode == null || agentIdNode.asText().isBlank()) {
            throw new IllegalStateException("llm response missing agentId");
        }
        String agentId = agentIdNode.asText().trim();

        Set<String> validIds = candidates.stream().map(Agent::getId).collect(Collectors.toUnmodifiableSet());
        if (!validIds.contains(agentId)) {
            throw new IllegalStateException("llm hallucinated agentId=" + agentId + "; valid=" + validIds);
        }

        double confidence = node.has("confidence") ? node.get("confidence").asDouble(0.5) : 0.5;
        confidence = Math.max(0.0, Math.min(1.0, confidence));

        String reasoning = node.has("reasoning") && !node.get("reasoning").asText().isBlank()
                ? node.get("reasoning").asText()
                : "AI recommended " + agentId + ".";

        return new Recommendation(agentId, confidence, reasoning);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
