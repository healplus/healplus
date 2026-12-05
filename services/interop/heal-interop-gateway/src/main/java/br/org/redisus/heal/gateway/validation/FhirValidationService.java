package br.org.redisus.heal.gateway.validation;

import br.org.redisus.heal.fhir.core.HealFhir;
import br.org.redisus.heal.gateway.fhir.FhirProblem;
import br.org.redisus.heal.gateway.fhir.FhirProblem.Issue;
import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.SingleValidationMessage;
import ca.uhn.fhir.validation.ValidationResult;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.NpmPackageValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.SnapshotGeneratingValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.OperationOutcome.IssueType;
import org.hl7.fhir.utilities.npm.NpmPackage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * First validation point (the FHIR store validates again on write): base R4, the Heal+ IG and any
 * institution-approved packages configured in {@code heal.gateway.validation.packages}.
 */
@Service
public class FhirValidationService {

  private static final int MAX_ISSUES = 20;

  private final FhirValidator validator;

  public FhirValidationService(
      FhirContext context, @Value("${heal.gateway.validation.packages:}") List<String> additionalPackages)
      throws IOException {
    NpmPackageValidationSupport packages = new NpmPackageValidationSupport(context);
    packages.loadPackageFromClasspath("classpath:" + HealFhir.IG_PACKAGE_CLASSPATH);
    DefaultResourceLoader loader = new DefaultResourceLoader();
    for (String location : additionalPackages) {
      if (!location.isBlank()) {
        loadPackage(context, packages, loader.getResource(location.trim()));
      }
    }
    ValidationSupportChain chain =
        new ValidationSupportChain(
            packages,
            new DefaultProfileValidationSupport(context),
            new CommonCodeSystemsTerminologyService(context),
            new InMemoryTerminologyServerValidationSupport(context),
            new SnapshotGeneratingValidationSupport(context));
    FhirInstanceValidator module = new FhirInstanceValidator(chain);
    module.setAnyExtensionsAllowed(true);
    this.validator = context.newValidator().registerValidatorModule(module);
  }

  /** Throws 422 with locations and rule ids; validator text is not echoed (it can quote the payload). */
  public void requireValid(IBaseResource resource) {
    ValidationResult result = validator.validateWithResult(resource);
    List<Issue> issues = new ArrayList<>();
    for (SingleValidationMessage message : result.getMessages()) {
      if (message.getSeverity() == ResultSeverityEnum.ERROR || message.getSeverity() == ResultSeverityEnum.FATAL) {
        String rule = message.getMessageId() == null ? "regra estrutural" : message.getMessageId();
        issues.add(
            new Issue(
                IssueType.INVALID,
                "Recurso não atende à estrutura FHIR R4 ou ao perfil declarado (" + rule + ").",
                message.getLocationString()));
        if (issues.size() == MAX_ISSUES) {
          break;
        }
      }
    }
    if (!issues.isEmpty()) {
      throw new FhirProblem(422, "fhir_validation_failed", issues);
    }
  }

  private static void loadPackage(FhirContext context, NpmPackageValidationSupport target, Resource source)
      throws IOException {
    NpmPackage npm;
    try (InputStream in = source.getInputStream()) {
      npm = NpmPackage.fromPackage(in);
    }
    for (String file :
        npm.listResources("StructureDefinition", "CodeSystem", "ValueSet", "NamingSystem", "ConceptMap")) {
      try (InputStream resource = npm.loadResource(file)) {
        target.addResource(context.newJsonParser().parseResource(resource));
      }
    }
  }
}
