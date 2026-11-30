# Changelog

All notable changes are recorded here. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added — M0 Foundations
- Maven multi-module skeleton (Java 21, Spring Boot 4.2.0) with ArchUnit layer rules per service.
- Local stack in Docker Compose: Postgres 18 (TLS only, one database and three users per
  service), Kafka 4.4 KRaft (SASL_SSL/SCRAM, mTLS controller, ACLs, saga topics and DLQs),
  Keycloak 26.8 (HTTPS only, realm `saga` with test users), OTel Collector, Jaeger,
  Prometheus and Grafana.
- `deploy/up.sh`: one-command start (secrets, dev certificates, health wait, plaintext check).
- `scripts/check-no-plaintext.sh`, `scripts/pin-image-digests.sh`.
- CI: build and tests, gitleaks, OWASP dependency-check, Trivy.
- ADR-0000 to ADR-0004; Apache-2.0 licence.
