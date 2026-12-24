// Executable formal specification for JaCoCo TIA runtime fused collection,
// Reset, weak-memory buffered probe writes, lock ordering, and snapshot delivery.
//
// Scope (issue #25, parent #4):
//   - Probe writes with cached boolean[] references held across Reset
//   - Weak-memory write buffer (BASTORE buffered before flushing to shared memory)
//   - Fused single-pass collectHitsAndReset (copy hit-bearing arrays, clear in place,
//     skip unhit classes, release store lock before consumer delivery)
//   - Standalone reset() and class lookup getExecutionData()
//   - Independent ExecutionDataSnapshot retention and explicit delivery outcomes
//     (Complete, Incomplete, Unknown)
//
// ADRs: ADR-0008 (evidence completeness), ADR-0011 (quiescent collection),
//       ADR-0013 (snapshot delivery).
module tia_runtime {

  // =========================================================================
  // Domains & Types
  // =========================================================================

  type ClassId = int
  type ProbeId = int
  type WriterId = int
  type SnapshotId = int

  pure val CLASSES: Set[ClassId] = Set(1, 2)
  pure val PROBES: Set[ProbeId] = Set(1, 2)
  pure val WRITERS: Set[WriterId] = Set(1, 2)
  pure val SESSIONS: Set[int] = Set(1, 2)
  pure val MAX_SNAPSHOTS: int = 2

  type ProbeHit = {
    cls: ClassId,
    probe: ProbeId,
  }

  // ADR-0008 / ADR-0013 completeness classification
  type Completeness =
    | Complete
    | Incomplete
    | Unknown

  type DeliveryOutcome =
    | NoDelivery
    | DeliveredOk
    | FailedKnownLoss
    | FailedUncertain

  // Actors participating in lock acquisition
  type ActorId =
    | WriterActor(WriterId)
    | CollectorActor
    | ResetterActor
    | ConsumerActor

  type LockHolder =
    | NoHolder
    | SomeHolder(ActorId)

  type WriterPhase =
    | WIdle           // Stopped: not executing an instrumented frame
    | WWaitingLookup  // Waiting for StoreLock in getExecutionData(cls)
    | WActive         // Executing inside a method frame with cached array refs

  type WriterState = {
    phase: WriterPhase,
    pendingLookupClass: ClassId,      // Valid when phase == WWaitingLookup
    cachedClasses: Set[ClassId],      // Classes whose live boolean[] ref is cached in frame
    cachedBeforeReset: Set[ClassId],  // Cached classes held across at least one Reset
    writeBuffer: Set[ProbeHit],       // Buffered BASTORE writes not yet flushed to shared memory
  }

  type CollectorPhase =
    | CIdle
    | CWaitingStore
    | CScanning
    | CClearing

  type CollectorState = {
    phase: CollectorPhase,
    remainingClasses: Set[ClassId],
    clearingClass: ClassId,
    capturedHits: Set[ProbeHit],
    wasQuiescent: bool,
    fromCleanInterval: bool,
    visibleAtStart: Set[ProbeHit],
    executedAtStart: Set[ProbeHit],
  }

  type ResetterPhase =
    | RIdle
    | RWaitingStore
    | RResetting

  type ResetterState = {
    phase: ResetterPhase,
    wasQuiescent: bool,
  }

  type ConsumerPhase =
    | ConsIdle
    | ConsBusy          // Holding ConsumerLock, delivering activeSnap
    | ConsWaitingStore  // Holding ConsumerLock, waiting for StoreLock in callback lookup

  type Snapshot = {
    id: SnapshotId,
    sessionId: int,
    hits: Set[ProbeHit],
    wasQuiescent: bool,
    losslessOk: bool,
  }

  type ConsumerState = {
    phase: ConsumerPhase,
    activeSnap: Snapshot,
    lookupClass: ClassId,
  }

  type DeliveryRecord = {
    id: SnapshotId,
    sessionId: int,
    hits: Set[ProbeHit],
    completeness: Completeness,
    outcome: DeliveryOutcome,
    wasQuiescent: bool,
  }

  // =========================================================================
  // State Variables
  // =========================================================================

  var loadedClasses: Set[ClassId]
  var liveProbes: Set[ProbeHit]
  var sessionId: int

  var storeLockHolder: LockHolder
  var consumerLockHolder: LockHolder

  var writers: WriterId -> WriterState
  var collector: CollectorState
  var resetter: ResetterState
  var consumer: ConsumerState

  var nextSnapshotId: SnapshotId
  var pendingSnapshots: Set[Snapshot]
  var createdIds: Set[SnapshotId]
  var resolvedIds: Set[SnapshotId]
  var immutableSnapshotHits: SnapshotId -> Set[ProbeHit]
  var lastDelivery: DeliveryRecord
  var allSnapshotsLossless: bool

  // Ground-truth interval tracking (independent of collector reads)
  var cleanInterval: bool
  var executedInInterval: Set[ProbeHit]
  var justCompletedQuiescentReset: bool

  // Non-vacuity reachability witnesses
  var seenCachedWriteAcrossReset: bool
  var seenRacingFlushDuringCollect: bool
  var seenLookupDuringDelivery: bool
  var seenResetDuringDelivery: bool
  var seenUnhitClassSkipped: bool

  // =========================================================================
  // Pure Helpers
  // =========================================================================

  pure val ALL_ACTORS: Set[ActorId] =
    WRITERS.map(w => WriterActor(w)).union(Set(CollectorActor, ResetterActor, ConsumerActor))

  pure val EMPTY_SNAPSHOT: Snapshot = {
    id: 0,
    sessionId: 0,
    hits: Set(),
    wasQuiescent: false,
    losslessOk: true,
  }

  pure val EMPTY_DELIVERY: DeliveryRecord = {
    id: 0,
    sessionId: 0,
    hits: Set(),
    completeness: Complete,
    outcome: NoDelivery,
    wasQuiescent: true,
  }

  pure def emptyWriterState: WriterState = {
    phase: WIdle,
    pendingLookupClass: 0,
    cachedClasses: Set(),
    cachedBeforeReset: Set(),
    writeBuffer: Set(),
  }

  pure def emptyCollectorState: CollectorState = {
    phase: CIdle,
    remainingClasses: Set(),
    clearingClass: 0,
    capturedHits: Set(),
    wasQuiescent: false,
    fromCleanInterval: false,
    visibleAtStart: Set(),
    executedAtStart: Set(),
  }

  pure def emptyResetterState: ResetterState = {
    phase: RIdle,
    wasQuiescent: false,
  }

  pure def emptyConsumerState: ConsumerState = {
    phase: ConsIdle,
    activeSnap: EMPTY_SNAPSHOT,
    lookupClass: 0,
  }

  pure def allBuffersEmpty(ws: WriterId -> WriterState): bool =
    WRITERS.forall(w => ws.get(w).writeBuffer == Set())

  pure def allWritersStopped(ws: WriterId -> WriterState): bool =
    WRITERS.forall(w => ws.get(w).phase == WIdle)

  pure def isQuiescent(ws: WriterId -> WriterState): bool =
    allWritersStopped(ws) and allBuffersEmpty(ws)

  pure def markCachedBeforeReset(ws: WriterId -> WriterState, cls: ClassId): WriterId -> WriterState =
    WRITERS.mapBy(w => {
      val st = ws.get(w)
      if (st.phase == WActive and st.cachedClasses.contains(cls)) {
        { ...st, cachedBeforeReset: st.cachedBeforeReset.union(Set(cls)) }
      } else {
        st
      }
    })

  pure def markAllCachedBeforeReset(ws: WriterId -> WriterState): WriterId -> WriterState =
    WRITERS.mapBy(w => {
      val st = ws.get(w)
      if (st.phase == WActive) {
        { ...st, cachedBeforeReset: st.cachedBeforeReset.union(st.cachedClasses) }
      } else {
        st
      }
    })

  pure def invalidateActiveQuiescence(c: CollectorState): CollectorState =
    if (c.phase == CScanning or c.phase == CClearing) {
      { ...c, wasQuiescent: false }
    } else {
      c
    }

  pure def invalidateResetQuiescence(r: ResetterState): ResetterState =
    if (r.phase == RResetting) {
      { ...r, wasQuiescent: false }
    } else {
      r
    }

  pure def waitsForStoreLock(
    a: ActorId,
    ws: WriterId -> WriterState,
    c: CollectorState,
    r: ResetterState,
    cons: ConsumerState
  ): bool =
    match a {
      | WriterActor(w) => ws.get(w).phase == WWaitingLookup
      | CollectorActor => c.phase == CWaitingStore
      | ResetterActor => r.phase == RWaitingStore
      | ConsumerActor => cons.phase == ConsWaitingStore
    }

  pure def waitsForConsumerLock(a: ActorId): bool = false

  pure def waitsForActor(
    a: ActorId,
    b: ActorId,
    ws: WriterId -> WriterState,
    c: CollectorState,
    r: ResetterState,
    cons: ConsumerState,
    sHolder: LockHolder,
    cHolder: LockHolder
  ): bool =
    (waitsForStoreLock(a, ws, c, r, cons) and sHolder == SomeHolder(b))
    or (waitsForConsumerLock(a) and cHolder == SomeHolder(b))

  // =========================================================================
  // Initialization
  // =========================================================================

  action init: bool = all {
    loadedClasses' = Set(),
    liveProbes' = Set(),
    sessionId' = 1,
    storeLockHolder' = NoHolder,
    consumerLockHolder' = NoHolder,
    writers' = WRITERS.mapBy(_ => emptyWriterState),
    collector' = emptyCollectorState,
    resetter' = emptyResetterState,
    consumer' = emptyConsumerState,
    nextSnapshotId' = 1,
    pendingSnapshots' = Set(),
    createdIds' = Set(),
    resolvedIds' = Set(),
    immutableSnapshotHits' = Map(),
    lastDelivery' = EMPTY_DELIVERY,
    allSnapshotsLossless' = true,
    cleanInterval' = true,
    executedInInterval' = Set(),
    justCompletedQuiescentReset' = false,
    seenCachedWriteAcrossReset' = false,
    seenRacingFlushDuringCollect' = false,
    seenLookupDuringDelivery' = false,
    seenResetDuringDelivery' = false,
    seenUnhitClassSkipped' = false,
  }

  // =========================================================================
  // Session ID Update (volatile visibility, lock-free)
  // =========================================================================

  action setSessionId(newSid: int): bool = all {
    SESSIONS.contains(newSid),
    newSid > sessionId,
    sessionId' = newSid,
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    collector' = collector,
    resetter' = resetter,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  // =========================================================================
  // Writer Actions: Lookup (getExecutionData), Frame Caching, Buffered Writes
  // =========================================================================

  // Writer initiates getExecutionData(cls) and waits for StoreLock.
  action writerRequestLookup(w: WriterId, cls: ClassId): bool = {
    val st = writers.get(w)
    all {
      WRITERS.contains(w),
      CLASSES.contains(cls),
      st.phase == WIdle,
      writers' = writers.put(w, { ...st, phase: WWaitingLookup, pendingLookupClass: cls }),
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Writer acquires StoreLock, loads cls if absent, caches the live probe array
  // reference in its active frame, and releases StoreLock.
  action writerCompleteLookup(w: WriterId): bool = {
    val st = writers.get(w)
    val cls = st.pendingLookupClass
    all {
      WRITERS.contains(w),
      st.phase == WWaitingLookup,
      storeLockHolder == NoHolder,
      loadedClasses' = loadedClasses.union(Set(cls)),
      writers' = writers.put(w, {
        ...st,
        phase: WActive,
        pendingLookupClass: 0,
        cachedClasses: st.cachedClasses.union(Set(cls)),
      }),
      collector' = invalidateActiveQuiescence(collector),
      resetter' = invalidateResetQuiescence(resetter),
      seenLookupDuringDelivery' =
        if (consumer.phase != ConsIdle) true else seenLookupDuringDelivery,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = NoHolder,
      consumerLockHolder' = consumerLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Lock-free method entry for an already-loaded class (Condy / $jacocoData field):
  // acquires the cached boolean[] without taking StoreLock.
  action writerEnterLoadedClass(w: WriterId, cls: ClassId): bool = {
    val st = writers.get(w)
    all {
      WRITERS.contains(w),
      loadedClasses.contains(cls),
      st.phase == WIdle or (st.phase == WActive and not(st.cachedClasses.contains(cls))),
      writers' = writers.put(w, {
        ...st,
        phase: WActive,
        cachedClasses: st.cachedClasses.union(Set(cls)),
      }),
      collector' = invalidateActiveQuiescence(collector),
      resetter' = invalidateResetQuiescence(resetter),
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Active frame executes BASTORE probes[p] = true on its cached boolean[].
  // Enters the weak-memory write buffer without taking any lock.
  action writerBufferProbeWrite(w: WriterId, cls: ClassId, p: ProbeId): bool = {
    val st = writers.get(w)
    val hit: ProbeHit = { cls: cls, probe: p }
    all {
      WRITERS.contains(w),
      PROBES.contains(p),
      st.phase == WActive,
      st.cachedClasses.contains(cls),
      not(st.writeBuffer.contains(hit)),
      writers' = writers.put(w, {
        ...st,
        writeBuffer: st.writeBuffer.union(Set(hit)),
      }),
      executedInInterval' = executedInInterval.union(Set(hit)),
      justCompletedQuiescentReset' = false,
      collector' = invalidateActiveQuiescence(collector),
      resetter' = invalidateResetQuiescence(resetter),
      seenCachedWriteAcrossReset' =
        if (st.cachedBeforeReset.contains(cls)) true else seenCachedWriteAcrossReset,
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Weak-memory store buffer flush: makes a buffered BASTORE visible in shared
  // liveProbes. Can occur without holding StoreLock, even after the writer frame
  // exited or between collectScanClass and collectClearClass.
  action writerFlushProbeWrite(w: WriterId, hit: ProbeHit): bool = {
    val st = writers.get(w)
    all {
      WRITERS.contains(w),
      st.writeBuffer.contains(hit),
      writers' = writers.put(w, {
        ...st,
        writeBuffer: st.writeBuffer.exclude(Set(hit)),
      }),
      liveProbes' = liveProbes.union(Set(hit)),
      justCompletedQuiescentReset' = false,
      collector' = invalidateActiveQuiescence(collector),
      resetter' = invalidateResetQuiescence(resetter),
      seenRacingFlushDuringCollect' =
        if (collector.phase == CScanning or collector.phase == CClearing) true else seenRacingFlushDuringCollect,
      loadedClasses' = loadedClasses,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Writer exits its active frame and stops writing. Any unflushed stores
  // remain in writeBuffer until flushed to shared memory.
  action writerExitFrame(w: WriterId): bool = {
    val st = writers.get(w)
    all {
      WRITERS.contains(w),
      st.phase == WActive,
      writers' = writers.put(w, {
        ...st,
        phase: WIdle,
        cachedClasses: Set(),
        cachedBeforeReset: Set(),
      }),
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // =========================================================================
  // Fused collectHitsAndReset Actions (Candidate 2 Stage 1)
  // =========================================================================

  // Collector requests StoreLock to begin fused collectHitsAndReset.
  action collectRequestLock: bool = all {
    collector.phase == CIdle,
    nextSnapshotId <= MAX_SNAPSHOTS,
    collector' = { ...collector, phase: CWaitingStore },
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    resetter' = resetter,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  // Collector acquires StoreLock and begins single-pass traversal of loadedClasses.
  action collectAcquireLock: bool = all {
    collector.phase == CWaitingStore,
    storeLockHolder == NoHolder,
    storeLockHolder' = SomeHolder(CollectorActor),
    collector' = {
      phase: CScanning,
      remainingClasses: loadedClasses,
      clearingClass: 0,
      capturedHits: Set(),
      wasQuiescent: isQuiescent(writers),
      fromCleanInterval: cleanInterval,
      visibleAtStart: liveProbes,
      executedAtStart: executedInInterval,
    },
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    resetter' = resetter,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  // Scan one class during the single-pass traversal:
  //   - If the class has hits, copy them into the snapshot buffer and move to
  //     CClearing so the live array is cleared in a separate step (modeling the
  //     ADR-0011 race window between read and clear).
  //   - If the class has no hits, skip clearing it.
  action collectScanClass(cls: ClassId): bool = {
    val classHits = liveProbes.filter(h => h.cls == cls)
    val hasHits = classHits.size() > 0
    all {
      collector.phase == CScanning,
      storeLockHolder == SomeHolder(CollectorActor),
      collector.remainingClasses.contains(cls),
      collector' = if (hasHits) {
        {
          ...collector,
          phase: CClearing,
          clearingClass: cls,
          capturedHits: collector.capturedHits.union(classHits),
        }
      } else {
        {
          ...collector,
          remainingClasses: collector.remainingClasses.exclude(Set(cls)),
        }
      },
      seenUnhitClassSkipped' =
        if (not(hasHits)) true else seenUnhitClassSkipped,
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      writers' = writers,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
    }
  }

  // Clear the hit-bearing class's live probe array in place (never replacing the
  // array reference; active frames continue to hold their cached reference).
  action collectClearClass: bool = {
    val cls = collector.clearingClass
    all {
      collector.phase == CClearing,
      storeLockHolder == SomeHolder(CollectorActor),
      liveProbes' = liveProbes.filter(h => h.cls != cls),
      writers' = markCachedBeforeReset(writers, cls),
      collector' = {
        ...collector,
        phase: CScanning,
        clearingClass: 0,
        remainingClasses: collector.remainingClasses.exclude(Set(cls)),
      },
      loadedClasses' = loadedClasses,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdIds' = createdIds,
      resolvedIds' = resolvedIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      lastDelivery' = lastDelivery,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Complete fused collectHitsAndReset: publish an immutable ExecutionDataSnapshot
  // into pendingSnapshots and release StoreLock BEFORE consumer delivery.
  action collectFinishAndReleaseLock: bool = {
    val losslessOk: bool =
      (collector.wasQuiescent implies (collector.capturedHits == collector.visibleAtStart))
      and ((collector.wasQuiescent and collector.fromCleanInterval) implies (collector.capturedHits == collector.executedAtStart))
    val snap: Snapshot = {
      id: nextSnapshotId,
      sessionId: sessionId,
      hits: collector.capturedHits,
      wasQuiescent: collector.wasQuiescent,
      losslessOk: losslessOk,
    }
    all {
      collector.phase == CScanning,
      collector.remainingClasses == Set(),
      storeLockHolder == SomeHolder(CollectorActor),
      storeLockHolder' = NoHolder,
      collector' = emptyCollectorState,
      writers' = markAllCachedBeforeReset(writers),
      nextSnapshotId' = nextSnapshotId + 1,
      pendingSnapshots' = pendingSnapshots.union(Set(snap)),
      createdIds' = createdIds.union(Set(snap.id)),
      immutableSnapshotHits' = immutableSnapshotHits.put(snap.id, snap.hits),
      allSnapshotsLossless' = if (losslessOk) allSnapshotsLossless else false,
      cleanInterval' = collector.wasQuiescent,
      executedInInterval' = Set(),
      justCompletedQuiescentReset' = collector.wasQuiescent,
      seenResetDuringDelivery' =
        if (pendingSnapshots.size() > 0) true else seenResetDuringDelivery,
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      consumerLockHolder' = consumerLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      resolvedIds' = resolvedIds,
      lastDelivery' = lastDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // =========================================================================
  // Standalone reset() Actions
  // =========================================================================

  action resetRequestLock: bool = all {
    resetter.phase == RIdle,
    resetter' = { ...resetter, phase: RWaitingStore },
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    collector' = collector,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  action resetAcquireLock: bool = all {
    resetter.phase == RWaitingStore,
    storeLockHolder == NoHolder,
    storeLockHolder' = SomeHolder(ResetterActor),
    resetter' = {
      phase: RResetting,
      wasQuiescent: isQuiescent(writers),
    },
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    collector' = collector,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  action resetClearAndReleaseLock: bool = all {
    resetter.phase == RResetting,
    storeLockHolder == SomeHolder(ResetterActor),
    liveProbes' = Set(),
    storeLockHolder' = NoHolder,
    resetter' = emptyResetterState,
    writers' = markAllCachedBeforeReset(writers),
    cleanInterval' = resetter.wasQuiescent,
    executedInInterval' = Set(),
    justCompletedQuiescentReset' = resetter.wasQuiescent,
    seenResetDuringDelivery' =
      if (pendingSnapshots.size() > 0) true else seenResetDuringDelivery,
    loadedClasses' = loadedClasses,
    sessionId' = sessionId,
    consumerLockHolder' = consumerLockHolder,
    collector' = collector,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  // =========================================================================
  // Snapshot Delivery Actions (Outside StoreLock, under ConsumerLock)
  // =========================================================================

  action consumerStartDelivery(snap: Snapshot): bool = all {
    consumer.phase == ConsIdle,
    consumerLockHolder == NoHolder,
    pendingSnapshots.contains(snap),
    consumerLockHolder' = SomeHolder(ConsumerActor),
    consumer' = {
      phase: ConsBusy,
      activeSnap: snap,
      lookupClass: 0,
    },
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    storeLockHolder' = storeLockHolder,
    writers' = writers,
    collector' = collector,
    resetter' = resetter,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  // Consumer callback triggers classloading / getExecutionData while holding
  // ConsumerLock (safe because Collector released StoreLock before delivery).
  action consumerRequestLookup(cls: ClassId): bool = all {
    consumer.phase == ConsBusy,
    consumerLockHolder == SomeHolder(ConsumerActor),
    CLASSES.contains(cls),
    consumer' = { ...consumer, phase: ConsWaitingStore, lookupClass: cls },
    loadedClasses' = loadedClasses,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    collector' = collector,
    resetter' = resetter,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  action consumerCompleteLookup: bool = all {
    consumer.phase == ConsWaitingStore,
    consumerLockHolder == SomeHolder(ConsumerActor),
    storeLockHolder == NoHolder,
    loadedClasses' = loadedClasses.union(Set(consumer.lookupClass)),
    consumer' = { ...consumer, phase: ConsBusy, lookupClass: 0 },
    seenLookupDuringDelivery' = true,
    liveProbes' = liveProbes,
    sessionId' = sessionId,
    storeLockHolder' = NoHolder,
    consumerLockHolder' = consumerLockHolder,
    writers' = writers,
    collector' = collector,
    resetter' = resetter,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdIds' = createdIds,
    resolvedIds' = resolvedIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    lastDelivery' = lastDelivery,
    allSnapshotsLossless' = allSnapshotsLossless,
    cleanInterval' = cleanInterval,
    executedInInterval' = executedInInterval,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenResetDuringDelivery' = seenResetDuringDelivery,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
  }

  // Delivery acknowledged by consumer: Complete if quiescent, Unknown if writes raced.
  action consumerFinishSuccess: bool = {
    val snap = consumer.activeSnap
    val comp: Completeness = if (snap.wasQuiescent) Complete else Unknown
    val rec: DeliveryRecord = {
      id: snap.id,
      sessionId: snap.sessionId,
      hits: snap.hits,
      completeness: comp,
      outcome: DeliveredOk,
      wasQuiescent: snap.wasQuiescent,
    }
    all {
      consumer.phase == ConsBusy,
      consumerLockHolder == SomeHolder(ConsumerActor),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedIds' = resolvedIds.union(Set(snap.id)),
      lastDelivery' = rec,
      consumerLockHolder' = NoHolder,
      consumer' = emptyConsumerState,
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      writers' = writers,
      collector' = collector,
      resetter' = resetter,
      nextSnapshotId' = nextSnapshotId,
      createdIds' = createdIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Delivery failed with known loss: explicitly recorded as Incomplete.
  action consumerFailKnownLoss: bool = {
    val snap = consumer.activeSnap
    val rec: DeliveryRecord = {
      id: snap.id,
      sessionId: snap.sessionId,
      hits: snap.hits,
      completeness: Incomplete,
      outcome: FailedKnownLoss,
      wasQuiescent: snap.wasQuiescent,
    }
    all {
      consumer.phase == ConsBusy,
      consumerLockHolder == SomeHolder(ConsumerActor),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedIds' = resolvedIds.union(Set(snap.id)),
      lastDelivery' = rec,
      consumerLockHolder' = NoHolder,
      consumer' = emptyConsumerState,
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      writers' = writers,
      collector' = collector,
      resetter' = resetter,
      nextSnapshotId' = nextSnapshotId,
      createdIds' = createdIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // Delivery outcome uncertain (e.g. transport broke after handoff): recorded as Unknown.
  action consumerFailUncertain: bool = {
    val snap = consumer.activeSnap
    val rec: DeliveryRecord = {
      id: snap.id,
      sessionId: snap.sessionId,
      hits: snap.hits,
      completeness: Unknown,
      outcome: FailedUncertain,
      wasQuiescent: snap.wasQuiescent,
    }
    all {
      consumer.phase == ConsBusy,
      consumerLockHolder == SomeHolder(ConsumerActor),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedIds' = resolvedIds.union(Set(snap.id)),
      lastDelivery' = rec,
      consumerLockHolder' = NoHolder,
      consumer' = emptyConsumerState,
      loadedClasses' = loadedClasses,
      liveProbes' = liveProbes,
      sessionId' = sessionId,
      storeLockHolder' = storeLockHolder,
      writers' = writers,
      collector' = collector,
      resetter' = resetter,
      nextSnapshotId' = nextSnapshotId,
      createdIds' = createdIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      allSnapshotsLossless' = allSnapshotsLossless,
      cleanInterval' = cleanInterval,
      executedInInterval' = executedInInterval,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenResetDuringDelivery' = seenResetDuringDelivery,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
    }
  }

  // =========================================================================
  // Step Relation
  // =========================================================================

  action step: bool = any {
    {
      nondet sid = SESSIONS.oneOf()
      setSessionId(sid)
    },
    {
      nondet w = WRITERS.oneOf()
      nondet cls = CLASSES.oneOf()
      writerRequestLookup(w, cls)
    },
    {
      nondet w = WRITERS.oneOf()
      writerCompleteLookup(w)
    },
    {
      nondet w = WRITERS.oneOf()
      nondet cls = CLASSES.oneOf()
      writerEnterLoadedClass(w, cls)
    },
    {
      nondet w = WRITERS.oneOf()
      nondet cls = CLASSES.oneOf()
      nondet p = PROBES.oneOf()
      writerBufferProbeWrite(w, cls, p)
    },
    {
      nondet w = WRITERS.oneOf()
      val buf = writers.get(w).writeBuffer
      all {
        buf.size() > 0,
        {
          nondet hit = buf.oneOf()
          writerFlushProbeWrite(w, hit)
        },
      }
    },
    {
      nondet w = WRITERS.oneOf()
      writerExitFrame(w)
    },
    collectRequestLock,
    collectAcquireLock,
    {
      nondet cls = CLASSES.oneOf()
      collectScanClass(cls)
    },
    collectClearClass,
    collectFinishAndReleaseLock,
    resetRequestLock,
    resetAcquireLock,
    resetClearAndReleaseLock,
    {
      all {
        pendingSnapshots.size() > 0,
        {
          nondet snap = pendingSnapshots.oneOf()
          consumerStartDelivery(snap)
        },
      }
    },
    {
      nondet cls = CLASSES.oneOf()
      consumerRequestLookup(cls)
    },
    consumerCompleteLookup,
    consumerFinishSuccess,
    consumerFailKnownLoss,
    consumerFailUncertain,
  }

  // =========================================================================
  // Safety Invariants
  // =========================================================================

  // 1. Lossless quiescent collection (ADR-0011):
  //    When writers stopped, their writes were visible, and they stayed stopped
  //    through Reset, every visible hit (and every executed hit in a clean
  //    interval) is captured without loss.
  val quiescentCollectionLossless: bool =
    allSnapshotsLossless and pendingSnapshots.forall(snap => snap.losslessOk)

  // 2. Quiescent reclamation:
  //    Zero stale probe bits remain in any live array (and no writes remain
  //    unflushed) immediately after quiescence and a completed Reset.
  val quiescentReclamation: bool =
    justCompletedQuiescentReset implies (liveProbes == Set() and allBuffersEmpty(writers))

  // 3. Deadlock freedom (no cyclic lock wait across lookup, collection, Reset,
  //    and consumer delivery) + store lock release before delivery.
  val noCyclicLockWait: bool = and {
    // No self-wait
    ALL_ACTORS.forall(a =>
      not(waitsForActor(a, a, writers, collector, resetter, consumer, storeLockHolder, consumerLockHolder))
    ),
    // No 2-cycle (exhaustive for 2 locks: StoreLock and ConsumerLock)
    ALL_ACTORS.forall(a =>
      ALL_ACTORS.forall(b =>
        not(
          waitsForActor(a, b, writers, collector, resetter, consumer, storeLockHolder, consumerLockHolder)
          and waitsForActor(b, a, writers, collector, resetter, consumer, storeLockHolder, consumerLockHolder)
        )
      )
    ),
    // Collector never holds ConsumerLock, and releases StoreLock before idle/delivery
    consumerLockHolder != SomeHolder(CollectorActor),
    (collector.phase == CIdle or collector.phase == CWaitingStore)
      implies (storeLockHolder != SomeHolder(CollectorActor)),
  }

  // 4. Snapshot retention and immutability (ADR-0013):
  //    Every created snapshot remains in pendingSnapshots until delivery
  //    succeeds or a failure is recorded in resolvedIds, and neither pending
  //    snapshots nor delivered records diverge from the hits captured at creation.
  val snapshotRetentionAndImmutability: bool = and {
    createdIds.forall(id => {
      val inPending = pendingSnapshots.exists(s => s.id == id)
      val isResolved = resolvedIds.contains(id)
      (inPending and not(isResolved)) or (not(inPending) and isResolved)
    }),
    immutableSnapshotHits.keys() == createdIds,
    pendingSnapshots.forall(s =>
      createdIds.contains(s.id) and s.hits == immutableSnapshotHits.get(s.id)
    ),
    resolvedIds.forall(id => createdIds.contains(id)),
    (consumer.phase != ConsIdle) implies pendingSnapshots.contains(consumer.activeSnap),
    (lastDelivery.outcome != NoDelivery) implies (
      createdIds.contains(lastDelivery.id)
      and resolvedIds.contains(lastDelivery.id)
      and lastDelivery.hits == immutableSnapshotHits.get(lastDelivery.id)
    ),
  }

  // 5. Explicit delivery completeness & racing-write uncertainty (ADR-0008, ADR-0011, ADR-0013):
  //    Known loss -> Incomplete; uncertain delivery -> Unknown; racing writes -> never Complete
  //    (Unknown when delivery succeeds). Neither loss nor uncertainty becomes an empty Complete.
  val deliveryCompletenessSafety: bool =
    (lastDelivery.outcome != NoDelivery) implies and {
      (lastDelivery.outcome == FailedKnownLoss) implies (lastDelivery.completeness == Incomplete),
      (lastDelivery.outcome == FailedUncertain) implies (lastDelivery.completeness == Unknown),
      (not(lastDelivery.wasQuiescent) and lastDelivery.outcome == DeliveredOk) implies (lastDelivery.completeness == Unknown),
      (not(lastDelivery.wasQuiescent)) implies (lastDelivery.completeness != Complete),
      (lastDelivery.completeness == Complete) implies (lastDelivery.outcome == DeliveredOk and lastDelivery.wasQuiescent),
    }

  // 6. Structural sanity: live probe hits exist only for loaded classes.
  val hitsOnlyForLoadedClasses: bool =
    liveProbes.forall(h => loadedClasses.contains(h.cls))

  // Combined safety invariant for single-pass checking.
  val allInvariants: bool = and {
    quiescentCollectionLossless,
    quiescentReclamation,
    noCyclicLockWait,
    snapshotRetentionAndImmutability,
    deliveryCompletenessSafety,
    hitsOnlyForLoadedClasses,
  }

  // =========================================================================
  // Reachability Witnesses (Positive Predicates for --witnesses)
  // =========================================================================

  // Nominal quiescent collection with hits delivered as Complete
  val witnessNominalQuiescentComplete: bool =
    lastDelivery.outcome == DeliveredOk
    and lastDelivery.completeness == Complete
    and lastDelivery.hits.size() > 0

  // Active frame writes to a probe array cached before a Reset
  val witnessCachedWriteAcrossReset: bool =
    seenCachedWriteAcrossReset

  // Racing buffered write flushed during collection produces Unknown result
  val witnessRacingWriteUnknown: bool =
    seenRacingFlushDuringCollect
    and lastDelivery.outcome == DeliveredOk
    and not(lastDelivery.wasQuiescent)
    and lastDelivery.completeness == Unknown

  // Failed delivery with known loss recorded as Incomplete
  val witnessFailedDeliveryKnownLoss: bool =
    lastDelivery.outcome == FailedKnownLoss and lastDelivery.completeness == Incomplete

  // Failed delivery with uncertain outcome recorded as Unknown
  val witnessFailedDeliveryUncertain: bool =
    lastDelivery.outcome == FailedUncertain and lastDelivery.completeness == Unknown

  // Store lock released before delivery: lookup proceeds while consumer delivers
  val witnessLookupDuringDelivery: bool =
    seenLookupDuringDelivery

  // Snapshot survives a subsequent Reset before delivery completes
  val witnessResetDuringDelivery: bool =
    seenResetDuringDelivery

  // Unhit class skipped without clearing during fused collectHitsAndReset
  val witnessUnhitClassSkipped: bool =
    seenUnhitClassSkipped

  // Negated witnesses for exhaustive reachability checking & ITF export
  val negWitnessNominalQuiescentComplete: bool = not(witnessNominalQuiescentComplete)
  val negWitnessCachedWriteAcrossReset: bool = not(witnessCachedWriteAcrossReset)
  val negWitnessRacingWriteUnknown: bool = not(witnessRacingWriteUnknown)
  val negWitnessFailedDeliveryKnownLoss: bool = not(witnessFailedDeliveryKnownLoss)
  val negWitnessFailedDeliveryUncertain: bool = not(witnessFailedDeliveryUncertain)
  val negWitnessLookupDuringDelivery: bool = not(witnessLookupDuringDelivery)
}
