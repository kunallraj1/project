package hackathon.project.web;

import hackathon.project.routing.RoutingConfig;
import hackathon.project.routing.StrategyRegistry;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/admin/routing")
public class AdminController {

    private final RoutingConfig config;
    private final StrategyRegistry registry;

    public AdminController(RoutingConfig config, StrategyRegistry registry) {
        this.config = config;
        this.registry = registry;
    }

    @GetMapping("/strategy")
    public Map<String, Object> current() {
        return Map.of(
                "active", config.getActiveStrategy(),
                "known", registry.known());
    }

    public record StrategyRequest(String name) {}

    @PatchMapping("/strategy")
    public ResponseEntity<Map<String, Object>> flip(@RequestBody StrategyRequest req) {
        if (req.name() == null || !registry.known().contains(req.name())) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "unknown strategy",
                    "known", registry.known()));
        }
        config.setActiveStrategy(req.name());
        return ResponseEntity.ok(Map.of(
                "active", config.getActiveStrategy(),
                "known", registry.known()));
    }
}
