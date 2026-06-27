package hackathon.project.web;

import hackathon.project.domain.Agent;
import hackathon.project.repo.AgentRepository;
import hackathon.project.service.AssignmentService;
import hackathon.project.web.dto.UpdateAgentStatusRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/agents")
public class AgentController {

    private final AgentRepository agents;
    private final AssignmentService assignment;

    public AgentController(AgentRepository agents, AssignmentService assignment) {
        this.agents = agents;
        this.assignment = assignment;
    }

    @GetMapping
    public List<Agent> list() {
        return agents.findAll();
    }

    @PatchMapping("/{id}/status")
    public ResponseEntity<Agent> updateStatus(@PathVariable String id,
                                              @RequestBody UpdateAgentStatusRequest req) {
        if (req.status() == null || agents.findById(id).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        // Returns immediately. If the new status is OFFLINE, AssignmentService publishes
        // an AgentWentOfflineEvent and the async loop (T-4) picks it up.
        return ResponseEntity.ok(assignment.changeAgentStatus(id, req.status()));
    }
}
