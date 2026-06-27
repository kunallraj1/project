package hackathon.project.repo;

import hackathon.project.domain.ReassignmentSuggestion;
import hackathon.project.domain.SuggestionStatus;
import hackathon.project.domain.TriggerReason;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReassignmentSuggestionRepository extends JpaRepository<ReassignmentSuggestion, String> {

    List<ReassignmentSuggestion> findByStatus(SuggestionStatus status);

    Optional<ReassignmentSuggestion> findFirstByOrderIdAndStatusAndTriggerReason(
            String orderId, SuggestionStatus status, TriggerReason triggerReason);

    List<ReassignmentSuggestion> findByOrderIdOrderByCreatedAtDesc(String orderId);

    List<ReassignmentSuggestion> findByStatusAndTriggerReason(SuggestionStatus status, TriggerReason triggerReason);
}
