# Code Atlas - Agent Tool API and Agents

**Status: everything here is implemented in deterministic mode** - the read-only
tool API (with *every* operation now answering), deterministic summaries, the
Repository Orientation Agent, the Data-Lineage Investigator Agent, and the
Repository Onboarding Coordinator that orchestrates them. Nothing in the core
platform depends on agents or AI; everything below works without either, and no
LLM is involved anywhere.

## The tool boundary

Agents (and scripts) query Code Atlas exclusively through `AtlasToolApi`
(module `atlas-tools`), or its CLI transport `atlas tool <operation>`. The
boundary enforces, by construction:

- **Read-only storage.** The index is opened with database-level read-only access
  (`ACCESS_MODE_DATA=r`); the engine itself rejects any write. The API exposes no
  mutating operation and never hands out the mutable model.
- **No repository access.** The API is constructed from an *index path* only. It
  never learns where the analyzed repository lives, so it cannot read or modify
  source files. Evidence is locations and hashes, not source text.
- **Pinned scan.** Every session serves the latest *completed* scan and stamps its
  content-derived scan id on every result. A failed or in-progress scan is never
  visible through the API.
- **Deterministic.** Identical index content yields byte-identical results,
  including ordering (verified by tests).

## Result envelope

Every operation returns:

```json
{ "operation": "...", "scanId": "scan-...", "supported": true,
  "truncated": false, "totalMatches": 7, "note": "", "value": ... }
```

Three states are explicit so an agent can never misread them: `supported=false`
means the platform cannot answer this kind of question yet (with the reason in
`note`); an empty `value` with `supported=true` means "the answer is nothing";
`truncated=true` means limits cut the result and `totalMatches` says how much
exists. **Every operation is implemented today, so nothing returns
`supported=false`** - the state stays in the contract so that a future capability
gap can never be mistaken for an empty answer. Where a question is answerable but
this repository has no such facts (say, no build files), the result is
supported-but-empty with the reason in `note`. Entities carry stable ids, locations and attributes; edges carry rule id,
confidence, resolution status, inferred/ambiguous flags and file:line evidence.

## Operations

| Operation | Answer | Status |
|---|---|---|
| `find_entity` | stable id / `"POST /path"` / unique name suffix -> one entity (ambiguity lists candidates, never picks) | Implemented |
| `get_entity`, `search_entities` | entity views, filtered and paginated | Implemented |
| `get_source_evidence` | canonical + Ada spec/body locations, file hash | Implemented |
| `get_callers`, `get_callees` | call-graph neighbors (evidence-bearing lineage edge preferred per pair) | Implemented |
| `get_dependencies`, `get_dependents` | all resolved usage edges in/out | Implemented |
| `get_members` | structural members of a container (package -> types, type -> methods/fields) | Implemented |
| `get_data_sources`, `get_data_sinks` | DATA_SOURCE / DATA_SINK entities | Implemented |
| `get_database_references` | edges touching database tables | Implemented |
| `trace_data_lineage` | full lineage traversal (direction, depth, filters, gaps) | Implemented |
| `calculate_change_impact` | direct/transitive dependents, database impact, downstream lineage, unresolved risks, stated blind spots | Implemented |
| `find_dead_code_candidates`, `get_complexity` | analysis findings with evidence | Implemented |
| `get_repository_summary` | headline facts for orientation | Implemented |
| `get_unresolved_references`, `get_diagnostics` | honest gaps and scan-time diagnostics | Implemented |
| `get_build_membership` | the build module that owns an entity, resolved through the file it lives in (Maven / Gradle / GNAT) | Implemented |
| `get_configuration_references` | config -> code references (CONFIGURES edges) with the config key and location | Implemented |
| `get_imports` | the imports of one file, or of all files, with the name that the parser recorded before linking | Implemented |

Dead-code and complexity views are computed over the persisted model with the
default thresholds (complexity 10, dead-code confidence 60); a scan run with
custom thresholds may show different counts in its own report.

## CLI transport

```
atlas tool get_repository_summary --repo /path/to/repo
atlas tool get_callers --id "java:method:com.example.CustomerService#createCustomer(CustomerRequest)"
atlas tool calculate_change_impact --id sql:table:customer
atlas tool trace_data_lineage --id java:endpoint:POST:/customers --direction downstream
atlas tool get_build_membership --id java:type:com.example.app.App
atlas tool get_imports --id file:src/com/example/app/App.java
```

## The contract every agent obeys

Agents may explain, investigate, navigate, organize findings, generate
documentation and recommend review steps. Agents may **not** invent entities,
relationships, call paths or data flows; hide uncertainty; edit or delete code;
modernize code automatically; or commit/push changes. Every agent answer must be
built from tool results and cite their stable ids and evidence, in the structure:
answer, confirmed facts, inferred findings, evidence, confidence, unresolved
questions, known limitations, suggested next investigation.

## Implemented agents (deterministic mode)

### Repository Orientation Agent - `atlas orient`

Answers the eight orientation questions (where to start, main modules, likely
entry points, most central components, data stores, external systems, what to
read first, what could not be analyzed) using only tool-API results: endpoints
and input sources as entry points, package member counts for module size,
resolved fan-in for centrality, tables + Ada package state as stores, and
unresolved qualified targets as *inferred* external systems. Every answer uses
the structure above; handlers and other facts are read from graph edges, never
from naming alone; candidate scans are capped (100 per kind) and the cap is a
documented heuristic.

### Deterministic summaries - `atlas summarize <stable-id>`

Method/subprogram summaries state parameters, returns, complexity, calls, reads,
writes (side effects), SPARK contracts and lineage role; component summaries
state members, dependencies, consumers, touched data stores, peak member
complexity and dead-code risks. Structural facts are confirmed and cited; the
responsibility line is always labelled **inferred**.

### Data-Lineage Investigator Agent - `atlas investigate <entity>`

Answers, for one entity: **where did this data originate, what transforms it,
where is it stored, where does it go and who consumes it, and which parts of the
path are unresolved** - plus an overview with the numbered confirmed path
(origin -> ... -> target), each step backed by per-edge evidence and the path
confidence taken from its weakest edge. Origins include input sources read by
the entity's writers (one evidence-backed hop); transformation steps cite their
`ATLAS-LINEAGE-*` rule; external consumers and unresolved references appear as
first-class answers. Accepts a stable id, `"POST /path"` shorthand, or a unique
name suffix.

```
atlas orient --repo /path/to/repo [--format json]
atlas summarize java:method:com.example.CustomerService#createCustomer(CustomerRequest) --repo ...
atlas investigate sql:table:customer --repo ...
atlas investigate ada:variable:Mission_Data.Current_Route --repo ...
```

All are deterministic: identical index content yields byte-identical output.

## Related UI status

- **atlas-ui:** the read-only explorer has landed (`atlas serve`), including an
  interactive graph viewer for pan/zoom/reset navigation over generated graph SVGs.

### Repository Onboarding Coordinator - `atlas onboard <repository>`

A guided, twelve-stage workflow (`atlas-onboarding`) that **orchestrates the agents
above** into one investigation for a developer joining an unfamiliar Java/Ada system.
The coordinator creates no new facts: it runs the Repository Orientation Agent, the
deterministic summaries and the tool API, and organizes their results - plus
evidence-based Java<->Ada boundary discovery, representative lineage sampling, central-
component ranking, a reading order and grounded expert questions - into an evidence-
backed onboarding package (deterministic JSON + self-contained HTML), written outside
the repository. A per-stage failure never aborts the workflow. No LLM. See
[ONBOARDING.md](ONBOARDING.md).

## Runtime modes

In order of delivery: **deterministic** (implemented - graph traversal, rules and
templates over this API, no LLM), then optional **local AI** that receives only
structured tool results (never the repository), then an optional AgentForge
adapter. The core product remains fully useful with AI disabled.
