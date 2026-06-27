package hackathon.project.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "orders")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Order {

    @Id
    private String id;

    private String description;

    @Column(name = "assigned_agent_id")
    private String assignedAgentId;

    @Enumerated(EnumType.STRING)
    private OrderStatus status;

    @Column(name = "created_at")
    private Instant createdAt;

    // Sprint-2 seams — nullable on purpose.
    private String zone;

    @Column(name = "weight_class")
    private String weightClass;

    @Column(name = "sla_deadline")
    private Instant slaDeadline;
}
