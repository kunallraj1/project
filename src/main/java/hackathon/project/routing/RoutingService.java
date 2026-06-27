package hackathon.project.routing;

import hackathon.project.domain.Agent;
import hackathon.project.domain.AgentStatus;
import hackathon.project.domain.Order;
import hackathon.project.domain.ReassignmentSuggestion;
import hackathon.project.domain.SuggestionStatus;
import hackathon.project.domain.TriggerReason;
import hackathon.project.repo.AgentRepository;
import hackathon.project.repo.ReassignmentSuggestionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The single entry point for "run the active strategy and persist a suggestion."
 * Called both by the HTTP /suggest endpoint and the async re-planning loop.
 *
 * Strategy resolution is per-call from {@link RoutingConfig} — flipping the active
 * strategy does not require a restart and does not require re-wiring callers.
 */
@Service
public class RoutingService {

    private static final Logger log = LoggerFactory.getLogger(RoutingService.class);

    private final StrategyRegistry registry;
    private final RoutingConfig config;
    private final AgentRepository agents;
    private final ReassignmentSuggestionRepository suggestions;

    public RoutingService(StrategyRegistry registry,
                          RoutingConfig config,
                          AgentRepository agents,
                          ReassignmentSuggestionRepository suggestions) {
        this.registry = registry;
        this.config = config;
        this.agents = agents;
        this.suggestions = suggestions;
    }

    @Transactional
    public ReassignmentSuggestion suggest(Order order, TriggerContext ctx) {
        RoutingStrategy active = registry.resolve(config.getActiveStrategy());
        log.info("routing.suggest order={} trigger={} strategy={}",
                order.getId(), ctx.triggerReason(), active.name());

        List<Agent> candidates = candidatesFor(order, ctx);
        List<Recommendation> recs = active.recommend(order, candidates, ctx);

        ReassignmentSuggestion suggestion;
        if (recs.isEmpty()) {
            // Edge: no eligible candidate. Surface as escalation, don't recommend
            // an overloaded or offline agent. See ADR.
            log.warn("routing.no_candidate order={} trigger={}", order.getId(), ctx.triggerReason());
            suggestion = ReassignmentSuggestion.pending(
                    order.getId(),
                    null,
                    0.0,
                    "No eligible agent — every other agent is offline or unavailable. Escalate manually.",
                    ctx.triggerReason());
        } else {
            Recommendation top = recs.get(0);
            suggestion = ReassignmentSuggestion.pending(
                    order.getId(),
                    top.agentId(),
                    top.confidence(),
                    top.reasoning(),
                    ctx.triggerReason());
        }
        return suggestions.save(suggestion);
    }

    /**
     * Candidate set: not OFFLINE, not the current holder, not the failed agent (for replans).
     *
     * Each candidate's load is the persisted {@code activeOrderCount} PLUS the count of
     * still-pending {@code AGENT_OFFLINE} suggestions already targeting them. Without this,
     * a single loop run would recommend the same agent for every stranded order — the DB
     * load stays at 0/0 until ops accepts, so a deterministic tie-break would route the
     * whole batch to the lowest-id available agent. With it, the loop self-balances:
     * once a candidate is queued for a recovery, their projected load competes against
     * the next stranded order.
     *
     * The returned agents are detached copies — mutating them does not touch JPA state.
     */
    private List<Agent> candidatesFor(Order order, TriggerContext ctx) {
        Map<String, Long> projected = suggestions
                .findByStatusAndTriggerReason(SuggestionStatus.PENDING, TriggerReason.AGENT_OFFLINE)
                .stream()
                .map(ReassignmentSuggestion::getRecommendedAgentId)
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(id -> id, Collectors.counting()));

        return agents.findAll().stream()
                .filter(a -> a.getStatus() != AgentStatus.OFFLINE)
                .filter(a -> !a.getId().equals(order.getAssignedAgentId()))
                .filter(a -> ctx.failedAgentId() == null || !a.getId().equals(ctx.failedAgentId()))
                .map(a -> withProjectedLoad(a, projected.getOrDefault(a.getId(), 0L).intValue()))
                .toList();
    }

    private static Agent withProjectedLoad(Agent original, int extra) {
        if (extra == 0) {
            return original;
        }
        Agent copy = new Agent();
        copy.setId(original.getId());
        copy.setName(original.getName());
        copy.setActiveOrderCount(original.getActiveOrderCount() + extra);
        copy.setStatus(original.getStatus());
        copy.setZone(original.getZone());
        copy.setMaxCapacity(original.getMaxCapacity());
        return copy;
    }
}
