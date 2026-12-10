FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY paymesh-domain paymesh-domain
COPY paymesh-core paymesh-core
COPY provider-simulator provider-simulator
COPY notification-service notification-service
RUN mvn -B -ntp -DskipTests package

# one build, three images: compose picks the module
FROM eclipse-temurin:21-jre
ARG MODULE=paymesh-core
RUN useradd --system --no-create-home paymesh && mkdir /logs && chown paymesh /logs
COPY --from=build /src/${MODULE}/target/${MODULE}-*.jar /app/app.jar
USER paymesh
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
