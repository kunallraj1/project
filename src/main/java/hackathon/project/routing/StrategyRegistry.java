package hackathon.project.routing;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class StrategyRegistry {

    private final Map<String, RoutingStrategy> byName;

    public StrategyRegistry(List<RoutingStrategy> all) {
        this.byName = all.stream()
                .collect(Collectors.toUnmodifiableMap(RoutingStrategy::name, s -> s));
    }

    public RoutingStrategy resolve(String name) {
        RoutingStrategy s = byName.get(name);
        if (s == null) {
            throw new NoSuchElementException(
                    "Unknown routing strategy: " + name + "; known: " + byName.keySet());
        }
        return s;
    }

    public Set<String> known() {
        return byName.keySet();
    }
}
