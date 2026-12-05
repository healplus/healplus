package br.org.redisus.heal.gateway.rnds;

import ca.uhn.fhir.context.FhirContext;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Active only with {@code heal.rnds.enabled=true}; disabled installations expose no RNDS route. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "heal.rnds.enabled", havingValue = "true")
@EnableConfigurationProperties(RndsConfiguration.Properties.class)
public class RndsConfiguration {

  @ConfigurationProperties("heal.rnds")
  public record Properties(
      boolean enabled,
      String environment,
      String requesterIdentifier,
      Path certificatePemPath,
      Path privateKeyPemPath,
      List<String> documentProfiles,
      String state,
      boolean productionApproved,
      Path caBundlePath,
      Duration timeout) {}

  @Bean
  RndsSettings rndsSettings(Properties properties) {
    RndsSettings.Environment environment =
        switch (properties.environment() == null ? "" : properties.environment().trim().toLowerCase(java.util.Locale.ROOT)) {
          case "homologation", "homologacao", "hmg" -> RndsSettings.Environment.HOMOLOGATION;
          case "production", "producao", "prod" -> RndsSettings.Environment.PRODUCTION;
          default -> null;
        };
    return new RndsSettings(environment, properties.requesterIdentifier(), properties.certificatePemPath(),
        properties.privateKeyPemPath(), properties.documentProfiles(), properties.state(),
        properties.productionApproved(), properties.caBundlePath(), properties.timeout());
  }

  @Bean
  RndsTransport rndsTransport(RndsSettings settings) {
    PemSslStoreDetails key =
        PemSslStoreDetails.forCertificate(settings.certificatePemPath().toUri().toString())
            .withPrivateKey(settings.privateKeyPemPath().toUri().toString());
    PemSslStoreDetails trust =
        settings.caBundlePath() == null ? null
            : PemSslStoreDetails.forCertificate(settings.caBundlePath().toUri().toString());
    SslBundle bundle = SslBundle.of(new PemSslStoreBundle(key, trust));
    return RndsTransport.mutualTls(bundle.createSslContext(), settings.timeout());
  }

  @Bean
  RndsTokenProvider rndsTokenProvider(RndsSettings settings, RndsTransport transport) {
    return new RndsTokenProvider(settings, transport, Clock.systemUTC());
  }

  @Bean
  RndsClient rndsClient(RndsSettings settings, RndsTokenProvider tokens, RndsTransport transport, FhirContext fhir) {
    return new RndsClient(settings, tokens, transport, fhir);
  }
}
