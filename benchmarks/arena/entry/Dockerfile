# ../run puts the packaged module here as arena.jar. An entry in HttpArena builds from a released version instead: see ../README.md.
FROM eclipse-temurin:25-jre
COPY arena.jar /arena.jar
EXPOSE 8080 8081 8082 8443
# Out of memory, an event loop of Netty ends and is not started again: the process ends instead of staying without an answer. See 8.4 in docs/engines.md.
ENTRYPOINT ["java", "-XX:+ExitOnOutOfMemoryError", "-jar", "/arena.jar"]
