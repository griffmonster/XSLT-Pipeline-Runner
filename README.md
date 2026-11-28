# XSLT Pipeline Runner

A desktop GUI for running XSLT transformations with [Saxon-HE](https://github.com/Saxonica/Saxon-HE) (Java).

## Features

- Transform a single XML file, or every `.xml` file in a folder (optionally including subfolders).
- Chain several XSLT stylesheets into a pipeline; each step's output feeds the next, in memory.
- Set stylesheet parameters per step ("Load from stylesheet" lists the declared `xsl:param`s).
- Folder runs continue past a failing file and report each success or failure in the log.
- Save and load pipelines, including input/output settings:
  - **Native XML** (round-trips everything)
  - **XProc 3.0** (`.xpl`) and **Apache Ant** `build.xml` (export, and import of files this app generates)

> **Status:** only Saxon-HE features are available. Stylesheets that need Saxon-PE/EE features
> (for example schema-aware processing) will fail with an error from Saxon.

## Requirements

| Tool | Version | Notes |
|---|---|---|
| JDK | **21 or newer** | A full JDK, not just a JRE (needed for `jpackage`). |
| Apache Maven | 3.8+ | |
| WiX Toolset | 3.x | Only for building a Windows `.msi` installer. |

If you have several Java versions installed, make sure the JDK 21 `bin` folder comes first on your `PATH`
and `JAVA_HOME` points to it. Check with `java -version` and `jpackage --version`.

## Run from source

```bash
mvn clean compile exec:exec
```

The first run downloads Saxon-HE and JavaFX, so it needs an internet connection.

## Build a runnable jar

```bash
mvn clean package
java -jar target/saxon-gui-1.0.0.jar
```

This produces one jar containing all dependencies. It works on the operating system you built it on
(JavaFX includes OS-specific native libraries) and needs Java 17+ installed to run.

## Package for distribution

`jpackage` can only build for the OS it runs on, so build each package on its own OS.
Packages include a trimmed Java runtime, so end users do not need Java.

### Portable app (no installer, no admin rights)

Windows (PowerShell):

```powershell
$env:PKG_TYPE = 'app-image'
powershell -ExecutionPolicy Bypass -File packaging\package.ps1
```

Linux / macOS:

```bash
PKG_TYPE=app-image bash packaging/package.sh
```

Output: `dist/XSLT-Pipeline-Runner-<version>-portable-<os>.zip`. Unzip anywhere and run the launcher inside.

### Installers

| OS | Command | Output |
|---|---|---|
| Windows | `powershell -ExecutionPolicy Bypass -File packaging\package.ps1` | `.msi` (needs WiX 3.x) |
| Linux | `bash packaging/package.sh` | `.deb` (needs `fakeroot`, `dpkg`) |
| macOS | `bash packaging/package.sh` | `.dmg` |

Optional settings (environment variables): `APP_NAME` (default "XSLT Pipeline Runner") and `VENDOR` (your name or organisation).
Windows builds are unsigned (SmartScreen warns on first launch) and macOS builds are unsigned (Gatekeeper warns);
code signing needs your own certificates.

### Build all platforms with GitHub Actions

`.github/workflows/installers.yml` builds installers and portable zips for Windows, Linux and macOS.
Run it from the **Actions** tab (*Run workflow*) or push a version tag:

```bash
git tag v1.0.0
git push origin v1.0.0
```

Download the results from the workflow run's **Artifacts** section and attach them to a GitHub Release.

## Pipeline file format (native)

```xml
<xslt-pipeline xmlns="https://example.com/saxon-gui/pipeline" version="1.0" name="my-pipeline">
  <input type="folder" path="data/in" recursive="true"/>
  <output path="data/out" extension=".html"/>
  <step xslt="transforms/clean.xsl"/>
  <step xslt="transforms/to-html.xsl">
    <param name="type" value="general"/>
  </step>
</xslt-pipeline>
```

Paths are relative to the pipeline file. A blank parameter value means "use the stylesheet's default".
XProc and Ant files can be run outside this app with an XProc 3.0 processor or Apache Ant (with Saxon-HE and
xmlresolver jars in `lib/`, see the comments inside the generated `build.xml`).

## Project layout

```
pom.xml
src/main/java/com/example/saxongui/
  engine/   Saxon wrapper, pipeline model, import/export (no GUI code)
  ui/       JavaFX window
packaging/  package.sh (Linux/macOS), package.ps1 (Windows)
.github/workflows/installers.yml
```

## Troubleshooting

- **`jdeps` / `jpackage` not found, or wrong Java version:** an older JDK is first on your `PATH`.
  Set `JAVA_HOME` and `PATH` to JDK 21 for the current terminal.
- **"No sources to compile":** run Maven from the folder that contains both `pom.xml` and `src`.
- **Log4j2 "could not find a logging implementation" message:** harmless warning, safe to ignore.

## Licence

This project is released under the MIT licence (see [LICENSE](LICENSE)).

It bundles third-party software under its own licences: **Saxon-HE** (Mozilla Public License 2.0, used unmodified),
**OpenJFX** and the bundled **OpenJDK** runtime (GPLv2 with Classpath Exception), and Saxon's dependencies.
See [NOTICE.txt](NOTICE.txt); a full generated list is produced by `mvn -Prelease package`
(`third-party/THIRD-PARTY.txt` in the packaged app). "Saxon" is a product of Saxonica Limited; this project
is independent and not affiliated with or endorsed by Saxonica.
