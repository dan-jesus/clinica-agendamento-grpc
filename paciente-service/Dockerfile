# syntax=docker/dockerfile:1
# Build a partir da raiz do monorepo Maven.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml ./
COPY contratos-grpc/pom.xml contratos-grpc/pom.xml
COPY paciente-service/pom.xml paciente-service/pom.xml
COPY agenda-service/pom.xml agenda-service/pom.xml
COPY api-gateway/pom.xml api-gateway/pom.xml
COPY contratos-grpc/src contratos-grpc/src
COPY paciente-service/src paciente-service/src
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -B -ntp -pl paciente-service -am package && \
    cp paciente-service/target/paciente-service-*.jar /app.jar

# Apenas o runtime Java e o JAR executavel; Maven e fontes ficam no build.
FROM eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app
COPY --from=build --chown=10001:10001 /app.jar /app/app.jar
USER 10001:10001
ENV PORT=8080
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
