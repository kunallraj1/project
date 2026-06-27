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

@Entity
@Table(name = "agents")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Agent {

    @Id
    private String id;

    private String name;

    @Column(name = "active_order_count")
    private int activeOrderCount;

    @Enumerated(EnumType.STRING)
    private AgentStatus status;

    // Sprint-2 seams — nullable on purpose.
    private String zone;

    @Column(name = "max_capacity")
    private Integer maxCapacity;
}
