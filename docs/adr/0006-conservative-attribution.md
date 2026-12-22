# Favor attribution soundness over precision

The fork will preserve uncertain evidence so the [downstream selector](0005-test-selection-boundary.md)
can widen selection when needed. An extra test costs execution time, while
omitting an affected test can hide a regression.

## Consequences

If test A schedules work that runs during test B, timing alone cannot establish
that B caused the hit or rule out A. Assigning spillover only to tests active
at the instant of the hit can therefore lose a dependency, even in a JVM
running tests sequentially.

Shared initialization has a different meaning. When a fixture serves a whole
container, its evidence applies to that container even if one invocation
triggered setup. Keep this known scope distinct from an unknown origin.
