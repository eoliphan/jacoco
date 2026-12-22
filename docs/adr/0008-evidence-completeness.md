# Make completeness and uncertainty explicit

JaCoCo's [execution data writer](../../org.jacoco.core/src/org/jacoco/core/data/ExecutionDataWriter.java)
omits classes with no hits. An absent record alone cannot distinguish a
successful collection with zero hits from a collection failure. The fork
will report whether collection was complete, incomplete or of unknown
completeness for the declared scope.

Only complete collection supports a conclusion that no hits occurred within
that scope. Even then, a [probe can miss an execution](0001-sparse-probes.md).

For missing evidence or unresolved attribution, report the narrowest scope
known to include every potentially affected invocation. If no narrower bound
is justified, use the entire run. This lets the [selector](0005-test-selection-boundary.md)
widen its decision without automatically rerunning unrelated tests.
