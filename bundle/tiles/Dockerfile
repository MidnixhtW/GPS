# Map tiles: Protomaps basemap profile for Planetiler, built from a pinned commit.
FROM maven:3.10.2-eclipse-temurin-21-noble AS build
ARG BASEMAPS_COMMIT=42ffaaa4a85a41bfcb23e43cc0f5b492a5eca123
RUN apt-get update && apt-get install -y --no-install-recommends git \
    && rm -rf /var/lib/apt/lists/*
RUN git init /src && cd /src \
    && git remote add origin https://github.com/protomaps/basemaps.git \
    && git fetch --depth 1 origin "${BASEMAPS_COMMIT}" \
    && git checkout --detach FETCH_HEAD \
    && test "$(git rev-parse HEAD)" = "${BASEMAPS_COMMIT}"
WORKDIR /src/tiles
RUN mvn -q package -DskipTests \
    && cp target/protomaps-basemap-HEAD-with-deps.jar /basemap.jar

FROM eclipse-temurin:21.0.13.1_2-jre-noble
COPY --from=build /basemap.jar /opt/basemap.jar
COPY build.sh /usr/local/bin/tiles-build
RUN chmod 0755 /usr/local/bin/tiles-build
ENTRYPOINT ["/usr/local/bin/tiles-build"]
