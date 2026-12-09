# syntax=docker/dockerfile:1.7
# Builds the Java images of the interoperability platform from one Maven reactor:
#   docker build --target fhir-server   -t heal/fhir-server .
#   docker build --target gateway       -t heal/interop-gateway .
#   docker build --target internal-jobs -t heal/internal-jobs .
#   docker build --target ml-worker     -t heal/ml-worker .

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

# HAPI FHIR JPA Server Starter with the Heal+ interceptors, the Heal+ IG and the hardened config.
FROM hapiproject/hapi:v9.0.0-1 AS fhir-server
COPY --from=build /src/heal-fhir-server-extensions/target/heal-fhir-server-extensions-0.1.0-SNAPSHOT.jar /app/extra-classes/heal-fhir-server-extensions.jar
COPY --from=build /src/heal-fhir-core/target/classes/heal-ig/heal-plus-ig.tgz /app/ig/heal-plus-ig.tgz
COPY fhir-server/application.yaml /app/config/application.yaml

FROM eclipse-temurin:21-jre-noble AS runtime
RUN groupadd --system --gid 10001 heal && useradd --system --uid 10001 --gid heal --no-create-home heal
WORKDIR /app
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

FROM runtime AS gateway
COPY --from=build /src/heal-interop-gateway/target/heal-interop-gateway-0.1.0-SNAPSHOT.jar /app/app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM runtime AS internal-jobs
COPY --from=build /src/heal-internal-jobs/target/heal-internal-jobs-0.1.0-SNAPSHOT.jar /app/app.jar
USER 10001:10001
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

# ML worker: no listening port; needs only the FHIR store and object storage.
FROM runtime AS ml-worker
COPY --from=build /src/heal-ml-worker/target/heal-ml-worker-0.1.0-SNAPSHOT.jar /app/app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
