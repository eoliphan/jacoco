# JaCoCo TIA Fork User and Integration Guide

This guide explains how to build, configure, and integrate the Test Impact Analysis (TIA) capabilities on `tia/main` in `eoliphan/jacoco`.
For design rationale and domain terminology, see [GLOSSARY.md](../GLOSSARY.md), [CHANGELOG-TIA.md](../CHANGELOG-TIA.md), [docs/adr/](adr/), and [tia-architecture-and-roadmap.md](tia-architecture-and-roadmap.md).

## 1. Upstream Compatibility and Build Modes

This fork keeps upstream JaCoCo behavior intact by default (ADR `0004`):

- **Default Maven build (upstream mode)**: Compiles with `bytecode.version=1.5` (`J2SE-1.5`), runs `animal-sniffer`, and leaves stock agent options, JMX `IAgent`, and `.exec` output unchanged.
- **TIA fork build (`-Ptia-fork`)**: Requires JDK 21+ (verified on JDK 21 and JDK 25 in CI). Enables Java 21 compilation (`JavaSE-21`), fork-only `src-java21/` fast paths (such as `ProbeScannerJava21`), and companion modules `org.jacoco.tia` and `org.jacoco.tia.test`.

Install the local `-Ptia-fork` artifacts into `~/.m2/repository` on JDK 21+:

```bash
./mvnw -B -e install -Ptia-fork \
  -pl org.jacoco.tia,org.jacoco.agent,org.jacoco.agent.rt,org.jacoco.core,org.jacoco.report \
  -am -DskipTests -Djacoco.skip=true -Dmaven.javadoc.skip=true
```

## 2. Java Agent Configuration

Attach the packaged agent JAR (`org.jacoco.agent.rt-0.8.17-SNAPSHOT-all.jar`, or `jacocoagent.jar` extracted from `org.jacoco.agent`) to your test JVM (single-quote or escape `$` in shell or Groovy build scripts so `$$` is not expanded):

```text
-javaagent:/path/to/org.jacoco.agent.rt-0.8.17-SNAPSHOT-all.jar=includes=com.example.*,excludes=*$$SpringCGLIB$$*:*$$EnhancerBySpringCGLIB$$*:*$HibernateProxy$*:*$MockitoMock$*:*$Subclass*,entryprobes=true,output=none
```

### Key Agent Options

| Option | Default | Purpose |
|---|---|---|
| `entryprobes` | `false` | Set `entryprobes=true` to insert selective tail-appended method-entry probes. Captures methods that exit through implicit exceptions before reaching standard probes, while keeping standard probe IDs `0..N_std-1` aligned with stock `Analyzer`. |
| `output` | `file` | Use `output=none` when collecting evidence in-JVM via `TiaRT.getAgent()` to avoid `.exec` file I/O on exit. |
| `includes` | `*` | Restrict instrumentation to application packages. |
| `excludes` | *(empty)* | Exclude runtime-generated proxy and mock classes inside application packages (see below). |

### Excluding Runtime-Generated Proxies and Mocks

Frameworks such as Spring, Hibernate, Mockito, and MockK generate proxy or mock classes inside application packages at runtime.
Those classes have no `.class` resource on disk, so TIA class-byte resolution records `INVALID_CLASS_BYTES` and marks affected test invocations incomplete unless excluded.

Exclude these patterns in `-javaagent` `excludes` and in `JUnit5TiaAdapter.Builder.classNameFilter(...)`:

- `$$SpringCGLIB$$`
- `$$EnhancerBySpringCGLIB$$`
- `$HibernateProxy$`
- `$MockitoMock$`
- `$Subclass`

In real-world Spring Boot and Kotlin validation ([external-validation.md](benchmarks/external-validation.md)), adding these exclusions raised `COMPLETE` evidence rates from `7.5%`–`47.6%` to `100%` (`473/473` tests) with `0` unresolved classes.

## 3. In-JVM JUnit 5 Integration (`org.jacoco.tia`)

`org.jacoco.tia.junit5.JUnit5TiaAdapter` is a JUnit Platform `TestExecutionListener` that connects test lifecycle boundaries directly to the unshaded in-JVM SPI (`org.jacoco.agent.rt.TiaRT.getAgent()`) and resolves probe hits through `ProbeMappingCache`.

### Classpath Rule for the Shaded Agent

Do **not** add unshaded `org.jacoco.agent.rt-<version>.jar` to the test runtime classpath when `-javaagent:org.jacoco.agent.rt-<version>-all.jar` is active.
The shaded `-all.jar` already exposes the unshaded `org.jacoco.agent.rt.TiaRT` and `ITiaAgent` SPI on the system class loader.
Putting a second copy of `org.jacoco.agent.rt` on a child test class loader (for example in Gradle test workers) loads a duplicate `TiaRT` class and causes `IllegalStateException: JaCoCo agent not started`.

Required runtime classpath additions alongside `-javaagent:...all.jar`:
- `org.jacoco:org.jacoco.tia:0.8.17-SNAPSHOT`
- `org.jacoco:org.jacoco.core:0.8.17-SNAPSHOT`
- `org.ow2.asm:asm`, `asm-commons`, and `asm-tree` (`9.11.1`)

### Example Listener Setup with Disk-Backed Cache

Register a thin `TestExecutionListener` via `META-INF/services/org.junit.platform.launcher.TestExecutionListener`:

```java
Path cacheDir = Path.of("target/jacoco-tia-cache");
ProbeMappingCache cache = new ProbeMappingCache(cacheDir);

JUnit5TiaAdapter adapter = JUnit5TiaAdapter.builder()
    .testRunId("ci-run-1")
    .cache(cache)
    .filterPolicy(FilterPolicy.TIA_SAFE)
    .classNameFilter(vmName ->
        vmName.startsWith("com/example/")
            && !vmName.contains("$$SpringCGLIB$$")
            && !vmName.contains("$$EnhancerBySpringCGLIB$$")
            && !vmName.contains("$HibernateProxy$")
            && !vmName.contains("$MockitoMock$")
            && !vmName.contains("$Subclass"))
    .build();
```

Notes:
- Pass a shared directory to `new ProbeMappingCache(Path)` across parallel forks (`forkCount=N` or `maxParallelForks=N`) to reuse verified `.jpm` class mappings across JVMs. See [forked-jvm-disk-cache.md](benchmarks/forked-jvm-disk-cache.md).
- `FilterPolicy.TIA_SAFE` (the default) retains generated-code hits (`record`, `enum`, `@Generated`) needed for dependency attribution (ADR `0012`).
- Use `EvidenceReconciler` to combine `JvmReport` outputs from multiple forked JVMs against expected executions (ADR `0009`).

## 4. External Selector Integration (`PROTOCOL=1`)

JaCoCo TIA collects and reconciles per-test evidence; test selection belongs to an external selector across the `ExternalProcessSelectorAdapter` UTF-8 stdin/stdout boundary (ADR `0005`).

Two executable `PROTOCOL=1` selectors ship in `scripts/`:

| Script | Version Format | Capabilities |
|---|---|---|
| [scripts/tia-starter-selector.py](../scripts/tia-starter-selector.py) | `0.1.0` | Pure dynamic-evidence conservative selector. Widens symbol-only targets (compile-time constants, source-only annotations) to all invocations. |
| [scripts/tia-moderne-prethink-selector.py](../scripts/tia-moderne-prethink-selector.py) | `0.1.0+moderne-<cliVersion>` | Hybrid Moderne Prethink `TestMapping` + Moderne LST (`mod search`, `mod navigate symbols`) + JaCoCo TIA selector. Narrows compile-time constants, source-only annotations, and runtime-proxied interfaces (such as Spring Data JPA repositories), failing closed to conservative widening on any LST error or missing symbol. |

### Running the Corpus Verification Harness

With the starter selector:

```bash
./mvnw -B -e test -Ptia-fork \
  -pl org.jacoco.tia.test \
  -Dtest=ExternalSelectorCorpusVerificationTest \
  -Djacoco.skip=true \
  -Dtia.selector.name=tia-starter-selector \
  -Dtia.selector.version=0.1.0 \
  -Dtia.selector.command="$(pwd)/scripts/tia-starter-selector.py" \
  -Dtia.selector.config.policy=conservative-evidence-v1 \
  -Dtia.mutation.report.dir=target/tia-starter-selector-report
```

With the Moderne Prethink + LST hybrid selector (requires Moderne CLI and a built `.moderne/build` LST for `LST_REPO`; optionally pass `-Dtia.selector.config.prethink.testMapping=/path/to/TestMapping.csv` exported from `io.moderne.prethink.testing.coverage.FindTestCoverage`):

```bash
MOD_VER="$(mod --version | awk '/Moderne CLI/{print $3; exit}')"

./mvnw -B -e test -Ptia-fork \
  -pl org.jacoco.tia.test \
  -Dtest=ExternalSelectorCorpusVerificationTest \
  -Djacoco.skip=true \
  -Dtia.selector.name=moderne-prethink-lst \
  -Dtia.selector.version="0.1.0+moderne-${MOD_VER}" \
  -Dtia.selector.command="$(pwd)/scripts/tia-moderne-prethink-selector.py" \
  -Dtia.selector.config.moderne.repo="$LST_REPO" \
  -Dtia.selector.config.policy=prethink-lst-hybrid-v1 \
  -Dtia.mutation.report.dir=target/tia-moderne-prethink-report
```

When `-Dtia.selector.command` is unset (the default in CI), `ExternalSelectorCorpusVerificationTest` records `SKIPPED_SELECTOR_UNAVAILABLE` with `passingSelectionResult=false` and visibly skips via JUnit assumptions so missing external selectors never report a false pass.

## 5. Publishing to Maven Central

`tia/main` keeps upstream `org.jacoco` coordinates (`0.8.17-SNAPSHOT`) in tracked POMs so upstream merges stay conflict-free (ADR `0004`).
Release-time coordinate rewriting and Sonatype Central Portal publishing run only in a disposable checkout via [scripts/prepare-central-release.py](../scripts/prepare-central-release.py) and [.github/workflows/tia-release.yml](../.github/workflows/tia-release.yml).

Published coordinates use `groupId` `io.github.eoliphan.jacoco` (for example `0.8.17-tia.1`) for the full TIA-enabled suite:
- `org.jacoco.build`, `org.jacoco.core`, `org.jacoco.report`, `org.jacoco.agent` (including `runtime` classifier), `org.jacoco.ant`, `org.jacoco.cli`, `jacoco-maven-plugin`, and `org.jacoco.tia`.

### Required GitHub Repository Secrets

Configure these repository secrets in `eoliphan/jacoco` before publishing to Maven Central (and verify namespace ownership of `io.github.eoliphan` on `central.sonatype.com`):

| Secret | Purpose |
|---|---|
| `MAVEN_CENTRAL_USERNAME` | Sonatype Central Portal user token username. |
| `MAVEN_CENTRAL_PASSWORD` | Sonatype Central Portal user token password. |
| `SIGNING_KEY` | ASCII-armored (or base64-encoded) GPG private key whose public key is published on `keys.openpgp.org` or `keyserver.ubuntu.com`. |
| `SIGNING_PASSWORD` | Passphrase for `SIGNING_KEY`. |

### Triggering a Dry-Run or Release

- **Dry-run (no secrets required)**: Trigger **TIA Maven Central Release** (`workflow_dispatch`) with `version=0.8.17-tia.1` and `publish_to_central=false`. The workflow rewrites coordinates, verifies tests, signs the staged Central bundle with an ephemeral key, and uploads the staged bundle as a workflow artifact.
- **Staging or release publish**: Push an annotated tag matching `v*-tia.*` (for example `v0.8.17-tia.1`) or run `workflow_dispatch` with `publish_to_central=true`. Set `auto_publish=false` (the default on `workflow_dispatch`) to review the validated deployment in Central Portal before clicking Publish, or `auto_publish=true` (also used by tag pushes) to release automatically after Central validation passes.

## 6. Reference Documentation

- **Fork changelog**: [CHANGELOG-TIA.md](../CHANGELOG-TIA.md)
- **Domain glossary**: [GLOSSARY.md](../GLOSSARY.md)
- **Architecture and roadmap**: [tia-architecture-and-roadmap.md](tia-architecture-and-roadmap.md)
- **Architecture decision records**: [docs/adr/](adr/) (`0001` through `0014`)
- **Verification reports**: [probe-mapping-cache-verification.md](probe-mapping-cache-verification.md) and [runtime-collection-verification.md](runtime-collection-verification.md)
- **Benchmarks and real-world validation**: [docs/benchmarks/](benchmarks/) (`probe-mapping-cache.md`, `tia-spi-collection.md`, `forked-jvm-throughput.md`, `entry-probes-checkpoint.md`, `forked-jvm-disk-cache.md`, `external-validation.md`)
