package hackathon.project.repo;

import hackathon.project.domain.Order;
import hackathon.project.domain.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderRepository extends JpaRepository<Order, String> {
    List<Order> findByStatus(OrderStatus status);
    List<Order> findByAssignedAgentIdAndStatusIn(String agentId, List<OrderStatus> statuses);
}
