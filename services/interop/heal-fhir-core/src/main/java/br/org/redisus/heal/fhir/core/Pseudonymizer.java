package br.org.redisus.heal.fhir.core;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.util.FhirTerser;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.hl7.fhir.r4.model.Address;
import org.hl7.fhir.r4.model.Annotation;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.CarePlan;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;

/**
 * Produces the pseudonymized copy delivered to the data platform (I-06).
 *
 * <p>Ids, references and identifier values become keyed HMAC-SHA256 pseudonyms, so the same
 * patient keeps a stable pseudonym across export runs while re-identification requires the key,
 * which stays with the clinical platform. Direct identifiers, free text, narratives and image
 * locations are removed; birth dates keep only the year.
 *
 * <p>This is pseudonymization, not anonymization: the output remains personal data under LGPD and
 * must be governed as such by the data platform.
 */
public final class Pseudonymizer {

  private static final Pattern RELATIVE_REFERENCE = Pattern.compile("^([A-Z][A-Za-z]+)/([A-Za-z0-9\\-.]{1,64})$");
  private static final int MIN_KEY_BYTES = 32;

  private final FhirTerser terser;
  private final SecretKeySpec key;

  public Pseudonymizer(FhirContext context, byte[] secretKey) {
    if (secretKey == null || secretKey.length < MIN_KEY_BYTES) {
      throw new IllegalArgumentException("Pseudonymization key must have at least 32 bytes");
    }
    this.terser = context.newTerser();
    this.key = new SecretKeySpec(secretKey.clone(), "HmacSHA256");
  }

  /** Returns a pseudonymized deep copy; the input is not modified. */
  public Resource pseudonymize(Resource source) {
    Resource copy = source.copy();
    apply(copy);
    return copy;
  }

  /** Stable pseudonym for {@code ResourceType/id}; 64 hex characters, a valid FHIR id. */
  public String pseudonym(String resourceType, String id) {
    return hmac(resourceType + "/" + id);
  }

  private void apply(Resource resource) {
    if (resource.hasIdElement() && resource.getIdElement().hasIdPart()) {
      resource.setId(pseudonym(resource.fhirType(), resource.getIdElement().getIdPart()));
    }
    resource.getMeta().setSource(null);
    resource.setImplicitRules(null);

    if (resource instanceof DomainResource domain) {
      domain.setText(null);
      for (Resource contained : domain.getContained()) {
        applyContained(contained);
      }
    }

    clearDirectIdentifiers(resource);
    clearNamesAndContacts(resource);
    clearFreeText(resource);

    for (Reference reference : terser.getAllPopulatedChildElementsOfType(resource, Reference.class)) {
      pseudonymizeReference(reference);
    }
    for (Identifier identifier : terser.getAllPopulatedChildElementsOfType(resource, Identifier.class)) {
      if (identifier.hasValue()) {
        identifier.setValue(hmac((identifier.hasSystem() ? identifier.getSystem() : "") + "|" + identifier.getValue()));
      }
      identifier.setAssigner(null);
      identifier.setPeriod(null);
    }
    for (Attachment attachment : terser.getAllPopulatedChildElementsOfType(resource, Attachment.class)) {
      // Images and documents never leave the clinical platform through the export.
      attachment.setData(null);
      attachment.setUrl(null);
      attachment.setHash(null);
      attachment.setTitle(null);
    }
    for (Annotation annotation : terser.getAllPopulatedChildElementsOfType(resource, Annotation.class)) {
      annotation.setAuthor(null);
      annotation.setTextElement(null);
      annotation.setTimeElement(null);
    }
    for (CodeableConcept concept : terser.getAllPopulatedChildElementsOfType(resource, CodeableConcept.class)) {
      concept.setText(null);
      concept.getCoding().forEach(coding -> coding.setDisplay(null));
    }
    if (resource instanceof DomainResource domain) {
      domain.getExtension().removeIf(extension -> HealFhir.SHA256_EXTENSION.equals(extension.getUrl()));
    }
  }

  private void applyContained(Resource contained) {
    // Contained ids are local anchors ("#id"); keep them so internal references still resolve.
    String localId = contained.getIdElement().getIdPart();
    apply(contained);
    contained.setId(localId);
  }

  private void pseudonymizeReference(Reference reference) {
    reference.setDisplay(null);
    reference.setIdentifier(null);
    String value = reference.getReference();
    if (value == null || value.startsWith("#")) {
      return;
    }
    var matcher = RELATIVE_REFERENCE.matcher(value);
    if (matcher.matches()) {
      reference.setReference(matcher.group(1) + "/" + pseudonym(matcher.group(1), matcher.group(2)));
    } else {
      // Absolute, versioned or URN references could point back to identifiable systems.
      reference.setReference(null);
    }
  }

  private static void clearDirectIdentifiers(Resource resource) {
    if (resource instanceof Patient patient) {
      patient.getName().clear();
      patient.getTelecom().clear();
      patient.getPhoto().clear();
      patient.getContact().clear();
      patient.getLink().clear();
      patient.setMaritalStatus(null);
      patient.getAddress().replaceAll(Pseudonymizer::coarseAddress);
      if (patient.hasBirthDate()) {
        patient.getBirthDateElement().setPrecision(TemporalPrecisionEnum.YEAR);
      }
      if (patient.hasDeceasedDateTimeType()) {
        patient.getDeceasedDateTimeType().setPrecision(TemporalPrecisionEnum.YEAR);
      }
    } else if (resource instanceof Practitioner practitioner) {
      practitioner.getName().clear();
      practitioner.getTelecom().clear();
      practitioner.getAddress().clear();
      practitioner.getPhoto().clear();
      practitioner.setBirthDate(null);
    }
  }

  private static void clearFreeText(Resource resource) {
    if (resource instanceof DiagnosticReport report) {
      report.setConclusion(null);
      report.getPresentedForm().clear();
    } else if (resource instanceof Observation observation) {
      if (observation.getValue() instanceof StringType) {
        observation.setValue(null);
      }
      observation.getComponent().forEach(component -> {
        if (component.getValue() instanceof StringType) {
          component.setValue(null);
        }
      });
    } else if (resource instanceof Task task) {
      task.setDescription(null);
    } else if (resource instanceof CarePlan carePlan) {
      carePlan.setDescription(null);
      carePlan.setTitle(null);
    }
  }

  private static Address coarseAddress(Address address) {
    Address coarse = new Address();
    coarse.setState(address.getState());
    coarse.setCountry(address.getCountry());
    return coarse;
  }

  /** Names and contact points anywhere in the resource are emptied; empty elements are not serialized. */
  private void clearNamesAndContacts(Resource resource) {
    for (HumanName name : terser.getAllPopulatedChildElementsOfType(resource, HumanName.class)) {
      name.setText(null);
      name.setFamily(null);
      name.getGiven().clear();
      name.getPrefix().clear();
      name.getSuffix().clear();
      name.setUse(null);
      name.setPeriod(null);
      name.getExtension().clear();
    }
    for (ContactPoint contact : terser.getAllPopulatedChildElementsOfType(resource, ContactPoint.class)) {
      contact.setSystem(null);
      contact.setValue(null);
      contact.setUse(null);
      contact.setRankElement(null);
      contact.setPeriod(null);
      contact.getExtension().clear();
    }
  }

  private String hmac(String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(key);
      return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException("HMAC-SHA256 unavailable", e);
    }
  }
}
