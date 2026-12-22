package br.org.redisus.heal.gateway.capability;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.gateway.takere.TakereSettings;
import ca.uhn.fhir.context.FhirContext;
import java.util.Date;
import java.util.TreeSet;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.CapabilityStatement.CapabilityStatementKind;
import org.hl7.fhir.r4.model.CapabilityStatement.CapabilityStatementRestComponent;
import org.hl7.fhir.r4.model.CapabilityStatement.CapabilityStatementRestResourceComponent;
import org.hl7.fhir.r4.model.CapabilityStatement.RestfulCapabilityMode;
import org.hl7.fhir.r4.model.CapabilityStatement.TypeRestfulInteraction;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Enumerations.FHIRVersion;
import org.hl7.fhir.r4.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.UriType;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * CapabilityStatement of the gateway itself (C-05), distinct from the image quality service and
 * from the internal store. It declares only what the gateway exposes and enforces.
 */
@RestController
public final class GatewayCapabilityStatement {

  static final String OAUTH_URIS = "http://fhir-registry.smarthealthit.org/StructureDefinition/oauth-uris";

  private final GatewayProperties properties;
  private final boolean subscriptionsEnabled;
  private final String json;

  public GatewayCapabilityStatement(GatewayProperties properties, FhirContext context, TakereSettings takere) {
    this.properties = properties;
    this.subscriptionsEnabled = properties.events().enabled() && !takere.partners().isEmpty();
    this.json = context.newJsonParser().encodeResourceToString(build());
  }

  @GetMapping(value = "/fhir/metadata", produces = "application/fhir+json")
  public ResponseEntity<String> metadata() {
    return ResponseEntity.ok().cacheControl(CacheControl.noCache()).body(json);
  }

  CapabilityStatement build() {
    String base = properties.publicBaseUrl().toString();
    CapabilityStatement statement = new CapabilityStatement();
    statement.setUrl(HealFhir.CANONICAL_BASE + "/CapabilityStatement/heal-interop-gateway");
    statement.setVersion("0.1.0");
    statement.setName("HealInteropGateway");
    statement.setTitle("Heal+ interoperability gateway");
    statement.setStatus(PublicationStatus.ACTIVE);
    statement.setExperimental(false);
    statement.setDate(new Date());
    statement.setKind(CapabilityStatementKind.INSTANCE);
    statement.getSoftware().setName("Heal+ Interoperability Gateway").setVersion("0.1.0");
    statement.getImplementation().setDescription("Única porta externa do Heal+ para FHIR R4").setUrl(base);
    statement.setFhirVersion(FHIRVersion._4_0_1);
    statement.addFormat("application/fhir+json");
    statement.addImplementationGuide(HealFhir.CANONICAL_BASE + "/ImplementationGuide/br.org.redisus.heal");

    CapabilityStatementRestComponent rest = statement.addRest().setMode(RestfulCapabilityMode.SERVER);
    rest.setDocumentation(
        "Buscas de dados clínicos exigem exatamente um paciente. _include, _revinclude, _has e encadeamentos"
            + " não são aceitos. Aplicativos de terceiros dependem de Consent ativo do paciente.");
    var security = rest.getSecurity().setCors(false);
    security.addService(new CodeableConcept().addCoding(
        new org.hl7.fhir.r4.model.Coding(
            "http://terminology.hl7.org/CodeSystem/restful-security-service", "SMART-on-FHIR", "SMART-on-FHIR")));
    var smart = properties.smart();
    // Without an authorization server only first-party tokens are accepted; no SMART URIs are advertised.
    if (smart.authorizationEndpoint() != null && smart.tokenEndpoint() != null) {
      Extension oauth = security.addExtension().setUrl(OAUTH_URIS);
      oauth.addExtension("authorize", new UriType(smart.authorizationEndpoint().toString()));
      oauth.addExtension("token", new UriType(smart.tokenEndpoint().toString()));
    }

    for (String type : new TreeSet<>(properties.access().readableTypes())) {
      CapabilityStatementRestResourceComponent resource = rest.addResource().setType(type);
      resource.addInteraction().setCode(TypeRestfulInteraction.READ);
      resource.addInteraction().setCode(TypeRestfulInteraction.VREAD);
      resource.addInteraction().setCode(TypeRestfulInteraction.SEARCHTYPE);
      if (properties.access().writableTypes().contains(type)) {
        resource.addInteraction().setCode(TypeRestfulInteraction.CREATE);
        resource.addInteraction().setCode(TypeRestfulInteraction.UPDATE);
        resource.setVersioning(CapabilityStatement.ResourceVersionPolicy.VERSIONED);
        resource.setUpdateCreate(false);
        resource.setConditionalUpdate(false);
      }
      if ("Media".equals(type)) {
        resource.addSupportedProfile(HealFhir.PROFILE_STORED_IMAGE);
        resource.addOperation().setName("content").setDefinition(HealFhir.CANONICAL_BASE + "/OperationDefinition/Media-content");
      }
      if ("Task".equals(type)) {
        resource.addSupportedProfile(HealFhir.PROFILE_IMAGE_ANALYSIS_TASK);
        resource.addOperation()
            .setName("submit-image-analysis")
            .setDefinition(HealFhir.CANONICAL_BASE + "/OperationDefinition/Task-submit-image-analysis");
      }
    }
    if (subscriptionsEnabled) {
      var subscription = rest.addResource().setType("Subscription");
      subscription.setDocumentation(
          "Apenas sistemas autorizados. Avisos sem conteúdo clínico para o destino rest-hook cadastrado."
              + " O filtro deve identificar o solicitante e o executor da Task.");
      subscription.addInteraction().setCode(TypeRestfulInteraction.CREATE);
      subscription.addInteraction().setCode(TypeRestfulInteraction.READ);
      subscription.addInteraction().setCode(TypeRestfulInteraction.DELETE);
    }
    return statement;
  }
}
