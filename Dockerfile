FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY paymesh-domain paymesh-domain
COPY paymesh-core paymesh-core
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre
RUN useradd --system --no-create-home paymesh
COPY --from=build /src/paymesh-core/target/paymesh-core-*.jar /app/app.jar
USER paymesh
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
