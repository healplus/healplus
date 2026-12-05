package br.org.redisus.heal.gateway.fhir;

import br.org.redisus.heal.gateway.config.GatewayProperties;
import br.org.redisus.heal.platform.storage.ObjectStorage;
import br.org.redisus.heal.platform.storage.S3ObjectStorage;
import ca.uhn.fhir.context.FhirContext;
import java.net.http.HttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class FhirConfig {

  @Bean
  FhirContext fhirContext() {
    return FhirContext.forR4Cached();
  }

  @Bean
  RestClient internalFhirRestClient(GatewayProperties properties) {
    HttpClient http =
        HttpClient.newBuilder()
            .connectTimeout(properties.internal().connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
    factory.setReadTimeout(properties.internal().readTimeout());
    return RestClient.builder().requestFactory(factory).build();
  }

  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean(ObjectStorage.class)
  S3ObjectStorage objectStorage(GatewayProperties properties) {
    var storage = properties.storage();
    return S3ObjectStorage.create(
        storage.endpoint(), storage.region(), storage.bucket(), storage.pathStyle(), storage.serverSideEncryption());
  }
}
