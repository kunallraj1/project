package hackathon.project.service;

import hackathon.project.domain.Agent;
import hackathon.project.domain.AgentStatus;
import hackathon.project.domain.Order;
import hackathon.project.domain.OrderStatus;
import hackathon.project.events.AgentWentOfflineEvent;
import hackathon.project.repo.AgentRepository;
import hackathon.project.repo.OrderRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.NoSuchElementException;

/**
 * Single writer for {@link Agent#getActiveOrderCount()} and {@link Agent#getStatus()}.
 *
 * Nothing else in the codebase is permitted to mutate those two fields. See ADR-0 (T-1 note).
 */
@Service
public class AssignmentService {

    private final OrderRepository orders;
    private final AgentRepository agents;
    private final ApplicationEventPublisher events;

    public AssignmentService(OrderRepository orders,
                             AgentRepository agents,
                             ApplicationEventPublisher events) {
        this.orders = orders;
        this.agents = agents;
        this.events = events;
    }

    /**
     * Create and assign a brand-new order to an agent. Initial assignment transition.
     */
    @Transactional
    public Order createAndAssign(Order order, String agentId) {
        Agent agent = agents.findById(agentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));
        order.setAssignedAgentId(agent.getId());
        order.setStatus(OrderStatus.ASSIGNED);
        Order saved = orders.save(order);

        agent.setActiveOrderCount(agent.getActiveOrderCount() + 1);
        if (agent.getStatus() != AgentStatus.OFFLINE) {
            agent.setStatus(AgentStatus.BUSY);
        }
        agents.save(agent);
        return saved;
    }

    /**
     * Reassign an order from its current holder to a new agent.
     * Order moves to REASSIGNED, counts/status adjust on both agents.
     */
    @Transactional
    public Order reassignOrder(String orderId, String newAgentId) {
        Order order = orders.findById(orderId)
                .orElseThrow(() -> new NoSuchElementException("Order not found: " + orderId));
        Agent newAgent = agents.findById(newAgentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + newAgentId));

        String previousAgentId = order.getAssignedAgentId();
        if (previousAgentId != null && !previousAgentId.equals(newAgentId)) {
            agents.findById(previousAgentId).ifPresent(prev -> {
                prev.setActiveOrderCount(Math.max(0, prev.getActiveOrderCount() - 1));
                // OFFLINE is sticky — load freeing on an offline agent does not promote them.
                if (prev.getStatus() != AgentStatus.OFFLINE) {
                    prev.setStatus(prev.getActiveOrderCount() == 0 ? AgentStatus.AVAILABLE : AgentStatus.BUSY);
                }
                agents.save(prev);
            });
        }

        newAgent.setActiveOrderCount(newAgent.getActiveOrderCount() + 1);
        if (newAgent.getStatus() != AgentStatus.OFFLINE) {
            newAgent.setStatus(AgentStatus.BUSY);
        }
        agents.save(newAgent);

        order.setAssignedAgentId(newAgentId);
        order.setStatus(OrderStatus.REASSIGNED);
        return orders.save(order);
    }

    /**
     * Mutate an agent's status. The OFFLINE transition publishes a domain event;
     * the async re-planning loop (T-4) listens for it.
     */
    @Transactional
    public Agent changeAgentStatus(String agentId, AgentStatus newStatus) {
        Agent agent = agents.findById(agentId)
                .orElseThrow(() -> new NoSuchElementException("Agent not found: " + agentId));
        AgentStatus previous = agent.getStatus();
        agent.setStatus(newStatus);
        agents.save(agent);

        if (newStatus == AgentStatus.OFFLINE && previous != AgentStatus.OFFLINE) {
            events.publishEvent(new AgentWentOfflineEvent(agentId));
        }
        return agent;
    }

    /**
     * Move an order to REASSIGNMENT_PENDING. Used by the async loop before persisting a suggestion.
     * Counts are not adjusted here — the old holder is offline and still nominally carries the order
     * until ops accepts a recommendation.
     *
     * Both ASSIGNED and REASSIGNED transition to PENDING — the latter covers the case where the
     * agent who picked up an order via a previous re-plan now goes offline themselves.
     */
    @Transactional
    public Order markPending(String orderId) {
        Order order = orders.findById(orderId)
                .orElseThrow(() -> new NoSuchElementException("Order not found: " + orderId));
        if (order.getStatus() == OrderStatus.ASSIGNED || order.getStatus() == OrderStatus.REASSIGNED) {
            order.setStatus(OrderStatus.REASSIGNMENT_PENDING);
            return orders.save(order);
        }
        return order;
    }
}
