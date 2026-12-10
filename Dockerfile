FROM maven:3.9-eclipse-temurin-21
WORKDIR /app
COPY pom.xml .
COPY src src
RUN mvn -q -B package -DskipTests
CMD ["java","-jar","target/worker-0.1.0.jar"]
