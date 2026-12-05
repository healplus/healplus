package org.redisus.heal.fhir;

import static org.redisus.heal.fhir.IntakeRejection.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
final class IntakeBundleMapper {
    private static final int MAX_IMAGES = 8;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9.-]{1,64}");
    private static final Set<String> RESOURCE_TYPES = Set.of("Media", "Task", "Patient", "Encounter");
    private static final String MEDIA_CODE_SYSTEM = "http://terminology.hl7.org/CodeSystem/media-type";
    private final ObjectMapper json;
    private final IntakeR4Validator validator;

    IntakeBundleMapper(ObjectMapper json, IntakeR4Validator validator) {
        this.json = json;
        this.validator = validator;
    }

    ObjectNode prepare(JsonNode input) {
        validator.validate(input);
        JsonNode payload = input.deepCopy();
        require(payload.path("modifierExtension").isEmpty(), "Modificadores não suportados pelo perfil de recepção.");

        var resources = new ArrayList<ObjectNode>();
        Map<String, String> aliases = new HashMap<>();
        var entries = entries(payload);
        require(!entries.isEmpty() && entries.size() <= MAX_IMAGES + 3, "Lote vazio ou acima do limite de recursos.");
        for (Entry entry : entries) {
            require(entry.resource() instanceof ObjectNode, "Cada entrada deve conter um recurso FHIR.");
            var resource = (ObjectNode) entry.resource();
            String type = resource.path("resourceType").asText("");
            require(RESOURCE_TYPES.contains(type) && resource.path("contained").isEmpty()
                    && resource.path("modifierExtension").isEmpty(), "Recurso ou modificador fora do perfil de recepção.");
            if (!resource.has("id")) {
                resource.put("id", UUID.randomUUID().toString());
            }
            String id = resource.path("id").asText("");
            require(ID.matcher(id).matches(), "Identificador FHIR inválido.");
            String identity = type + "/" + id;
            String alias = entry.alias() == null ? identity : entry.alias();
            require(!aliases.containsKey(identity) && !aliases.containsKey(alias), "Referências duplicadas no lote.");
            aliases.put(identity, identity);
            aliases.put(alias, identity);
            resources.add(resource);
        }

        var patients = byType(resources, "Patient");
        var encounters = byType(resources, "Encounter");
        var media = byType(resources, "Media");
        var tasks = new ArrayList<JsonNode>(byType(resources, "Task"));
        if ("Task".equals(payload.path("resourceType").asText())) {
            tasks.add(payload);
        }
        require(media.size() >= 1 && media.size() <= MAX_IMAGES && patients.size() <= 1
                && encounters.size() <= 1 && tasks.size() <= 1,
                "Envie de 1 a 8 imagens de um único paciente e atendimento.");
        JsonNode task = tasks.isEmpty() ? json.createObjectNode() : tasks.getFirst();
        checkTask(task, media, aliases);
        String defaultPatient = defaultReference(patients, task.path("for"), "Patient", aliases);
        String defaultEncounter = defaultReference(encounters, task.path("encounter"), "Encounter", aliases);
        String patient = normalizeImages(media, defaultPatient, defaultEncounter, aliases);
        for (ObjectNode encounter : encounters) {
            require(patient.equals(reference(encounter.path("subject"), "Patient", aliases)),
                    "Atendimento pertence a outro paciente.");
            encounter.putObject("subject").put("reference", patient);
        }

        var bundle = json.createObjectNode().put("resourceType", "Bundle")
                .put("id", UUID.randomUUID().toString()).put("type", "collection");
        var normalized = bundle.putArray("entry");
        // FastAPI resolves this identifier with the caller's own token and replaces the stub.
        normalized.addObject().putObject("resource").put("resourceType", "Patient")
                .put("id", patient.substring("Patient/".length()));
        for (ObjectNode encounter : encounters) {
            normalized.addObject().set("resource", encounter);
        }
        for (ObjectNode image : media) {
            normalized.addObject().set("resource", image);
        }
        validator.validateNormalizedBundle(bundle);
        return bundle;
    }

    private static List<Entry> entries(JsonNode payload) {
        var entries = new ArrayList<Entry>();
        switch (payload.path("resourceType").asText()) {
            case "Media" -> entries.add(new Entry(null, payload));
            case "Bundle" -> {
                require("collection".equals(payload.path("type").asText()), "Use Bundle do tipo collection.");
                for (JsonNode entry : payload.path("entry")) {
                    entries.add(new Entry(entry.path("fullUrl").asText(null), entry.path("resource")));
                }
            }
            case "Task" -> {
                for (JsonNode resource : payload.path("contained")) {
                    entries.add(new Entry("#" + resource.path("id").asText(""), resource));
                }
            }
            default -> throw new IntakeRejection(422, "Envie Media, Bundle collection ou Task com recursos contidos.");
        }
        return entries;
    }

    private static List<ObjectNode> byType(List<ObjectNode> resources, String type) {
        return resources.stream().filter(node -> type.equals(node.path("resourceType").asText())).toList();
    }

    private static String reference(JsonNode value, String type, Map<String, String> aliases) {
        String raw = value.path("reference").asText("");
        String canonical = aliases.getOrDefault(raw, raw);
        String prefix = type + "/";
        require(canonical.startsWith(prefix) && ID.matcher(canonical.substring(prefix.length())).matches(),
                "Use referências locais válidas para paciente, atendimento e imagens.");
        return canonical;
    }

    private static String defaultReference(List<ObjectNode> resources, JsonNode taskReference, String type,
                                           Map<String, String> aliases) {
        String existing = resources.isEmpty() ? null : type + "/" + resources.getFirst().path("id").asText();
        if (taskReference.isEmpty()) {
            return existing;
        }
        String claimed = reference(taskReference, type, aliases);
        require(existing == null || existing.equals(claimed), "Referência da tarefa diverge do lote.");
        return claimed;
    }

    private static void checkTask(JsonNode task, List<ObjectNode> media, Map<String, String> aliases) {
        if (task.isEmpty()) {
            return;
        }
        require("requested".equals(task.path("status").asText()) && "order".equals(task.path("intent").asText()),
                "Envie uma Task requested com intent order.");
        var mediaRefs = new HashSet<String>();
        for (ObjectNode image : media) {
            mediaRefs.add("Media/" + image.path("id").asText());
        }
        for (JsonNode item : task.path("input")) {
            require(mediaRefs.contains(reference(item.path("valueReference"), "Media", aliases)),
                    "Task.input deve referenciar uma imagem do lote.");
        }
    }

    private static String normalizeImages(List<ObjectNode> media, String defaultPatient, String defaultEncounter,
                                          Map<String, String> aliases) {
        var subjects = new HashSet<String>();
        var visits = new HashSet<String>();
        for (ObjectNode image : media) {
            String patient = !image.has("subject") && defaultPatient != null ? defaultPatient
                    : reference(image.path("subject"), "Patient", aliases);
            subjects.add(patient);
            image.putObject("subject").put("reference", patient);
            if (!image.path("encounter").isEmpty() || defaultEncounter != null) {
                String visit = !image.has("encounter") ? defaultEncounter
                        : reference(image.path("encounter"), "Encounter", aliases);
                visits.add(visit);
            }
            checkImage(image);
        }
        require(subjects.size() == 1 && visits.size() <= 1, "Não misture pacientes ou atendimentos no lote.");
        String patient = subjects.iterator().next();
        require(defaultPatient == null || defaultPatient.equals(patient), "Paciente informado diverge das imagens.");
        require(defaultEncounter == null || visits.equals(Set.of(defaultEncounter)),
                "Atendimento informado diverge das imagens.");
        if (!visits.isEmpty()) {
            String visit = visits.iterator().next();
            for (ObjectNode image : media) {
                image.putObject("encounter").put("reference", visit);
            }
        }
        return patient;
    }

    private static void checkImage(JsonNode image) {
        String timestamp = image.path("createdDateTime").asText("");
        require("completed".equals(image.path("status").asText()) && !timestamp.isEmpty(),
                "Media exige status completed e createdDateTime da captura.");
        try {
            // java.time stores nine fractional digits. The original FHIR primitive remains intact.
            OffsetDateTime.parse(timestamp.replaceFirst("(\\.\\d{9})\\d+(?=Z|[+-])", "$1"));
        } catch (DateTimeParseException e) {
            throw new IntakeRejection(422, "Informe a data/hora real da captura com fuso horário.");
        }
        JsonNode attachment = image.path("content");
        if (!"image/jpeg".equals(attachment.path("contentType").asText())
                || attachment.path("data").asText("").isEmpty() || !attachment.path("url").asText("").isEmpty()) {
            throw new IntakeRejection(415, "Envie JPEG inline em Media.content.data, sem URL.");
        }
        JsonNode coding = image.path("type").path("coding");
        if (!coding.isEmpty()) {
            for (JsonNode code : coding) {
                if ("image".equals(code.path("code").asText()) && MEDIA_CODE_SYSTEM.equals(code.path("system").asText())) {
                    return;
                }
            }
            throw new IntakeRejection(422, "Media.type deve identificar uma imagem.");
        }
    }

    private record Entry(String alias, JsonNode resource) {}
}
