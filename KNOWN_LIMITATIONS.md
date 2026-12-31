# Code Atlas - Known Limitations

Code Atlas reports honestly. This document lists what the current implementation
does **not** do, or does only approximately, so results are read with the right
expectations. It is updated as limitations are addressed.

## Symbol resolution

- Resolution is **name-based**, not a full type-aware symbol solver. Method calls
  and type references are matched by simple name (and, for Java, argument count).
  Overloads and same-named symbols across packages may over- or under-link.
- Ambiguous references (too many candidates) are intentionally left **unresolved**
  rather than guessed. The scan's coverage numbers reflect this.
- External / library references (e.g. `System.out.println`, Ada `with Interfaces`)
  are correctly reported as **unresolved** - they are not part of the scanned repo.

## Identifiers

- Entity ids are deterministic and **location-independent** (they survive line
  movement and rescans), and Ada spec/body declarations merge into one entity.
  Residual limitations: parameter types in ids are **source-spelled**, not
  fully-qualified (no classpath symbol solver), so `String` and
  `java.lang.String` would yield different ids; Ada **return-type-only overloads**
  are not distinguished; and the `PROJECT` id is the repository folder name (a
  label, not a cross-machine-stable identity). Duplicate qualified names across
  files are reported as `STABLE_ID_COLLISION` diagnostics rather than resolved.
  See [STABLE_IDENTIFIERS.md](STABLE_IDENTIFIERS.md).
- **Java:** a method with one parameter, such as `String`, and a method with the same name and a
  variable number of them, such as `String...`, get the same id. The model keeps only one of them.
- **Ada:** a private type that is declared first and completed later in the same package can be
  reported as `STABLE_ID_COLLISION`. The code has no error. Only the first place is in the model.

## Files that fail

- A file that has one of the problems below does not stop the scan. That file counts as failed,
  its facts are not used, and the scan is `PARTIAL`.
- `atlas scan` and `atlas onboard` show the reason for each failed file, for at most 10 files.
- A file fails when its code is nested too deeply, or when one name or expression has too many
  parts. The depth that is possible depends on the computer.
- A file also fails when a name in it is longer than 1,000 characters, when one text in its facts
  is longer than 500,000 characters, or when all its facts need more than 32,000,000 characters.
  Usual source files are far below these limits.
- A Java file fails when Java does not have enough memory to parse it. Code Atlas estimates the
  memory before it parses a large file. The reason names a heap size that is large enough, for
  example `-Xmx2g`. Run `java -Xmx2g -jar atlas.jar scan <repository>` to analyze the file.
- The estimate is higher than the real need, by a factor of about 2.5 for usual code. A file can
  therefore fail although it would just fit. Large Java files are parsed one at a time, after the
  other files.

- An XML configuration file with an error fails, and none of its facts are used. An XML file with a
  `DOCTYPE` fails too, because Code Atlas does not read it for safety.
- The summary of `atlas scan` does not name a file that has no readable text. The scan is
  `PARTIAL`, and `report.json` has the reason.
- `PARTIAL` can also mean only that some references have no link, although each file was read.
- On a computer that has no native file for the Python parser, the reason is a technical message
  from Java.

## Files that are not scanned

- Code Atlas does not read a file that is larger than the size limit (8 MB, or 4 MB with
  `atlas --hardened`). It also cannot read a file or folder without the permission to do so.
- Code Atlas does not follow links in the repository: symbolic links, and on Windows also junctions
  and mounted folders. This keeps the scan inside the repository. The folder that you give to
  Code Atlas can be a link.
- A link to a file or folder that the scan reads at its own place hides nothing. The scan lists it
  as information. It does not make the scan `PARTIAL`, and nothing is read twice.
- A link is not scanned, and the scan is `PARTIAL`, when it points outside the repository, is
  broken, leads into a loop, or leads to something that was not scanned.
- `atlas scan`, `atlas onboard`, `report.json`, `report.html` and the onboarding report count the
  files and folders that were not scanned. They name at most 10 of them, with the reason. The scan is `PARTIAL`.
- The index keeps this information. A later `atlas onboard` that reuses the scan shows it too.
- Code Atlas does not enter folders that have the name of an output folder: `target`, `build`,
  `out`, `dist`, `bin` and `obj`. It does enter them below a folder named `src`, because source
  folders can have the same names. The exceptions are `target` next to a `pom.xml` and `build` next
  to a `build.gradle` or `build.gradle.kts`. These folders are always output.
- Code Atlas never enters `node_modules`, `.venv`, `venv`, `.tox` and `site-packages`.
- `atlas scan`, `report.json` and `report.html` list the folders that were excluded by name. Such a
  folder does not make the scan `PARTIAL`. Check the list if you miss source code in a report.
- Folders that hold only settings, history or caches, such as `.git`, `.idea`, `.mvn` and
  `__pycache__`, are excluded but not listed.

## Language coverage

- First-class parsers: **Java** and **Ada/SPARK** only. **Python** has an optional
  parser with more limits ([see below](#python)). Other languages are
  detected (for the language-distribution stats) but **not parsed**; their files
  are counted as skipped in coverage.
- The Ada parser is not a full grammar. It reads the start, end, parent and complexity of
  each unit from the whole file. It reads calls, types and variables line by line, so it can
  miss some that have unusual formatting. One example is a type with `record` on the line
  below `is`. SPARK contract capture handles common `Pre`/`Post` aspect forms.
- Ada names link to a package of the repository only when the rules of the language give one
  answer. These stay without a link:
  - a package that is declared in more than one directory, for example in several tests;
  - an instance of a generic procedure or function;
  - a call by full name when many subprograms have that last name, and the package has more
    than one of them.
- Calls without a package name, such as `Put (X);`, are still matched by name alone and can be
  wrong. Data lineage does not follow renamed packages in calls yet.
- The complexity of Ada code counts each `when` of a `case`, also the first one. Many other tools
  do not count the first one. So the Ada value of code with `case` can be higher than in these tools.
- The file page shows a name after `private` in an Ada specification as public.
- An Ada type has no list of the variables and parameters that use it. An empty list does not mean
  that nobody uses the type.
- A file with thousands of Ada package variables can need a long time. The time limit of the scan
  also applies there.
- When a body has a version for each operating system, or test programs have the same name,
  they have one id. The report shows the highest complexity of them.
- **Configuration** (Spring/JEE XML, `.properties`, YAML) is parsed for code
  references, which sharpen dead-code (wired classes are not dead). Limits: JSON
  config is not parsed; a value is not stored when its key, its element or an element around it
  has a name that sounds secret, such as `password` or `passphrase`. The user and the password
  in an address are not stored. A secret with another name cannot be recognized; only dotted class-name *values* become references (SpEL,
  placeholder-indirected and annotation-scanned beans are not followed); the YAML
  reader is minimal (no anchors/flow collections); config values are not yet lineage
  data sources.
- **Build files** (Maven `pom.xml`, Gradle `build.gradle[.kts]`/`settings.gradle[.kts]`,
  GNAT `.gpr`) are parsed into modules, declared dependencies and declared main units,
  and every file is assigned to the module that owns it. They are read **literally**:
  no Maven/Gradle resolution or script evaluation ever runs. So property interpolation
  (`${...}`), `<dependencyManagement>`/parent-inherited dependency versions, profiles,
  Gradle version catalogs (`libs.foo`), `ext` properties and plugin-injected
  dependencies are **not** resolved; GNAT variables, scenario variables
  (`external(...)`) and `package` blocks are not evaluated. Only literal declarations
  are recorded.
- **SQL/DDL** (`.sql`, `.ddl`) is parsed for the schema a repository *declares*:
  `CREATE TABLE`/`VIEW` with their columns, primary keys and foreign keys, and
  `ALTER TABLE ... ADD ... FOREIGN KEY`. Because a table's stable id is its name, a
  declared table and the table a JPA entity maps to are the same entity, so a
  mapping is confirmed against a real schema; a table with no `declaredIn`
  attribute was inferred from JPA naming and no parsed DDL declares it. Limits:
  this is a statement scanner, not a SQL grammar - a view is recorded as an object
  but its query is **not** analysed (no view->table lineage), and stored procedures,
  triggers, dynamic SQL, vendor extensions and partitioning are not modeled.
- **Literal SQL in code** (JDBC and `@Query`) is read for the tables it touches, so
  code->table edges no longer come only from JPA mappings. Only the derived table
  name and read/write direction are stored, never the SQL text. Limits: SQL built at
  runtime is only partly visible (its literal fragments name real tables, but the
  edge is `INFERRED` at 0.60); SQL built entirely from variables is invisible; a
  table named only by SQL is modeled but carries no `declaredIn`. **Ada database
  bindings are still not parsed**, so a table shared between Java and Ada is not yet
  detectable as a cross-language boundary.

## Python

- Only the edition with Python contains the Python parser: the download with `with-python` in its
  name, or a build with `-Ptreesitter`. The other edition counts Python files as skipped.
- **Python dead-code results are experimental.** Do not remove code because of such a result
  alone. Code Atlas cannot see these uses: names that code builds at run time (`getattr`,
  `globals()`, plugin names in text), uses in templates and in configuration, and a call that
  has more than 8 possible targets. The evidence of each Python result says that it is
  experimental.
- A name without a leading underscore counts as public. Code Atlas does not report public
  Python names as dead code. It ignores `__all__`.
- Calls are matched by name. The type of an object is not known, so two functions with the
  same name can get the same link, and many calls stay unresolved.
- A function inside a function is not a separate entity. Its calls belong to the outer
  function.
- A base class with a type in brackets, such as `Base[int]`, has no inheritance link.
- The parser reads each file as UTF-8, also when the file says that it has another encoding. Names
  with letters outside ASCII can then be wrong. Bytes that are not UTF-8 are not reported.
- Files that end each line only with a carriage return, as very old Mac programs did, are read as
  one line. The classes and functions in them can be missing. For all languages, the number of
  lines of such a file is wrong.
- The parser reads `.py` files. It does not read `.pyi` files or notebooks.
- There is no data lineage for Python.
- A file with a syntax error counts as failed, and the scan is `PARTIAL`. The parser keeps
  the parts that it can read.
- A name or a dotted reference in a Python file can have at most 1,000 bytes. See
  [Files that fail](#files-that-fail) for the limits of all languages.
- `pyproject.toml` fails when it is larger than 1 MB. Code Atlas does not read it into memory.

## Analysis

- **Dead code is probabilistic.** Findings are candidates with confidence scores,
  not certainty. Reflection, DI, external invocation, and dynamic configuration are
  known blind spots and should be assumed possible. For Python, the results are
  experimental ([see above](#python)).
- **Java fields are not reported as dead code.** Code Atlas does not record where a field is read.
- In Java, a use in a local class or in an anonymous class belongs to the named class around it. A
  use in a lambda belongs to the method. The types in the head of a method (parameters and result)
  belong to the class of the method, not to the method.
- **Data lineage covers two vertical slices: Java/Spring and Ada.** Java:
  endpoint -> ... -> table; Ada: console input -> procedure -> transformation -> package
  state -> output, each with per-edge evidence (see [DATA_LINEAGE.md](DATA_LINEAGE.md)).
  Java limits: JAX-RS unsupported; receiver resolution does not follow local
  variables or chained calls; literal SQL is extracted but runtime-assembled SQL is
  only partly visible (labelled INFERRED);
  single-parameter transformations; default table naming is an inference. Ada
  limits: package-level state only; unqualified cross-package reads and inner-block
  shadowing are blind spots; overloads stay ambiguous (no argument-type matching);
  no Ada database bindings. Runtime reflection, framework proxies, dynamic SQL and
  external configuration remain blind spots that can add paths Code Atlas cannot see.
- Unused-package/namespace detection is disabled (it needs import-graph resolution)
  to avoid false positives.
- Complexity is cyclomatic complexity. For Ada `case`, see
  [Language coverage](#language-coverage). It does not model cognitive
  complexity or data-flow complexity.

## Storage & performance

- The CLI now defaults to a **file-backed H2 index** under `~/.code-atlas/index/`
  with scan versioning and conservative parse-result reuse (see
  [PERSISTENCE.md](PERSISTENCE.md) and [INCREMENTAL_ANALYSIS.md](INCREMENTAL_ANALYSIS.md)).
  Remaining limitations: only the **latest completed scan's model snapshot** is
  retained (older scans keep metadata only, so cross-scan model diffing is not yet
  possible); the model is re-merged in memory each scan (reuse avoids re-parsing,
  not re-merging); and entity locations persisted in the model snapshot drop
  column numbers (the parse cache keeps them).

- `atlas scan` saves the scan before it writes the reports. If the reports cannot be written, the
  saved scan is newer than the old reports.
- Reports and the index cannot be in the repository. If you scan your home folder, choose a place
  outside it for both.

## Graph colour and colour-vision deficiency

Exported graphs (`atlas graph`, and the SVG the explorer embeds) use an Okabe-Ito
palette placed by search rather than by eye: `PaletteTest` simulates protanopia,
deuteranopia and tritanopia and fails the build if two categories that can share a
graph become confusable. It is the only palette, not an opt-in mode - an exported
SVG outlives the session that made it and reaches readers nobody surveyed first.

What is **guaranteed**:

- Where colour carries the meaning - dead vs live, the risk ramp - categories stay
  separable under all three dichromacies (worst-case deltaE 48 and 15 respectively), and
  every opposed pair *also* differs in border treatment (dead is dashed, high risk is
  heavy). So those graphs survive greyscale printing and monochromacy, not just CVD.
- Risk is ordinal, so it reads as ordered by lightness: high risk is decisively the
  darkest fill regardless of colour vision.
- Node labels clear the WCAG AAA 7:1 contrast floor on every fill.

What is **not**:

- The architecture graph's ten layer roles are held only to the *common* dichromacies
  (protanopia, deuteranopia; worst-case deltaE 12.7). Ten categories cannot be made
  mutually separable under tritanopia as well - each dichromacy flattens colour space
  to roughly two dimensions, and that many points will not stay apart in all of them
  at once (`SERVICE` and `TABLE` collapse to deltaE 0.5 under tritanopia however they are
  placed). This is survivable because every architecture node is **labelled with its
  role**: hue groups the nodes, the label states what they are, and no information
  lives in the colour alone. `PaletteTest` pins this concession so it cannot quietly
  become untrue in either direction.
- Graphviz renders DOT with its own defaults; the guarantees above cover the colours
  and styles Code Atlas emits, not whatever a downstream `dot` theme overrides.
- The pages of the explorer use text, borders or underlines together with color, so no
  meaning is in color alone. A test calculates the contrast of the page colors in both
  themes (WCAG AA). The graph pictures always have a white background.

## Agent tool API

- Every operation is now implemented: `get_configuration_references` (configuration
  parsing) and `get_build_membership` (build-file parsing) both answer. A repository
  that declares no build files gets an explicit "no build files were found" note
  rather than a silent empty answer.
- An entity in a file that no module directory covers is reported **unowned**, not
  unknown; membership is by directory nesting, so a file outside every module's
  directory has no owner.
- An empty answer does not always say why it is empty.
- Dead-code/complexity served through the tool API use the default analysis
  thresholds; a scan run with custom thresholds may report different counts.
- Change impact states its blind spots explicitly (no build/config membership;
  reflection/DI/dynamic paths invisible).

## Not provided

- Agents run in **deterministic mode only** (templates and graph rules); the
  optional local-AI explanation mode and AgentForge adapter are not implemented.
  A dedicated Impact agent remains future (the tool operation exists).
- The investigator's origin detection follows lineage paths plus one
  evidence-backed hop from writers to their input sources; longer indirect
  origin chains may be missed and are reported as absent, not guessed.
- Orientation heuristics are bounded: candidate scans cap at 100 entities per
  kind, "responsibility" lines are structural inferences, and reading-order
  advice is heuristic - all labelled as such in the output.
- Graph **SVG** export uses a simple deterministic layered layout, capped at 200
  nodes; for large or dense graphs, export **DOT** and render with Graphviz for
  better routing. The explorer can pan, zoom and reset these SVGs, but Code Atlas
  is still not a graph-layout engine.
- The explorer (`atlas serve`) is a **read-only** view: it searches the model and
  navigates entities, lineage and build membership, but it cannot edit, re-scan or
  change anything, and it renders only what the persisted index already holds.
- Its CSS and JavaScript are **inline and self-contained** - nothing is fetched from
  any host, so it runs fully offline. The script is **progressive enhancement only**
  (theme switching, live list filtering, a "/" shortcut); search, navigation, the
  theme and the text spacing all work with scripting disabled. It is authorised by a
  per-response CSP nonce rather than `unsafe-inline`.
- The first page of the explorer needs the onboarding data. The explorer prepares it one
  time after the start, which takes some seconds for a large repository. All other pages
  work during that time. A repository as large as Django (about 7,100 files) needs a Java
  heap of 1 GB (`-Xmx1g`).
- One local program that opens a connection and does not finish its request can block the explorer
  for other pages. Close that program, or start the explorer again. Only programs on the same
  computer can connect.
- A page for a name that does not exist says so, but its HTTP status is 200.
- The start scripts keep a running explorer. If you scan another repository, run `explore-stop`
  and then `explore`. A scan that starts with `--hardened` does not change the repository that
  the other commands of the script use.
- Some terminals wait when the output of `explore` goes to another program, because the explorer
  still runs.
- The label "test" and the lists of examples and tests come only from the path of a file.
- The file page and the map show only links that Code Atlas can prove from exact names. Some
  real links are missing:
  - **Java:** imports with `*`, types of the same package that occur only in the body of a
    method without `new`, types with a name of one letter, and types that two files declare.
    The scan does not keep the line of an import.
  - **Ada:** units with more than one specification, for example one for each operating system.
  - **Python:** imports that the code makes while it runs, and names that can mean more than
    one file.
  - **Other languages:** no links between files.
- The page of a class or function lists the uses that Code Atlas can prove. Links that it made
  from a name alone are in a separate list, "Possible uses", and can be wrong. Some real uses
  are missing, and the page says which ones:
  - **Python:** names in quotes, names that a file imports with `*`, names that can mean more
    than one thing at the same place, and calls on objects.
  - **Java:** types of local variables, types in angle brackets, calls on objects and
    reflection. Most uses in Java have no line.
  - **Ada:** calls to single procedures and functions.
- The map shows at most 30 boxes for a folder, and at most 8 files on each side of one file.
  It says when it leaves something out.
- The page of a file shows no source code, because the scan does not store it. For Ada, the
  page of a package body cannot say which names are public.
- Graphs are still rendered from deterministic **static SVG** exports. In
  `atlas serve`, the explorer adds pan/zoom/reset navigation over that SVG; the
  CLI export itself remains script-free and non-interactive.
- The explorer is **single-user and unauthenticated by design**: it binds to loopback
  only and serves a read-only view, so there is no boundary to authenticate across.
  It is a local tool and is **not** hardened for network exposure - do not put it
  behind a proxy or bind it to a routable interface.

## Guided onboarding (`atlas onboard`)

- **It is a guided view over existing analysis, not new analysis.** The onboarding
  coordinator organizes results from the read-only tool API and the deterministic
  agents; it never creates new facts, and it inherits every limitation above.
- **Java<->Ada boundaries are graded by evidence and never invented from names.** A
  boundary requires a real crossing signal (a `native`/JNI method, a process/message/
  network API reference, an actual unresolved cross-language reference, or a shared
  data-store identity). A native method's Ada counterpart is reached by a conservative
  normalized-name match and is always reported **INFERRED** with its missing
  information stated - Code Atlas does not resolve symbols across languages. Process/
  message/network boundaries name the far side only when evidence supports it.
- **Python repositories** get their own entry points, ranking and reading order when Python
  is the main language. See [ONBOARDING.md](ONBOARDING.md#python-repositories).
- **Entry points** cover Java `main(String[])` and REST endpoints, and Ada top-level
  parameterless library procedures (the GNAT main shape, inferred) and tasks. An entry point
  in a test, an example or a benchmark says so in its type. If a Java project has another kind of
  start, the report says that no start was found and that the project is probably a library.
  Schedulers, message listeners and build-configured mains are **not** detected.
- **Build files come first in the reading order**, also a build file of an example.
- **Front doors in the reading order come from tests and examples.** A project without them has
  no front doors. Python calls are matched by name, so the number of files that use a front
  door can be too high. See [ONBOARDING.md](ONBOARDING.md#suggested-reading-order).
- **Representative lineage paths are a small deterministic sample** (default 5), never
  the whole system; partial paths are labelled partial.
- **A report from a saved scan has the same scan-health numbers as the report of the scan that
  made the index.** Only the number of reused files is not saved.
- **Entry points** are strongest when a build file declares them (a GNAT
  `for Main use (...)` yields a DISCOVERED main); without one, an Ada main falls back
  to the top-level-parameterless-procedure shape and is labelled INFERRED.
- **"External dependency" is only claimed where it was checked**: a declared build
  coordinate that matched no module in this repository. Unresolved *code* references
  are reported as an analysis gap instead, because Code Atlas cannot tell a
  third-party call from a reference it simply failed to link.
- Entity scanning caps at **1000 per kind**, but not for Python files, classes and
  functions. Onboarding writes reports **outside** the
  analyzed repository and never modifies, patches, deletes, commits, executes or
  uploads anything. See [ONBOARDING.md](ONBOARDING.md).

## Release checks

- The program that checks a release compares the files in the release list. It does not report an
  extra file in the same folder. The person who publishes must compare the names of the files.
- No test runs that program with a wrong release.

## What Code Atlas does **not** claim

- It does not claim complete understanding of any repository.
- It does not claim formal authorization, security accreditation, or
  vulnerability-free status. It is designed for offline and controlled
  environments; it is not certified.
