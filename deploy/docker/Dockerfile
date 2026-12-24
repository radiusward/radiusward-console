# Copyright 2026 The radiusward Authors
# SPDX-License-Identifier: Apache-2.0
#
# The radiusward console image. Build from the repository root after `./mvnw package` (Quarkus' fast-jar in
# target/quarkus-app; the libraries are their own layer, so a new version mostly ships the small app layer):
#   docker build -f deploy/docker/Dockerfile -t radiusward-console:dev .
# (src/main/dist/radiusward-console is executable in the repository; COPY keeps that.)
FROM eclipse-temurin:25-jre-noble@sha256:22979b66470fe2b26bfe2716793388ddcc131cc6965772f1d0383c8154138fdd

ARG VERSION=dev
ARG REVISION=unknown
LABEL org.opencontainers.image.title="radiusward-console" \
      org.opencontainers.image.description="Admin console for radiusward" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}"

RUN groupadd --system --gid 10001 radiusward-console \
    && useradd --system --uid 10001 --gid radiusward-console --home-dir /var/lib/radiusward-console --shell /usr/sbin/nologin radiusward-console \
    && mkdir -p /opt/radiusward-console /var/lib/radiusward-console \
    && chown radiusward-console:radiusward-console /var/lib/radiusward-console && chmod 0700 /var/lib/radiusward-console

COPY --chown=root:root target/quarkus-app/lib/ /opt/radiusward-console/quarkus-app/lib/
COPY --chown=root:root target/quarkus-app/quarkus/ /opt/radiusward-console/quarkus-app/quarkus/
COPY --chown=root:root target/quarkus-app/app/ /opt/radiusward-console/quarkus-app/app/
COPY --chown=root:root target/quarkus-app/quarkus-run.jar /opt/radiusward-console/quarkus-app/
COPY --chown=root:root src/main/dist/radiusward-console /usr/local/bin/radiusward-console
COPY --chown=root:root LICENSE /opt/radiusward-console/

USER 10001:10001
WORKDIR /var/lib/radiusward-console
ENV RADIUSWARD_CONSOLE_HOME=/opt/radiusward-console \
    CONSOLE_DATA_DIR=/var/lib/radiusward-console \
    QUARKUS_HTTP_HOST=0.0.0.0 \
    QUARKUS_HTTP_PORT=8080 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75"
VOLUME ["/var/lib/radiusward-console"]
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=3 CMD ["/usr/local/bin/radiusward-console", "health"]

ENTRYPOINT ["/usr/local/bin/radiusward-console"]
CMD ["start"]
