# syntax=docker/dockerfile:1

FROM eclipse-temurin:25.0.5.1_2-jdk-alpine AS build
WORKDIR /src
COPY . .
# The cache mount keeps the Gradle distribution and dependencies between builds.
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon :app:bootJar

FROM eclipse-temurin:25.0.5.1_2-jre-alpine
# Alpine fixes released after the base image; refresh with `docker compose build --no-cache`.
RUN apk upgrade --no-cache \
  && addgroup -S -g 10001 app \
  && adduser -S -D -H -u 10001 -G app app
WORKDIR /app
COPY --from=build /src/app/build/libs/app-*.jar app.jar
USER 10001:10001
# 8080: API, 9090: actuator
EXPOSE 8080 9090
ENTRYPOINT ["java", "-jar", "app.jar"]
