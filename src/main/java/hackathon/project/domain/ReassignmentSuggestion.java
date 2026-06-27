package hackathon.project.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "reassignment_suggestions")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReassignmentSuggestion {

    @Id
    private String id;

    @Column(name = "order_id")
    private String orderId;

    @Column(name = "recommended_agent_id")
    private String recommendedAgentId;

    private double confidence;

    @Lob
    @Column(length = 4000)
    private String reasoning;

    @Enumerated(EnumType.STRING)
    private SuggestionStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_reason")
    private TriggerReason triggerReason;

    @Column(name = "created_at")
    private Instant createdAt;

    public static ReassignmentSuggestion pending(String orderId,
                                                 String recommendedAgentId,
                                                 double confidence,
                                                 String reasoning,
                                                 TriggerReason triggerReason) {
        ReassignmentSuggestion s = new ReassignmentSuggestion();
        s.setId(UUID.randomUUID().toString());
        s.setOrderId(orderId);
        s.setRecommendedAgentId(recommendedAgentId);
        s.setConfidence(confidence);
        s.setReasoning(reasoning);
        s.setStatus(SuggestionStatus.PENDING);
        s.setTriggerReason(triggerReason);
        s.setCreatedAt(Instant.now());
        return s;
    }
}
