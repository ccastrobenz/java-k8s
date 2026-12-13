FROM eclipse-temurin:25-jre
ARG SERVICE
ARG SERVICE_VERSION=dev
ENV SERVICE_VERSION=${SERVICE_VERSION}
WORKDIR /app
COPY --chown=10001:10001 ${SERVICE}/target/${SERVICE}.jar /app/service.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
