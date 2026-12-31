# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B package -DskipTests
RUN jar tf /app/target/nexora-backend-*.jar | grep -q 'sqlite-jdbc-'

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
RUN groupadd -r nexora && useradd -r -g nexora -m -d /app nexora
WORKDIR /app
RUN mkdir -p /data/storage /data/db /data/tmp && chown -R nexora:nexora /data /app
COPY --from=build /app/target/nexora-backend-*.jar /app/app.jar
USER nexora
EXPOSE 8080
ENTRYPOINT ["java", "-Dorg.sqlite.tmpdir=/data/tmp", "-jar", "/app/app.jar"]
