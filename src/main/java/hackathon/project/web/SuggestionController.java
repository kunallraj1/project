package hackathon.project.web;

import hackathon.project.domain.ReassignmentSuggestion;
import hackathon.project.domain.SuggestionStatus;
import hackathon.project.repo.ReassignmentSuggestionRepository;
import hackathon.project.service.AssignmentService;
import hackathon.project.web.dto.UpdateSuggestionRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/suggestions")
public class SuggestionController {

    private final ReassignmentSuggestionRepository suggestions;
    private final AssignmentService assignment;

    public SuggestionController(ReassignmentSuggestionRepository suggestions,
                                AssignmentService assignment) {
        this.suggestions = suggestions;
        this.assignment = assignment;
    }

    @GetMapping
    public List<ReassignmentSuggestion> list(@RequestParam(required = false) SuggestionStatus status) {
        return status == null ? suggestions.findAll() : suggestions.findByStatus(status);
    }

    @PatchMapping("/{id}")
    @Transactional
    public ResponseEntity<ReassignmentSuggestion> update(@PathVariable String id,
                                                         @RequestBody UpdateSuggestionRequest req) {
        ReassignmentSuggestion suggestion = suggestions.findById(id).orElse(null);
        if (suggestion == null || req.status() == null) {
            return ResponseEntity.notFound().build();
        }
        if (suggestion.getStatus() != SuggestionStatus.PENDING) {
            // already decided — idempotent no-op
            return ResponseEntity.ok(suggestion);
        }

        switch (req.status()) {
            case ACCEPTED -> {
                assignment.reassignOrder(suggestion.getOrderId(), suggestion.getRecommendedAgentId());
                suggestion.setStatus(SuggestionStatus.ACCEPTED);
            }
            case REJECTED -> suggestion.setStatus(SuggestionStatus.REJECTED);
            default -> {
                return ResponseEntity.badRequest().build();
            }
        }
        return ResponseEntity.ok(suggestions.save(suggestion));
    }
}
