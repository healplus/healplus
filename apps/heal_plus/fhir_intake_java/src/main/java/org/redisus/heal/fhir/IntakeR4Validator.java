package org.redisus.heal.fhir;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
final class IntakeR4Validator {
    static final Set<String> INTAKE_TYPES = Set.of("Media", "Bundle", "Patient", "Encounter", "Task");
    private final FhirContext fhir = FhirContext.forR4();
    private final Map<String, Schema> schemas;

    IntakeR4Validator(ObjectMapper json) throws IOException {
        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_6);
        Map<String, Schema> compiled = new HashMap<>();
        try (var source = Objects.requireNonNull(getClass().getResourceAsStream("/fhir-r4.schema.json"))) {
            ObjectNode base = (ObjectNode) json.readTree(source);
            for (String type : INTAKE_TYPES) {
                compiled.put(type, registry.getSchema(base.deepCopy().put("$ref", "#/definitions/" + type)));
            }
        }
        schemas = Map.copyOf(compiled);
    }

    void validate(JsonNode resource) {
        String type = resource.path("resourceType").asText("");
        Schema schema = schemas.get(type);
        IntakeRejection.require(resource.isObject() && schema != null, "Tipo de recurso FHIR não suportado.");
        IntakeRejection.require(schema.validate(resource).isEmpty(), "Recurso inválido para a estrutura FHIR R4 4.0.1.");
    }

    void validateNormalizedBundle(ObjectNode bundle) {
        validate(bundle);
        // The original Attachment.data remains in the wire bundle. The Python decoder still owns byte validation.
        var structural = bundle.deepCopy();
        for (JsonNode entry : structural.path("entry")) {
            JsonNode attachment = entry.path("resource").path("content");
            if (attachment instanceof ObjectNode object && object.has("data")) {
                object.remove("data");
            }
        }
        try {
            var parser = fhir.newJsonParser();
            parser.setParserErrorHandler(new ca.uhn.fhir.parser.StrictErrorHandler());
            parser.parseResource(org.hl7.fhir.r4.model.Bundle.class, structural.toString());
        } catch (DataFormatException e) {
            throw new IntakeRejection(422, "Bundle incompatível com o modelo FHIR R4 4.0.1.");
        }
    }
}
