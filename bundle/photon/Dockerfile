# Search: Photon 1.3.0 (Apache-2.0), jar checked against a recorded SHA-256.
FROM eclipse-temurin:21.0.13.1_2-jre-noble
ARG PHOTON_VERSION=1.3.0
ARG PHOTON_SHA256=a89707c0045e4807b2a1180e132e68e108d998709f48b6c94b98a6e281f571a5
ADD https://github.com/komoot/photon/releases/download/${PHOTON_VERSION}/photon-${PHOTON_VERSION}.jar /opt/photon.jar
RUN echo "${PHOTON_SHA256}  /opt/photon.jar" | sha256sum -c - \
    && chmod 0644 /opt/photon.jar \
    && useradd --system --no-create-home --uid 10003 photon
COPY entrypoint.sh /usr/local/bin/photon-entrypoint
COPY import.sh /usr/local/bin/photon-import
RUN chmod 0755 /usr/local/bin/photon-entrypoint /usr/local/bin/photon-import
USER photon
EXPOSE 2322
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s \
    CMD wget -q -O /dev/null "http://127.0.0.1:2322/api?q=a" || exit 1
ENTRYPOINT ["/usr/local/bin/photon-entrypoint"]
