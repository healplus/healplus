package org.redisus.interop;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

public final class Gateway {
    private static final String ANALYSES = "/api/v1/analyses";
    private static final String FHIR_JSON = "application/fhir+json";
    private static final String ID = "(?!(?:\\.|\\.\\.)(?:/|$))[A-Za-z0-9.-]{1,64}";
    private static final Pattern STATUS = Pattern.compile(ANALYSES + "/" + ID);
    private static final Pattern READ = Pattern.compile(ANALYSES + "/" + ID + "(?:/result|/payload|/images/" + ID + ")?");
    private static final Pattern BEARER = Pattern.compile("Bearer [A-Za-z0-9._~+/-]+=*", Pattern.CASE_INSENSITIVE);
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._-]{8,128}");
    private static final int MAX_REQUEST_BYTES = 28 * 1024 * 1024;
    private static final int MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
    private static final Duration UPSTREAM_TIMEOUT = Duration.ofSeconds(30);
    private static final List<String> RESPONSE_HEADERS = List.of(
            "Content-Type", "Content-Disposition", "Retry-After", "WWW-Authenticate");

    private final Semaphore active = new Semaphore(8);
    private final Semaphore submissions = new Semaphore(2);
    private final URI upstream;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private Gateway(URI upstream) {
        this.upstream = upstream;
    }

    public static void main(String[] args) throws IOException {
        URI upstream = URI.create(System.getenv().getOrDefault("HEAL_INTAKE_ORIGIN", "http://127.0.0.1:8000"));
        boolean loopbackHttp = "http".equals(upstream.getScheme()) && "127.0.0.1".equals(upstream.getHost());
        if ((!loopbackHttp && !"https".equals(upstream.getScheme())) || upstream.getHost() == null
                || upstream.getUserInfo() != null || upstream.getRawQuery() != null || upstream.getRawFragment() != null
                || !List.of("", "/").contains(upstream.getRawPath())) {
            throw new IllegalArgumentException("HEAL_INTAKE_ORIGIN deve ser uma origem HTTPS ou HTTP em 127.0.0.1.");
        }

        System.setProperty("jdk.httpserver.maxConnections", "64");
        System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384");
        // OpenJDK 21 interprets these two HttpServer properties in seconds.
        System.setProperty("sun.net.httpserver.maxReqTime", "30");
        System.setProperty("sun.net.httpserver.maxRspTime", "60");
        int port = Integer.parseInt(System.getenv().getOrDefault("HEAL_GATEWAY_PORT", "8080"));
        Gateway gateway = new Gateway(upstream);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
        server.createContext("/", gateway::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(2)));
        server.start();
        System.out.println("Heal+ gateway listening on 127.0.0.1:" + server.getAddress().getPort());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            if (!active.tryAcquire()) {
                fail(exchange, 429, "throttled", "Gateway ocupado. Tente novamente em instantes.");
                return;
            }
            try {
                route(exchange);
            } finally {
                active.release();
            }
        }
    }

    private void route(HttpExchange exchange) throws IOException {
        var target = exchange.getRequestURI();
        var path = target.getRawPath();
        String method = exchange.getRequestMethod();
        boolean submission = ANALYSES.equals(path);
        boolean health = "/_health".equals(path);
        if (target.isAbsolute() || path == null || (!submission && !health && !READ.matcher(path).matches())) {
            fail(exchange, 404, "not-found", "Rota indisponível.");
            return;
        }
        String allowed = submission ? "POST" : "GET";
        if (!allowed.equals(method)) {
            exchange.getResponseHeaders().set("Allow", allowed);
            fail(exchange, 405, "not-supported", "Método indisponível para esta rota.");
            return;
        }
        if (target.getRawQuery() != null && !target.getRawQuery().isEmpty()) {
            fail(exchange, 400, "invalid", "Esta rota não aceita parâmetros de URL.");
            return;
        }
        if (health) {
            send(exchange, 200, "application/json", "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }

        String authorization = singleHeader(exchange, "Authorization");
        if (authorization == null || !BEARER.matcher(authorization).matches()) {
            fail(exchange, 401, "login", "Envie uma sessão Bearer válida.");
            return;
        }
        var request = HttpRequest.newBuilder(upstream.resolve(path))
                .timeout(UPSTREAM_TIMEOUT)
                .header("Authorization", "Bearer " + authorization.substring(7));
        if (!submission) {
            forward(exchange, request.GET().build());
        } else if (submissions.tryAcquire()) {
            try {
                submit(exchange, request);
            } finally {
                submissions.release();
            }
        } else {
            fail(exchange, 429, "throttled", "Recepção ocupada. Tente novamente em instantes.");
        }
    }

    private void submit(HttpExchange exchange, HttpRequest.Builder request) throws IOException {
        if (!"true".equals(singleHeader(exchange, "X-Patient-Consent"))) {
            fail(exchange, 403, "forbidden", "Confirme o consentimento com X-Patient-Consent: true.");
            return;
        }
        String contentType = singleHeader(exchange, "Content-Type");
        String encoding = singleHeader(exchange, "Content-Encoding");
        if (!r4MediaType(contentType) || (exchange.getRequestHeaders().containsKey("Content-Encoding")
                && !"identity".equals(encoding))) {
            fail(exchange, 415, "not-supported", "Envie application/fhir+json R4 sem compressão HTTP.");
            return;
        }
        String key = singleHeader(exchange, "Idempotency-Key");
        if (exchange.getRequestHeaders().containsKey("Idempotency-Key")
                && (key == null || !IDEMPOTENCY_KEY.matcher(key).matches())) {
            fail(exchange, 400, "invalid", "Use uma Idempotency-Key opaca de 8 a 128 caracteres.");
            return;
        }
        String length = singleHeader(exchange, "Content-Length");
        if (length != null && Long.parseLong(length) > MAX_REQUEST_BYTES) {
            fail(exchange, 413, "too-costly", "O lote deve ter no máximo 28 MiB.");
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
        if (body.length > MAX_REQUEST_BYTES) {
            fail(exchange, 413, "too-costly", "O lote deve ter no máximo 28 MiB.");
            return;
        }
        request.header("Content-Type", FHIR_JSON).header("X-Patient-Consent", "true");
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        forward(exchange, request.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build());
    }

    private void forward(HttpExchange exchange, HttpRequest request) throws IOException {
        // The intake service remains authoritative for session, role, patient access and profile validation.
        var pending = client.sendAsync(request, info -> new BoundedResponse());
        HttpResponse<byte[]> response;
        try {
            response = pending.get(UPSTREAM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException error) {
            pending.cancel(true);
            fail(exchange, 504, "timeout", "O serviço de recepção demorou a responder.");
            return;
        } catch (InterruptedException error) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException error) {
            if (error.getCause() instanceof java.net.http.HttpTimeoutException) {
                fail(exchange, 504, "timeout", "O serviço de recepção demorou a responder.");
            } else {
                fail(exchange, 502, "transient", "O serviço de recepção está indisponível.");
            }
            return;
        }
        int status = response.statusCode();
        if (status == 503) {
            fail(exchange, 503, "transient", "O serviço de recepção está indisponível.");
            return;
        }
        if ((status >= 300 && status < 400) || status >= 500) {
            fail(exchange, 502, "transient", "O serviço de recepção retornou uma resposta indisponível.");
            return;
        }
        var headers = exchange.getResponseHeaders();
        for (String name : RESPONSE_HEADERS) {
            response.headers().firstValue(name).ifPresent(value -> headers.set(name, value));
        }
        response.headers().firstValue("Location").filter(location -> STATUS.matcher(location).matches())
                .ifPresent(location -> headers.set("Location", location));
        send(exchange, status, headers.getFirst("Content-Type"), response.body());
    }

    private static String singleHeader(HttpExchange exchange, String name) {
        var values = exchange.getRequestHeaders().getOrDefault(name, List.of());
        return values.size() == 1 ? values.getFirst() : null;
    }

    private static boolean r4MediaType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String[] parts = contentType.split(";", -1);
        if (!FHIR_JSON.equalsIgnoreCase(parts[0].strip())) {
            return false;
        }
        boolean hasVersion = false;
        for (int index = 1; index < parts.length; index++) {
            String[] parameter = parts[index].strip().split("=", 2);
            if ("fhirversion".equalsIgnoreCase(parameter[0].strip())) {
                if (hasVersion || parameter.length != 2 || !List.of("4.0", "4.0.1", "\"4.0\"", "\"4.0.1\"")
                        .contains(parameter[1].strip())) {
                    return false;
                }
                hasVersion = true;
            }
        }
        return true;
    }

    private static void fail(HttpExchange exchange, int status, String code, String message) throws IOException {
        if (status == 401) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
        }
        if (status == 429 || status == 503) {
            exchange.getResponseHeaders().set("Retry-After", "5");
        }
        if (status == 413) {
            exchange.getResponseHeaders().set("Connection", "close");
        }
        // The values are constants from the gateway, independent of headers, identifiers and remote errors.
        String body = """
                {"resourceType":"OperationOutcome","issue":[{"severity":"error","code":"%s","details":{"text":"%s"}}]}
                """.formatted(code, message);
        send(exchange, status, FHIR_JSON, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        if (type != null) {
            exchange.getResponseHeaders().set("Content-Type", type);
        }
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            exchange.getResponseBody().write(body);
        }
    }

    private static final class BoundedResponse implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long received;

        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }

        public void onSubscribe(Flow.Subscription current) {
            subscription = current;
            delegate.onSubscribe(current);
        }

        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                received += buffer.remaining();
            }
            if (received > MAX_RESPONSE_BYTES) {
                subscription.cancel();
                delegate.onError(new IOException("Intake response exceeds limit"));
            } else {
                delegate.onNext(buffers);
            }
        }

        public void onError(Throwable error) { delegate.onError(error); }

        public void onComplete() { delegate.onComplete(); }
    }
}
