# Code Atlas Release Guide

This project is distributed as a self-contained Java command-line tool for
controlled environments. The release artifacts contain the runnable jar, local
launcher scripts, the Apache License 2.0, third-party notices, CycloneDX SBOM,
assurance documents, checksums, screenshots, and this deployment guidance.

## Downloads

There are two editions. Most users need the one with Python.

| Edition | Windows | Linux and macOS | Native code |
|---|---|---|---|
| Java, Ada and Python (recommended) | `code-atlas-<version>-with-python.zip` | `code-atlas-<version>-with-python.tar.gz` | yes |
| Java and Ada | `code-atlas-<version>.zip` | `code-atlas-<version>.tar.gz` | no |

The edition for Java and Ada is for computers where native code is not permitted. The other
edition is built with the Maven profile `treesitter`. Its native files are for Windows x64, Linux
x64 and ARM64 (with glibc), and macOS x64 and ARM64. The Python parser copies them to
`~/.code-atlas/native` when it runs.

The `.zip` and the `.tar.gz` of one edition contain the same program. They are portable archives,
not installers, and they do not contain Java.

Each edition has its own SBOM and license notices. Only the edition with Python contains the folder
`third-party-licenses/python-parser`.

## Runtime requirements

- Java 21 or newer. The start scripts look in `JAVA_HOME` first, and then on `PATH`.
- Maven 3.9 or newer only when building from source
- No network access is required at any point after the jar is built
- No administrator privileges are required
- No database, service or container is required - the index is a local file

## Build and package

From the repository root:

```powershell
.\scripts\package-release.ps1
```

The script makes a full build with all tests for each edition, and then the packages. The version
comes from `pom.xml`. `scripts/release-editions.ps1` has the list of the editions.

Artifacts are written to `dist/`.

A tag that starts with `v` starts the release workflow. The workflow has two jobs:

- The first job builds, tests, and verifies the packages. It can only read the
  repository.
- The second job checks the checksums, adds the attestations, and publishes the
  release. It does not run Maven, and it does not check out the source.

For a dry run, start the "Publish Release" workflow manually. It builds and
verifies all packages, and keeps them for seven days as a workflow artifact. It
publishes nothing.

## Verify a download

Each archive and each SBOM has a `.sha256` file. Put both files into one folder and compare them.

Windows PowerShell shows `True` when the file is correct:

```powershell
$file = "code-atlas-0.4.0-with-python.zip"
(Get-FileHash $file).Hash -eq (Get-Content "$file.sha256").Split(" ")[0]
```

Linux:

```bash
sha256sum -c code-atlas-0.4.0-with-python.tar.gz.sha256
```

macOS:

```bash
shasum -a 256 -c code-atlas-0.4.0-with-python.tar.gz.sha256
```

`release-manifest.json` has the source commit, the build tools, the two editions, and the size and
hash of each file. In a copy of the source, this command checks a full set of release files:

```powershell
.\scripts\verify-release.ps1 -DistPath .\dist
```

It unpacks each archive and checks that the program, the SBOM and the license notices belong to the
edition. It also checks that the edition for Java and Ada has no native code.

## Local operation

Linux and macOS:

```bash
tar -xzf code-atlas-0.4.0-with-python.tar.gz
cd code-atlas-0.4.0-with-python
./atlas.sh scan /path/to/repo
```

Windows:

```powershell
Expand-Archive .\code-atlas-0.4.0-with-python.zip -DestinationPath .
cd .\code-atlas-0.4.0-with-python
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
.\atlas.ps1 scan C:\path\to\repo
```

Reports are generated locally. The optional report server binds to
`127.0.0.1` only.

For restricted operation, place `--hardened` before the subcommand. This applies
conservative resource limits and disables the optional explorer listener:

```powershell
.\atlas.ps1 --hardened scan C:\path\to\repo
```

## Release integrity

Tagged releases built by the hosted workflow receive build-provenance and SBOM
attestations. Maintainers can also create detached signatures with an existing,
independently trusted GPG key:

```powershell
.\scripts\sign-release.ps1 -DistPath .\dist -SigningKey <key-id>
.\scripts\verify-release.ps1 -DistPath .\dist -RequireSignatures
```

The signing script never creates a key. Key generation, protection, identity
validation, rotation, and revocation are external maintainer responsibilities.

## Review notes

- Static analysis is deterministic and evidence-based.
- The core product does not require cloud services or AI.
- Persistent indexes are file-backed H2 databases stored outside the scanned
  repository by default.
- Findings that involve uncertainty expose confidence and resolution status
  rather than making absolute claims.
- The explorer (`atlas serve`) is a read-only view bound to loopback with no
  authentication, because there is no boundary to authenticate across. It must not
  be placed behind a proxy or bound to a routable interface.
- Nothing in an archive reaches the network: the reports and the explorer embed
  their CSS and script inline and load nothing from any host.
- `KNOWN_LIMITATIONS.md` ships inside every archive and states plainly what the
  tool does not do and does not claim.
- `assurance/` ships inside every archive and provides the threat model, security
  architecture, data-handling statement, hardening guide, vulnerability process,
  and verification procedure.
