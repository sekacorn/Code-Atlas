# Code Atlas

Code Atlas reads a repository on your computer and shows what is in it, how the parts connect, and
where to start to read. It works offline, does not change your code, and does not use AI.

![The first page of the explorer, with a reading path for the project Click](docs/images/screenshot-explorer-start-here.jpg)

## Install

**1. Get Java 21 or newer.** On Windows, this command installs it:

```powershell
winget install Microsoft.OpenJDK.21
```

For Linux and macOS, get it from your package manager or from
[Microsoft](https://learn.microsoft.com/java/openjdk/download).

**2. Get Code Atlas** from the [releases page](https://github.com/sekacorn/Code-Atlas/releases):

| Download | Reads | For |
|---|---|---|
| `code-atlas-0.4.0-with-python` | Java, Ada and Python | most users |
| `code-atlas-0.4.0` | Java and Ada | computers where native code is not permitted |

Take the `.zip` file for Windows, or the `.tar.gz` file for Linux and macOS.

**3. Unpack it** into an empty folder. There is no installer, and you do not need administrator
rights.

## Try it

Open a **new** terminal in the unpacked folder, the one that contains `atlas.ps1` and `atlas.sh`. Use
the path of your own project in the first command.

**Windows (PowerShell).** The first line lets this window run the script. It changes nothing else.

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
.\atlas.ps1 scan "C:\path\to\your project"
.\atlas.ps1 onboard
.\atlas.ps1 explore
```

If your company does not permit scripts, you do not need them. The `java -jar` command is in
[The start script](#the-start-script).

**Linux and macOS:**

```bash
./atlas.sh scan "/path/to/your project"
./atlas.sh onboard
./atlas.sh explore
```

| Command | What you get |
|---|---|
| `scan` | reads the project and writes a report, `atlas-report/report.html` |
| `onboard` | writes a guide for a new developer, `atlas-onboarding-report/onboarding-report.html` |
| `explore` | opens the explorer from the picture in your browser |

To stop the explorer, use `explore-stop` in place of `explore`. The scan status `PARTIAL` is normal. It
means that Code Atlas did not analyze some files, for example text files.

The results help you to read code. They are not a proof: links can be missing, and dead code is a list
of candidates that you must check. See [Known limitations](KNOWN_LIMITATIONS.md) and
[what is new in 0.4.0](docs/RELEASE_NOTES_0.4.0.md).

---

# Details

## The start script

`atlas.ps1` and `atlas.sh` look for Java 21 or newer in `JAVA_HOME` first, and then on `PATH`. If they
find only an older Java, they say what to install.

Without a command, the script shows a menu:

```
==================  Code Atlas  ==================
  2) Scan a repository
  3) Start report server   (view the HTML report)
  4) Stop report server
  5) Orient            "where do I start?"
  6) Lineage           trace where data flows
  7) Export a graph    (SVG)
  8) Onboard           guided onboarding package
  9) Explore           search + browse the model (read-only UI)
 10) Stop explorer
 11) Status
  0) Quit
```

In a copy of the source, the menu also has `1) Build`.

- All commands after `scan` use the last repository that you scanned with the script. If the
  explorer runs already, use `explore-stop` first to see another repository.
- The script keeps its state in `.atlas-run/`. It writes reports to `atlas-report/` and
  `atlas-onboarding-report/`, all in the folder of Code Atlas. This folder must not be in the
  repository that you scan, because Code Atlas never writes into a repository.
- The explorer uses port `8138` and the report server uses port `8137`. To change them, set
  `ATLAS_UI_PORT` and `ATLAS_PORT`. Both listen only on `127.0.0.1`. To open no browser, set
  `ATLAS_NO_BROWSER` to `1`.
- If the first argument starts with `--`, the script gives all arguments to `atlas.jar`. Example:
  `.\atlas.ps1 --hardened scan C:\path\to\repo`.
- To use hardened mode for all commands, set `ATLAS_HARDENED` to `1` or `true`. The scripts then
  start no explorer and no report server.
- If a policy of your organization does not permit scripts, use `atlas.jar` directly:
  `java -jar atlas.jar scan C:\path\to\repo`. This `java` must be version 21 or newer.

For all commands and options, see [Run](#run). To check a download, see
[the release guide](docs/RELEASE.md#verify-a-download).

---

## Screenshots

The local explorer shows a saved scan in the browser. It is read-only. The pictures show
scans of two public projects, Click and spring-petclinic.

![Explorer page of one file](docs/images/screenshot-explorer-file.jpg)

![Explorer map of the source code](docs/images/screenshot-explorer-map.jpg)

The page of a class or function shows what can break if you change it. It lists the files that Code
Atlas can prove use it, with the line of each use. Here is `Option` in Click.

![Explorer page of a class with the files that use it](docs/images/screenshot-explorer-what-can-break.jpg)

| Overview | Search |
|---|---|
| ![Explorer overview](docs/images/screenshot-explorer-overview.jpg) | ![Explorer search](docs/images/screenshot-explorer-search.jpg) |

| Architecture graph | Dead-code candidates |
|---|---|
| ![Explorer architecture graph](docs/images/screenshot-explorer-architecture-graph.jpg) | ![Explorer dead-code candidates](docs/images/screenshot-explorer-dead-code.jpg) |

![Explorer dead-code graph](docs/images/screenshot-explorer-dead-code-graph.jpg)

Data lineage shows where data goes, from a web request to a database table. Each step has its place
in the code.

![Explorer data lineage from a web request to a table](docs/images/screenshot-explorer-data-lineage.jpg)

The static report can be opened directly from disk and remains fully self-contained.

---

## Documentation

- [assurance/README.md](assurance/README.md) - security architecture, threat model, data handling, deployment hardening, development practices, and reproducible test evidence.
- [SECURITY.md](SECURITY.md) - private vulnerability reporting and supported-version policy.
- [CURRENT_STATE.md](CURRENT_STATE.md) - factual assessment of what is implemented, build health, and technical risks.
- [EVIDENCE_MODEL.md](EVIDENCE_MODEL.md) - source evidence, resolution status, and analysis coverage.
- [STABLE_IDENTIFIERS.md](STABLE_IDENTIFIERS.md) - the deterministic id grammar, Ada spec/body merge, and collisions.
- [DATA_LINEAGE.md](DATA_LINEAGE.md) - Java **and Ada** data lineage: rules, confidence, CLI queries, tracing recipes, JSON format, gaps.
- [PERSISTENCE.md](PERSISTENCE.md) / [INCREMENTAL_ANALYSIS.md](INCREMENTAL_ANALYSIS.md) - file-backed index, scan versioning, parse reuse.
- [ONBOARDING.md](ONBOARDING.md) - the guided `atlas onboard` workflow: stages, entry points, Java/Ada boundaries, Python repositories, reading order, expert questions, report formats.
- [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) - what the tool does not (yet) do, and what it does not claim.

## Status

The full pipeline runs end to end, and every capability below is implemented and
test-enforced:

```
scan -> parse (Java, Ada, configuration, build files, SQL/DDL) -> unified model
     -> link cross-references -> local H2 index -> analysis + data lineage
     -> reports / graphs / deterministic agents / guided onboarding / explorer UI
```

It directly answers the platform's core questions on a real repository:
**what exists, how it connects, what depends on what, what is unused, what is
risky, how large the system is, where data comes from and who consumes it, and -
for a developer arriving cold - where to start.**

**18 Maven modules | 731 tests with 0 failures or errors | `mvn clean verify` green |
no AI, no network, no writes into the analyzed repository.**

### What works today

| Capability | Detail |
|---|---|
| **Repository scanner** | Recursive walk, default exclusions (`.git`, `node_modules`, ..., and output folders such as `target` and `build` outside a source tree), language/type detection, SHA-256 hashing, parallel processing |
| **Java parser** | Packages, classes, interfaces, enums, records, methods, constructors, fields, imports, inheritance/implements, method calls, instantiations, type references, cyclomatic complexity, exposure heuristics (annotations, `main`, visibility) - built on [JavaParser] |
| **Configuration parser** | XML (Spring/JEE beans, XXE-safe), `.properties` and YAML -> `CONFIGURATION` entities and `CONFIGURES` references to the classes they wire up; framework-wired classes are no longer flagged as dead code; values with a key that sounds secret, such as `password`, and the user and password in an address are not stored |
| **Build-file parser** | Maven `pom.xml` (XXE-safe), Gradle `build.gradle[.kts]`/`settings.gradle[.kts]` and GNAT `.gpr` -> **modules** with coordinates, declared **dependencies** (linked module->module inside the repo; third-party coordinates stay honestly unresolved, never fabricated as nodes) and **declared main units**. Every file is assigned to the module that owns it, so `get_build_membership` answers and a **GNAT-declared main is an entry point, not dead code**. Read literally - nothing is resolved, fetched or executed |
| **SQL / DDL parser** | `.sql`/`.ddl` -> the schema the repository **declares**: `CREATE TABLE`/`VIEW` with columns, primary keys and foreign keys, plus `ALTER TABLE ... FOREIGN KEY`. A table's stable id is its name, so a **declared table and the table a JPA entity maps to are one entity** - the mapping is confirmed against a real schema, while a table with no declaration is visibly inferred from naming. Foreign keys to undeclared tables stay honestly unresolved |
| **Ada / SPARK parser** | `.ads`/`.adb`: packages & child packages, procedures, functions, types (record/enum/access/derived), tasks, protected types, exceptions, `with` and `use` dependencies, renamings, generic instantiations, **SPARK Pre/Post contracts**, cyclomatic complexity - deterministic scanner, no native toolchain required |
| **Python parser** (optional) | `.py` files: modules, classes, functions, methods, imports, base classes, call names, cyclomatic complexity. The parser uses tree-sitter, which is native code. Only the download with `with-python` in its name contains it, or a build with `-Ptreesitter`. Python **dead-code results are experimental** - see [the module README](atlas-parser-treesitter/README.md) |
| **Python project file** | `pyproject.toml`: name, description, dependencies, console scripts and build backend. Both builds read this file. Code Atlas does not run the project or its build |
| **Unified model** | Language-neutral entities & relationships with **deterministic, location-independent stable ids** (`java:type:...`, `ada:function:...(Integer)`), Ada spec/body merged into one identity, and source locations kept as evidence - see [STABLE_IDENTIFIERS.md](STABLE_IDENTIFIERS.md) |
| **Cross-reference linker** | Resolves symbolic call/type targets across files; conservative on ambiguity so dead-code is never overstated |
| **Analysis** | Repository metrics (files, LOC, comments, language distribution, entity counts), complexity hotspots with risk bands, **dead-code detection with an evidence + confidence model**, package coupling & circular-dependency detection |
| **Local index** | **File-backed H2 by default** (`~/.code-atlas/index/...`, never inside the analyzed repo) with scan versioning, atomic snapshot replacement (a failed scan never clobbers the last good one), and full relationship metadata - see [PERSISTENCE.md](PERSISTENCE.md) |
| **Incremental scanning** | Per-file SHA-256 change detection plus **conservative reuse of unchanged parser results** (same content + same parser version). Tests compare the saved facts with those of a new scan - see [INCREMENTAL_ANALYSIS.md](INCREMENTAL_ANALYSIS.md) |
| **Data lineage (Java + Ada)** | Deterministic tracing with a rule id, confidence and source evidence on every edge - Java: endpoint->controller->service->transformation->repository->**table**; Ada: **console input->procedure->transformation->package state->output**; ambiguity and unresolvable calls surface as explicit gaps; `atlas lineage` queries the persisted index up- or downstream - see [DATA_LINEAGE.md](DATA_LINEAGE.md) |
| **Analysis coverage** | Every scan reports files analyzed/skipped/failed/not scanned and reference resolution rate, and is labelled **PARTIAL** when it knows that coverage is incomplete |
| **Resolution status** | Relationships expose `DISCOVERED` / `RESOLVED` / `INFERRED` / `UNRESOLVED` so uncertainty is explicit (see [EVIDENCE_MODEL.md](EVIDENCE_MODEL.md)) |
| **Reports** | Self-contained **HTML** dashboard (offline, no CDN/scripts), plus **JSON** and **CSV** |
| **Graph exports** | `atlas graph --type <dependency\|call\|dead-code\|architecture> --format <dot\|svg>` - deterministic Graphviz DOT and self-contained SVG views over the persisted model (risk-coloured coupling, call graph, active-vs-dead, role layers). Colour-vision-deficiency safe by default: an Okabe-Ito palette verified against simulated protanopia, deuteranopia and tritanopia in the build, with dead and high-risk nodes also marked by border treatment so the graphs read in greyscale ([limits](KNOWN_LIMITATIONS.md#graph-colour-and-colour-vision-deficiency)) |
| **Agent tool API** | `atlas tool <operation>` / `AtlasToolApi`: a controlled, **database-level read-only** query boundary over the persisted index (callers, dependents, members, lineage, impact, dead code, complexity, build membership, configuration references, summary) with stable ids and evidence on every result. **Every operation is implemented**; most empty answers say why they are empty |
| **Deterministic agents** | `atlas orient` (where do I start / what's central / what couldn't be analyzed), `atlas summarize <id>` (method/component summaries) and `atlas investigate <id>` (where data originates, what transforms it, where it's stored, who consumes it, what's unresolved - with the numbered confirmed path) - **templates over the tool API, no LLM**, confirmed facts separated from labelled inferences, every statement citing stable ids and file:line evidence |
| **Guided onboarding** | `atlas onboard <repo>` - one command runs a twelve-stage, deterministic investigation and writes an evidence-backed onboarding package (JSON + self-contained HTML): scan health, inventory, **Java & Ada entry points**, architecture orientation, **Java<->Ada boundary discovery** (JNI/native, process, message, shared-data - never name-similarity alone), representative lineage paths, central components, risks & gaps, a suggested reading order that shows early the code that tests and examples use most, and grounded questions for subject-matter experts. A repository that is mainly **Python** gets Python entry points and a Python reading order. Read-only; reuses the existing agents; no AI - see [ONBOARDING.md](ONBOARDING.md) |
| **Explorer UI** | `atlas serve` - a local **read-only** explorer. The first page, **Start here**, shows what the scan read, what failed, and the same reading path as `atlas onboard`. Each step opens the **page of the file**: what is in it, what it uses, and what uses it. The **map** shows which part of the source code uses which other part. The file page and the map show only links that Code Atlas can prove, so some real links can be missing. Type in the search box, open any entity, click through its callers, dependencies, build module and data lineage, and inspect dependency/call/dead-code/architecture graphs with an interactive pan/zoom/reset viewer. Light/dark/auto **theme switcher**, dyslexia-friendly text spacing, live list filtering and `/` to focus search. Bound to **loopback only**, `GET`-only, single-user (no login, because there is no boundary to authenticate across). The CSS and script are **inline - nothing is fetched from any host**, so it runs fully offline; the script is **progressive enhancement**, so everything works with scripting disabled, and it is authorised by a per-response CSP **nonce** rather than `unsafe-inline` |
| **CLI** | `atlas scan <repo>` - single runnable jar, no install |

### Dead-code philosophy

Findings are **probable, never absolute**. Each candidate lists the evidence
that produced it and a confidence score (capped below 100%), and always
recommends review before removal - matching the spec's requirement to never make
absolute claims.

Python dead-code results are **experimental**. Python code usually does not name the
type of an object, so Code Atlas cannot see all uses of a name. The evidence of each
Python result says this. Check each result by hand before you remove code.

---

## Build

You need this only to change Code Atlas. A download is ready to use.

Requires **JDK 21** and **Maven 3.9+**.

```bash
mvn clean install
```

This produces a self-contained runnable jar at `atlas-cli/target/atlas.jar`.

To make the edition with Python, use the `treesitter` profile:

```bash
mvn -Ptreesitter clean verify
```

This jar contains native libraries for Windows x64, Linux x64 and ARM64, and macOS x64
and ARM64. Without the profile, Code Atlas counts Python files but does not analyze them.

## Run

In a download, the file is `atlas.jar`. In a copy of the source, it is `atlas-cli/target/atlas.jar`.

```bash
java -jar atlas-cli/target/atlas.jar scan /path/to/repo --out ./atlas-report
```

Then open `atlas-report/report.html` in any browser (works offline). The scan
persists a file-backed index under `~/.code-atlas/index/`, which lineage queries
read without rescanning:

```bash
java -jar atlas-cli/target/atlas.jar lineage "POST /customers" --downstream --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar lineage sql:table:customer --upstream --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar lineage ada:variable:Mission_Data.Current_Route --upstream --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar tool get_repository_summary --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar tool calculate_change_impact --id sql:table:customer --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar orient --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar summarize sql:table:customer --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar investigate sql:table:customer --repo /path/to/repo
java -jar atlas-cli/target/atlas.jar graph --type architecture --format svg --repo /path/to/repo -o arch.svg
java -jar atlas-cli/target/atlas.jar onboard /path/to/repo --output ./atlas-onboarding-report
java -jar atlas-cli/target/atlas.jar serve --repo /path/to/repo   # explorer on 127.0.0.1:8138
```

`atlas onboard` runs the full guided workflow and writes `onboarding-report.json`,
`onboarding-report.html` and `onboarding-report.txt` outside the analyzed repository
(see [ONBOARDING.md](ONBOARDING.md)).

For step-by-step examples that help a developer trace data from endpoints,
tables, Ada package state or console input, see
[DATA_LINEAGE.md](DATA_LINEAGE.md#developer-tracing-recipes).

### Options

| Option | Default | Description |
|---|---|---|
| `--out <dir>` | `atlas-report` | Report folder. It must be outside the repository. If the default is inside, the reports go to `~/.code-atlas/reports/` |
| `--index <path>` | `~/.code-atlas/index/...` | Path of the saved scan |
| `--complexity-threshold <n>` | `10` | Cyclomatic complexity flag threshold |
| `--min-confidence <0-100>` | `60` | Minimum dead-code confidence to report |
| `--threads <n>` | CPU count | Parallel workers |

---

## Architecture

```
Repository -> Scanner -> Parser framework (plugins) -> Unified model
          -> Linker -> Local index (H2)
          -> Analysis engine -> Reports        (-> optional local AI layer)
```

### Module map

| Module | Responsibility |
|---|---|
| `atlas-model` | Language-neutral entities, relationships, source locations (zero dependencies) |
| `atlas-parser-api` | `RepositoryParser` SPI, `ParseRequest`/`ParseResult` - the plugin contract |
| `atlas-scanner` | Recursive scan, language detection, hashing, parallel walk |
| `atlas-parser-java` | Java extraction (JavaParser) |
| `atlas-parser-ada` | Ada / SPARK extraction |
| `atlas-parser-config` | Configuration extraction (XML/`.properties`/YAML) |
| `atlas-parser-build` | Build-file extraction (Maven / Gradle / GNAT `.gpr`) and `pyproject.toml` |
| `atlas-parser-sql` | SQL/DDL schema extraction (tables, columns, foreign keys) |
| `atlas-parser-treesitter` | Optional Python extraction with native code (built only with `-Ptreesitter`) |
| `atlas-index` | H2-backed store + incremental change detection |
| `atlas-analysis` | Metrics, complexity, dead-code, dependency, data-lineage analysis |
| `atlas-reporting` | HTML / JSON / CSV generation |
| `atlas-graph` | Graph exports (Graphviz DOT + self-contained SVG) |
| `atlas-tools` | Read-only agent tool API over the persisted index |
| `atlas-agents` | Deterministic agents (Orientation, Data-Lineage Investigator, summaries) |
| `atlas-onboarding` | Guided repository-onboarding workflow (`atlas onboard`) |
| `atlas-ui` | Local read-only explorer UI (`atlas serve`) |
| `atlas-core` | Pipeline orchestration + cross-reference linker |
| `atlas-cli` | Command-line driver |

### Extensibility

Parsers are discovered at runtime via `java.util.ServiceLoader`. A new language
or proprietary format is added by implementing `RepositoryParser` and declaring
it in `META-INF/services/com.codeatlas.parser.api.RepositoryParser` - **no core
changes, no rebuild of the platform.**

---

## Roadmap (per the platform spec)

Everything in the [What works today](#what-works-today) table is implemented. What
remains - all of it drops into the existing, language-neutral core without changing it:

- **Parsers:** JSON configuration, custom proprietary formats (`.workflow`, `.mapping`,
  `.rules`, ...), and further languages (C/C++, COBOL, Fortran). SQL/DDL schema
  and literal in-code SQL (JDBC / `@Query`) have both landed; what remains on the data
  side is **Ada database bindings** - the last piece before a table shared by Java and
  Ada could register as a genuine cross-language boundary.
- **`atlas-ui`:** the read-only explorer is available (`atlas serve`). It has a reading
  path, a page for each file, a map of the source code, and a viewer for the graphs.
- **`atlas-ai`:** optional local explanation layer (consumes structured context only;
  never scans source directly). The platform is fully useful with it absent.
- **Analysis:** unused-package detection, architecture compliance rules, PDF reports,
  git-history analysis, security mapping. Change impact already exists as
  `atlas tool calculate_change_impact`, though build membership does not yet feed it.

---

## Design principles

1. Static analysis is the source of truth (AI optional).
2. Language-independent core; Java and Ada are first-class.
3. Fully offline; no administrator privileges.
4. Extensible parser plugin architecture.
5. Evidence-based, auditable results.
6. The knowledge graph is the product.

Built for controlled environments where local execution, auditability, and
offline operation matter.

## License

Code Atlas is licensed under the [Apache License 2.0](LICENSE).

[JavaParser]: https://javaparser.org/
