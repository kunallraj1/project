package hackathon.project.routing;

import hackathon.project.domain.TriggerReason;

/**
 * Why the routing call is happening. For AGENT_OFFLINE, the failed agent id and the
 * total stranded-order count let the AI prompt know it's a recovery situation, not
 * a fresh assignment.
 */
public record TriggerContext(TriggerReason triggerReason,
                             String failedAgentId,
                             Integer strandedOrderCount) {

    public static TriggerContext initial() {
        return new TriggerContext(TriggerReason.INITIAL, null, null);
    }

    public static TriggerContext agentOffline(String failedAgentId, int strandedOrderCount) {
        return new TriggerContext(TriggerReason.AGENT_OFFLINE, failedAgentId, strandedOrderCount);
    }
}
