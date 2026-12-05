package br.org.redisus.heal.gateway.fhir;

import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.platform.storage.ObjectRef;
import ca.uhn.fhir.context.FhirContext;
import java.net.URI;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Media;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Component;

/**
 * Removes internal topology from responses: store URLs become gateway URLs and object storage
 * locations become the authorized {@code $content} endpoint of the gateway.
 */
@Component
public class ResponseRewriter {

  private final FhirContext context;
  private final String internalBase;
  private final String publicBase;

  public ResponseRewriter(FhirContext context, GatewayProperties properties, InternalFhirClient store) {
    this.context = context;
    this.internalBase = trimSlash(store.base().toString());
    this.publicBase = trimSlash(properties.publicBaseUrl().toString());
  }

  public IBaseResource rewrite(IBaseResource resource) {
    if (resource instanceof Bundle bundle) {
      bundle.getLink().forEach(link -> link.setUrl(publicUrl(link.getUrl())));
      for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
        if (entry.hasFullUrl()) {
          entry.setFullUrl(publicUrl(entry.getFullUrl()));
        }
        if (entry.hasResponse() && entry.getResponse().hasLocation()) {
          entry.getResponse().setLocation(publicUrl(entry.getResponse().getLocation()));
        }
        if (entry.getResource() != null) {
          rewriteResource(entry.getResource());
        }
      }
    } else if (resource instanceof Resource single) {
      rewriteResource(single);
    }
    return resource;
  }

  public String serialize(IBaseResource resource) {
    return context.newJsonParser().encodeResourceToString(rewrite(resource));
  }

  public String publicUrl(String url) {
    if (url == null) {
      return null;
    }
    return url.startsWith(internalBase) ? publicBase + url.substring(internalBase.length()) : url;
  }

  public URI publicLocation(URI location) {
    return location == null ? null : URI.create(publicUrl(location.toString()));
  }

  private void rewriteResource(Resource resource) {
    resource.getMeta().setSource(null);
    if (resource instanceof Media media && media.hasContent() && ObjectRef.isUrn(media.getContent().getUrl())) {
      media.getContent().setUrl(publicBase + "/Media/" + media.getIdElement().getIdPart() + "/$content");
    }
  }

  private static String trimSlash(String value) {
    return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
  }
}
