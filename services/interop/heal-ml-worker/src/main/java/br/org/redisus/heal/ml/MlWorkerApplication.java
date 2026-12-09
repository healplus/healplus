package br.org.redisus.heal.ml;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Internal-only ML worker: no HTTP port, talks only to the FHIR store and object storage. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MlWorkerApplication {

  public static void main(String[] args) {
    SpringApplication.run(MlWorkerApplication.class, args);
  }
}
