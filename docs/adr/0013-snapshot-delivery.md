# Preserve execution data through reset and delivery

Instrumented methods can retain live probe arrays across a reset. The new
TIA collection path copies hit-bearing arrays before clearing them in place
and gives consumers independent snapshots outside the store lock. The copies
allow consumers to retain evidence without serializing it through `.exec`.

Keep the snapshot until delivery succeeds or a failure is explicitly recorded.
Report known loss as incomplete evidence and uncertain delivery as unknown
completeness for the [affected scope](0008-evidence-completeness.md).
A failed handoff cannot establish zero hits.

The runtime creates snapshots and reports collection and delivery outcomes
through a framework-independent interface. The [test harness](0009-tia-evidence-boundary.md)
reconciles those outcomes with expected attempts, including JVMs that never
report. This keeps JUnit and external selector dependencies outside the runtime.
