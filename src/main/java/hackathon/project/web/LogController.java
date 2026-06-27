package hackathon.project.web;

import hackathon.project.loop.InMemoryLogTail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/logs")
public class LogController {

    private final InMemoryLogTail tail;

    public LogController(InMemoryLogTail tail) {
        this.tail = tail;
    }

    @GetMapping
    public Map<String, Object> get(@RequestParam(defaultValue = "0") long since,
                                   @RequestParam(defaultValue = "200") int limit) {
        List<InMemoryLogTail.Entry> entries = tail.tail(since, Math.min(Math.max(limit, 1), 500));
        long lastSeq = entries.isEmpty() ? since : entries.get(entries.size() - 1).seq();
        return Map.of(
                "entries", entries,
                "since", lastSeq,
                "latest", tail.latestSeq());
    }
}
