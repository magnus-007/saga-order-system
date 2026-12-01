# One image recipe for the three services: docker build --build-arg SERVICE=order-service ...
# Base images are pinned by digest (spec section 10, ADR-0002).

FROM maven:3.9-eclipse-temurin-21-noble@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS build
ARG OTEL_AGENT_VERSION=2.34.0
WORKDIR /src
COPY . .
# Identical for all three images, so the builder reuses this layer after the first build.
# (No BuildKit cache mount: the classic builder, as in Colima, must work too.)
RUN mvn -B -q -DskipTests -pl order-service,inventory-service,payment-service -am package \
 && mvn -B -q dependency:copy -Dartifact=io.opentelemetry.javaagent:opentelemetry-javaagent:${OTEL_AGENT_VERSION} \
        -DoutputDirectory=/agent -Dmdep.stripVersion=true

FROM eclipse-temurin:21-jre-noble@sha256:5112224de7021c323cbd1ba750c49c4366525aaa91d0b24ce8fe8708f78e4600
ARG SERVICE
RUN groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid app --no-create-home app
COPY --from=build /src/${SERVICE}/target/${SERVICE}-0.1.0-SNAPSHOT.jar /app/app.jar
COPY --from=build /agent/opentelemetry-javaagent.jar /app/opentelemetry-javaagent.jar
# Non-root; Compose also mounts the root filesystem read-only (spec section 10).
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-javaagent:/app/opentelemetry-javaagent.jar", "-jar", "/app/app.jar"]
