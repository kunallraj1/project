package hackathon.project.repo;

import hackathon.project.domain.Agent;
import hackathon.project.domain.AgentStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AgentRepository extends JpaRepository<Agent, String> {
    List<Agent> findByStatus(AgentStatus status);
}
