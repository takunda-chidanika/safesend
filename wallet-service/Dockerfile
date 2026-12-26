FROM eclipse-temurin:25.0.5.1_2-jdk-alpine-3.24 AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src src
# The tests need Docker and contracts/, so CI runs them and not this build.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -Dmaven.test.skip package

FROM eclipse-temurin:25.0.5.1_2-jre-alpine-3.24
RUN adduser -S -D -H wallet
COPY --from=build /build/target/wallet-service-*.jar /app.jar
USER wallet
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app.jar"]
