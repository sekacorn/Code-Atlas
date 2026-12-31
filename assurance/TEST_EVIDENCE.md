# Test Evidence

## Build prerequisites

- Java Development Kit 21
- Apache Maven 3.9 or later
- Git
- PowerShell 7, or Windows PowerShell 5.1, for release packaging and manifest scripts
- GPG only when creating or verifying optional detached signatures

Run verification from a clean checkout of the exact tag under review. Record the
commit id, operating system, Java version, Maven version, command, exit status, and
artifact hashes with the review record.

## Core verification

```bash
git status --short
git rev-parse HEAD
java -version
mvn -version
mvn -B -ntp clean verify
```

A successful build produces unit and integration test reports, SpotBugs output,
JaCoCo coverage reports, and `target/bom.json`.

Run the same command with `-Ptreesitter` for the edition with Python.

For 0.4.0, the default build completed 731 tests and the build with Python completed
791 tests, both with 0 failures and 0 errors. On Windows, 8 tests are skipped in each
build because they need a right or a file system that the computer does not have. SpotBugs
reported 0 findings at medium confidence or higher. The CycloneDX 1.6 runtime SBOM has
33 components without Python and 36 components with Python.

## Parser fuzz campaign

Run a time-bounded Jazzer campaign in an isolated build environment:

```bash
mvn -B -ntp -Pparser-fuzz -pl atlas-core -am test
```

Preserve any crashing input with the defect report and convert it to a deterministic
regression test before closing the issue.

## Package and manifest

```powershell
pwsh ./scripts/package-release.ps1
pwsh ./scripts/verify-release.ps1 -DistPath ./dist
```

The verifier checks every artifact listed in `dist/release-manifest.json`, validates
SHA-256 sidecar files, and unpacks each archive. It confirms that the program, the SBOM
and the license notices belong to the edition, and that the edition for Java and Ada
contains no native code.

## Reproducible JAR check

```powershell
pwsh ./scripts/verify-reproducible-build.ps1
```

This performs two clean Maven package builds from the same source state and compares
the SHA-256 hash of the shaded `atlas.jar`.

## Software bill of materials

Review `target/bom.json` or the versioned `.cdx.json` file of the edition in the release
directory.
Confirm that its root component version matches the release and that runtime
dependencies match `THIRD_PARTY_NOTICES.txt`. For the edition with Python, also use
`third-party-licenses/python-parser/NOTICE.txt`.

## Static and dependency analysis

The hosted workflows retain CodeQL, SpotBugs, dependency-review, OSV, Gitleaks, and
test evidence. For disconnected review, export the workflow evidence and place it
with the exact release manifest. Findings require triage; tool completion alone is
not evidence that no defect exists.

## Functional acceptance checks

Use a representative, non-sensitive Java and Ada repository:

```bash
atlas --hardened scan /path/to/repository --out /tmp/atlas-report
atlas orient --repo /path/to/repository
atlas onboard /path/to/repository --out /tmp/atlas-onboarding
atlas investigate "POST /example" --repo /path/to/repository
atlas tool get_repository_summary --repo /path/to/repository
atlas tool get_diagnostics --repo /path/to/repository
```

Confirm that reports open offline, results carry a scan id, evidence points to real
file locations, unresolved and ambiguous references are visible, and the reported
coverage is acceptable for the intended decision.

## Data trace evidence

For an endpoint, table, Ada variable, or stable entity id:

```bash
atlas investigate sql:table:customer --repo /path/to/repository
atlas tool trace_data_lineage --id sql:table:customer --direction upstream --repo /path/to/repository
atlas tool trace_data_lineage --id sql:table:customer --direction downstream --repo /path/to/repository
atlas tool get_source_evidence --id sql:table:customer --repo /path/to/repository
```

Retain the command, version, scan id, structured result, and referenced source lines.
Treat the output as static evidence with known gaps, not proof of runtime execution.
