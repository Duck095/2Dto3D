FROM eclipse-temurin:17-jdk AS build

WORKDIR /workspace

COPY 2Dto3D_BE/.mvn/ .mvn/
COPY 2Dto3D_BE/mvnw ./mvnw
COPY 2Dto3D_BE/pom.xml ./pom.xml
COPY 2Dto3D_BE/src/main/ ./src/main/

RUN chmod +x ./mvnw && ./mvnw -B -Dmaven.test.skip=true package

FROM eclipse-temurin:17-jre

WORKDIR /app
COPY --from=build /workspace/.mvn-target/*.jar /app/app.jar

EXPOSE 10000
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
