# Atlas Parser: Tree-sitter

This module is a spike. It adds Python to Code Atlas with the tree-sitter grammar.
The module contains native code, so the default build does not include it.

## Build

```
mvn -Ptreesitter clean verify
```

## What the parser extracts

- Modules, classes, functions and methods, with line numbers
- Imports, base classes and call names
- Cyclomatic complexity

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
- `atlas onboard` supports Java and Ada only. It reports `FAILED` for a Python repository.
- The parser copies the native files to `~/.code-atlas/native`. Only the current user can access
  this directory. The parser compares the files with the ones in the jar before it loads them.
  If the home directory is not usable, the parser uses a private temporary directory.

## Before a release

- Add the MIT notices for tree-sitter, tree-sitter-python and tree-sitter-ng to `THIRD_PARTY_NOTICES.txt`.
- Run the full Maven build with this profile on Windows, macOS and Linux.
