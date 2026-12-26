FROM eclipse-temurin:21.0.13.1_2-jdk-alpine-3.24 AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src src
# CI runs the tests, not this build.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -Dmaven.test.skip package

FROM eclipse-temurin:21.0.13.1_2-jre-alpine-3.24
RUN adduser -S -D -H gateway
COPY --from=build /build/target/gateway-*.jar /app.jar
USER gateway
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-jar", "/app.jar"]
