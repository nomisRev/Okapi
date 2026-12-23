# ../run puts the packaged module here as arena.jar. An entry in HttpArena builds from a released version instead: see ../README.md.
FROM eclipse-temurin:25-jre
COPY arena.jar /arena.jar
EXPOSE 8080 8081 8082 8443
ENTRYPOINT ["java", "-jar", "/arena.jar"]
