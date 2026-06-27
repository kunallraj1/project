package hackathon.project.routing;

import hackathon.project.domain.Agent;
import hackathon.project.domain.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Recommend the agent carrying the fewest active orders. Deterministic,
 * dependency-free, and the fallback when the AI strategy is unavailable.
 *
 * Confidence heuristic (deliberately simple, documented here):
 *   base   = 0.85 - 0.05 * chosenLoad      (lower load → more confident)
 *   tied   = 0.05 * (number of other agents with the same load)
 *   conf   = clamp(base - tied, 0.5, 0.95)
 *
 * So a sole 0-load agent → 0.85; two tied at 0 → 0.80 each (ambiguous); a sole
 * 2-load agent → 0.75 (we'd rather have something better but it's the best we have).
 */
@Component
public class RuleBasedStrategy implements RoutingStrategy {

    public static final String NAME = "rule-based";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Recommendation> recommend(Order order,
                                          List<Agent> candidates,
                                          TriggerContext ignored) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }

        List<Agent> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingInt(Agent::getActiveOrderCount).thenComparing(Agent::getId));

        int topLoad = sorted.get(0).getActiveOrderCount();
        long tiedAtTop = sorted.stream().filter(a -> a.getActiveOrderCount() == topLoad).count();

        List<Recommendation> out = new ArrayList<>(sorted.size());
        for (Agent agent : sorted) {
            double confidence = scoreFor(agent.getActiveOrderCount(), topLoad, tiedAtTop);
            String reasoning = String.format(
                    "%s has the lightest load (%d active order%s) among available agents.",
                    agent.getName(),
                    agent.getActiveOrderCount(),
                    agent.getActiveOrderCount() == 1 ? "" : "s");
            out.add(new Recommendation(agent.getId(), confidence, reasoning));
        }
        return out;
    }

    private static double scoreFor(int load, int topLoad, long tiedAtTop) {
        double base = 0.85 - 0.05 * load;
        double tiePenalty = (load == topLoad) ? 0.05 * (tiedAtTop - 1) : 0.0;
        double raw = base - tiePenalty;
        return Math.max(0.5, Math.min(0.95, raw));
    }
}
