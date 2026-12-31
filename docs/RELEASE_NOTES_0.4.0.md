# Code Atlas 0.4.0

Code Atlas reads a repository on your computer and shows what is in it, how the parts connect and
where to start to read. Version 0.4.0 can read Python, corrects many wrong results for Ada, and
has a new explorer.

**If you used Code Atlas for Ada, scan your repositories again. The Ada results changed a lot,
because the old results were often wrong.** See [What changed in the numbers](#what-changed-in-the-numbers).

**Delete the saved scans of older versions, and then scan again.** Older versions could keep a
password from an XML configuration file in a saved scan. See [How to upgrade](#how-to-upgrade).

## Which download do I need?

| Download | Reads | Native code | For |
|---|---|---|---|
| `code-atlas-0.4.0-with-python` | Java, Ada and Python | yes, for the Python parser | most users |
| `code-atlas-0.4.0` | Java and Ada | no | computers where native code is not permitted |

Both also read SQL files, build files and configuration files. Use the `.zip` file on Windows and
the `.tar.gz` file on Linux and macOS. The three old Linux downloads were the same program, so there
is now only one.

You need Java 21 or newer. The download does not contain Java.

## What is new

- **Python.** Code Atlas finds modules, classes, functions, imports and calls in Python files. The
  onboarding report has the entry points and a reading order for Python projects.
- **A new explorer.** The first page, "Start here", shows a reading path. Each file has its own page
  that shows what it uses and what uses it. A map shows which part of the source code uses which
  other part.
- **What can break.** The page of a class or a function lists the places that Code Atlas can prove
  use it. Possible uses are in a separate list, because they can be wrong.
- **A better reading order.** It starts with the files that tests and examples use most, because
  users of the project meet these files first. Build files come first. Tests, examples and benchmarks come
  after the source.
- **Clear scan results.** A scan says which files it did not read, and why. One bad file does not
  stop a scan.
- **Start scripts that find Java.** `atlas.ps1` and `atlas.sh` look in `JAVA_HOME` first, and then on
  `PATH`. If they find only an older Java, they say what to install.
- **Safer scans.** A scan does not follow links out of the repository. Text from a repository cannot
  send commands to your terminal. Reports, graphs and the index are never written into the
  repository, also when a link leads there.
- **Hardened mode for all commands.** Set `ATLAS_HARDENED` to `1`, or use the option `--hardened`.
  One of the two is enough. The start scripts obey it too.
- **Fewer wrong results from configuration files.** A value with a key that sounds secret, such as
  `password`, is not stored. The user and password in an address are also not stored. An XML file
  with an error gives no facts, and the scan is `PARTIAL`.

## Fixed in the start scripts

- `start` and `explore` failed when the path of Code Atlas or of the repository had a space.
- `--hardened` was in the documents, but the start scripts did not accept it.
- `./atlas.sh` did not have the right to run on Linux and macOS.

## What changed in the numbers

Some numbers in your reports are different from those of 0.3.1, also when your code is the same.

### Ada: large changes

The old Ada results were often wrong. We worked out the start, the end, the parent and the complexity
of 30 subprograms in two public Ada projects by hand. For the complexity, we counted each `when` of
a `case`, as Code Atlas does. Many other tools do not count the first one. The old parser had 4 of the 30 right. The new
parser has all 30 right. This is a small sample, and it does not prove that every result is right.

These are the results for the same source code with both versions:

| Project | Number | 0.3.1 | 0.4.0 |
|---|---|---|---|
| gnatcoll-core | Subprograms | 3,227 | 2,787 |
| gnatcoll-core | Complex subprograms | 58 | 162 |
| gnatcoll-core | Dead-code candidates | 335 | 236 |
| gnatcoll-core | Linked references | 3,627 | 7,595 |
| zip-ada, Linux line ends | Subprograms | 1,040 | 1,047 |
| zip-ada, Linux line ends | Complex subprograms | 58 | 87 |
| zip-ada, Linux line ends | Dead-code candidates | 251 | 265 |
| zip-ada, Linux line ends | Linked references | 1,886 | 3,580 |
| zip-ada, Windows line ends | Complex subprograms | 0 | 87 |
| zip-ada, Windows line ends | Linked references | 22 | 3,580 |

We used gnatcoll-core at commit `44490de` and zip-ada at commit `1be7f4d`.

The reasons are:

- **Where a unit ends.** The old parser looked at one line at a time. An instance with `new` on the
  next line, or an expression function, opened a body that never ended. Everything after it then had
  the wrong parent and the wrong complexity.
- **Windows line ends.** The old parser did not see the subprogram bodies in many of these files. It
  lost their calls and their complexity.
- **Links between packages.** The old version never linked a `with` clause to a package of the
  project. Sometimes it linked to a type with the same last name. Names now follow the rules of Ada.

Do not compare an old Ada report with a new one to see if your code became better or worse.

### Java: small changes

- **Fewer dead-code candidates.** Fields are no longer in the list, because Code Atlas does not record
  where a field is read. In the project spring-petclinic, the number went from 54 to 18. The numbers of
  subprograms and of complex subprograms are the same there. We did not compare other Java projects
  with 0.3.1 for these notes.
- **The complexity of some methods is lower.** The `default` of a `switch` no longer counts, and
  neither do the methods of a class inside the method.
- **More uses are recorded**, for example a call in the first value of a field.
- Only a method that Java can start counts as a main method.
- The link rate of an onboarding report from a saved scan can be lower. The old number counted some
  references more than once.
- The reading order and the central components are different, because tests and examples no longer
  come first.

### All languages

- Source folders with a name such as `target` or `bin` below a folder `src` are now scanned, so there
  can be more files.
- More scans have the status `PARTIAL`, because Code Atlas now reports the files that it did not read.
- A low link rate alone no longer gives a poor scan health.

## How to upgrade

1. Install Java 21 or newer, if you do not have it.
2. Unpack the new download into a new, empty folder. Do not unpack it over the old version.
3. Scan each repository again: `.\atlas.ps1 scan C:\path\to\repo` or `./atlas.sh scan /path/to/repo`.
4. When the new version works, you can delete the old folder. It can contain your old reports in
   `atlas-report` and `atlas-onboarding-report`, so keep these first if you need them.

**Delete the old saved scans before you scan again.** They are in the folder `.code-atlas/index` in
your home folder, and at each place that you gave with `--index`. An old saved scan can contain a
password from an XML configuration file, and a new scan may not remove all traces of it from the
old file. If you gave an old saved scan or an old report to another person, check if you must change
a password.

Windows (PowerShell):

```powershell
Remove-Item -Recurse "$HOME\.code-atlas\index"
```

Linux and macOS:

```bash
rm -r ~/.code-atlas/index
```

If you do not delete a saved scan, Code Atlas sees that an older version made it. `scan` and
`onboard` read the files again, the explorer shows the command that you must run, and the other
commands print a warning.

If you have scripts of your own:

- The file is now `atlas.jar` in the main folder. The second copy in `atlas-cli/target` is gone.
- The names of the downloads changed. The old names ended with `-windows10`, `-rhel-linux`,
  `-ubuntu-linux` and `-debian-linux`.
- `release-manifest.json` has schema version 2. It has a new list, `editions`.
- The start scripts now end with an exit code that is not 0 when a command fails.
- A folder inside the repository is refused for `--out`, `--output` and `--index`. If you run `scan`
  in the repository without `--out`, the reports go to `~/.code-atlas/reports/`.
- `onboard` does not use a saved scan of another repository. Add `--scan` to replace it.

## Known limits

- **Dead code is a list of candidates, not a proof.** Check each result before you delete code. Code
  Atlas cannot see reflection, dependency injection and calls from outside the repository.
- **Python dead-code results are experimental.** Many calls in Python stay without a link, because
  the code does not name the type of an object. There is no data lineage for Python.
- **The Python parser** has native files for Windows x64, Linux x64 and ARM64 (with glibc), and macOS
  x64 and ARM64. On other computers each Python file fails with a reason, and the scan goes on.
- **Ada:** Code Atlas does not have a full grammar. Calls without a package name are matched by name
  and can be wrong. It has no data lineage for Ada database bindings.
- **Java:** Code Atlas does not know the types of all objects. Methods with the same name can get a
  wrong link or no link.
- Other languages, such as C and C++, are counted but not analyzed.
- Large repositories can need more memory than Java uses by default.

The full list is in [KNOWN_LIMITATIONS.md](../KNOWN_LIMITATIONS.md).

## Check your download

Each download has a file with the same name and the ending `.sha256`. Each edition also has its own
list of components (SBOM), which ends with `.cdx.json`. [RELEASE.md](RELEASE.md#verify-a-download)
shows how to check a download.
