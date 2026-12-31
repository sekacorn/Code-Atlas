# Code Atlas - Guided Repository Onboarding

`atlas onboard <repository>` runs a guided, deterministic investigation that helps
a developer understand an unfamiliar mixed **Java + Ada** system, or a
[Python repository](#python-repositories), and produces an evidence-backed onboarding package. It combines the existing read-only tool API and
deterministic agents into one practical sequence - **no AI, no network, no changes
to the analyzed repository.**

> Code Atlas onboarding provides **evidence-backed software understanding, not
> operational authorization, certification, or accreditation**. It does not claim
> complete understanding of any system. Every finding is traceable to source evidence.

## Purpose

A developer joining an unfamiliar project should be able to run one command and get
grounded answers to: *Did analysis succeed? Where do I start? What are the Java and
Ada entry points? What are the major modules? Which components are central? How do
Java and Ada interact? Where does important data originate, what transforms it, where
is it stored, and who consumes it? What is unresolved? Which files should I read
first? Which questions should I take to an experienced engineer?*

## Intended users

Engineers picking up high-assurance or legacy Java/Ada systems in **controlled,
offline environments** - disconnected development networks, managed workstations,
and restricted repositories - where documentation is often incomplete and cloud
tools are unavailable.

## CLI usage

```bash
atlas onboard /approved/workspace/mission-system
```

Options:

| Option | Default | Meaning |
|---|---|---|
| `--scan` | | Force a fresh scan even if a completed scan exists |
| `--reuse-latest` | on | Reuse the latest completed scan when this version of Code Atlas made it |
| `--full-rebuild` | | Discard the cached index and reparse everything |
| `--max-components <n>` | 10 | Central components to review |
| `--max-paths <n>` | 5 | Representative lineage paths to sample |
| `--include-inferred` | off | Include inferred lineage edges in sampled paths |
| `--min-confidence <0-100>` | 40 | Minimum lineage edge confidence for sampled paths |
| `--format text\|json\|html` | text | What to print to stdout |
| `-o, --output <dir>` | `./atlas-onboarding-report` | Report output directory (must be **outside** the repo) - see below |

By default onboarding **reuses the latest completed scan** when the index is present
and compatible, and scans automatically when it is not. It also scans again when an older
version of Code Atlas made the saved scan and the results could be different now. Because scan ids are
content-derived, reusing a scan of unchanged content yields an identical report.

## Workflow stages

The workflow runs twelve explicit stages. Each records its name, status
(`COMPLETE` / `PARTIAL` / `UNAVAILABLE` / `FAILED`), inputs, output, evidence,
warnings and duration. **A failure in one stage never aborts the workflow** - the
stage is recorded `FAILED` and the rest continue.

1. **Repository Intake** - key, name, sanitized location, branch, scan id, storage
   mode, tool/schema version, languages, build systems, file count.
2. **Scan Health** - files discovered/analyzed/reused/skipped/failed, references
   resolved/unresolved/ambiguous, and a classification (below).
3. **System Inventory** - counts and examples: Java packages/classes/endpoints, Ada
   packages/subprograms/tasks/state, tables, data sources/sinks, config files,
   unresolved artifacts.
4. **Entry-Point Discovery** - for Java and Ada: build-declared mains (strongest), Java `main(String[])`
   methods and REST endpoints, Ada library-level main procedures and tasks. Never
   classified on naming alone.
5. **Architecture Orientation** - reuses the Repository Orientation Agent: major
   modules, most-connected components, data-access and external-facing components,
   and inferred layers (labelled as inferences).
6. **Java/Ada Boundary Discovery** - see below.
7. **Data-Lineage Sampling** - a small, ranked, representative set of data paths.
8. **Central Component Review** - the components to study first, multi-signal ranked,
   each with a deterministic structured summary.
9. **Risk and Gap Review** - parser failures, unresolved references, external
   dependencies, high-complexity and weak-evidence components, and standing analysis
   limitations - each categorized.
10. **Suggested Reading Order** - an ordered reading path adapted to the evidence.
11. **Questions for Subject-Matter Experts** - grounded questions per expert role.
12. **Final Onboarding Summary** - compact answers with facts, resolved
    relationships, inferred architecture, unresolved questions and limitations kept
    in separate buckets.

## Scan-health interpretation

Deterministic thresholds:

- **FAILED** - no files were analyzed.
- **POOR** - more than a quarter of files failed to parse.
- **PARTIAL** - anything was skipped, failed or not scanned, or any reference is unresolved or
  ambiguous.
- **HEALTHY** - everything analyzed resolved.

A low link rate does not lower the status. Code Atlas reads only the files of the repository,
so it cannot link a reference to code outside it, such as a standard library. The report always
shows the rate.

If Code Atlas links less than **10%** of the references, the report shows a warning: Code Atlas
may not have read the code correctly. Small repositories often use mostly libraries, so this
warning needs at least 20 analyzed source files and 100 references.

A saved scan has the same file counts, link rate and status as the scan that made the index.
Only the number of reused files is not saved. The report says when it uses a saved scan.
Incomplete analysis is never hidden.

## Entry-point discovery

The strongest evidence wins. When a build file **declares** an entry point (a GNAT
project's `for Main use (...)`), that unit is reported as a `DISCOVERED`
build-declared main and the shape heuristic is skipped entirely. Otherwise: Java
entry points are `main(String[])` methods (by JVM signature, not name) and REST
endpoints (HTTP-verb mapping annotations); an Ada entry point falls back to the
**top-level, parameterless library procedure** shape (the GNAT main-unit shape -
`INFERRED`, and labelled as such). The procedure must be the first unit of its own body
file and have more than one line. Ada tasks are reported too.

**Tests and examples.** The path of a file shows if it is a test or an example. An entry
point in such a file has "in a test" or "in an example" in its type. It comes after the
entry points of the product.

In Java projects, such programs are often below `src/main/java`. Code Atlas finds them from the
name of the module or package, such as `examples`, `shop-benchmarks` or `test-minify`, or
from two or more files with names such as `ParseBenchmark.java` that are at least half of a folder.
A name alone is not enough, because an application can have a package named `samples`. The
folder must also meet these conditions:

- No other source file uses it, and it uses other source files.
- It is not most of the code: of the project for a module, of its source folder for a package.
- A package has a `main(String[])` method.

**No start.** If a Java project has no entry point outside examples, benchmarks and tests, the summary
says that Code Atlas found no start and that the project is probably a library.

Scheduled jobs and message listeners are **not** detected (their annotations are not
persisted) and are listed as a limitation.

## Java/Ada boundary discovery

A direct Java->Ada call rarely exists in source, so boundaries are graded by the
strength of the **crossing evidence**, and **name similarity alone never creates a
boundary**:

| Type | Evidence |
|---|---|
| `DIRECT_BOUNDARY` | a Java `native` (JNI) method |
| `PROCESS_BOUNDARY` | a Java reference to a process-launch API (`ProcessBuilder`, `Runtime.exec`) |
| `MESSAGE_BOUNDARY` | a Java reference to a messaging API (`send`, `publish`, `JmsTemplate`...) |
| `NETWORK_BOUNDARY` | a Java reference to a socket/HTTP API |
| `SHARED_DATA_BOUNDARY` | a Java and an Ada entity that touch the **same** data-store identity |
| `INFERRED_BOUNDARY` | a **real** unresolved Java reference whose name matches a declared Ada subprogram |
| `UNRESOLVED_BOUNDARY` | a native/process boundary whose far side is outside the analyzed sources |

The Ada counterpart of a native method is reached by a conservative normalized-name
match (`calculateRoute` <-> `Calculate_Route`); such a counterpart is always reported
as **INFERRED**, with its **missing information** stated, because Code Atlas does not
resolve symbols across languages.

## Representative lineage selection

Candidate starts are the system's real inputs (endpoints, data sources, Ada mains).
Each is traced downstream; the strongest path from each start is kept and the sample
is ranked deterministically, favouring high confidence, paths that cross a boundary
or a data store, and Java/Ada coverage. The default sample size is **5**. Paths with
unresolved segments are labelled **partial**. A sample is never presented as the whole
system.

## Suggested reading order

A deterministic template adapted to the evidence: build files -> main methods ->
controllers -> main Java types -> other interfaces and services -> the Java/Ada boundary ->
core Ada packages -> persistence/state -> output -> examples -> benchmarks -> tests. Each recommendation
states why it matters, the question it answers, prerequisites and evidence; nothing is
recommended twice.

**Front doors.** A front door is code that a user of the project meets first. Code Atlas
finds it from the tests and examples: they use the project as a user does. For Python, the
docs count too. The report shows how many files use the front door, for example
"Front door - used by 6 test files".

**Controllers.** Each controller is one step. The controller with the most endpoints comes
first. The step names at most three endpoints. The entry-point list shows all of them.

**Main Java types.** The list has at most seven types. One front door comes first, then two
types with the highest score, and so on. A type gets a higher score when more source files
use it, when it uses more source files, and when its code is more complex. Only exact links
between files count. If the project has no start, the list begins with four front doors.

**Core Ada packages.** The list has at most four packages. The packages that most tests and
examples use come first. If no test or example uses a package, the largest packages come
first.

**Tests.** A test is not a central component or a main type. Test files that have a main
method come first in the list of tests. The variables of Ada tests and examples are not in
the package state.

## Python repositories

The report describes Python when the repository has more Python files than Java files and
more Python files than Ada files. In all other cases, the report for Java and Ada stays
the same. If Python files were analyzed but the report does not show them, `atlas onboard`
prints a note.

You need the edition with Python: the download with `with-python` in its name, or a build with
`mvn -Ptreesitter clean verify`. The other edition still shows the project file, but it does not analyze Python code. Its report
then has the health `FAILED` and tells you which download to use.

**Project file.** Code Atlas reads the `pyproject.toml` in the root folder. The report shows
the name, description, build backend, dependencies and console scripts. The description is
the text of the project. Code Atlas does not check it. When the `[project]` table does not
have a field, the report shows `none declared`. When the field is in the `dynamic` list, or
when the file cannot be read, the report shows `unknown` and the reason. The title of the
report is the name of the project. If the project declares no name, the title is the name of
the folder. When the two names are different, the `Name` line and the summary show both. Code Atlas does not read `setup.py` or `setup.cfg`. It never runs them.

**File roles.** The path of a file gives its role: source, test, docs, example or tooling.
The main lists use only source files.

**Entry points.**

| Entry point | Evidence | Status |
|---|---|---|
| Console script | `pyproject.toml` declares it, and the function is in the scan | `DISCOVERED` |
| Console script without a target | `pyproject.toml` declares it, but there is no single matching function | `UNRESOLVED` |
| `python -m <package>` | the package has a `__main__.py` file | `DISCOVERED` |
| `import <package>` | the package file imports names from its own modules | `DISCOVERED` |
| Main function | the file calls its own `main()` outside a function | `INFERRED` |
| Web application | the file imports a known framework and creates its application | `INFERRED` |

The known frameworks are Flask, Quart, Bottle, FastAPI, Starlette, Sanic and Django.

**Component ranking.** A source file gets a higher score when more source files import it,
when it imports more source files, when its code is more complex, and when the package file
uses it. Imports from tests and examples do not count in this score.

**Reading order.** The order is: the project file, the package file, seven source files at
most, the command-line file, and then the related tests. In the source files, one front door
comes first, then two files with the highest score, and so on. When a class in a file extends
a class in another source file, the file of the base class comes next.

**Front doors.** A front door is a public source file that tests, examples or docs use. They
can use it through a package file or import it directly. A file that a package file offers
comes before a file that is only imported directly. A file with a name that starts with `_`
is public only when a public package file offers its names. A file that has mostly exception
classes is not a front door.

**Large frameworks.** In some projects, users import most names from sub-packages and not from
the top package. Then the list starts with the best front door of each sub-package, for six
sub-packages at most.

**Scan health.** Python code usually does not name the type of an object, so many calls
stay unresolved.

**Dead code.** Python dead-code results are experimental. See
[KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md#python).

## Expert-question generation

Grounded questions for a technical lead, Java and Ada specialists, a systems engineer,
a database engineer, a cybersecurity engineer and a test engineer. A question is only
generated for a role the evidence supports (no Ada-specialist question without Ada, no
question about a component that does not exist). Resolved facts are stated as facts;
only the genuinely unknown part is asked.

## Report formats

`onboarding-report.json`, `onboarding-report.html` and `onboarding-report.txt` are
written to `--output`, always **outside** the analyzed repository:

- an explicit `--output` inside the repository is **refused**;
- the default is `./atlas-onboarding-report`, but when that would fall inside the
  repository (e.g. `atlas onboard .` from the repository root) it falls back to
  `~/.code-atlas/onboarding/<repo>-<hash>/` and says so. The HTML is **self-contained**: inline CSS only, no external scripts,
fonts, styles or images, and no network access.

## Determinism

Given the same repository state, completed scan, tool version, rule versions and
options, the report is **byte-for-byte reproducible**, excluding explicitly volatile
metadata (per-stage durations and the generation timestamp, which are omitted from the
JSON body). Ranking ties break on stable id, then qualified name, then source path.

## Read-only guarantees

The onboarding stages are constructed from a **database-level read-only** index and
never learn where the repository lives, so they cannot touch its files. Onboarding
**may** scan, query, rank and write reports outside the repository; it **may not**
modify source, generate patches, delete code, commit, execute repository code or build
scripts, upload data, or call any cloud API. Values with a key that sounds secret are masked by the
underlying reporting, and reports cite source ranges rather than embedding whole files.

## Known limitations

- Representative lineage paths are a small deterministic sample, not the whole system.
- Java<->Ada counterparts reached by name match are inferred, not resolved.
- Schedulers, message listeners and build-configured mains are not detected as entry
  points.
- Reflection, dynamic dispatch, dynamic SQL, dependency-injection wiring and external
  configuration are blind spots that may add paths not shown.
- Entity scanning caps at 1000 per kind. Python files, classes and functions have no cap.
- Python project facts come only from `pyproject.toml`. Optional dependencies and dependency
  groups are not listed.
- Code Atlas matches Python calls to front doors by name. The number of files that use a front
  door can be too high.
- A project without tests, examples or docs has no front doors. Its list has only the files
  or types with the highest score.
- A Python source folder with a name such as `tests` or `tools` gets the wrong file role.
- A single benchmark class in a normal package stays an entry point of the product. A module with a
  name such as `lab-samples` can be product code and still count as an example.
- Only the entry points and the reading order know examples, benchmarks and tests below
  `src/main/java`. The other lists and pages use the path only.
- No build-file (Maven/Gradle/`.gpr`) parsing yet, so build membership does not inform
  the workflow.

## Use in controlled environments

Onboarding runs locally, needs no cloud services and no administrator privileges,
stores reports locally, does not write into the analyzed repository, does not execute
the analyzed code or arbitrary builds, and makes no external network calls. It is
**designed for** offline and restricted environments; it is **not** certified,
accredited, or authorized for any system. It provides software understanding to
support human judgement - it does not replace it.
