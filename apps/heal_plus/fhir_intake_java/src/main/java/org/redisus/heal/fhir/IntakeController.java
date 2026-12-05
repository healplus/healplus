package org.redisus.heal.fhir;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class IntakeController {
    private final ObjectMapper json;
    private final IntakeBundleMapper mapper;
    private final byte[] authorization;
    private final Semaphore slots = new Semaphore(2);

    IntakeController(ObjectMapper json, IntakeBundleMapper mapper, @Value("${HEAL_FHIR_JAVA_TOKEN:}") String token) {
        if (!token.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new IllegalArgumentException("Configure HEAL_FHIR_JAVA_TOKEN para o serviço interno.");
        }
        this.json = json;
        this.mapper = mapper;
        this.authorization = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping(value = "/internal/fhir-intake/prepare", consumes = "application/fhir+json",
            produces = "application/fhir+json")
    ResponseEntity<ObjectNode> prepare(HttpServletRequest request) throws IOException {
        String supplied = request.getHeader("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new IntakeRejection(401, "Credencial interna inválida.");
        }
        if (!slots.tryAcquire()) {
            throw new IntakeRejection(429, "Validação FHIR ocupada.");
        }
        try {
            if (request.getContentLengthLong() > FhirIntakeApplication.MAX_BODY) {
                throw oversized();
            }
            byte[] body = request.getInputStream().readNBytes(FhirIntakeApplication.MAX_BODY + 1);
            if (body.length > FhirIntakeApplication.MAX_BODY) {
                throw oversized();
            }
            try {
                var input = json.readTree(body);
                if (input == null || input.isMissingNode()) {
                    throw new IntakeRejection(400, "Envie um JSON FHIR.");
                }
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mapper.prepare(input));
            } catch (JsonProcessingException e) {
                throw new IntakeRejection(400, "JSON inválido ou com propriedades duplicadas.");
            }
        } finally {
            slots.release();
        }
    }

    private static IntakeRejection oversized() {
        return new IntakeRejection(413, "O lote deve ter no máximo 28 MiB.");
    }

    @ExceptionHandler(IntakeRejection.class)
    ResponseEntity<Map<String, Object>> reject(IntakeRejection error) {
        var issue = Map.of("severity", "error", "code", "processing", "details", Map.of("text", error.getMessage()));
        return ResponseEntity.status(error.status()).cacheControl(CacheControl.noStore())
                .body(Map.of("resourceType", "OperationOutcome", "issue", java.util.List.of(issue)));
    }
}
