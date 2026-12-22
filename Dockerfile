# Stage 1: Build the JAR with Maven + Amazon Corretto 27 (AL2023)
FROM docker.io/library/maven:3.10-amazoncorretto-27-al2023 AS build
WORKDIR /app

# Copy pom.xml first to cache Maven dependencies
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source code and build the JAR
COPY src ./src
RUN mvn clean package -DskipTests

# Stage 2: Run with the lightweight Corretto 27 headless runtime (AL2023)
FROM docker.io/library/amazoncorretto:27-al2023-headless
WORKDIR /app

RUN dnf upgrade -y --releasever=latest expat \
    && dnf install -y shadow-utils \
    && groupadd --system spring \
    && useradd --system --gid spring --shell /sbin/nologin --no-create-home spring \
    && dnf remove -y shadow-utils \
    && dnf clean all \
    && rm -rf /var/cache/dnf

COPY --from=build --chown=spring:spring /app/target/*.jar app.jar
USER spring:spring

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]