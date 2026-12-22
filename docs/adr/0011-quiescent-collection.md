# Guarantee lossless collection at a quiescent boundary

A probe writer can update a cached array between the collector's read and
reset, even while the collector holds the store lock. We guarantee lossless
collection when writers have stopped, their writes are visible, and they stay
stopped through reset. If writes can race with collection, preserve observed
hits and report [uncertainty](0008-evidence-completeness.md) for the affected
scope.
