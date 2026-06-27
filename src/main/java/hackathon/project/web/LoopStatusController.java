package hackathon.project.web;

import hackathon.project.loop.LoopProgressTracker;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/loop")
public class LoopStatusController {

    private final LoopProgressTracker progress;

    public LoopStatusController(LoopProgressTracker progress) {
        this.progress = progress;
    }

    public record BusyAgent(String agentId, Instant startedAt) {}

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Instant> snap = progress.snapshot();
        List<BusyAgent> busy = snap.entrySet().stream()
                .map(e -> new BusyAgent(e.getKey(), e.getValue()))
                .toList();
        return Map.of("busy", busy);
    }
}
