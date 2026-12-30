# Product Profile

## Identity

| Field | Value |
|---|---|
| Product | Code Atlas |
| Publisher | Code Atlas project maintainers |
| Repository | `https://github.com/sekacorn/Code-Atlas` |
| License | Apache License 2.0 |
| Product type | Offline-first source-code indexing and static-analysis command-line application |
| Implementation | Java 21, Maven multi-module build |
| Primary interfaces | Command line, generated HTML/JSON/CSV/DOT reports, optional loopback-only explorer |
| Supported source inputs | Java, Ada, Python (only in the edition with Python), SQL/DDL, Maven, Gradle, GNAT project files, and selected configuration formats |

The exact product version is stored in the root `pom.xml`, printed by
`atlas --version`, and recorded in each release manifest. A reviewer should
evaluate one exact version and checksum, not the moving default branch.

## Intended use

Code Atlas helps developers orient themselves in unfamiliar Java and Ada
repositories. It inventories source structures, builds an evidence-bearing
relationship graph, reports complexity and possible dead code, calculates
change impact, and traces supported static data-lineage relationships.

The application can provide meaningful onboarding and investigation support when
its coverage report is reviewed with the findings. It is not a compiler, runtime
monitor, dynamic taint tracker, formal verifier, or substitute for source review.

## Supported release targets

- Windows 10 or newer with a Java 21 runtime and PowerShell
- Linux with a Java 21 runtime
- macOS with a Java 21 runtime

There are two editions:

- `code-atlas-<version>` reads Java and Ada. It is a platform-independent Java
  application with no native code.
- `code-atlas-<version>-with-python` also reads Python. Its parser contains native
  files for Windows x64, Linux x64 and ARM64 (with glibc), and macOS x64 and ARM64.
  It copies them to `~/.code-atlas/native` and loads them when it scans Python files.

Choose the edition with no native code where policy does not permit native code.
Each edition has its own SBOM and license notices. Both contain start scripts for
all platforms. Java 21 is an external prerequisite and is not bundled.
The operating system, Java distribution, update level, and lifecycle remain the
responsibility of the deploying organization.

## Runtime dependencies

The distributed application includes Java libraries for Java parsing, embedded
H2 indexing, command-line parsing, and logging. The edition with Python also
includes tree-sitter. The generated CycloneDX SBOM and
`THIRD_PARTY_NOTICES.txt` identify exact versions and licenses. No application
dependency is downloaded at runtime.

## Privileges and connectivity

- Administrative privileges are not required.
- Normal analysis requires read access to the target repository and write access
  to the selected index and report directories.
- Core scan, analysis, reporting, tool, and onboarding operations do not require
  network access.
- The optional explorer listens only on the local loopback interface and serves
  read-only views from the completed index.
- Hardened mode disables the explorer listener and applies stricter scan limits.

## Ownership fields for an evaluation record

Complete these outside the source tree for each deployment:

| Field | Required record |
|---|---|
| Business or engineering owner | Named accountable owner |
| Technical maintainer | Team or individual responsible for updates |
| Security contact | Monitored private reporting channel |
| Installed version and hash | Exact version plus SHA-256 |
| Installation locations | Hosts, images, or managed software catalog entry |
| Associated systems | Repositories and workflows that consume the tool |
| User population | Authorized roles or groups |
| Support period | Review and replacement date |
| Alternatives considered | Existing tools and reason for selection |
| Cost and license record | Apache-2.0 terms and any internal support cost |

## Support lifecycle

The project currently publishes versioned releases but does not promise a fixed
long-term-support period. Deployments should define an update owner, review new
releases and security advisories, and remove unsupported versions according to
local policy.
