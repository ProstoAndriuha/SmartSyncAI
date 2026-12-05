FROM eclipse-temurin:25-jdk AS build
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY server/java ./server/java
RUN ./server/java/build.sh

FROM eclipse-temurin:25-jre
RUN apt-get update && apt-get install -y --no-install-recommends openssl libreoffice-writer fonts-dejavu-core && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /build/server/java/build/ ./server/
COPY local/start.sh ./start.sh
EXPOSE 8796
ENTRYPOINT ["/app/start.sh"]
