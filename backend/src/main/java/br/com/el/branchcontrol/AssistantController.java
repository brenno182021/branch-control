package br.com.el.branchcontrol;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    private static final int MAX_REQUEST_BYTES = 170_000;
    private static final Set<String> CHAT_FIELDS = Set.of("message", "history", "environmentId", "planId", "runId");
    private static final Set<String> TURN_FIELDS = Set.of("role", "content");
    private final LocalAssistantService assistant;
    private final ObjectReader reader;

    public AssistantController(LocalAssistantService assistant, ObjectMapper json) {
        this.assistant = assistant;
        reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    record Turn(String role, String content) {}
    record Chat(String message, List<Turn> history, String environmentId, String planId, String runId) {}
    public record Status(boolean enabled, String model, String message) {}
    public record Answer(String answer, String model) {}

    @GetMapping("/status")
    public Status status() {
        return assistant.status();
    }

    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Answer chat(HttpServletRequest request, Authentication auth) {
        return assistant.chat(AuthController.actor(auth), readChat(request));
    }

    private Chat readChat(HttpServletRequest request) {
        try {
            if (request.getContentLengthLong() > MAX_REQUEST_BYTES) throw invalid();
            byte[] bytes = request.getInputStream().readNBytes(MAX_REQUEST_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_REQUEST_BYTES) throw invalid();
            JsonNode body = reader.readTree(bytes);
            checkFields(body, CHAT_FIELDS);
            return new Chat(text(body, "message", 2_000), history(body.get("history")),
                    id(body, "environmentId"), id(body, "planId"), id(body, "runId"));
        } catch (IOException | JacksonException ex) {
            throw invalid();
        }
    }

    private static List<Turn> history(JsonNode node) {
        if (node == null) return List.of();
        if (!node.isArray() || node.size() > 12) throw invalid();
        var turns = new ArrayList<Turn>();
        for (JsonNode turn : node) {
            checkFields(turn, TURN_FIELDS);
            String role = text(turn, "role", 9);
            if (!role.equals("user") && !role.equals("assistant")) throw invalid();
            turns.add(new Turn(role, text(turn, "content", 2_000)));
        }
        return List.copyOf(turns);
    }

    private static void checkFields(JsonNode node, Set<String> allowed) {
        if (node == null || !node.isObject() || !allowed.containsAll(node.propertyNames())) throw invalid();
    }

    private static String text(JsonNode parent, String field, int limit) {
        JsonNode node = parent.get(field);
        if (node == null || !node.isTextual()) throw invalid();
        String text = node.stringValue();
        if (text.isBlank() || text.length() > limit) throw invalid();
        return text;
    }

    private static String id(JsonNode parent, String field) {
        JsonNode node = parent.get(field);
        return node == null || node.isNull() ? null : text(parent, field, 64);
    }

    private static AppException invalid() {
        return AppException.bad("Confira a pergunta, o histórico e o contexto selecionado do assistente.");
    }
}
