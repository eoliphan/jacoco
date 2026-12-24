// Rejected-design counterexample model: dirty marking at array access ($jacocoInit).
//
// Purpose (issue #25, parent #4):
//   Demonstrates why marking a class "dirty" only when $jacocoInit() /
//   getExecutionData() is called is UNSOUND when an active method frame holds a
//   cached boolean[] reference across a Reset boundary.
//
// In this rejected variant:
//   - dirtyClasses is set only at array access (writerLookup / $jacocoInit).
//   - collectHitsAndReset scans and clears ONLY classes in dirtyClasses, then
//     clears dirtyClasses.
//   - An active frame that already cached boolean[] before Reset writes a new
//     probe hit after Reset without re-calling $jacocoInit().
//   - At the next quiescent collection, dirtyClasses does not contain that class,
//     so the collector skips it and reports empty Complete evidence while leaving
//     a stale probe hit in liveProbes.
//
// Both quiescentCollectionLossless and quiescentReclamation are VIOLATED.
module tia_runtime_dirty_init {

  type ClassId = int
  type ProbeId = int
  type SnapshotId = int

  pure val CLASSES: Set[ClassId] = Set(1)
  pure val PROBES: Set[ProbeId] = Set(1, 2)

  type ProbeHit = {
    cls: ClassId,
    probe: ProbeId,
  }

  type WriterPhase =
    | WIdle
    | WActive

  type Snapshot = {
    id: SnapshotId,
    hits: Set[ProbeHit],
    wasQuiescent: bool,
    visibleAtStart: Set[ProbeHit],
    executedAtStart: Set[ProbeHit],
  }

  var loadedClasses: Set[ClassId]
  var dirtyClasses: Set[ClassId]
  var liveProbes: Set[ProbeHit]

  var writerPhase: WriterPhase
  var cachedClasses: Set[ClassId]
  var cachedBeforeReset: Set[ClassId]
  var writeBuffer: Set[ProbeHit]

  var nextSnapshotId: SnapshotId
  var snapshots: SnapshotId -> Snapshot

  var cleanInterval: bool
  var executedInInterval: Set[ProbeHit]
  var justCompletedQuiescentReset: bool

  pure def isQuiescentState(phase: WriterPhase, buf: Set[ProbeHit]): bool =
    phase == WIdle and buf == Set()

  action init: bool = all {
    loadedClasses' = Set(),
    dirtyClasses' = Set(),
    liveProbes' = Set(),
    writerPhase' = WIdle,
    cachedClasses' = Set(),
    cachedBeforeReset' = Set(),
    writeBuffer' = Set(),
    nextSnapshotId' = 1,
    snapshots' = Map(),
    cleanInterval' = true,
    executedInInterval' = Set(),
    justCompletedQuiescentReset' = false,
  }

  // $jacocoInit() / array access: marks cls dirty and caches boolean[] in active frame.
  action writerAccessArray(cls: ClassId): bool = all {
    CLASSES.contains(cls),
    writerPhase == WIdle,
    loadedClasses' = loadedClasses.union(Set(cls)),
    dirtyClasses' = dirtyClasses.union(Set(cls)),
    writerPhase' = WActive,
    cachedClasses' = Set(cls),
    cachedBeforeReset' = Set(),
    liveProbes' = liveProbes,
    writeBuffer' = writeBuffer,
    nextSnapshotId' = nextSnapshotId,
    snapshots' = snapshots,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
  }

  // Active frame writes probes[p] = true on its cached array without re-calling
  // $jacocoInit(), so dirtyClasses is NOT updated.
  action writerBufferProbeWrite(cls: ClassId, p: ProbeId): bool = {
    val hit: ProbeHit = { cls: cls, probe: p }
    all {
      PROBES.contains(p),
      writerPhase == WActive,
      cachedClasses.contains(cls),
      not(writeBuffer.contains(hit)),
      writeBuffer' = writeBuffer.union(Set(hit)),
      executedInInterval' = executedInInterval.union(Set(hit)),
      justCompletedQuiescentReset' = false,
      loadedClasses' = loadedClasses,
      dirtyClasses' = dirtyClasses,
      liveProbes' = liveProbes,
      writerPhase' = writerPhase,
      cachedClasses' = cachedClasses,
      cachedBeforeReset' = cachedBeforeReset,
      nextSnapshotId' = nextSnapshotId,
      snapshots' = snapshots,
      cleanInterval' = cleanInterval,
    }
  }

  action writerFlushProbeWrite(hit: ProbeHit): bool = all {
    writeBuffer.contains(hit),
    writeBuffer' = writeBuffer.exclude(Set(hit)),
    liveProbes' = liveProbes.union(Set(hit)),
    justCompletedQuiescentReset' = false,
    loadedClasses' = loadedClasses,
    dirtyClasses' = dirtyClasses,
    writerPhase' = writerPhase,
    cachedClasses' = cachedClasses,
    cachedBeforeReset' = cachedBeforeReset,
    nextSnapshotId' = nextSnapshotId,
    snapshots' = snapshots,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
  }

  action writerExitFrame: bool = all {
    writerPhase == WActive,
    writerPhase' = WIdle,
    cachedClasses' = Set(),
    cachedBeforeReset' = Set(),
    loadedClasses' = loadedClasses,
    dirtyClasses' = dirtyClasses,
    liveProbes' = liveProbes,
    writeBuffer' = writeBuffer,
    nextSnapshotId' = nextSnapshotId,
    snapshots' = snapshots,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
  }

  // Rejected collector: only scans and clears classes currently in dirtyClasses.
  action collectDirtyAndReset: bool = {
    val quiescent = isQuiescentState(writerPhase, writeBuffer)
    val scannedHits = liveProbes.filter(h => dirtyClasses.contains(h.cls))
    val remainingHits = liveProbes.filter(h => not(dirtyClasses.contains(h.cls)))
    val snap: Snapshot = {
      id: nextSnapshotId,
      hits: scannedHits,
      wasQuiescent: quiescent,
      visibleAtStart: liveProbes,
      executedAtStart: executedInInterval,
    }
    all {
      loadedClasses.size() > 0,
      liveProbes' = remainingHits,
      dirtyClasses' = Set(),
      cachedBeforeReset' = if (writerPhase == WActive) cachedClasses else Set(),
      nextSnapshotId' = nextSnapshotId + 1,
      snapshots' = snapshots.put(snap.id, snap),
      cleanInterval' = quiescent,
      executedInInterval' = Set(),
      justCompletedQuiescentReset' = quiescent,
      loadedClasses' = loadedClasses,
      writerPhase' = writerPhase,
      cachedClasses' = cachedClasses,
      writeBuffer' = writeBuffer,
    }
  }

  action step: bool = any {
    {
      nondet cls = CLASSES.oneOf()
      writerAccessArray(cls)
    },
    {
      nondet cls = CLASSES.oneOf()
      nondet p = PROBES.oneOf()
      writerBufferProbeWrite(cls, p)
    },
    {
      all {
        writeBuffer.size() > 0,
        {
          nondet hit = writeBuffer.oneOf()
          writerFlushProbeWrite(hit)
        },
      }
    },
    writerExitFrame,
    collectDirtyAndReset,
  }

  // Safety properties that this rejected design VIOLATES:
  val quiescentCollectionLossless: bool =
    snapshots.keys().forall(id => {
      val snap = snapshots.get(id)
      snap.wasQuiescent implies (snap.hits == snap.visibleAtStart)
    })

  val quiescentReclamation: bool =
    justCompletedQuiescentReset implies (liveProbes == Set() and writeBuffer == Set())

  // Deterministic counterexample test confirming the rejected design fails both
  // quiescentCollectionLossless and quiescentReclamation.
  run dirtyInitCachedFrameCounterexampleTest =
    init
      // 1. Active frame calls $jacocoInit() for class 1 (marks dirty) and writes probe 1.
      .then(writerAccessArray(1))
      .then(writerBufferProbeWrite(1, 1))
      .then(writerFlushProbeWrite({ cls: 1, probe: 1 }))
      // 2. Collection + Reset clears dirtyClasses while the active frame still holds cached array.
      .then(collectDirtyAndReset)
      .expect(dirtyClasses == Set() and cachedBeforeReset == Set(1))
      // 3. Same active frame writes probe 2 across Reset (dirtyClasses stays empty), flushes, and exits.
      .then(writerBufferProbeWrite(1, 2))
      .then(writerFlushProbeWrite({ cls: 1, probe: 2 }))
      .then(writerExitFrame)
      // 4. Quiescent collection skips class 1 because dirtyClasses is empty: loses hit and leaves stale bit.
      .then(collectDirtyAndReset)
      .expect(and {
        not(quiescentCollectionLossless),
        not(quiescentReclamation),
        snapshots.get(2).wasQuiescent,
        snapshots.get(2).hits == Set(),
        snapshots.get(2).visibleAtStart == Set({ cls: 1, probe: 2 }),
        liveProbes == Set({ cls: 1, probe: 2 }),
      })
}
