# Code Atlas - Incremental Analysis

_Created with the persistent-scan milestone._

Every scan compares the repository's current per-file SHA-256 hashes against the
persisted index and classifies each file as **added**, **changed**, **removed** or
**unchanged**. On top of that classification the pipeline reuses work
conservatively.

## Conservative reuse of parser results

A file's cached parser facts (its exact entities and relationships, pre-linking)
are reused **only when all of these match**:

1. the file's **content hash** is unchanged,
2. the **parser id** that would handle it today equals the one that produced the
   cached facts,
3. that parser's **version** is unchanged,
4. the version of the **shared code** (linker, lineage rules, index and scanner) is
   unchanged, and
5. the cached parse **did not fail**: the cause may lie outside the file.

Anything else - edited content, a newly installed parser claiming the file, a
parser upgrade, an earlier failure - forces a re-parse. Reuse is required to be indistinguishable from
re-parsing: the cache stores the parser output verbatim (including source
locations with columns, attributes, and unresolved references), and tests assert
that a fully-reused scan produces an identical model and identical scan id.

## Saved scans of an older version

`onboard`, `serve` and the query commands read a saved scan and do not scan. They first
check that it has the facts that this version of Code Atlas would find: the parser id and
version of **every file** and the version of the shared code must be those of today. This
is the same for all languages. If they are not:

| Command | What it does |
|---|---|
| `atlas scan` | parses the files again whose parser has changed, or all files if the shared code has changed |
| `atlas onboard` | says so and scans again by itself |
| `atlas serve` | does not start, and shows the exact command that scans again |
| `lineage`, `graph`, `tool`, `orient`, `summarize`, `investigate` | print a warning with that command on the error output, and go on |

The build with the Python parser and the build without it find different facts in a repository
with Python files. A saved scan of one is therefore not used by the other.

### For developers: raise the version

The version is a text in the code: `parserVersion()` of a parser, and
`SavedScans.SHARED_VERSION` for the shared code. `ParserVersionsTest` fails when the code or a
parser library changes and the version does not. It compares the code with the checksums in
`atlas-cli/src/test/resources/parser-versions.tsv`, and says what to do. The test cannot know
whether a change has an effect on the facts, so each change needs a new version. The checksum
of Python is checked only in the build with `-Ptreesitter`.

The test cannot stop a person who writes a new checksum next to an old version. In a review, a
changed line in that file must have a new version too.

## What is never cached

- **Cross-reference linking**, **lineage rules** and **analysis** run fresh on
  every scan over the merged model - they are cheap, deterministic, and depend on
  the whole repository, not single files. (Lineage edges are then persisted with
  the scan snapshot, so `atlas lineage` reads them without rescanning.)
- The `FILE` entities' line statistics are cached in the parse-cache header so
  unchanged files need not even be re-read.

## Change semantics

| Event | Effect |
|---|---|
| File added | parsed, facts cached, model gains its entities |
| File changed | re-parsed; stale facts replaced in cache and model |
| File deleted | its facts are absent from the new snapshot; its cache rows are pruned |
| Nothing changed | all files reused; identical model and scan id |
| Scan fails | previous completed snapshot remains current and queryable |

## Current limitations

- The model snapshot is rebuilt in memory each scan (reuse avoids re-parsing, not
  re-merging). Fine at current scale; revisit for very large repositories.
- Only the latest completed scan's model is retained; older scans keep metadata
  (id, key, status) but not their snapshots, so cross-scan model diffing is not
  yet possible.
