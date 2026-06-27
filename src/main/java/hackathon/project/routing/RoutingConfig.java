package hackathon.project.routing;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Mutable holder for the active routing strategy name. RESOLVED PER CALL by
 * {@link RoutingService} — never injected into the strategies themselves, so flipping
 * it does not need a restart.
 *
 * Seeded from {@code routing.active-strategy} at startup; the admin endpoint
 * (PATCH /admin/routing/strategy) mutates it at runtime.
 */
@Component
public class RoutingConfig {

    private volatile String activeStrategy;

    public RoutingConfig(@Value("${routing.active-strategy:rule-based}") String initial) {
        this.activeStrategy = initial;
    }

    public String getActiveStrategy() {
        return activeStrategy;
    }

    public void setActiveStrategy(String name) {
        this.activeStrategy = name;
    }
}
