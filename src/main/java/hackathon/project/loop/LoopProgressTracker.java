package hackathon.project.loop;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks which agents currently have an async re-planning loop in flight, so the
 * UI can show "re-planning..." rather than appearing frozen during multi-second
 * LLM calls. In-memory only — this is a UI affordance, not durable state.
 */
@Component
public class LoopProgressTracker {

    private final Map<String, Instant> inFlight = new ConcurrentHashMap<>();

    public void start(String agentId) {
        inFlight.put(agentId, Instant.now());
    }

    public void end(String agentId) {
        inFlight.remove(agentId);
    }

    public Set<String> busyAgents() {
        return Set.copyOf(inFlight.keySet());
    }

    public Map<String, Instant> snapshot() {
        return Map.copyOf(inFlight);
    }
}
