# Reconstruct probe meaning during analysis

JaCoCo keeps [runtime recording and execution data compact](../../org.jacoco.doc/docroot/doc/classids.html)
by recording hit status and leaving method and line attribution to analysis.
This inherited design requires analysis to reproduce the probe layout from
the original class files. Repeating that work for each test motivates the
fork's [proposed mapping cache](../tia-architecture-and-roadmap.md).
