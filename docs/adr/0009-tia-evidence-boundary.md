# Reconcile runtime observations with the test harness

The fork will preserve standard JaCoCo `.exec` compatibility. Class-level hits
alone cannot identify [individual attempts](0007-retain-attempt-evidence.md)
or establish [collection completeness](0008-evidence-completeness.md).
TIA evidence must also carry identity, provenance, attribution and completeness.

The external test harness tracks expected executions and lifecycle events.
JaCoCo TIA supplies observations and attribution. Assessing completeness
requires reconciling both accounts, since a JVM can exit before producing
any data. The [downstream selector](0005-test-selection-boundary.md) decides
which tests to rerun.

The storage and transport format remains open.
