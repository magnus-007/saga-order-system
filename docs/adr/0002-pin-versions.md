# ADR-0002: Pin toolchain, library and image versions

- Status: accepted
- Date: 2026-11-30

## Context
The spec asks for the latest stable releases at M0 start, pinned so builds are repeatable
and supply-chain changes are deliberate (spec sections 4 and 10).

## Decision
Versions as of 2026-11-30. Java library versions live only in the parent `pom.xml`.
Container images are pinned by tag **and** digest in `deploy/docker-compose.yml`
(`scripts/pin-image-digests.sh` refreshes digests). CI actions are pinned to commit SHAs.

| Component | Version |
|---|---|
| Java | 21 (Temurin in CI; Homebrew OpenJDK 21 locally) |
| Maven | 3.9+ required (enforcer) |
| Spring Boot | 4.2.0 |
| Testcontainers | 2.0.5 |
| ArchUnit | 1.5.1 |
| java-uuid-generator | 5.2.0 |
| Bucket4j | 8.23.0 |
| networknt json-schema-validator | 3.0.9 |
| OWASP dependency-check | 13.0.0 |
| Postgres | 18.7 |
| Apache Kafka | 4.4.0 (KRaft) |
| Keycloak | 26.8.2 |
| OpenTelemetry Collector (contrib) | 0.166.0 |
| Jaeger | 2.23.0 |
| Prometheus | 3.16.0 |
| Grafana | 13.3.2 |
| Trivy (CI) | 0.76.2 |
| OpenTelemetry Java agent (added M2) | 2.34.0 |
| Service runtime image (added M2) | `eclipse-temurin:21-jre-noble` (pinned by digest in `deploy/service.Dockerfile`) |
| Service build image (added M2) | `maven:3.9-eclipse-temurin-21-noble` (pinned by digest) |
| lz4-java, snappy-java (security overrides, M2) | 1.11.4, 1.1.10.9 |

## Consequences
- Spring Boot 4 brings Jackson 3 (`tools.jackson.*` packages) and modular starters; code in
  M1+ follows those, not Boot 3 examples.
- Third-party infrastructure images are scanned by Trivy in CI as a report; findings there
  are fixed by bumping the pinned version. Images we build (from M1) are gated: any unfixed
  HIGH/CRITICAL fails CI.
- Upgrades are deliberate: bump here, rerun the digest script, note it in CHANGELOG.md.

## Alternatives considered
- Floating tags (`latest`, `18`): rejected; builds would change without a commit.
