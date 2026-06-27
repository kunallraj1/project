package hackathon.project.routing;

import hackathon.project.domain.Agent;
import hackathon.project.domain.Order;

import java.util.List;

/**
 * One contract; two implementations (rule-based + AI). Recommendations are returned
 * ordered, best first — the top element is the suggestion, the rest are alternatives.
 *
 * Sprint-2 will add a ZoneAffinityStrategy by implementing this interface and registering
 * the bean — no other code change.
 */
public interface RoutingStrategy {

    String name();

    List<Recommendation> recommend(Order order,
                                   List<Agent> availableAgents,
                                   TriggerContext context);
}
