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
- The linker connects an import to a class. It does not connect an import to a module or a function.
- The parser does not make an entity for a function inside a function.
- The parser reads `.py` files only. It does not read `.pyi` files.
- `atlas onboard` supports Java and Ada only. It reports `FAILED` for a Python repository.
- At startup, the library copies its native files to the temporary directory. To prevent this,
  set the `tree-sitter-lib` system property to a directory that contains the files.

## Before a release

- Add the MIT notices for tree-sitter, tree-sitter-python and tree-sitter-ng to `THIRD_PARTY_NOTICES.txt`.
- Run the full Maven build with this profile on Windows, macOS and Linux.
