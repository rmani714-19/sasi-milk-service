# syntax=docker/dockerfile:1
# SASI backend. Tests run in CI before this image is built.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q -DskipTests package \
 && java -Djarmode=tools -jar target/sasi-milk-service.jar extract --layers --launcher --destination /layers

FROM eclipse-temurin:21-jre
# pick up OS security fixes published since the base image was built
RUN apt-get update && apt-get -y upgrade && apt-get clean
RUN groupadd --system --gid 10001 sms && useradd --system --uid 10001 --gid sms --no-create-home sms
WORKDIR /app
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
  CMD curl -fsS http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-XX:+ExitOnOutOfMemoryError", "-Djava.awt.headless=true", \
            "org.springframework.boot.loader.launch.JarLauncher"]
