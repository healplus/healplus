package br.org.redisus.heal.gateway.takere;

import br.org.redisus.heal.gateway.security.AccessDeniedProblem;
import br.org.redisus.heal.gateway.security.SmartAccess;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Institutional routes are provisioned by the operator, never learned from incoming resources. */
@ConfigurationProperties("heal.takere")
public record TakereSettings(@DefaultValue List<Partner> partners, @DefaultValue("false") boolean simulation) {

  public TakereSettings {
    partners = List.copyOf(partners);
    var clients = new HashSet<String>();
    var requesters = new HashSet<String>();
    var credentials = new HashSet<String>();
    for (Partner partner : partners) {
      URI endpoint = partner.endpoint();
      boolean local = simulation && endpoint != null && "http".equals(endpoint.getScheme())
          && ("127.0.0.1".equals(endpoint.getHost()) || "simulator".equals(endpoint.getHost()));
      if (partner.clientId() == null || !partner.clientId().matches("[a-zA-Z0-9._-]{1,128}")
          || partner.issuer() == null || partner.issuer().isBlank()
          || !validId(partner.requester()) || !validId(partner.owner())
          || !clients.add(partner.clientId()) || !requesters.add(partner.requester())
          || partner.secret() == null || partner.secret().isBlank() || partner.secret().length() < 32
          || !credentials.add(partner.secret())
          || endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
          || endpoint.getQuery() != null || endpoint.getFragment() != null
          || (!"https".equals(endpoint.getScheme()) && !local)) {
        throw new IllegalArgumentException("Invalid or duplicate Takere partner configuration");
      }
    }
  }

  private static boolean validId(String value) {
    return value != null && value.matches("[A-Za-z0-9-][A-Za-z0-9.-]{0,63}");
  }

  public Optional<Partner> partner(SmartAccess access) {
    var partner = partners.stream().filter(p -> p.clientId().equals(access.clientId())).findFirst();
    if (partner.isPresent() && (access.firstParty() || access.patientContext().isPresent()
        || !"system".equals(access.actorType())
        || !partner.get().issuer().equals(access.issuer()) || !access.clientId().equals(access.subject()))) {
      throw new AccessDeniedProblem("invalid_partner", "Identidade institucional inválida.");
    }
    return partner;
  }

  public record Partner(String issuer, String clientId, String requester, String owner, URI endpoint, String secret) {
    @Override
    public String toString() {
      return "Partner[redacted]";
    }
  }
}
