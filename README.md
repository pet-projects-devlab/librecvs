# LibreCVS

CVS support for IntelliJ IDEA 2026.1 and later: browse repositories, check out and update working copies,
commit with an optional tag, annotate files, inspect history, and work with branches and tags. The plugin
talks to CVS servers through Java libraries and never runs a `cvs` executable, so local repositories
(`:local:` or a bare path as CVSROOT) are rejected. It connects with `pserver`, `ext` or `ssh`: `ssh` goes through
the built-in SSH client, and `ext` through an external rsh or ssh program set in the CVS root settings, the only
external program the plugin starts.

The plugin cannot be installed next to OpenCVS or JetBrains' CVS plugin: they register the same actions.

## Installation

The plugin is published in a custom plugin repository. Add it once; after that the IDE offers updates by itself.

1. Open **Settings → Plugins**, click the gear icon next to the tabs and choose **Manage Plugin Repositories…**.
2. Click **+**, enter `https://raw.githubusercontent.com/pet-projects-devlab/librecvs/main/updatePlugins.xml`
   and click **OK**.
3. On the **Marketplace** tab find **LibreCVS**, click **Install** and restart the IDE.

The former address `https://devlab.by/plugins/updatePlugins.xml` keeps working; there is no need to replace it.

To install without the repository, download [LibreCVS-1.1.9.zip](https://github.com/pet-projects-devlab/librecvs/releases/download/v1.1.9/LibreCVS-1.1.9.zip)
and choose **Install Plugin from Disk…** in the same gear menu.

## User guide

- [English (PDF)](https://github.com/pet-projects-devlab/librecvs/releases/latest/download/LibreCVS-guide-en.pdf)
- [Russian (PDF)](https://github.com/pet-projects-devlab/librecvs/releases/latest/download/LibreCVS-guide-ru.pdf)

The same two PDFs are in the repository: [docs/LibreCVS-guide-en.pdf](docs/LibreCVS-guide-en.pdf) and
[docs/LibreCVS-guide-ru.pdf](docs/LibreCVS-guide-ru.pdf). They start with the main features, then cover the
differences from other CVS clients, installation, settings and the use of the non-standard functions.

## Where the code comes from

Almost all of the code is [OpenCVS](https://github.com/jieyuexing/intellij-cvs-plugin) release `262.0.8`, a
maintained fork of JetBrains' CVS plugin, kept as a squashed git subtree under `upstream/opencvs/`:

| Part | Origin | License |
|---|---|---|
| `cvs-core`, `cvs-plugin` | OpenCVS / JetBrains CVS plugin | Apache License 2.0 (`upstream/opencvs/LICENSE`) |
| `javacvs-src`, `smartcvs-src` | NetBeans JavaCVS client library, modified | Sun Public License 1.0 (`upstream/opencvs/javacvs-src/sun-public-license.txt`) |
| `lib/trilead-ssh2-build213.jar` | Trilead SSH-2 for Java | BSD-style (`upstream/opencvs/trilead-ssh2-build213/LICENSE.txt`) |

`NOTICE` names them; the build packages `NOTICE` and the three licenses into the plugin jar under `META-INF/`.

This repository adds:

- `build.gradle.kts`: compiles the upstream sources (upstream's own Gradle build is not used) and gives
  upstream's `plugin.xml` this plugin's identity at build time (ID `librecvs`, name "LibreCVS",
  vendor "Pet Projects DevLab", since-build 261, no until-build). The upstream descriptor itself is not edited.
  The version is declared only here; `buildPlugin` also writes `build/distributions/updatePlugins.xml` for the
  plugin repository and logs the ZIP's SHA-256.
- `updatePlugins.xml`: the plugin repository file that the IDE reads from GitHub, a committed copy of the generated one.
  After a change of the version, the description or the change notes run `./gradlew updateRepositoryFile` and commit it;
  `PackagingTest` fails on a stale copy.
- `CHANGE-NOTES.html`: the change notes ("What's New" in the IDE and in `updatePlugins.xml`), one `<h2>` section
  per version, newest first; a release adds its section at the top.
- `src/test/kotlin`: tests of root detection, registration, connections and packaging.

## Upstream edits

Upstream files are changed only where this plugin needs different behavior. Each edit is a commit whose message
starts with `upstream-patch:` (some earlier edits were committed under `feat`/`fix` subjects), and each edited place
is marked with a `LibreCVS upstream-patch` comment (GUI Designer `.form` files excepted). `UpstreamEditsRecordTest`
fails when an edited file is unmarked.

List the edited files with

```
git diff --name-only $(git log -1 --format=%H --grep="^Squashed 'upstream/opencvs/'") HEAD:upstream/opencvs
```

It compares `upstream/opencvs` with the content of the last OpenCVS import, so it works in the development and the
public repository and after a later `git subtree pull`.

## Updating OpenCVS

1. On a branch, with a clean working tree, pull the new release tag:

   ```
   git subtree pull --prefix=upstream/opencvs https://github.com/jieyuexing/intellij-cvs-plugin.git <tag> --squash
   ```

2. Conflicts can only occur in the edited files (the command under "Upstream edits" lists them). Resolve them so
   that each edit still does what its comment and commit say; drop an edit if upstream now does the same.
3. Check upstream's `build.gradle.kts` for new source dirs, bundled modules or libraries and mirror them in
   `build.gradle.kts`.
4. Run `./gradlew clean build verifyPlugin` and a `./gradlew runIde` smoke check, then update the version in
   `NOTICE` and this README.

## Building

Build from Git Bash with `./gradlew buildPlugin`; the ZIP lands in `build/distributions/`. Tests:
`./gradlew test`; compatibility: `./gradlew verifyPlugin`; worktrees can run it at the same
time (each has its own verifier home, `build/plugin-verifier`). The optional JetBrains Runtime property is described
in `build.gradle.kts`.
