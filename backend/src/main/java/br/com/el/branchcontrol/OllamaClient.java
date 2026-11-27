package br.com.el.branchcontrol;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.*;
import java.util.regex.Pattern;

final class OllamaClient {
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_ANSWER_CHARS = 12_000;
    private static final String UNAVAILABLE = "O assistente local está indisponível. Tente novamente ou verifique o serviço no servidor.";
    private static final Pattern MODEL = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}(?::[a-zA-Z0-9][a-zA-Z0-9._-]{0,63})?");
    private static final Pattern CLOUD = Pattern.compile("(?:^|[:._-])cloud(?:$|[:._-])");

    record Configuration(URI endpoint, String model, Duration timeout) {
        static Configuration from(AssistantProperties properties) {
            String model = properties.model();
            if (!MODEL.matcher(model).matches() || CLOUD.matcher(model.toLowerCase(Locale.ROOT)).find()) {
                throw new IllegalArgumentException();
            }
            URI base = URI.create(properties.baseUrl());
            String host = base.getHost();
            if (!"http".equalsIgnoreCase(base.getScheme()) || host == null
                    || !(host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost") || host.equals("[::1]"))
                    || base.getPort() < 1 || base.getPort() > 65535 || base.getRawUserInfo() != null
                    || base.getRawQuery() != null || base.getRawFragment() != null
                    || !(base.getRawPath().isEmpty() || base.getRawPath().equals("/"))) {
                throw new IllegalArgumentException();
            }
            int seconds = Integer.parseInt(properties.timeoutSeconds());
            if (seconds < 5 || seconds > 300) throw new IllegalArgumentException();
            // Resolve the conventional localhost spelling to an explicit loopback address.
            String address = host.equalsIgnoreCase("localhost") ? "127.0.0.1" : host;
            return new Configuration(URI.create("http://" + address + ":" + base.getPort() + "/api/chat"),
                    model, Duration.ofSeconds(seconds));
        }
    }

    private static final ProxySelector DIRECT = new ProxySelector() {
        @Override public List<Proxy> select(URI uri) {
            return List.of(Proxy.NO_PROXY);
        }
        @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
    };

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .proxy(DIRECT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final Configuration config;
    private final ObjectMapper json;

    OllamaClient(Configuration config, ObjectMapper json) {
        this.config = config;
        this.json = json;
    }

    String chat(Map<String, Object> body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(config.endpoint())
                    .timeout(config.timeout())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)))
                    .build();
            var pending = http.sendAsync(request, info -> new BoundedBody());
            HttpResponse<byte[]> response;
            try {
                response = pending.get(config.timeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException ex) {
                pending.cancel(true);
                throw timeout();
            } catch (InterruptedException ex) {
                pending.cancel(true);
                Thread.currentThread().interrupt();
                throw unavailable();
            }
            if (response.statusCode() == 404) {
                throw new AppException(503, "O modelo configurado não foi encontrado no serviço local. Verifique o modelo no servidor.");
            }
            if (response.statusCode() != 200) throw unavailable();
            JsonNode root = json.readTree(response.body());
            if (root == null) throw unavailable();
            JsonNode content = root.path("message").path("content");
            if (!content.isTextual()) throw unavailable();
            String answer = content.stringValue();
            if (answer.isBlank() || answer.length() > MAX_ANSWER_CHARS) throw unavailable();
            return answer;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof HttpTimeoutException) throw timeout();
            throw unavailable();
        } catch (JacksonException | IllegalArgumentException ex) {
            throw unavailable();
        }
    }

    private static AppException unavailable() {
        return new AppException(503, UNAVAILABLE);
    }

    private static AppException timeout() {
        return new AppException(504, "O assistente local demorou demais para responder. Tente novamente.");
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - output.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException());
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                output.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override public void onError(Throwable failure) {
            result.completeExceptionally(failure);
        }

        @Override public void onComplete() {
            result.complete(output.toByteArray());
        }
    }
}
