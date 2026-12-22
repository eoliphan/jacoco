# Retain generated-code evidence for test impact analysis

Standard coverage filters can hide dependencies on generated methods.
The `STANDARD` policy follows upstream coverage, while `TIA_SAFE` retains
evidence suppressed by `RecordsFilter`, `EnumFilter` and
`AnnotationGeneratedFilter` by default. This can increase the number of
candidate tests but lets the [external selector](0005-test-selection-boundary.md)
combine runtime observations with whatever static information is available.
