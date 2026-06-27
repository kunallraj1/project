package hackathon.project.web.dto;

import hackathon.project.domain.SuggestionStatus;

public record UpdateSuggestionRequest(SuggestionStatus status) {}
