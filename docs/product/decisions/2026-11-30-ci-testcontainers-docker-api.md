# Decision: run Testcontainers tests in backend CI

**Recorded:** 2026-11-30

**Decision input:** Delegated to the implementing agent. The product owner delegated engineering decisions to the implementing agent (see the 2026-10-22 decision record) and approved this fix as the next task on 2026-11-30.

**Scope:** `.github/workflows/backend.yml` and `.github/workflows/backend-opt-in-tests.yml`.
**State:** Closed.

## Problem

Every `backend-ci` run logged `client version 1.32 is too old. Minimum supported API version is 1.40` and skipped all `@Testcontainers(disabledWithoutDocker = true)` classes: 79 of 1166 tests, including every Flyway migration and persistence adapter test. The job still passed, so a green check said nothing about migrations.

## Disposition

1. **Pin the API version in the workflow.** A step writes `api.version=1.44` to `~/.docker-java.properties` before Maven runs. This is the same setting that fixed the problem locally.
2. **Add a tripwire.** After the tests, the job fails if the Surefire report for `UnresolvedAssetTypeMigrationTest` is missing or shows skipped tests. A future Docker or runner change can no longer turn the migration tests off silently.
3. **Opt-in workflow too.** `backend-opt-in-tests` gets the same pin, because its backup-restore and CSV performance proofs also use Testcontainers.
4. **Testcontainers is not upgraded now.** Newer Testcontainers releases negotiate a compatible API version, but upgrading means overriding the Spring Boot 3.4.5 managed version, which is a separate dependency change. The pin is a one-line workflow change and is easy to reverse.

## Cost if wrong

If the runner's Docker engine stops accepting API 1.44, the tripwire fails the job visibly instead of skipping tests. To reverse, remove the step. Upgrading Testcontainers is the follow-up if the pin stops working.
