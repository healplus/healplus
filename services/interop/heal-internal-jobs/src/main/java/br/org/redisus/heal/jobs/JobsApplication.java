package br.org.redisus.heal.jobs;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Internal-only jobs: never exposed on the edge network. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class JobsApplication {

  public static void main(String[] args) {
    SpringApplication.run(JobsApplication.class, args);
  }
}
