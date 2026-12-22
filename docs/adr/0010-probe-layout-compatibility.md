# Check probe meaning before reusing execution data

The fork will require compatible probe layouts for the observations it
combines or reuses. JaCoCo's [execution data checks](../../org.jacoco.core/src/org/jacoco/core/data/ExecutionData.java)
compare class ID, name and probe count. Two instrumentation policies could
agree on all three while assigning a probe ID to different methods.

For example, appending method-entry probes can preserve the meaning of
every standard probe. That permits comparison of standard coverage over
the shared IDs, but the original layout supplies no entry observations.
Verify [coverage equivalence and TIA equivalence](../../GLOSSARY.md#comparing-results-planned-for-this-fork)
separately.
