# Atlas Parser: Tree-sitter

This module adds Python to Code Atlas with the tree-sitter grammar. The module contains
native code, so the default build does not include it. The download with `with-python` in its name
includes it. The commands below build the same edition from the source.

## Build

```
mvn -Ptreesitter clean verify
```

Then scan a Python repository, or make an onboarding report:

```
java -jar atlas-cli/target/atlas.jar scan /path/to/repo
java -jar atlas-cli/target/atlas.jar onboard /path/to/repo --scan
```

Use `--scan` after a change from the default build to this build. Without it,
`atlas onboard` can use a saved scan that has no Python facts.

## Platforms

The libraries tree-sitter 0.26.6 and tree-sitter-python 0.25.0 contain native files for:

- Windows x64
- Linux x64 and ARM64 (with glibc)
- macOS x64 and ARM64

On another platform, each Python file fails with the reason. The scan continues.

## What the parser extracts

- Modules, classes, functions and methods, with line numbers
- Imports, base classes and call names
- Uses of private names without a call, such as `callback=_on_save`
- Cyclomatic complexity

`atlas onboard` uses these facts for entry points, the component ranking and the reading order.
See [ONBOARDING.md](../ONBOARDING.md#python-repositories).

## Dead-code results are experimental

Python can use a name in ways that the parser cannot see. Examples are `getattr`, templates and
plugin names in text. The evidence of each Python dead-code result has a line that starts with
"Experimental". Check each result by hand before you remove code.

## Limits

- Call links use names only. Two functions with the same name can get the same link.
- The linker connects an import to a class or a function. It does not connect an import to a module.
- The linker finds an imported function by its full name, at the root of the repository or below a
  directory named `src`. It does not find it below a source root with another name.
- The linker drops a call that has more than 8 possible targets. A private method can then appear as
  dead code when only a base class in another file calls it. Example: `_resolve_output_field` in
  Django. Such a finding has a lower confidence and the text "an unresolved call shares this name".
- The parser does not make an entity for a function inside a function.
- The parser reads `.py` files only. It does not read `.pyi` files.
- A file fails when a name or a dotted reference in it is longer than 1,000 bytes. It also fails when
  its facts need more than 32,000,000 characters. The scan continues and shows the reason.
- The parser copies the native files to `~/.code-atlas/native`. Only the current user can access
  this directory. The parser compares the files with the ones in the jar before it loads them.
  If the home directory is not usable, the parser uses a private temporary directory.

## Licenses

The file `third-party-licenses/python-parser/NOTICE.txt` lists the licenses of the native libraries.
Only the edition with Python has this file.
