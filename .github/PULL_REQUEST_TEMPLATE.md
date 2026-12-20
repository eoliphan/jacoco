## Summary

Closes #

<!-- Briefly explain what this PR changes and why. -->

## Thin-Diff & Compatibility Check

- [ ] Does this PR touch upstream `org.jacoco.core` or `org.jacoco.agent.rt`?
  - If **yes**: add label `area:core-diff` and verify all of the following:
    - [ ] New behavior is strictly opt-in (default JaCoCo behavior & existing tests 100% unchanged)
    - [ ] `org.jacoco.agent.rt.IAgent` public method set is untouched (`MBeanClientTest` parity preserved)
    - [ ] Java 8–10 bytecode probe strategies (`ClassFieldProbeArrayStrategy` / `InterfaceFieldProbeArrayStrategy`) remain intact for `V1_8` classpath JARs

## Verification Gates

- [ ] Unit tests pass (`org.jacoco.core.test`, `org.jacoco.agent.rt.test`, `org.jacoco.tia.test`)
- [ ] Formatting & EPL-2.0 license headers pass (`./mvnw validate spotless:check`)
- [ ] Self-coverage checked (`jacoco-aggregate` / `jacoco:check` thresholds on touched packages)
- [ ] Applicable rigor gates run:
  - [ ] Quint formal spec (`quint typecheck`, `quint test`, `quint run` / `quint verify`)
  - [ ] `jqwik` property-based / differential oracle / bytecode CFG fuzz tests
  - [ ] JVM strict verifier (`-Xverify:all`) & `FramesTest` (`-Dbytecode.version=25`)
  - [ ] OpenJDK `jcstress` (label `run-heavy-ci` for x86_64 + arm64 CI)
  - [ ] PIT mutation testing (`-Ppitest -Djacoco.skip=true`)
  - [ ] JMH microbenchmark comparison (note before/after ns/op below)
