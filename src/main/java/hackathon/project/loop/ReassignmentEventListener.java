package hackathon.project.loop;

import hackathon.project.domain.Order;
import hackathon.project.domain.OrderStatus;
import hackathon.project.domain.SuggestionStatus;
import hackathon.project.domain.TriggerReason;
import hackathon.project.events.AgentWentOfflineEvent;
import hackathon.project.repo.OrderRepository;
import hackathon.project.repo.ReassignmentSuggestionRepository;
import hackathon.project.routing.RoutingService;
import hackathon.project.routing.TriggerContext;
import hackathon.project.service.AssignmentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * The agentic re-planning loop.
 *
 * Fires when an agent goes OFFLINE: finds the stranded orders, transitions each to
 * REASSIGNMENT_PENDING, asks {@link RoutingService} for a suggestion (which uses the
 * active strategy — rule-based or AI), and persists it. Ops sees the suggestions on
 * the next UI poll; nobody clicked anything.
 *
 * <h3>Why this is off the request path</h3>
 * The PATCH /agents/{id}/status endpoint publishes {@link AgentWentOfflineEvent} and
 * returns immediately. {@code @TransactionalEventListener(AFTER_COMMIT)} ensures we
 * only run after that PATCH transaction commits, and {@code @Async} runs us on a
 * separate thread so the HTTP response isn't waiting.
 *
 * <h3>Idempotency</h3>
 * If a PENDING suggestion with {@code triggerReason=AGENT_OFFLINE} already exists for
 * an order, we skip it. Same agent flipping offline twice produces no duplicate
 * suggestions.
 *
 * <h3>No silent drops</h3>
 * If AI fails, {@link hackathon.project.routing.AiRoutingStrategy} falls back to rule-based.
 * If every other agent is offline, {@link RoutingService} persists an
 * escalation suggestion with no recommended agent. Either way, ops sees something.
 */
@Component
public class ReassignmentEventListener {

    private static final Logger log = LoggerFactory.getLogger(ReassignmentEventListener.class);

    private final OrderRepository orders;
    private final ReassignmentSuggestionRepository suggestions;
    private final AssignmentService assignment;
    private final RoutingService routing;
    private final LoopProgressTracker progress;

    public ReassignmentEventListener(OrderRepository orders,
                                     ReassignmentSuggestionRepository suggestions,
                                     AssignmentService assignment,
                                     RoutingService routing,
                                     LoopProgressTracker progress) {
        this.orders = orders;
        this.suggestions = suggestions;
        this.assignment = assignment;
        this.routing = routing;
        this.progress = progress;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAgentOffline(AgentWentOfflineEvent event) {
        String failedAgentId = event.agentId();
        progress.start(failedAgentId);

        try {
            // Re-plannable = anything the agent is actively carrying.
            //   ASSIGNED              — original morning assignment.
            //   REASSIGNED            — picked up via a previous re-plan they accepted;
            //                           still "in flight," so if THIS agent goes offline
            //                           the order is stranded again and needs another re-plan.
            //   REASSIGNMENT_PENDING  — included so a re-fire of the event still hits dedup
            //                           cleanly instead of being mis-categorised as "nothing to do".
            // DELIVERED is excluded — the order is gone.
            List<Order> stranded = orders.findByAssignedAgentIdAndStatusIn(
                    failedAgentId,
                    List.of(OrderStatus.ASSIGNED, OrderStatus.REASSIGNED, OrderStatus.REASSIGNMENT_PENDING));

            log.info("loop.start agent={} stranded={}", failedAgentId, stranded.size());

            int created = 0;
            int skipped = 0;
            for (Order order : stranded) {
                try {
                    if (alreadyPending(order.getId())) {
                        skipped++;
                        log.info("loop.dedup orderId={} agent={}", order.getId(), failedAgentId);
                        continue;
                    }
                    // Independent transactions per order — one failure does not roll back the rest.
                    assignment.markPending(order.getId());
                    routing.suggest(order, TriggerContext.agentOffline(failedAgentId, stranded.size()));
                    created++;
                } catch (Exception e) {
                    // Single-order failure must not stop the loop — surface and continue.
                    log.error("loop.error orderId={} agent={} err={}",
                            order.getId(), failedAgentId, e.getMessage(), e);
                }
            }
            log.info("loop.end agent={} created={} skipped={}", failedAgentId, created, skipped);
        } finally {
            progress.end(failedAgentId);
        }
    }

    private boolean alreadyPending(String orderId) {
        return suggestions.findFirstByOrderIdAndStatusAndTriggerReason(
                orderId, SuggestionStatus.PENDING, TriggerReason.AGENT_OFFLINE).isPresent();
    }
}
