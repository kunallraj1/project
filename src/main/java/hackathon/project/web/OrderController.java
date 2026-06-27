package hackathon.project.web;

import hackathon.project.domain.Order;
import hackathon.project.domain.OrderStatus;
import hackathon.project.domain.ReassignmentSuggestion;
import hackathon.project.repo.AgentRepository;
import hackathon.project.repo.OrderRepository;
import hackathon.project.routing.RoutingService;
import hackathon.project.routing.TriggerContext;
import hackathon.project.service.AssignmentService;
import hackathon.project.web.dto.CreateOrderRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/orders")
public class OrderController {

    private final OrderRepository orders;
    private final AgentRepository agents;
    private final AssignmentService assignment;
    private final RoutingService routing;

    public OrderController(OrderRepository orders,
                           AgentRepository agents,
                           AssignmentService assignment,
                           RoutingService routing) {
        this.orders = orders;
        this.agents = agents;
        this.assignment = assignment;
        this.routing = routing;
    }

    @PostMapping
    public ResponseEntity<Order> create(@RequestBody CreateOrderRequest req) {
        if (req.assignedAgentId() == null || req.assignedAgentId().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        if (agents.findById(req.assignedAgentId()).isEmpty()) {
            return ResponseEntity.badRequest().build();
        }

        Order order = new Order();
        order.setId("ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        order.setDescription(req.description());
        order.setCreatedAt(Instant.now());

        return ResponseEntity.ok(assignment.createAndAssign(order, req.assignedAgentId()));
    }

    @GetMapping
    public List<Order> list(@RequestParam(required = false) OrderStatus status) {
        return status == null ? orders.findAll() : orders.findByStatus(status);
    }

    @PostMapping("/{id}/suggest")
    public ResponseEntity<ReassignmentSuggestion> suggest(@PathVariable String id) {
        Order order = orders.findById(id).orElse(null);
        if (order == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(routing.suggest(order, TriggerContext.initial()));
    }
}
