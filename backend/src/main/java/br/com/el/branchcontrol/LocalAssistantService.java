package br.com.el.branchcontrol;

import br.com.el.branchcontrol.Models.Actor;
import br.com.el.branchcontrol.Models.RunView;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

@Service
public class LocalAssistantService {
    private static final int MAX_LOG_LINES = 10;
    private static final int MAX_LOG_CHARS = 4_000;
    private static final int MAX_BRANCH_CHARS = 300;
    private static final String DISABLED = "O assistente local está desativado no servidor.";
    private static final String INVALID_SETTINGS = "A configuração do assistente local é inválida. Verifique as configurações no servidor.";
    private static final Pattern LOG_TIMESTAMP = Pattern.compile("^\\[[0-9TZ:.-]+] ");
    private static final Pattern LOG_PROGRESS = Pattern.compile("(?:VALIDADO|APLICADO): [a-f0-9]{40,64}(?: -> [a-f0-9]{40,64})?");
    private static final Set<String> LOG_STATUS = Set.of(
            "Simulação em cópia temporária isolada; checkout original preservado.",
            "Simulação interrompida.",
            "Execução interrompida.",
            "Simulação concluída sem conflitos. HEAD original preservado.",
            "Aplicação concluída. Nenhum push foi executado.",
            "Há outra operação em andamento neste repositório.");
    private final EnvironmentStore environments;
    private final PlanStore plans;
    private final RunService runs;
    private final ObjectMapper json;
    private final Semaphore inference = new Semaphore(1);
    private final OllamaClient client;
    private final String model;
    private final String prompt;
    private final String statusMessage;

    public LocalAssistantService(AssistantProperties properties, EnvironmentStore environments,
                                 PlanStore plans, RunService runs, ObjectMapper json) {
        this.environments = environments;
        this.plans = plans;
        this.runs = runs;
        this.json = json;
        OllamaClient configuredClient = null;
        String configuredPrompt = "";
        String configuredModel = "";
        String message = INVALID_SETTINGS;
        try {
            var configuration = OllamaClient.Configuration.from(properties);
            configuredModel = configuration.model();
            if ("false".equalsIgnoreCase(properties.enabled())) {
                message = DISABLED;
            } else if ("true".equalsIgnoreCase(properties.enabled())) {
                configuredPrompt = new ClassPathResource("assistant/system-prompt.txt").getContentAsString(StandardCharsets.UTF_8);
                if (configuredPrompt.isBlank()) throw new IllegalArgumentException();
                configuredClient = new OllamaClient(configuration, json);
                message = "Assistente local configurado. A disponibilidade do modelo é verificada ao enviar uma pergunta.";
            }
        } catch (IllegalArgumentException | IOException ex) {
            // Keep other application features available with invalid configuration.
        }
        client = configuredClient;
        prompt = configuredPrompt;
        model = configuredModel;
        statusMessage = message;
    }

    AssistantController.Status status() {
        return new AssistantController.Status(client != null, model, statusMessage);
    }

    AssistantController.Answer chat(Actor actor, AssistantController.Chat request) {
        Map<String, Object> context = context(actor, request);
        if (client == null) throw new AppException(503, statusMessage);
        if (!inference.tryAcquire()) throw new AppException(429, "O assistente local está respondendo a outra pergunta. Tente novamente em instantes.");
        try {
            var messages = new ArrayList<Map<String, String>>();
            messages.add(Map.of("role", "system", "content", prompt));
            for (var turn : request.history()) {
                messages.add(Map.of("role", turn.role(), "content", json.writeValueAsString(turn.content())));
            }
            messages.add(Map.of("role", "user", "content", json.writeValueAsString(
                    Map.of("pergunta", request.message(), "contexto", context))));
            Map<String, Object> body = new HashMap<>();
            body.put("model", model);
            body.put("messages", messages);
            body.put("stream", false);
            body.put("options", Map.of("num_ctx", 4096, "num_predict", 768));
            if (model.regionMatches(true, 0, "qwen3:", 0, 6) || model.equalsIgnoreCase("qwen3")) {
                body.put("think", false);
            }
            return new AssistantController.Answer(client.chat(body), model);
        } catch (JacksonException ex) {
            throw new AppException(503, "Não foi possível preparar a pergunta para o assistente local.");
        } finally {
            inference.release();
        }
    }

    private Map<String, Object> context(Actor actor, AssistantController.Chat request) {
        if (request.runId() != null) {
            // An authorized run supersedes its ephemeral preview, which may have expired.
            var run = runs.get(request.runId(), actor);
            checkSameEnvironment(request.environmentId(), run.environmentId());
            if (request.environmentId() != null) operationalEnvironment(actor, request.environmentId());
            return runContext(run);
        }
        if (request.planId() != null) {
            var plan = plans.get(request.planId(), actor);
            environments.validatePlan(actor, plan, Permissions.PREPARE);
            checkSameEnvironment(request.environmentId(), plan.environmentId());
            var env = environments.require(actor, plan.environmentId(), Permissions.PREPARE);
            return Map.of("ambiente", env.name(), "origem", boundedBranch(plan.sourceBranch()),
                    "destino", boundedBranch(plan.targetBranch()), "commitsNaPrevia", plan.commits().size());
        }
        if (request.environmentId() != null) {
            var env = operationalEnvironment(actor, request.environmentId());
            var branches = environments.open(actor, env.id()).branches().stream().limit(20)
                    .map(branch -> boundedBranch(branch.ref())).toList();
            return Map.of("ambiente", env.name(), "branches", branches);
        }
        return Map.of();
    }

    private EnvironmentStore.Environment operationalEnvironment(Actor actor, String id) {
        var env = environments.require(actor, id, null);
        if (!environments.administrator(actor) && env.permissions().stream().noneMatch(Permissions.GIT_OPERATIONS::contains)) {
            throw new AppException(403, "Este ambiente permite apenas relatórios.");
        }
        return env;
    }

    private static void checkSameEnvironment(String requested, String actual) {
        if (requested != null && !requested.equals(actual)) {
            throw AppException.bad("O ambiente selecionado não corresponde à prévia ou execução.");
        }
    }

    private static Map<String, Object> runContext(RunView run) {
        var commits = run.commits().stream().limit(20).map(LocalAssistantService::commitProgress).toList();
        Map<String, Object> context = new HashMap<>();
        context.put("ambiente", run.environmentName());
        context.put("origem", boundedBranch(run.sourceBranch()));
        context.put("destino", boundedBranch(run.targetBranch()));
        context.put("tipo", run.simulation() ? "SIMULAÇÃO" : "APLICAÇÃO REAL");
        context.put("estado", run.state());
        context.put("commits", commits);
        context.put("log", logTail(run.lines()));
        run.commits().stream().filter(commit -> commit.state().equals("CONFLICT")).findFirst()
                .ifPresent(commit -> context.put("commitEmConflito", commitProgress(commit)));
        return context;
    }

    private static Map<String, String> commitProgress(Models.CommitProgress commit) {
        return Map.of("hash", commit.hash(), "estado", commit.state());
    }

    private static String boundedBranch(String branch) {
        return branch.substring(0, Math.min(branch.length(), MAX_BRANCH_CHARS));
    }

    private static List<String> logTail(List<String> lines) {
        var safe = new ArrayList<String>();
        int chars = 0;
        // The active log includes paths, raw Git output and commit messages. Send only known status lines.
        for (int i = Math.max(0, lines.size() - MAX_LOG_LINES); i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.length() > MAX_LOG_CHARS) continue;
            String status = LOG_TIMESTAMP.matcher(line).replaceFirst("");
            if (status.startsWith("Simulação interrompida. ")) status = "Simulação interrompida.";
            if (status.startsWith("Execução interrompida. ")) status = "Execução interrompida.";
            if (!LOG_STATUS.contains(status) && !LOG_PROGRESS.matcher(status).matches()) continue;
            if (chars + status.length() > MAX_LOG_CHARS) break;
            safe.add(status);
            chars += status.length();
        }
        return safe;
    }
}
