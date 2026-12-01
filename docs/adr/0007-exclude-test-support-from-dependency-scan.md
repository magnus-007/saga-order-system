# ADR-0007: Exclude the test-support module from the OWASP dependency scan

- Status: accepted
- Date: 2026-12-01
- Deciders: owner

## Context
M1 added Testcontainers 2.0.5 to `common/test-support`. It depends on
`docker-java-transport-zerodep` 3.7.1, which bundles (shades) Apache httpclient5 5.5.1 and
httpcore5 5.3.6. The OWASP scan flags CVE-2026-71290 (CVSS 9.1), CVE-2026-54399 (7.5) and
CVE-2026-54428 (7.5) in those copies and fails CI (threshold CVSS ≥ 7).

Both are the latest releases (checked 2026-12-01), so no upgrade fixes it. Because the code is
shaded, a dependency-management override cannot replace it. The library is test-only: tests
use it to reach the local Docker daemon. No service artifact contains it, because services
depend on `test-support` in test scope only, which the scan already ignores.

## Decision
Set `dependency-check.skip=true` in `common/test-support/pom.xml`. The aggregate scan then
leaves out that module; every other module, including all three services, stays gated at
CVSS ≥ 7.

## Consequences
- Future CVEs in test tooling (Testcontainers, Nimbus test signing) are not reported by the
  OWASP scan. Trivy's repository scan still runs.
- Revisit when Testcontainers or docker-java ships fixed httpclient5/httpcore5, or if
  test-support ever becomes a compile-scope dependency of a service.

## Alternatives considered
- Time-boxed suppression of the three CVEs for that jar only: narrower, but not chosen by the owner.
- Blocking M1 until an upstream fix: rejected; the code never ships.
