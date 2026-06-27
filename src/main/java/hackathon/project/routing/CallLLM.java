package hackathon.project.routing;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Thin shim around Ollama's /api/generate. Returns the model's raw text response,
 * or throws {@link LlmException} on any failure (connect / timeout / non-2xx / empty).
 *
 * The brief stipulates a callLLM(String prompt) utility — this is it. Parsing,
 * validating, and falling back are the strategy's job, not this class's.
 */
@Component
public class CallLLM {

    private static final Logger log = LoggerFactory.getLogger(CallLLM.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final boolean enabled;
    private final String baseUrl;
    private final String model;
    private final Duration timeout;
    private final HttpClient http;

    public CallLLM(@Value("${llm.enabled:true}") boolean enabled,
                   @Value("${llm.base-url:http://localhost:11434}") String baseUrl,
                   @Value("${llm.model:llama3.2}") String model,
                   @Value("${llm.timeout-ms:8000}") long timeoutMs) {
        this.enabled = enabled;
        this.baseUrl = baseUrl;
        this.model = model;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(2000, timeoutMs)))
                .build();
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Returns the model's raw text reply for the given prompt.
     * @throws LlmException on any failure (callers fall back to rule-based)
     */
    public String call(String prompt) {
        if (!enabled) {
            throw new LlmException("llm disabled by config");
        }
        try {
            ObjectNode body = MAPPER.createObjectNode();
            body.put("model", model);
            body.put("prompt", prompt);
            body.put("stream", false);
            body.put("format", "json");

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/generate"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                    .build();

            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                throw new LlmException("ollama returned http " + res.statusCode() + ": "
                        + truncate(res.body(), 200));
            }

            JsonNode root = MAPPER.readTree(res.body());
            JsonNode response = root.get("response");
            if (response == null || response.asText().isBlank()) {
                throw new LlmException("ollama returned empty response field");
            }
            return response.asText();
        } catch (LlmException e) {
            throw e;
        } catch (java.net.http.HttpTimeoutException e) {
            throw new LlmException("ollama timed out after " + timeout.toMillis() + "ms", e);
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw new LlmException("ollama call failed: " + msg, e);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    public static class LlmException extends RuntimeException {
        public LlmException(String msg) { super(msg); }
        public LlmException(String msg, Throwable cause) { super(msg, cause); }
    }
}
