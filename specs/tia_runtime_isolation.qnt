// Executable formal specification for JaCoCo TIA in-JVM parallel probe
// isolation: paged per-context Probe tables, global Spillover bucket,
// one-time <clinit> Shared execution evidence, context-switch lock ordering,
// weak-memory buffered writes, fused collection, Reset, retries, and snapshot
// delivery.
//
// Scope (issue #27, parent #4; informs gated decision on #12):
//   - Paged per-context Probe tables (boolean[][][] modeled as per-context
//     allocated pages and live probe sets) so concurrent contexts write to
//     separate Probe tables with zero cross-context contamination
//   - Global Spillover bucket for hits without an active context (pooled
//     workers, orphaned tasks, unbound threads)
//   - Conservative Spillover Uncertainty scope including earlier invocations
//     that could have started the work, widening to ScopeRun (whole Test run)
//     when no narrower scope is justified (ADR-0006, ADR-0008)
//   - One-time per-class <clinit> Shared execution evidence kept distinct from
//     both per-context Direct attribution and Spillover (ADR-0006)
//   - All earlier runtime model invariants preserved (#25 and #26): quiescent
//     collection losslessness, quiescent reclamation, snapshot retention and
//     immutability, explicit completeness safety (separate from Attribution
//     soundness), attempt retention and retry union, loaded-class hit sanity,
//     and deadlock freedom across getExecutionData, collect, reset, delivery,
//     and context switch (3-lock wait-for acyclicity)
//
// Out of scope: implementation or approval of #12 (remains gated), Java code,
// downstream Test selection.
module tia_runtime_isolation {

  // =========================================================================
  // Domains & Types
  // =========================================================================

  type ClassId = int
  type ProbeId = int
  type ContextId = int
  type InvocationId = int
  type AttemptId = int
  type AttemptKey = int
  type ThreadId = int
  type SnapshotId = int

  // 2 classes -> 2 slots -> 2 pages in each context's paged probe table
  pure val CLASSES: Set[ClassId] = Set(1, 2)
  pure val PROBES: Set[ProbeId] = Set(1, 2)

  // Context 1 serves Invocation 1; Context 2 serves Invocation 2 (both on JVM 1).
  // Invocation 3 represents another invocation in the same Test run outside
  // JVM 1, so ScopeRun ({1, 2, 3}) is strictly wider than ScopeJvm ({1, 2}).
  pure val CONTEXTS: Set[ContextId] = Set(1, 2)
  pure val JVM1_INVOCATIONS: Set[InvocationId] = Set(1, 2)
  pure val INVOCATIONS: Set[InvocationId] = Set(1, 2, 3)
  pure val ATTEMPTS: Set[AttemptId] = Set(1, 2)

  // Threads 1 and 2 are test threads that can switch contexts;
  // Thread 3 is a pooled background worker that always runs with NoContext.
  pure val TEST_THREADS: Set[ThreadId] = Set(1, 2)
  pure val WORKER_THREAD: ThreadId = 3
  pure val THREADS: Set[ThreadId] = Set(1, 2, 3)

  pure val MAX_SNAPSHOTS: int = 4

  pure def attemptKey(inv: InvocationId, att: AttemptId): AttemptKey =
    inv * 10 + att

  pure val ALL_ATTEMPT_KEYS: Set[AttemptKey] = Set(11, 12, 21, 22)

  type ProbeHit = {
    cls: ClassId,
    probe: ProbeId,
  }

  type ActiveContext =
    | NoContext
    | SomeCtx(ContextId)

  // Three separate storage planes in the isolated runtime
  type TableTarget =
    | TargetContext(ContextId)
    | TargetSpillover
    | TargetClinit

  type ClinitStatus =
    | ClinitNotRun
    | ClinitRunning
    | ClinitDone

  // ADR-0008 Uncertainty scope hierarchy (narrowest justified -> whole Test run)
  type UncertaintyScope =
    | ScopeInvocation(InvocationId)
    | ScopeJvm
    | ScopeRun

  pure def scopeMembers(s: UncertaintyScope): Set[InvocationId] =
    match s {
      | ScopeInvocation(inv) => Set(inv)
      | ScopeJvm             => JVM1_INVOCATIONS
      | ScopeRun             => INVOCATIONS
    }

  // ADR-0006 Attribution kinds (Shared <clinit> stays distinct from Spillover)
  type Attribution =
    | DirectAttribution(InvocationId)
    | SharedClinitAttribution(ClassId)
    | UnresolvedSpillover(UncertaintyScope)

  pure def attributionMembers(attr: Attribution): Set[InvocationId] =
    match attr {
      | DirectAttribution(inv)    => Set(inv)
      | SharedClinitAttribution(_) => JVM1_INVOCATIONS
      | UnresolvedSpillover(sc)   => scopeMembers(sc)
    }

  // ADR-0008 / ADR-0013 Evidence completeness
  type Completeness =
    | Complete
    | Incomplete
    | Unknown

  type DeliveryOutcome =
    | DeliveredOk
    | FailedKnownLoss
    | FailedUncertain

  type AttemptOutcome =
    | AttemptNotRun
    | AttemptRunning
    | AttemptPassed
    | AttemptFailed

  // Ghost ground-truth origin of a probe write (never read by runtime actions)
  type TrueOrigin =
    | OriginInvocation(InvocationId)
    | OriginClinit(ClassId)
    | OriginExternalUnknown

  type TruthHit = {
    cls: ClassId,
    probe: ProbeId,
    origin: TrueOrigin,
  }

  type BufferedWrite = {
    cls: ClassId,
    probe: ProbeId,
    target: TableTarget,
    origin: TrueOrigin,
  }

  type CachedRef = {
    cls: ClassId,
    target: TableTarget,
    beforeReset: bool,
  }

  type PooledTask = {
    originInv: InvocationId,
    cls: ClassId,
    probe: ProbeId,
  }

  // Actors participating in the 3-lock hierarchy:
  //   ConsumerLock (rank 1) < StoreLock (rank 2) < ContextLock (rank 3)
  type ActorId =
    | ThreadActor(ThreadId)
    | CollectorActor
    | ResetterActor
    | ConsumerActor

  type LockHolder =
    | NoHolder
    | SomeHolder(ActorId)

  type ThreadPhase =
    | TIdle            // Stopped: no active instrumented frame
    | TWaitingStore    // Waiting for StoreLock in getExecutionData(cls)
    | TWaitingContext  // Waiting for ContextLock in contextSwitch
    | TSwitchingContext // Holding ContextLock to switch activeContext (leaf lock)
    | TActive          // Executing normal method frame with cached Probe array refs
    | TInClinit        // Executing one-time <clinit> for clinitClass

  type ThreadState = {
    phase: ThreadPhase,
    activeContext: ActiveContext,
    pendingTargetContext: ActiveContext,
    pendingLookupClass: ClassId,
    clinitClass: ClassId,
    cachedRefs: Set[CachedRef],
    writeBuffer: Set[BufferedWrite],
  }

  type CollectKind =
    | CollectNone
    | CollectContext(ContextId)
    | CollectSpillover
    | CollectClinit(ClassId)

  type CollectorPhase =
    | CIdle
    | CWaitingStore
    | CWaitingContext
    | CScanning
    | CClearing

  type CollectorState = {
    phase: CollectorPhase,
    kind: CollectKind,
    finishAttempt: bool,
    passed: bool,
    widenToRun: bool,
    remainingClasses: Set[ClassId],
    clearingClass: ClassId,
    capturedHits: Set[ProbeHit],
    capturedTruth: Set[TruthHit],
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

  type ResetTarget =
    | NoReset
    | ResetContext(ContextId)
    | ResetSpillover
    | ResetClinit(ClassId)
    | ResetAll

  type AttemptRecord = {
    inv: InvocationId,
    att: AttemptId,
    outcome: AttemptOutcome,
    directHits: Set[ProbeHit],
    reported: bool,
    completeness: Completeness,
  }

  type PendingSnapshot = {
    id: SnapshotId,
    target: TableTarget,
    attemptKeyOpt: AttemptKey,
    hits: Set[ProbeHit],
    attribution: Attribution,
    affectedScope: UncertaintyScope,
    wasQuiescent: bool,
    losslessOk: bool,
    startedAtCollect: Set[InvocationId],
    narrowJustified: bool,
    truthHits: Set[TruthHit],
  }

  type EvidenceRecord = {
    id: SnapshotId,
    target: TableTarget,
    attemptKeyOpt: AttemptKey,
    hits: Set[ProbeHit],
    attribution: Attribution,
    affectedScope: UncertaintyScope,
    outcome: DeliveryOutcome,
    completeness: Completeness,
    wasQuiescent: bool,
    startedAtCollect: Set[InvocationId],
    narrowJustified: bool,
  }

  type ConsumerPhase =
    | ConsIdle
    | ConsBusy
    | ConsWaitingStore

  type ConsumerState = {
    phase: ConsumerPhase,
    activeSnap: PendingSnapshot,
    lookupClass: ClassId,
  }

  // =========================================================================
  // State Variables
  // =========================================================================

  // Class slot registry & one-time <clinit> lifecycle
  var loadedClasses: Set[ClassId]
  var clinitStatus: ClassId -> ClinitStatus
  var clinitExecCount: ClassId -> int

  // Live probe tables (per-context paged tables, global Spillover, <clinit>)
  var contextTables: ContextId -> Set[ProbeHit]
  var contextAllocatedPages: ContextId -> Set[ClassId]
  var spilloverProbes: Set[ProbeHit]
  var clinitProbes: Set[ProbeHit]

  // Invocation & attempt lifecycle
  var startedInvocations: Set[InvocationId]
  var activeAttemptOfContext: ContextId -> AttemptId
  var attemptRecords: AttemptKey -> AttemptRecord
  var spilloverHasUnknownOrigin: bool

  // Threads, pooled background queue, and 3-lock state
  var threads: ThreadId -> ThreadState
  var pooledQueue: Set[PooledTask]
  var storeLockHolder: LockHolder
  var consumerLockHolder: LockHolder
  var contextLockHolder: LockHolder

  // Collector, Resetter, Consumer, snapshots, and evidence log
  var collector: CollectorState
  var resetter: ResetterState
  var consumer: ConsumerState
  var nextSnapshotId: SnapshotId
  var pendingSnapshots: Set[PendingSnapshot]
  var createdSnapshotIds: Set[SnapshotId]
  var resolvedSnapshotIds: Set[SnapshotId]
  var immutableSnapshotHits: SnapshotId -> Set[ProbeHit]
  var evidenceLog: Set[EvidenceRecord]
  var allSnapshotsLossless: bool

  // Ground-truth interval & reclamation tracking
  var contextCleanInterval: ContextId -> bool
  var spilloverCleanInterval: bool
  var clinitCleanInterval: ClassId -> bool
  var contextExecuted: ContextId -> Set[ProbeHit]
  var spilloverExecuted: Set[ProbeHit]
  var clinitExecuted: Set[ProbeHit]
  var justCompletedQuiescentReset: ResetTarget

  // Ghost ground truth (read strictly by invariants and witnesses)
  var contextTruth: ContextId -> Set[TruthHit]
  var spilloverTruth: Set[TruthHit]
  var clinitTruth: Set[TruthHit]
  var deliveredTruth: Set[TruthHit]
  var executedByInvocation: InvocationId -> Set[ProbeHit]

  // Non-vacuity reachability witness flags
  var seenConcurrentContexts: bool
  var seenMultiPageAllocation: bool
  var seenUnhitClassSkipped: bool
  var seenPooledSpilloverAfterEarlierInvEnded: bool
  var seenSpilloverWholeRunFallback: bool
  var seenClinitTriggeredUnderContext: bool
  var seenContextSwitchDuringLockHeld: bool
  var seenLookupDuringDelivery: bool
  var seenCachedWriteAcrossReset: bool
  var seenRacingFlushDuringCollect: bool
  var seenRetryTwoAttempts: bool
  var seenDeliveryKnownLoss: bool
  var seenDeliveryUncertain: bool

  // =========================================================================
  // Pure Helpers
  // =========================================================================

  pure val ALL_ACTORS: Set[ActorId] =
    THREADS.map(t => ThreadActor(t)).union(Set(CollectorActor, ResetterActor, ConsumerActor))

  pure val EMPTY_SNAPSHOT: PendingSnapshot = {
    id: 0,
    target: TargetSpillover,
    attemptKeyOpt: 0,
    hits: Set(),
    attribution: UnresolvedSpillover(ScopeRun),
    affectedScope: ScopeRun,
    wasQuiescent: false,
    losslessOk: true,
    startedAtCollect: Set(),
    narrowJustified: false,
    truthHits: Set(),
  }

  pure def emptyThreadState: ThreadState = {
    phase: TIdle,
    activeContext: NoContext,
    pendingTargetContext: NoContext,
    pendingLookupClass: 0,
    clinitClass: 0,
    cachedRefs: Set(),
    writeBuffer: Set(),
  }

  pure def emptyCollectorState: CollectorState = {
    phase: CIdle,
    kind: CollectNone,
    finishAttempt: false,
    passed: true,
    widenToRun: false,
    remainingClasses: Set(),
    clearingClass: 0,
    capturedHits: Set(),
    capturedTruth: Set(),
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

  pure def emptyAttemptRecord(inv: InvocationId, att: AttemptId): AttemptRecord = {
    inv: inv,
    att: att,
    outcome: AttemptNotRun,
    directHits: Set(),
    reported: false,
    completeness: Unknown,
  }

  pure def targetOfCollectKind(k: CollectKind): TableTarget =
    match k {
      | CollectContext(ctx) => TargetContext(ctx)
      | CollectSpillover    => TargetSpillover
      | CollectClinit(_)    => TargetClinit
      | CollectNone         => TargetSpillover
    }

  pure def resetTargetOfCollectKind(k: CollectKind): ResetTarget =
    match k {
      | CollectContext(ctx) => ResetContext(ctx)
      | CollectSpillover    => ResetSpillover
      | CollectClinit(cls)  => ResetClinit(cls)
      | CollectNone         => NoReset
    }

  pure def allBuffersEmpty(ts: ThreadId -> ThreadState): bool =
    THREADS.forall(t => ts.get(t).writeBuffer == Set())

  pure def hasBufferedForTarget(ts: ThreadId -> ThreadState, target: TableTarget): bool =
    THREADS.exists(t => ts.get(t).writeBuffer.exists(bw => bw.target == target))

  pure def hasBufferedForClinitClass(ts: ThreadId -> ThreadState, cls: ClassId): bool =
    THREADS.exists(t =>
      ts.get(t).writeBuffer.exists(bw => bw.target == TargetClinit and bw.cls == cls)
    )

  // Collection-scope quiescence (ADR-0011):
  // All writers targeting this Collection scope have stopped, their earlier
  // writes are visible (buffers flushed), and no writer resumes through Reset.
  pure def isContextQuiescent(ctx: ContextId, ts: ThreadId -> ThreadState): bool =
    THREADS.forall(t => {
      val st = ts.get(t)
      not(st.phase == TActive and st.cachedRefs.exists(r => r.target == TargetContext(ctx)))
      and not(st.writeBuffer.exists(bw => bw.target == TargetContext(ctx)))
    })

  pure def isSpilloverQuiescent(ts: ThreadId -> ThreadState): bool =
    THREADS.forall(t => {
      val st = ts.get(t)
      not(st.phase == TActive and st.cachedRefs.exists(r => r.target == TargetSpillover))
      and not(st.writeBuffer.exists(bw => bw.target == TargetSpillover))
    })

  pure def isClinitQuiescent(cls: ClassId, ts: ThreadId -> ThreadState): bool =
    THREADS.forall(t => {
      val st = ts.get(t)
      not(st.phase == TInClinit and st.clinitClass == cls)
      and not(st.writeBuffer.exists(bw => bw.target == TargetClinit and bw.cls == cls))
    })

  pure def isAllQuiescent(ts: ThreadId -> ThreadState): bool =
    THREADS.forall(t => {
      val st = ts.get(t)
      st.phase != TActive and st.phase != TInClinit and st.writeBuffer == Set()
    })

  pure def isCollectorActiveFor(c: CollectorState, target: TableTarget, cls: ClassId): bool =
    (c.phase == CScanning or c.phase == CClearing)
    and match c.kind {
      | CollectContext(ctx) => target == TargetContext(ctx)
      | CollectSpillover    => target == TargetSpillover
      | CollectClinit(cCls) => target == TargetClinit and cls == cCls
      | CollectNone         => false
    }

  pure def invalidateCollectorIfMatching(
    c: CollectorState,
    target: TableTarget,
    cls: ClassId
  ): CollectorState =
    if (isCollectorActiveFor(c, target, cls)) {
      { ...c, wasQuiescent: false }
    } else {
      c
    }

  pure def invalidateResetterIfActive(r: ResetterState): ResetterState =
    if (r.phase == RResetting) {
      { ...r, wasQuiescent: false }
    } else {
      r
    }

  pure def clearResetMarkerIfAffected(
    marker: ResetTarget,
    target: TableTarget,
    cls: ClassId
  ): ResetTarget =
    match marker {
      | NoReset => NoReset
      | ResetAll => NoReset
      | ResetContext(ctx) =>
        if (target == TargetContext(ctx)) NoReset else marker
      | ResetSpillover =>
        if (target == TargetSpillover) NoReset else marker
      | ResetClinit(cCls) =>
        if (target == TargetClinit and cls == cCls) NoReset else marker
    }

  pure def markCachedBeforeResetForTargetClass(
    ts: ThreadId -> ThreadState,
    target: TableTarget,
    cls: ClassId
  ): ThreadId -> ThreadState =
    THREADS.mapBy(t => {
      val st = ts.get(t)
      if (st.phase == TActive) {
        {
          ...st,
          cachedRefs: st.cachedRefs.map(r =>
            if (r.target == target and r.cls == cls) { ...r, beforeReset: true } else r
          ),
        }
      } else {
        st
      }
    })

  pure def markCachedBeforeResetForTarget(
    ts: ThreadId -> ThreadState,
    target: TableTarget
  ): ThreadId -> ThreadState =
    THREADS.mapBy(t => {
      val st = ts.get(t)
      if (st.phase == TActive) {
        {
          ...st,
          cachedRefs: st.cachedRefs.map(r =>
            if (r.target == target) { ...r, beforeReset: true } else r
          ),
        }
      } else {
        st
      }
    })

  pure def markAllCachedBeforeReset(ts: ThreadId -> ThreadState): ThreadId -> ThreadState =
    THREADS.mapBy(t => {
      val st = ts.get(t)
      if (st.phase == TActive) {
        { ...st, cachedRefs: st.cachedRefs.map(r => { ...r, beforeReset: true }) }
      } else {
        st
      }
    })

  // Lock wait-for graph helpers across all 3 locks (ConsumerLock, StoreLock, ContextLock)
  pure def waitsForConsumerLock(a: ActorId): bool = false

  pure def waitsForStoreLock(
    a: ActorId,
    ts: ThreadId -> ThreadState,
    c: CollectorState,
    r: ResetterState,
    cons: ConsumerState
  ): bool =
    match a {
      | ThreadActor(t) => ts.get(t).phase == TWaitingStore
      | CollectorActor => c.phase == CWaitingStore
      | ResetterActor  => r.phase == RWaitingStore
      | ConsumerActor  => cons.phase == ConsWaitingStore
    }

  pure def waitsForContextLock(
    a: ActorId,
    ts: ThreadId -> ThreadState,
    c: CollectorState
  ): bool =
    match a {
      | ThreadActor(t) => ts.get(t).phase == TWaitingContext
      | CollectorActor => c.phase == CWaitingContext
      | ResetterActor  => false
      | ConsumerActor  => false
    }

  pure def waitTargetOf(
    a: ActorId,
    ts: ThreadId -> ThreadState,
    c: CollectorState,
    r: ResetterState,
    cons: ConsumerState,
    sHolder: LockHolder,
    ctxHolder: LockHolder
  ): LockHolder =
    if (waitsForStoreLock(a, ts, c, r, cons)) sHolder
    else if (waitsForContextLock(a, ts, c)) ctxHolder
    else NoHolder

  pure def hasWaitCycleFrom(
    a: ActorId,
    ts: ThreadId -> ThreadState,
    c: CollectorState,
    r: ResetterState,
    cons: ConsumerState,
    sHolder: LockHolder,
    ctxHolder: LockHolder
  ): bool =
    match waitTargetOf(a, ts, c, r, cons, sHolder, ctxHolder) {
      | NoHolder => false
      | SomeHolder(b) =>
        if (b == a) true
        else match waitTargetOf(b, ts, c, r, cons, sHolder, ctxHolder) {
          | NoHolder => false
          | SomeHolder(d) =>
            if (d == a or d == b) true
            else match waitTargetOf(d, ts, c, r, cons, sHolder, ctxHolder) {
              | NoHolder => false
              | SomeHolder(e) => e == a or e == b or e == d
            }
        }
    }

  // Evidence query helpers
  pure def perTestAttemptUnion(
    inv: InvocationId,
    records: AttemptKey -> AttemptRecord
  ): Set[ProbeHit] =
    ATTEMPTS.fold(Set(), (acc, att) =>
      acc.union(records.get(attemptKey(inv, att)).directHits)
    )

  pure def directEvidenceFor(
    inv: InvocationId,
    records: AttemptKey -> AttemptRecord,
    log: Set[EvidenceRecord]
  ): Set[ProbeHit] = {
    val fromAttempts = perTestAttemptUnion(inv, records)
    val fromLog = log.fold(Set(), (acc, ev) =>
      if (ev.outcome == DeliveredOk and ev.attribution == DirectAttribution(inv)) {
        acc.union(ev.hits)
      } else {
        acc
      }
    )
    fromAttempts.union(fromLog)
  }

  pure def sharedClinitEvidenceFor(
    inv: InvocationId,
    log: Set[EvidenceRecord]
  ): Set[ProbeHit] =
    log.fold(Set(), (acc, ev) =>
      if (ev.outcome == DeliveredOk) {
        match ev.attribution {
          | SharedClinitAttribution(_) =>
            if (JVM1_INVOCATIONS.contains(inv)) acc.union(ev.hits) else acc
          | _ => acc
        }
      } else {
        acc
      }
    )

  pure def spilloverEvidenceFor(
    inv: InvocationId,
    log: Set[EvidenceRecord]
  ): Set[ProbeHit] =
    log.fold(Set(), (acc, ev) =>
      if (ev.outcome == DeliveredOk) {
        match ev.attribution {
          | UnresolvedSpillover(sc) =>
            if (scopeMembers(sc).contains(inv)) acc.union(ev.hits) else acc
          | _ => acc
        }
      } else {
        acc
      }
    )

  pure def effectiveEvidenceFor(
    inv: InvocationId,
    records: AttemptKey -> AttemptRecord,
    log: Set[EvidenceRecord]
  ): Set[ProbeHit] =
    directEvidenceFor(inv, records, log)
      .union(sharedClinitEvidenceFor(inv, log))
      .union(spilloverEvidenceFor(inv, log))

  pure def hasDirectHit(
    inv: InvocationId,
    hit: ProbeHit,
    records: AttemptKey -> AttemptRecord,
    log: Set[EvidenceRecord]
  ): bool =
    directEvidenceFor(inv, records, log).contains(hit)

  pure def hasSharedClinitHit(
    cls: ClassId,
    hit: ProbeHit,
    log: Set[EvidenceRecord]
  ): bool =
    log.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.attribution == SharedClinitAttribution(cls)
      and ev.hits.contains(hit)
    )

  pure def hasSpilloverHitFor(
    inv: InvocationId,
    hit: ProbeHit,
    log: Set[EvidenceRecord]
  ): bool =
    log.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.contains(hit)
      and match ev.attribution {
        | UnresolvedSpillover(sc) => scopeMembers(sc).contains(inv)
        | _ => false
      }
    )

  pure def hasWholeRunSpilloverHit(
    hit: ProbeHit,
    log: Set[EvidenceRecord]
  ): bool =
    log.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.contains(hit)
      and ev.attribution == UnresolvedSpillover(ScopeRun)
    )

  pure def computeSpilloverScope(
    started: Set[InvocationId],
    narrowJustified: bool
  ): UncertaintyScope =
    if (not(narrowJustified) or started == Set()) {
      ScopeRun
    } else if (started == Set(1)) {
      ScopeInvocation(1)
    } else if (started == Set(2)) {
      ScopeInvocation(2)
    } else {
      ScopeJvm
    }

  pure def mergeCompleteness(prev: Completeness, nextComp: Completeness, hadPrev: bool): Completeness =
    if (not(hadPrev)) {
      nextComp
    } else if (prev == Incomplete or nextComp == Incomplete) {
      Incomplete
    } else if (prev == Unknown or nextComp == Unknown) {
      Unknown
    } else {
      Complete
    }

  // =========================================================================
  // Initialization
  // =========================================================================

  action init: bool = all {
    loadedClasses' = Set(),
    clinitStatus' = CLASSES.mapBy(_ => ClinitNotRun),
    clinitExecCount' = CLASSES.mapBy(_ => 0),
    contextTables' = CONTEXTS.mapBy(_ => Set()),
    contextAllocatedPages' = CONTEXTS.mapBy(_ => Set()),
    spilloverProbes' = Set(),
    clinitProbes' = Set(),
    startedInvocations' = Set(),
    activeAttemptOfContext' = CONTEXTS.mapBy(_ => 0),
    attemptRecords' = ALL_ATTEMPT_KEYS.mapBy(k => emptyAttemptRecord(k / 10, k % 10)),
    spilloverHasUnknownOrigin' = false,
    threads' = THREADS.mapBy(_ => emptyThreadState),
    pooledQueue' = Set(),
    storeLockHolder' = NoHolder,
    consumerLockHolder' = NoHolder,
    contextLockHolder' = NoHolder,
    collector' = emptyCollectorState,
    resetter' = emptyResetterState,
    consumer' = emptyConsumerState,
    nextSnapshotId' = 1,
    pendingSnapshots' = Set(),
    createdSnapshotIds' = Set(),
    resolvedSnapshotIds' = Set(),
    immutableSnapshotHits' = Map(),
    evidenceLog' = Set(),
    allSnapshotsLossless' = true,
    contextCleanInterval' = CONTEXTS.mapBy(_ => true),
    spilloverCleanInterval' = true,
    clinitCleanInterval' = CLASSES.mapBy(_ => true),
    contextExecuted' = CONTEXTS.mapBy(_ => Set()),
    spilloverExecuted' = Set(),
    clinitExecuted' = Set(),
    justCompletedQuiescentReset' = NoReset,
    contextTruth' = CONTEXTS.mapBy(_ => Set()),
    spilloverTruth' = Set(),
    clinitTruth' = Set(),
    deliveredTruth' = Set(),
    executedByInvocation' = INVOCATIONS.mapBy(_ => Set()),
    seenConcurrentContexts' = false,
    seenMultiPageAllocation' = false,
    seenUnhitClassSkipped' = false,
    seenPooledSpilloverAfterEarlierInvEnded' = false,
    seenSpilloverWholeRunFallback' = false,
    seenClinitTriggeredUnderContext' = false,
    seenContextSwitchDuringLockHeld' = false,
    seenLookupDuringDelivery' = false,
    seenCachedWriteAcrossReset' = false,
    seenRacingFlushDuringCollect' = false,
    seenRetryTwoAttempts' = false,
    seenDeliveryKnownLoss' = false,
    seenDeliveryUncertain' = false,
  }

  // =========================================================================
  // Class Slot Registration (getExecutionData under StoreLock)
  // =========================================================================

  action threadRequestLookup(t: ThreadId, cls: ClassId): bool = {
    val st = threads.get(t)
    all {
      THREADS.contains(t),
      CLASSES.contains(cls),
      st.phase == TIdle,
      not(loadedClasses.contains(cls)),
      threads' = threads.put(t, { ...st, phase: TWaitingStore, pendingLookupClass: cls }),
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action threadCompleteLookup(t: ThreadId): bool = {
    val st = threads.get(t)
    val cls = st.pendingLookupClass
    all {
      THREADS.contains(t),
      st.phase == TWaitingStore,
      storeLockHolder == NoHolder,
      loadedClasses' = loadedClasses.union(Set(cls)),
      threads' = threads.put(t, { ...st, phase: TIdle, pendingLookupClass: 0 }),
      seenLookupDuringDelivery' =
        if (consumerLockHolder == SomeHolder(ConsumerActor)) true else seenLookupDuringDelivery,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Invocation / Attempt Lifecycle & Context Switch (ContextLock, leaf lock)
  // =========================================================================

  action startAttempt(inv: InvocationId, att: AttemptId): bool = {
    val key = attemptKey(inv, att)
    val rec = attemptRecords.get(key)
    all {
      JVM1_INVOCATIONS.contains(inv),
      ATTEMPTS.contains(att),
      activeAttemptOfContext.get(inv) == 0,
      rec.outcome == AttemptNotRun,
      (att == 2) implies (attemptRecords.get(attemptKey(inv, 1)).outcome == AttemptFailed),
      not(THREADS.exists(t => threads.get(t).activeContext == SomeCtx(inv))),
      activeAttemptOfContext' = activeAttemptOfContext.put(inv, att),
      startedInvocations' = startedInvocations.union(Set(inv)),
      attemptRecords' = attemptRecords.put(key, { ...rec, outcome: AttemptRunning }),
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Test thread requests ContextLock to switch its active CoverageContext
  // (never while holding StoreLock or ConsumerLock).
  action threadRequestContextSwitch(t: ThreadId, targetCtx: ActiveContext): bool = {
    val st = threads.get(t)
    val canBind: bool =
      match targetCtx {
        | NoContext => true
        | SomeCtx(ctx) =>
          CONTEXTS.contains(ctx)
          and activeAttemptOfContext.get(ctx) > 0
          and THREADS.forall(other =>
            (other != t) implies (
              threads.get(other).activeContext != SomeCtx(ctx)
              and not(
                (threads.get(other).phase == TWaitingContext
                  or threads.get(other).phase == TSwitchingContext)
                and threads.get(other).pendingTargetContext == SomeCtx(ctx)
              )
            )
          )
      }
    all {
      TEST_THREADS.contains(t),
      st.phase == TIdle,
      st.activeContext != targetCtx,
      canBind,
      threads' = threads.put(t, {
        ...st,
        phase: TWaitingContext,
        pendingTargetContext: targetCtx,
      }),
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action threadAcquireContextLock(t: ThreadId): bool = {
    val st = threads.get(t)
    all {
      TEST_THREADS.contains(t),
      st.phase == TWaitingContext,
      contextLockHolder == NoHolder,
      contextLockHolder' = SomeHolder(ThreadActor(t)),
      threads' = threads.put(t, { ...st, phase: TSwitchingContext }),
      seenContextSwitchDuringLockHeld' =
        if (storeLockHolder != NoHolder or consumerLockHolder != NoHolder) true
        else seenContextSwitchDuringLockHeld,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action threadCompleteContextSwitch(t: ThreadId): bool = {
    val st = threads.get(t)
    val nextCtx = st.pendingTargetContext
    val nextThreads = threads.put(t, {
      ...st,
      phase: TIdle,
      activeContext: nextCtx,
      pendingTargetContext: NoContext,
    })
    val bothContextsBound: bool =
      CONTEXTS.forall(ctx =>
        TEST_THREADS.exists(th => nextThreads.get(th).activeContext == SomeCtx(ctx))
      )
    all {
      TEST_THREADS.contains(t),
      st.phase == TSwitchingContext,
      contextLockHolder == SomeHolder(ThreadActor(t)),
      contextLockHolder' = NoHolder,
      threads' = nextThreads,
      seenConcurrentContexts' =
        if (bothContextsBound) true else seenConcurrentContexts,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Normal Method Execution, Paged Table Allocation & Weak-Memory Writes
  // =========================================================================

  // Lock-free getProbes(slot): resolves active context's paged table (allocating
  // page for cls if needed), or routes to Spillover when activeContext == NoContext.
  action threadEnterFrame(t: ThreadId, cls: ClassId): bool = {
    val st = threads.get(t)
    val target: TableTarget =
      match st.activeContext {
        | SomeCtx(ctx) => TargetContext(ctx)
        | NoContext    => TargetSpillover
      }
    val nextPages =
      match st.activeContext {
        | SomeCtx(ctx) =>
          contextAllocatedPages.put(ctx, contextAllocatedPages.get(ctx).union(Set(cls)))
        | NoContext => contextAllocatedPages
      }
    val reachedMultiPage: bool =
      match st.activeContext {
        | SomeCtx(ctx) => nextPages.get(ctx) == CLASSES
        | NoContext    => false
      }
    all {
      TEST_THREADS.contains(t),
      CLASSES.contains(cls),
      st.phase == TIdle or st.phase == TActive,
      loadedClasses.contains(cls),
      clinitStatus.get(cls) != ClinitRunning,
      not(st.cachedRefs.exists(r => r.cls == cls and r.target == target)),
      threads' = threads.put(t, {
        ...st,
        phase: TActive,
        cachedRefs: st.cachedRefs.union(Set({ cls: cls, target: target, beforeReset: false })),
      }),
      contextAllocatedPages' = nextPages,
      collector' = invalidateCollectorIfMatching(collector, target, cls),
      resetter' = invalidateResetterIfActive(resetter),
      justCompletedQuiescentReset' = clearResetMarkerIfAffected(justCompletedQuiescentReset, target, cls),
      seenMultiPageAllocation' =
        if (reachedMultiPage) true else seenMultiPageAllocation,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Buffer a weak-memory BASTORE probe write via a cached boolean[] reference.
  action threadBufferProbeWrite(t: ThreadId, ref: CachedRef, p: ProbeId): bool = {
    val st = threads.get(t)
    val hit: ProbeHit = { cls: ref.cls, probe: p }
    val origin: TrueOrigin =
      match ref.target {
        | TargetContext(ctx) => OriginInvocation(ctx)
        | TargetSpillover    => OriginExternalUnknown
        | TargetClinit       => OriginClinit(ref.cls)
      }
    val bw: BufferedWrite = {
      cls: ref.cls,
      probe: p,
      target: ref.target,
      origin: origin,
    }
    all {
      TEST_THREADS.contains(t),
      PROBES.contains(p),
      st.phase == TActive,
      st.cachedRefs.contains(ref),
      ref.target != TargetClinit,
      threads' = threads.put(t, { ...st, writeBuffer: st.writeBuffer.union(Set(bw)) }),
      contextExecuted' =
        match ref.target {
          | TargetContext(ctx) =>
            contextExecuted.put(ctx, contextExecuted.get(ctx).union(Set(hit)))
          | _ => contextExecuted
        },
      spilloverExecuted' =
        if (ref.target == TargetSpillover) spilloverExecuted.union(Set(hit))
        else spilloverExecuted,
      executedByInvocation' =
        match ref.target {
          | TargetContext(ctx) =>
            executedByInvocation.put(ctx, executedByInvocation.get(ctx).union(Set(hit)))
          | _ => executedByInvocation
        },
      spilloverHasUnknownOrigin' =
        if (ref.target == TargetSpillover) true else spilloverHasUnknownOrigin,
      collector' = invalidateCollectorIfMatching(collector, ref.target, ref.cls),
      resetter' = invalidateResetterIfActive(resetter),
      justCompletedQuiescentReset' = clearResetMarkerIfAffected(justCompletedQuiescentReset, ref.target, ref.cls),
      seenCachedWriteAcrossReset' =
        if (ref.beforeReset) true else seenCachedWriteAcrossReset,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      clinitExecuted' = clinitExecuted,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action threadExitFrame(t: ThreadId): bool = {
    val st = threads.get(t)
    all {
      TEST_THREADS.contains(t),
      st.phase == TActive,
      threads' = threads.put(t, { ...st, phase: TIdle, cachedRefs: Set() }),
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Pooled Background Worker (No active context -> global Spillover bucket)
  // =========================================================================

  action submitPooledTask(t: ThreadId, cls: ClassId, p: ProbeId): bool = {
    val st = threads.get(t)
    val originInv: InvocationId =
      match st.activeContext {
        | SomeCtx(ctx) => ctx
        | NoContext    => 0
      }
    val task: PooledTask = { originInv: originInv, cls: cls, probe: p }
    all {
      TEST_THREADS.contains(t),
      CLASSES.contains(cls),
      PROBES.contains(p),
      st.phase == TActive,
      originInv > 0,
      pooledQueue.size() < 2,
      not(pooledQueue.contains(task)),
      pooledQueue' = pooledQueue.union(Set(task)),
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Worker executes a queued task without an active context -> routes hit to
  // global Spillover (never mutating any per-context Probe table).
  action workerExecutePooledTask(task: PooledTask): bool = {
    val wst = threads.get(WORKER_THREAD)
    val hit: ProbeHit = { cls: task.cls, probe: task.probe }
    val bw: BufferedWrite = {
      cls: task.cls,
      probe: task.probe,
      target: TargetSpillover,
      origin: OriginInvocation(task.originInv),
    }
    val originEnded: bool = activeAttemptOfContext.get(task.originInv) == 0
    all {
      pooledQueue.contains(task),
      loadedClasses.contains(task.cls),
      clinitStatus.get(task.cls) != ClinitRunning,
      wst.phase == TIdle,
      wst.activeContext == NoContext,
      pooledQueue' = pooledQueue.exclude(Set(task)),
      threads' = threads.put(WORKER_THREAD, {
        ...wst,
        writeBuffer: wst.writeBuffer.union(Set(bw)),
      }),
      spilloverExecuted' = spilloverExecuted.union(Set(hit)),
      executedByInvocation' = executedByInvocation.put(
        task.originInv,
        executedByInvocation.get(task.originInv).union(Set(hit))
      ),
      collector' = invalidateCollectorIfMatching(collector, TargetSpillover, task.cls),
      resetter' = invalidateResetterIfActive(resetter),
      justCompletedQuiescentReset' = clearResetMarkerIfAffected(justCompletedQuiescentReset, TargetSpillover, task.cls),
      seenPooledSpilloverAfterEarlierInvEnded' =
        if (originEnded) true else seenPooledSpilloverAfterEarlierInvEnded,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      clinitExecuted' = clinitExecuted,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // One-Time Class Initialization (<clinit> -> Shared execution evidence)
  // =========================================================================

  action threadStartClinit(t: ThreadId, cls: ClassId): bool = {
    val st = threads.get(t)
    all {
      THREADS.contains(t),
      CLASSES.contains(cls),
      st.phase == TIdle,
      loadedClasses.contains(cls),
      clinitStatus.get(cls) == ClinitNotRun,
      clinitStatus' = clinitStatus.put(cls, ClinitRunning),
      clinitExecCount' = clinitExecCount.put(cls, clinitExecCount.get(cls) + 1),
      threads' = threads.put(t, { ...st, phase: TInClinit, clinitClass: cls }),
      collector' = invalidateCollectorIfMatching(collector, TargetClinit, cls),
      resetter' = invalidateResetterIfActive(resetter),
      justCompletedQuiescentReset' = clearResetMarkerIfAffected(justCompletedQuiescentReset, TargetClinit, cls),
      seenClinitTriggeredUnderContext' =
        if (st.activeContext != NoContext) true else seenClinitTriggeredUnderContext,
      loadedClasses' = loadedClasses,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Probe hit inside <clinit> always targets clinitProbes (Shared execution
  // evidence), never the calling thread's context table and never Spillover.
  action threadBufferClinitProbe(t: ThreadId, p: ProbeId): bool = {
    val st = threads.get(t)
    val cls = st.clinitClass
    val hit: ProbeHit = { cls: cls, probe: p }
    val bw: BufferedWrite = {
      cls: cls,
      probe: p,
      target: TargetClinit,
      origin: OriginClinit(cls),
    }
    all {
      THREADS.contains(t),
      PROBES.contains(p),
      st.phase == TInClinit,
      threads' = threads.put(t, { ...st, writeBuffer: st.writeBuffer.union(Set(bw)) }),
      clinitExecuted' = clinitExecuted.union(Set(hit)),
      collector' = invalidateCollectorIfMatching(collector, TargetClinit, cls),
      resetter' = invalidateResetterIfActive(resetter),
      justCompletedQuiescentReset' = clearResetMarkerIfAffected(justCompletedQuiescentReset, TargetClinit, cls),
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action threadFinishClinit(t: ThreadId): bool = {
    val st = threads.get(t)
    val cls = st.clinitClass
    all {
      THREADS.contains(t),
      st.phase == TInClinit,
      clinitStatus' = clinitStatus.put(cls, ClinitDone),
      threads' = threads.put(t, { ...st, phase: TIdle, clinitClass: 0 }),
      loadedClasses' = loadedClasses,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Weak-Memory Write Buffer Flush (Lock-Free, May Race with Collect/Reset)
  // =========================================================================

  action threadFlushProbeWrite(t: ThreadId, bw: BufferedWrite): bool = {
    val st = threads.get(t)
    val hit: ProbeHit = { cls: bw.cls, probe: bw.probe }
    val th: TruthHit = { cls: bw.cls, probe: bw.probe, origin: bw.origin }
    val racingCollect: bool = isCollectorActiveFor(collector, bw.target, bw.cls)
    all {
      THREADS.contains(t),
      st.writeBuffer.contains(bw),
      threads' = threads.put(t, { ...st, writeBuffer: st.writeBuffer.exclude(Set(bw)) }),
      contextTables' =
        match bw.target {
          | TargetContext(ctx) =>
            contextTables.put(ctx, contextTables.get(ctx).union(Set(hit)))
          | _ => contextTables
        },
      contextTruth' =
        match bw.target {
          | TargetContext(ctx) =>
            contextTruth.put(ctx, contextTruth.get(ctx).union(Set(th)))
          | _ => contextTruth
        },
      spilloverProbes' =
        if (bw.target == TargetSpillover) spilloverProbes.union(Set(hit))
        else spilloverProbes,
      spilloverTruth' =
        if (bw.target == TargetSpillover) spilloverTruth.union(Set(th))
        else spilloverTruth,
      clinitProbes' =
        if (bw.target == TargetClinit) clinitProbes.union(Set(hit))
        else clinitProbes,
      clinitTruth' =
        if (bw.target == TargetClinit) clinitTruth.union(Set(th))
        else clinitTruth,
      collector' = invalidateCollectorIfMatching(collector, bw.target, bw.cls),
      resetter' = invalidateResetterIfActive(resetter),
      justCompletedQuiescentReset' = clearResetMarkerIfAffected(justCompletedQuiescentReset, bw.target, bw.cls),
      seenRacingFlushDuringCollect' =
        if (racingCollect) true else seenRacingFlushDuringCollect,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextAllocatedPages' = contextAllocatedPages,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Fused collectHitsAndReset (Context Table, Spillover, or <clinit>)
  // =========================================================================

  action collectRequest(
    kind: CollectKind,
    finishAttempt: bool,
    passed: bool,
    widenToRun: bool
  ): bool = {
    val validKind: bool =
      match kind {
        | CollectContext(ctx) =>
          CONTEXTS.contains(ctx)
          and (not(finishAttempt) or activeAttemptOfContext.get(ctx) > 0)
        | CollectSpillover =>
          not(finishAttempt)
        | CollectClinit(cls) =>
          CLASSES.contains(cls)
          and not(finishAttempt)
          and loadedClasses.contains(cls)
          and clinitStatus.get(cls) == ClinitDone
        | CollectNone => false
      }
    all {
      collector.phase == CIdle,
      nextSnapshotId <= MAX_SNAPSHOTS,
      validKind,
      collector' = {
        ...emptyCollectorState,
        phase: CWaitingStore,
        kind: kind,
        finishAttempt: finishAttempt,
        passed: passed,
        widenToRun: widenToRun,
      },
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action collectAcquireStoreLock: bool = {
    val nextCollector: CollectorState =
      match collector.kind {
        | CollectContext(_) =>
          { ...collector, phase: CWaitingContext }
        | CollectSpillover =>
          {
            ...collector,
            phase: CScanning,
            remainingClasses: loadedClasses,
            wasQuiescent: isSpilloverQuiescent(threads),
            fromCleanInterval: spilloverCleanInterval,
            visibleAtStart: spilloverProbes,
            executedAtStart: spilloverExecuted,
          }
        | CollectClinit(cls) =>
          {
            ...collector,
            phase: CScanning,
            remainingClasses: Set(cls),
            wasQuiescent: isClinitQuiescent(cls, threads),
            fromCleanInterval: clinitCleanInterval.get(cls),
            visibleAtStart: clinitProbes.filter(h => h.cls == cls),
            executedAtStart: clinitExecuted.filter(h => h.cls == cls),
          }
        | CollectNone => collector
      }
    all {
      collector.phase == CWaitingStore,
      storeLockHolder == NoHolder,
      storeLockHolder' = SomeHolder(CollectorActor),
      collector' = nextCollector,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Strict lock hierarchy: Collector holds StoreLock (rank 2) then acquires
  // ContextLock (rank 3) when collecting a per-context paged table.
  action collectAcquireContextLock: bool = {
    val ctx: ContextId =
      match collector.kind {
        | CollectContext(c) => c
        | _ => 1
      }
    all {
      collector.phase == CWaitingContext,
      storeLockHolder == SomeHolder(CollectorActor),
      contextLockHolder == NoHolder,
      contextLockHolder' = SomeHolder(CollectorActor),
      collector' = {
        ...collector,
        phase: CScanning,
        remainingClasses: loadedClasses,
        wasQuiescent: isContextQuiescent(ctx, threads),
        fromCleanInterval: contextCleanInterval.get(ctx),
        visibleAtStart: contextTables.get(ctx),
        executedAtStart: contextExecuted.get(ctx),
      },
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action collectScanClass(cls: ClassId): bool = {
    val targetHits: Set[ProbeHit] =
      match collector.kind {
        | CollectContext(ctx) => contextTables.get(ctx).filter(h => h.cls == cls)
        | CollectSpillover    => spilloverProbes.filter(h => h.cls == cls)
        | CollectClinit(_)    => clinitProbes.filter(h => h.cls == cls)
        | CollectNone         => Set()
      }
    val targetTruth: Set[TruthHit] =
      match collector.kind {
        | CollectContext(ctx) => contextTruth.get(ctx).filter(th => th.cls == cls)
        | CollectSpillover    => spilloverTruth.filter(th => th.cls == cls)
        | CollectClinit(_)    => clinitTruth.filter(th => th.cls == cls)
        | CollectNone         => Set()
      }
    val hasHits: bool = targetHits.size() > 0
    all {
      collector.phase == CScanning,
      collector.remainingClasses.contains(cls),
      storeLockHolder == SomeHolder(CollectorActor),
      collector' = if (hasHits) {
        {
          ...collector,
          phase: CClearing,
          clearingClass: cls,
          capturedHits: collector.capturedHits.union(targetHits),
          capturedTruth: collector.capturedTruth.union(targetTruth),
        }
      } else {
        {
          ...collector,
          remainingClasses: collector.remainingClasses.exclude(Set(cls)),
        }
      },
      seenUnhitClassSkipped' = if (not(hasHits)) true else seenUnhitClassSkipped,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action collectClearClass: bool = {
    val cls = collector.clearingClass
    val target = targetOfCollectKind(collector.kind)
    all {
      collector.phase == CClearing,
      storeLockHolder == SomeHolder(CollectorActor),
      contextTables' =
        match collector.kind {
          | CollectContext(ctx) =>
            contextTables.put(ctx, contextTables.get(ctx).filter(h => h.cls != cls))
          | _ => contextTables
        },
      contextTruth' =
        match collector.kind {
          | CollectContext(ctx) =>
            contextTruth.put(ctx, contextTruth.get(ctx).filter(th => th.cls != cls))
          | _ => contextTruth
        },
      spilloverProbes' =
        if (collector.kind == CollectSpillover) spilloverProbes.filter(h => h.cls != cls)
        else spilloverProbes,
      spilloverTruth' =
        if (collector.kind == CollectSpillover) spilloverTruth.filter(th => th.cls != cls)
        else spilloverTruth,
      clinitProbes' =
        match collector.kind {
          | CollectClinit(_) => clinitProbes.filter(h => h.cls != cls)
          | _ => clinitProbes
        },
      clinitTruth' =
        match collector.kind {
          | CollectClinit(_) => clinitTruth.filter(th => th.cls != cls)
          | _ => clinitTruth
        },
      threads' = markCachedBeforeResetForTargetClass(threads, target, cls),
      collector' = {
        ...collector,
        phase: CScanning,
        clearingClass: 0,
        remainingClasses: collector.remainingClasses.exclude(Set(cls)),
      },
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextAllocatedPages' = contextAllocatedPages,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      attemptRecords' = attemptRecords,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      consumerLockHolder' = consumerLockHolder,
      contextLockHolder' = contextLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      evidenceLog' = evidenceLog,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action collectFinishAndReleaseLock: bool = {
    val target = targetOfCollectKind(collector.kind)
    val losslessOk: bool =
      (collector.wasQuiescent implies (collector.capturedHits == collector.visibleAtStart))
      and ((collector.wasQuiescent and collector.fromCleanInterval) implies (collector.capturedHits == collector.executedAtStart))
    val narrowJustified: bool =
      not(collector.widenToRun)
      and not(spilloverHasUnknownOrigin)
      and startedInvocations.size() > 0
    val spillScope: UncertaintyScope =
      computeSpilloverScope(startedInvocations, narrowJustified)
    val attr: Attribution =
      match collector.kind {
        | CollectContext(ctx) => DirectAttribution(ctx)
        | CollectSpillover    => UnresolvedSpillover(spillScope)
        | CollectClinit(cls)  => SharedClinitAttribution(cls)
        | CollectNone         => UnresolvedSpillover(ScopeRun)
      }
    val affScope: UncertaintyScope =
      match collector.kind {
        | CollectContext(ctx) => ScopeInvocation(ctx)
        | CollectSpillover    => spillScope
        | CollectClinit(_)    => ScopeJvm
        | CollectNone         => ScopeRun
      }
    val attKeyOpt: AttemptKey =
      match collector.kind {
        | CollectContext(ctx) =>
          val curAtt = activeAttemptOfContext.get(ctx)
          if (curAtt > 0) attemptKey(ctx, curAtt) else 0
        | _ => 0
      }
    val finishingRetry: bool =
      match collector.kind {
        | CollectContext(ctx) =>
          collector.finishAttempt and activeAttemptOfContext.get(ctx) == 2
        | _ => false
      }
    val snap: PendingSnapshot = {
      id: nextSnapshotId,
      target: target,
      attemptKeyOpt: attKeyOpt,
      hits: collector.capturedHits,
      attribution: attr,
      affectedScope: affScope,
      wasQuiescent: collector.wasQuiescent,
      losslessOk: losslessOk,
      startedAtCollect: startedInvocations,
      narrowJustified: if (collector.kind == CollectSpillover) narrowJustified else true,
      truthHits: collector.capturedTruth,
    }
    val nextAttemptRecords =
      match collector.kind {
        | CollectContext(ctx) =>
          val curAtt = activeAttemptOfContext.get(ctx)
          if (collector.finishAttempt and curAtt > 0) {
            val k = attemptKey(ctx, curAtt)
            val rec = attemptRecords.get(k)
            attemptRecords.put(k, {
              ...rec,
              outcome: if (collector.passed) AttemptPassed else AttemptFailed,
            })
          } else {
            attemptRecords
          }
        | _ => attemptRecords
      }
    val nextActiveAttempt =
      match collector.kind {
        | CollectContext(ctx) =>
          if (collector.finishAttempt and activeAttemptOfContext.get(ctx) > 0) {
            activeAttemptOfContext.put(ctx, 0)
          } else {
            activeAttemptOfContext
          }
        | _ => activeAttemptOfContext
      }
    all {
      collector.phase == CScanning,
      collector.remainingClasses == Set(),
      storeLockHolder == SomeHolder(CollectorActor),
      storeLockHolder' = NoHolder,
      contextLockHolder' =
        if (contextLockHolder == SomeHolder(CollectorActor)) NoHolder else contextLockHolder,
      collector' = emptyCollectorState,
      threads' = markCachedBeforeResetForTarget(threads, target),
      attemptRecords' = nextAttemptRecords,
      activeAttemptOfContext' = nextActiveAttempt,
      nextSnapshotId' = nextSnapshotId + 1,
      pendingSnapshots' = pendingSnapshots.union(Set(snap)),
      createdSnapshotIds' = createdSnapshotIds.union(Set(snap.id)),
      immutableSnapshotHits' = immutableSnapshotHits.put(snap.id, snap.hits),
      allSnapshotsLossless' = if (losslessOk) allSnapshotsLossless else false,
      contextCleanInterval' =
        match collector.kind {
          | CollectContext(ctx) => contextCleanInterval.put(ctx, collector.wasQuiescent)
          | _ => contextCleanInterval
        },
      spilloverCleanInterval' =
        if (collector.kind == CollectSpillover) collector.wasQuiescent
        else spilloverCleanInterval,
      clinitCleanInterval' =
        match collector.kind {
          | CollectClinit(cls) => clinitCleanInterval.put(cls, collector.wasQuiescent)
          | _ => clinitCleanInterval
        },
      contextExecuted' =
        match collector.kind {
          | CollectContext(ctx) => contextExecuted.put(ctx, Set())
          | _ => contextExecuted
        },
      spilloverExecuted' =
        if (collector.kind == CollectSpillover) Set() else spilloverExecuted,
      clinitExecuted' =
        match collector.kind {
          | CollectClinit(cls) => clinitExecuted.filter(h => h.cls != cls)
          | _ => clinitExecuted
        },
      spilloverHasUnknownOrigin' =
        if (collector.kind == CollectSpillover and collector.wasQuiescent) false
        else spilloverHasUnknownOrigin,
      justCompletedQuiescentReset' =
        if (collector.wasQuiescent) resetTargetOfCollectKind(collector.kind) else NoReset,
      seenSpilloverWholeRunFallback' =
        if (collector.kind == CollectSpillover and spillScope == ScopeRun) true
        else seenSpilloverWholeRunFallback,
      seenRetryTwoAttempts' =
        if (finishingRetry) true else seenRetryTwoAttempts,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      pooledQueue' = pooledQueue,
      consumerLockHolder' = consumerLockHolder,
      resetter' = resetter,
      consumer' = consumer,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Standalone reset() Across All Live Probe Tables
  // =========================================================================

  action resetRequestLock: bool = all {
    resetter.phase == RIdle,
    resetter' = { ...resetter, phase: RWaitingStore },
    loadedClasses' = loadedClasses,
    clinitStatus' = clinitStatus,
    clinitExecCount' = clinitExecCount,
    contextTables' = contextTables,
    contextAllocatedPages' = contextAllocatedPages,
    spilloverProbes' = spilloverProbes,
    clinitProbes' = clinitProbes,
    startedInvocations' = startedInvocations,
    activeAttemptOfContext' = activeAttemptOfContext,
    attemptRecords' = attemptRecords,
    spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
    threads' = threads,
    pooledQueue' = pooledQueue,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    contextLockHolder' = contextLockHolder,
    collector' = collector,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    evidenceLog' = evidenceLog,
    allSnapshotsLossless' = allSnapshotsLossless,
    contextCleanInterval' = contextCleanInterval,
    spilloverCleanInterval' = spilloverCleanInterval,
    clinitCleanInterval' = clinitCleanInterval,
    contextExecuted' = contextExecuted,
    spilloverExecuted' = spilloverExecuted,
    clinitExecuted' = clinitExecuted,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    contextTruth' = contextTruth,
    spilloverTruth' = spilloverTruth,
    clinitTruth' = clinitTruth,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentContexts' = seenConcurrentContexts,
    seenMultiPageAllocation' = seenMultiPageAllocation,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
    seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
    seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
    seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
    seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  action resetAcquireLock: bool = all {
    resetter.phase == RWaitingStore,
    storeLockHolder == NoHolder,
    storeLockHolder' = SomeHolder(ResetterActor),
    resetter' = { phase: RResetting, wasQuiescent: isAllQuiescent(threads) },
    loadedClasses' = loadedClasses,
    clinitStatus' = clinitStatus,
    clinitExecCount' = clinitExecCount,
    contextTables' = contextTables,
    contextAllocatedPages' = contextAllocatedPages,
    spilloverProbes' = spilloverProbes,
    clinitProbes' = clinitProbes,
    startedInvocations' = startedInvocations,
    activeAttemptOfContext' = activeAttemptOfContext,
    attemptRecords' = attemptRecords,
    spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
    threads' = threads,
    pooledQueue' = pooledQueue,
    consumerLockHolder' = consumerLockHolder,
    contextLockHolder' = contextLockHolder,
    collector' = collector,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    evidenceLog' = evidenceLog,
    allSnapshotsLossless' = allSnapshotsLossless,
    contextCleanInterval' = contextCleanInterval,
    spilloverCleanInterval' = spilloverCleanInterval,
    clinitCleanInterval' = clinitCleanInterval,
    contextExecuted' = contextExecuted,
    spilloverExecuted' = spilloverExecuted,
    clinitExecuted' = clinitExecuted,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    contextTruth' = contextTruth,
    spilloverTruth' = spilloverTruth,
    clinitTruth' = clinitTruth,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentContexts' = seenConcurrentContexts,
    seenMultiPageAllocation' = seenMultiPageAllocation,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
    seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
    seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
    seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
    seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  action resetClearAndReleaseLock: bool = all {
    resetter.phase == RResetting,
    storeLockHolder == SomeHolder(ResetterActor),
    storeLockHolder' = NoHolder,
    resetter' = emptyResetterState,
    contextTables' = CONTEXTS.mapBy(_ => Set()),
    spilloverProbes' = Set(),
    clinitProbes' = Set(),
    contextTruth' = CONTEXTS.mapBy(_ => Set()),
    spilloverTruth' = Set(),
    clinitTruth' = Set(),
    threads' = markAllCachedBeforeReset(threads),
    contextCleanInterval' = CONTEXTS.mapBy(_ => resetter.wasQuiescent),
    spilloverCleanInterval' = resetter.wasQuiescent,
    clinitCleanInterval' = CLASSES.mapBy(_ => resetter.wasQuiescent),
    contextExecuted' = CONTEXTS.mapBy(_ => Set()),
    spilloverExecuted' = Set(),
    clinitExecuted' = Set(),
    spilloverHasUnknownOrigin' = if (resetter.wasQuiescent) false else spilloverHasUnknownOrigin,
    justCompletedQuiescentReset' = if (resetter.wasQuiescent) ResetAll else NoReset,
    loadedClasses' = loadedClasses,
    clinitStatus' = clinitStatus,
    clinitExecCount' = clinitExecCount,
    contextAllocatedPages' = contextAllocatedPages,
    startedInvocations' = startedInvocations,
    activeAttemptOfContext' = activeAttemptOfContext,
    attemptRecords' = attemptRecords,
    pooledQueue' = pooledQueue,
    consumerLockHolder' = consumerLockHolder,
    contextLockHolder' = contextLockHolder,
    collector' = collector,
    consumer' = consumer,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    evidenceLog' = evidenceLog,
    allSnapshotsLossless' = allSnapshotsLossless,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentContexts' = seenConcurrentContexts,
    seenMultiPageAllocation' = seenMultiPageAllocation,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
    seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
    seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
    seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
    seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  // =========================================================================
  // Snapshot Delivery Actions (Outside StoreLock, under ConsumerLock)
  // =========================================================================

  action consumerStartDelivery(snap: PendingSnapshot): bool = all {
    consumer.phase == ConsIdle,
    consumerLockHolder == NoHolder,
    pendingSnapshots.contains(snap),
    consumerLockHolder' = SomeHolder(ConsumerActor),
    consumer' = { phase: ConsBusy, activeSnap: snap, lookupClass: 0 },
    loadedClasses' = loadedClasses,
    clinitStatus' = clinitStatus,
    clinitExecCount' = clinitExecCount,
    contextTables' = contextTables,
    contextAllocatedPages' = contextAllocatedPages,
    spilloverProbes' = spilloverProbes,
    clinitProbes' = clinitProbes,
    startedInvocations' = startedInvocations,
    activeAttemptOfContext' = activeAttemptOfContext,
    attemptRecords' = attemptRecords,
    spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
    threads' = threads,
    pooledQueue' = pooledQueue,
    storeLockHolder' = storeLockHolder,
    contextLockHolder' = contextLockHolder,
    collector' = collector,
    resetter' = resetter,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    evidenceLog' = evidenceLog,
    allSnapshotsLossless' = allSnapshotsLossless,
    contextCleanInterval' = contextCleanInterval,
    spilloverCleanInterval' = spilloverCleanInterval,
    clinitCleanInterval' = clinitCleanInterval,
    contextExecuted' = contextExecuted,
    spilloverExecuted' = spilloverExecuted,
    clinitExecuted' = clinitExecuted,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    contextTruth' = contextTruth,
    spilloverTruth' = spilloverTruth,
    clinitTruth' = clinitTruth,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentContexts' = seenConcurrentContexts,
    seenMultiPageAllocation' = seenMultiPageAllocation,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
    seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
    seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
    seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
    seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  // Consumer callback may trigger getExecutionData(cls) under ConsumerLock
  // (rank 1 -> rank 2: ConsumerLock -> StoreLock, strictly acyclic).
  action consumerRequestLookup(cls: ClassId): bool = all {
    CLASSES.contains(cls),
    consumer.phase == ConsBusy,
    consumerLockHolder == SomeHolder(ConsumerActor),
    not(loadedClasses.contains(cls)),
    consumer' = { ...consumer, phase: ConsWaitingStore, lookupClass: cls },
    loadedClasses' = loadedClasses,
    clinitStatus' = clinitStatus,
    clinitExecCount' = clinitExecCount,
    contextTables' = contextTables,
    contextAllocatedPages' = contextAllocatedPages,
    spilloverProbes' = spilloverProbes,
    clinitProbes' = clinitProbes,
    startedInvocations' = startedInvocations,
    activeAttemptOfContext' = activeAttemptOfContext,
    attemptRecords' = attemptRecords,
    spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
    threads' = threads,
    pooledQueue' = pooledQueue,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    contextLockHolder' = contextLockHolder,
    collector' = collector,
    resetter' = resetter,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    evidenceLog' = evidenceLog,
    allSnapshotsLossless' = allSnapshotsLossless,
    contextCleanInterval' = contextCleanInterval,
    spilloverCleanInterval' = spilloverCleanInterval,
    clinitCleanInterval' = clinitCleanInterval,
    contextExecuted' = contextExecuted,
    spilloverExecuted' = spilloverExecuted,
    clinitExecuted' = clinitExecuted,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    contextTruth' = contextTruth,
    spilloverTruth' = spilloverTruth,
    clinitTruth' = clinitTruth,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentContexts' = seenConcurrentContexts,
    seenMultiPageAllocation' = seenMultiPageAllocation,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
    seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
    seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
    seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
    seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
    seenLookupDuringDelivery' = seenLookupDuringDelivery,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  action consumerCompleteLookup: bool = all {
    consumer.phase == ConsWaitingStore,
    consumerLockHolder == SomeHolder(ConsumerActor),
    storeLockHolder == NoHolder,
    loadedClasses' = loadedClasses.union(Set(consumer.lookupClass)),
    consumer' = { ...consumer, phase: ConsBusy, lookupClass: 0 },
    seenLookupDuringDelivery' = true,
    clinitStatus' = clinitStatus,
    clinitExecCount' = clinitExecCount,
    contextTables' = contextTables,
    contextAllocatedPages' = contextAllocatedPages,
    spilloverProbes' = spilloverProbes,
    clinitProbes' = clinitProbes,
    startedInvocations' = startedInvocations,
    activeAttemptOfContext' = activeAttemptOfContext,
    attemptRecords' = attemptRecords,
    spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
    threads' = threads,
    pooledQueue' = pooledQueue,
    storeLockHolder' = storeLockHolder,
    consumerLockHolder' = consumerLockHolder,
    contextLockHolder' = contextLockHolder,
    collector' = collector,
    resetter' = resetter,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    immutableSnapshotHits' = immutableSnapshotHits,
    evidenceLog' = evidenceLog,
    allSnapshotsLossless' = allSnapshotsLossless,
    contextCleanInterval' = contextCleanInterval,
    spilloverCleanInterval' = spilloverCleanInterval,
    clinitCleanInterval' = clinitCleanInterval,
    contextExecuted' = contextExecuted,
    spilloverExecuted' = spilloverExecuted,
    clinitExecuted' = clinitExecuted,
    justCompletedQuiescentReset' = justCompletedQuiescentReset,
    contextTruth' = contextTruth,
    spilloverTruth' = spilloverTruth,
    clinitTruth' = clinitTruth,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentContexts' = seenConcurrentContexts,
    seenMultiPageAllocation' = seenMultiPageAllocation,
    seenUnhitClassSkipped' = seenUnhitClassSkipped,
    seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
    seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
    seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
    seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
    seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
    seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  action consumerFinishSuccess: bool = {
    val snap = consumer.activeSnap
    val comp: Completeness = if (snap.wasQuiescent) Complete else Unknown
    val rec: EvidenceRecord = {
      id: snap.id,
      target: snap.target,
      attemptKeyOpt: snap.attemptKeyOpt,
      hits: snap.hits,
      attribution: snap.attribution,
      affectedScope: snap.affectedScope,
      outcome: DeliveredOk,
      completeness: comp,
      wasQuiescent: snap.wasQuiescent,
      startedAtCollect: snap.startedAtCollect,
      narrowJustified: snap.narrowJustified,
    }
    val nextAttemptRecords =
      if (snap.attemptKeyOpt > 0) {
        val oldRec = attemptRecords.get(snap.attemptKeyOpt)
        attemptRecords.put(snap.attemptKeyOpt, {
          ...oldRec,
          directHits: oldRec.directHits.union(snap.hits),
          reported: true,
          completeness: mergeCompleteness(oldRec.completeness, comp, oldRec.reported),
        })
      } else {
        attemptRecords
      }
    all {
      consumer.phase == ConsBusy,
      consumerLockHolder == SomeHolder(ConsumerActor),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(Set(snap.id)),
      evidenceLog' = evidenceLog.union(Set(rec)),
      attemptRecords' = nextAttemptRecords,
      deliveredTruth' = deliveredTruth.union(snap.truthHits),
      consumerLockHolder' = NoHolder,
      consumer' = emptyConsumerState,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action consumerFailKnownLoss: bool = {
    val snap = consumer.activeSnap
    val rec: EvidenceRecord = {
      id: snap.id,
      target: snap.target,
      attemptKeyOpt: snap.attemptKeyOpt,
      hits: snap.hits,
      attribution: snap.attribution,
      affectedScope: snap.affectedScope,
      outcome: FailedKnownLoss,
      completeness: Incomplete,
      wasQuiescent: snap.wasQuiescent,
      startedAtCollect: snap.startedAtCollect,
      narrowJustified: snap.narrowJustified,
    }
    val nextAttemptRecords =
      if (snap.attemptKeyOpt > 0) {
        val oldRec = attemptRecords.get(snap.attemptKeyOpt)
        attemptRecords.put(snap.attemptKeyOpt, {
          ...oldRec,
          reported: true,
          completeness: mergeCompleteness(oldRec.completeness, Incomplete, oldRec.reported),
        })
      } else {
        attemptRecords
      }
    all {
      consumer.phase == ConsBusy,
      consumerLockHolder == SomeHolder(ConsumerActor),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(Set(snap.id)),
      evidenceLog' = evidenceLog.union(Set(rec)),
      attemptRecords' = nextAttemptRecords,
      consumerLockHolder' = NoHolder,
      consumer' = emptyConsumerState,
      seenDeliveryKnownLoss' = true,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action consumerFailUncertain: bool = {
    val snap = consumer.activeSnap
    val rec: EvidenceRecord = {
      id: snap.id,
      target: snap.target,
      attemptKeyOpt: snap.attemptKeyOpt,
      hits: snap.hits,
      attribution: snap.attribution,
      affectedScope: snap.affectedScope,
      outcome: FailedUncertain,
      completeness: Unknown,
      wasQuiescent: snap.wasQuiescent,
      startedAtCollect: snap.startedAtCollect,
      narrowJustified: snap.narrowJustified,
    }
    val nextAttemptRecords =
      if (snap.attemptKeyOpt > 0) {
        val oldRec = attemptRecords.get(snap.attemptKeyOpt)
        attemptRecords.put(snap.attemptKeyOpt, {
          ...oldRec,
          reported: true,
          completeness: mergeCompleteness(oldRec.completeness, Unknown, oldRec.reported),
        })
      } else {
        attemptRecords
      }
    all {
      consumer.phase == ConsBusy,
      consumerLockHolder == SomeHolder(ConsumerActor),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(Set(snap.id)),
      evidenceLog' = evidenceLog.union(Set(rec)),
      attemptRecords' = nextAttemptRecords,
      consumerLockHolder' = NoHolder,
      consumer' = emptyConsumerState,
      seenDeliveryUncertain' = true,
      loadedClasses' = loadedClasses,
      clinitStatus' = clinitStatus,
      clinitExecCount' = clinitExecCount,
      contextTables' = contextTables,
      contextAllocatedPages' = contextAllocatedPages,
      spilloverProbes' = spilloverProbes,
      clinitProbes' = clinitProbes,
      startedInvocations' = startedInvocations,
      activeAttemptOfContext' = activeAttemptOfContext,
      spilloverHasUnknownOrigin' = spilloverHasUnknownOrigin,
      threads' = threads,
      pooledQueue' = pooledQueue,
      storeLockHolder' = storeLockHolder,
      contextLockHolder' = contextLockHolder,
      collector' = collector,
      resetter' = resetter,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      immutableSnapshotHits' = immutableSnapshotHits,
      allSnapshotsLossless' = allSnapshotsLossless,
      contextCleanInterval' = contextCleanInterval,
      spilloverCleanInterval' = spilloverCleanInterval,
      clinitCleanInterval' = clinitCleanInterval,
      contextExecuted' = contextExecuted,
      spilloverExecuted' = spilloverExecuted,
      clinitExecuted' = clinitExecuted,
      justCompletedQuiescentReset' = justCompletedQuiescentReset,
      contextTruth' = contextTruth,
      spilloverTruth' = spilloverTruth,
      clinitTruth' = clinitTruth,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentContexts' = seenConcurrentContexts,
      seenMultiPageAllocation' = seenMultiPageAllocation,
      seenUnhitClassSkipped' = seenUnhitClassSkipped,
      seenPooledSpilloverAfterEarlierInvEnded' = seenPooledSpilloverAfterEarlierInvEnded,
      seenSpilloverWholeRunFallback' = seenSpilloverWholeRunFallback,
      seenClinitTriggeredUnderContext' = seenClinitTriggeredUnderContext,
      seenContextSwitchDuringLockHeld' = seenContextSwitchDuringLockHeld,
      seenLookupDuringDelivery' = seenLookupDuringDelivery,
      seenCachedWriteAcrossReset' = seenCachedWriteAcrossReset,
      seenRacingFlushDuringCollect' = seenRacingFlushDuringCollect,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    }
  }

  // =========================================================================
  // Step Relation
  // =========================================================================

  action step: bool = any {
    {
      nondet t = THREADS.oneOf()
      nondet cls = CLASSES.oneOf()
      threadRequestLookup(t, cls)
    },
    {
      nondet t = THREADS.oneOf()
      threadCompleteLookup(t)
    },
    {
      nondet inv = JVM1_INVOCATIONS.oneOf()
      nondet att = ATTEMPTS.oneOf()
      startAttempt(inv, att)
    },
    {
      nondet t = TEST_THREADS.oneOf()
      nondet targetCtx = Set(NoContext, SomeCtx(1), SomeCtx(2)).oneOf()
      threadRequestContextSwitch(t, targetCtx)
    },
    {
      nondet t = TEST_THREADS.oneOf()
      threadAcquireContextLock(t)
    },
    {
      nondet t = TEST_THREADS.oneOf()
      threadCompleteContextSwitch(t)
    },
    {
      nondet t = TEST_THREADS.oneOf()
      nondet cls = CLASSES.oneOf()
      threadEnterFrame(t, cls)
    },
    {
      nondet t = TEST_THREADS.oneOf()
      val refs = threads.get(t).cachedRefs
      all {
        refs.size() > 0,
        {
          nondet ref = refs.oneOf()
          nondet p = PROBES.oneOf()
          threadBufferProbeWrite(t, ref, p)
        },
      }
    },
    {
      nondet t = TEST_THREADS.oneOf()
      threadExitFrame(t)
    },
    {
      nondet t = TEST_THREADS.oneOf()
      nondet cls = CLASSES.oneOf()
      nondet p = PROBES.oneOf()
      submitPooledTask(t, cls, p)
    },
    {
      all {
        pooledQueue.size() > 0,
        {
          nondet task = pooledQueue.oneOf()
          workerExecutePooledTask(task)
        },
      }
    },
    {
      nondet t = THREADS.oneOf()
      nondet cls = CLASSES.oneOf()
      threadStartClinit(t, cls)
    },
    {
      nondet t = THREADS.oneOf()
      nondet p = PROBES.oneOf()
      threadBufferClinitProbe(t, p)
    },
    {
      nondet t = THREADS.oneOf()
      threadFinishClinit(t)
    },
    {
      nondet t = THREADS.oneOf()
      val buf = threads.get(t).writeBuffer
      all {
        buf.size() > 0,
        {
          nondet bw = buf.oneOf()
          threadFlushProbeWrite(t, bw)
        },
      }
    },
    {
      nondet ctx = CONTEXTS.oneOf()
      nondet finishAttempt = Set(true, false).oneOf()
      nondet passed = Set(true, false).oneOf()
      collectRequest(CollectContext(ctx), finishAttempt, passed, false)
    },
    {
      nondet widen = Set(true, false).oneOf()
      collectRequest(CollectSpillover, false, true, widen)
    },
    {
      nondet cls = CLASSES.oneOf()
      collectRequest(CollectClinit(cls), false, true, false)
    },
    collectAcquireStoreLock,
    collectAcquireContextLock,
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

  // 1. Lossless quiescent collection (ADR-0011, carried from #25):
  //    Whenever writers in the Collection scope stopped, their earlier writes
  //    were visible, and no writer resumed through Reset, the snapshot captures
  //    every visible hit (and every executed hit in a clean interval).
  val quiescentCollectionLossless: bool =
    allSnapshotsLossless and pendingSnapshots.forall(snap => snap.losslessOk)

  // 2. Quiescent reclamation (carried from #25):
  //    Immediately after a quiescent Reset of a scope (context table, Spillover,
  //    <clinit>, or full Reset), zero stale probe bits remain in the reset live
  //    table(s) and no unflushed writes remain for that scope.
  val quiescentReclamation: bool =
    match justCompletedQuiescentReset {
      | NoReset => true
      | ResetContext(ctx) =>
        contextTables.get(ctx) == Set()
        and not(hasBufferedForTarget(threads, TargetContext(ctx)))
      | ResetSpillover =>
        spilloverProbes == Set()
        and not(hasBufferedForTarget(threads, TargetSpillover))
      | ResetClinit(cls) =>
        clinitProbes.filter(h => h.cls == cls) == Set()
        and not(hasBufferedForClinitClass(threads, cls))
      | ResetAll =>
        CONTEXTS.forall(ctx => contextTables.get(ctx) == Set())
        and spilloverProbes == Set()
        and clinitProbes == Set()
        and allBuffersEmpty(threads)
    }

  // 3. Deadlock freedom across getExecutionData, collect, reset, delivery, and
  //    context switch (carried from #25 and extended to 3-lock hierarchy):
  //    Exhaustive check for 1-cycles, 2-cycles, and 3-cycles across
  //    ConsumerLock, StoreLock, and ContextLock.
  val noCyclicLockWait: bool = and {
    ALL_ACTORS.forall(a => and {
      not(waitsForStoreLock(a, threads, collector, resetter, consumer)
          and waitsForContextLock(a, threads, collector)),
      not(waitsForConsumerLock(a)),
      not(hasWaitCycleFrom(a, threads, collector, resetter, consumer, storeLockHolder, contextLockHolder)),
    }),
    consumerLockHolder != SomeHolder(CollectorActor),
    (collector.phase == CIdle or collector.phase == CWaitingStore) implies (
      storeLockHolder != SomeHolder(CollectorActor)
      and contextLockHolder != SomeHolder(CollectorActor)
    ),
    THREADS.forall(t => {
      val st = threads.get(t)
      and {
        (contextLockHolder == SomeHolder(ThreadActor(t))) implies (
          st.phase == TSwitchingContext
          and storeLockHolder != SomeHolder(ThreadActor(t))
          and consumerLockHolder != SomeHolder(ThreadActor(t))
        ),
        (st.phase == TWaitingContext) implies (
          storeLockHolder != SomeHolder(ThreadActor(t))
          and consumerLockHolder != SomeHolder(ThreadActor(t))
        ),
      }
    }),
  }

  // 4. Snapshot retention and immutability (ADR-0013, carried from #25/#26):
  //    Every created snapshot remains in pendingSnapshots until delivery
  //    succeeds or a failure is recorded in resolvedSnapshotIds / evidenceLog,
  //    and hits match immutableSnapshotHits across later writes and Resets.
  val snapshotRetentionAndImmutability: bool = and {
    createdSnapshotIds.forall(id => {
      val inPending = pendingSnapshots.exists(s => s.id == id)
      val isResolved = resolvedSnapshotIds.contains(id)
      (inPending and not(isResolved)) or (not(inPending) and isResolved)
    }),
    immutableSnapshotHits.keys() == createdSnapshotIds,
    pendingSnapshots.forall(s =>
      createdSnapshotIds.contains(s.id)
      and s.hits == immutableSnapshotHits.get(s.id)
    ),
    resolvedSnapshotIds.forall(id =>
      createdSnapshotIds.contains(id)
      and evidenceLog.exists(ev => ev.id == id)
    ),
    (consumer.phase != ConsIdle) implies pendingSnapshots.contains(consumer.activeSnap),
    evidenceLog.forall(ev =>
      createdSnapshotIds.contains(ev.id)
      and resolvedSnapshotIds.contains(ev.id)
      and ev.hits == immutableSnapshotHits.get(ev.id)
    ),
  }

  // 5. Evidence completeness safety (ADR-0008, ADR-0011, ADR-0013; separate
  //    from Attribution soundness, carried from #25/#26).
  val evidenceCompletenessSafety: bool =
    evidenceLog.forall(ev => and {
      (ev.outcome == FailedKnownLoss) implies (ev.completeness == Incomplete),
      (ev.outcome == FailedUncertain) implies (ev.completeness == Unknown),
      (not(ev.wasQuiescent) and ev.outcome == DeliveredOk) implies (ev.completeness == Unknown),
      (not(ev.wasQuiescent)) implies (ev.completeness != Complete),
      (ev.completeness == Complete) implies (ev.outcome == DeliveredOk and ev.wasQuiescent),
    })

  // 6. Structural sanity: live probe hits and allocated pages exist only for
  //    classes registered in loadedClasses (carried from #25).
  val hitsOnlyForLoadedClasses: bool = and {
    CONTEXTS.forall(ctx =>
      contextTables.get(ctx).forall(h => loadedClasses.contains(h.cls))
      and contextAllocatedPages.get(ctx).subseteq(loadedClasses)
    ),
    spilloverProbes.forall(h => loadedClasses.contains(h.cls)),
    clinitProbes.forall(h => loadedClasses.contains(h.cls)),
  }

  // 7. Attribution soundness & conservative Spillover scoping (ADR-0006,
  //    ADR-0008; separate from evidenceCompletenessSafety):
  //    - Every delivered observed hit is preserved for its true origin:
  //      * OriginInvocation(inv) -> DirectAttribution(inv) or UnresolvedSpillover covering inv
  //      * OriginClinit(cls)     -> SharedClinitAttribution(cls) (never Spillover)
  //      * OriginExternalUnknown -> UnresolvedSpillover(ScopeRun) (whole Test run)
  //    - Every delivered Spillover record covers all invocations that had
  //      already started at collection time, and widens to ScopeRun when no
  //      narrower scope is justified.
  val attributionSoundness: bool = and {
    deliveredTruth.forall(th => {
      val hit: ProbeHit = { cls: th.cls, probe: th.probe }
      match th.origin {
        | OriginInvocation(inv) =>
          hasDirectHit(inv, hit, attemptRecords, evidenceLog)
          or hasSpilloverHitFor(inv, hit, evidenceLog)
        | OriginClinit(cls) =>
          hasSharedClinitHit(cls, hit, evidenceLog)
        | OriginExternalUnknown =>
          hasWholeRunSpilloverHit(hit, evidenceLog)
      }
    }),
    evidenceLog.forall(ev =>
      match ev.attribution {
        | UnresolvedSpillover(sc) => and {
            ev.startedAtCollect.subseteq(scopeMembers(sc)),
            (not(ev.narrowJustified) or ev.startedAtCollect == Set()) implies (sc == ScopeRun),
          }
        | _ => true
      }
    ),
  }

  // 8. Attempt retention and per-test union (ADR-0007, carried from #26):
  //    Failed attempt hits are never erased by retries, and perTestAttemptUnion
  //    equals the exact union of all attempts of each invocation.
  val attemptRetentionAndUnion: bool =
    JVM1_INVOCATIONS.forall(inv => {
      val a1 = attemptRecords.get(attemptKey(inv, 1))
      val a2 = attemptRecords.get(attemptKey(inv, 2))
      val unionHits = perTestAttemptUnion(inv, attemptRecords)
      and {
        a1.directHits.subseteq(unionHits),
        a2.directHits.subseteq(unionHits),
        unionHits == a1.directHits.union(a2.directHits),
        evidenceLog.forall(ev =>
          (ev.outcome == DeliveredOk
            and ev.attemptKeyOpt == attemptKey(inv, 1)
            and ev.attribution == DirectAttribution(inv))
          implies ev.hits.subseteq(a1.directHits)
        ),
        evidenceLog.forall(ev =>
          (ev.outcome == DeliveredOk
            and ev.attemptKeyOpt == attemptKey(inv, 2)
            and ev.attribution == DirectAttribution(inv))
          implies ev.hits.subseteq(a2.directHits)
        ),
      }
    })

  // 9. Per-context Probe table isolation & <clinit> vs Spillover separation:
  //    - Concurrent contexts write to separate Probe tables (no cross-context
  //      contamination in live tables, write buffers, or Direct attribution).
  //    - Pooled worker always runs with NoContext and routes to Spillover.
  //    - <clinit> executes at most once per class, writes only to clinitProbes
  //      (Shared execution evidence), and stays strictly distinct from Spillover.
  val perContextIsolationAndClinitSeparation: bool = and {
    CONTEXTS.forall(ctx =>
      contextTruth.get(ctx).forall(th => th.origin == OriginInvocation(ctx))
    ),
    THREADS.forall(t => {
      val st = threads.get(t)
      and {
        st.writeBuffer.forall(bw =>
          match bw.target {
            | TargetContext(ctx) => bw.origin == OriginInvocation(ctx)
            | TargetSpillover    => match bw.origin {
                                      | OriginClinit(_) => false
                                      | _ => true
                                    }
            | TargetClinit       => match bw.origin {
                                      | OriginClinit(c) => c == bw.cls
                                      | _ => false
                                    }
          }
        ),
        (t == WORKER_THREAD) implies (st.activeContext == NoContext),
      }
    }),
    spilloverTruth.forall(th =>
      match th.origin {
        | OriginClinit(_) => false
        | _ => true
      }
    ),
    clinitTruth.forall(th =>
      match th.origin {
        | OriginClinit(c) => c == th.cls
        | _ => false
      }
    ),
    CLASSES.forall(c => clinitExecCount.get(c) <= 1),
    evidenceLog.forall(ev =>
      match ev.target {
        | TargetContext(ctx) => ev.attribution == DirectAttribution(ctx)
        | TargetClinit       => match ev.attribution {
                                  | SharedClinitAttribution(_) => true
                                  | _ => false
                                }
        | TargetSpillover    => match ev.attribution {
                                  | UnresolvedSpillover(_) => true
                                  | _ => false
                                }
      }
    ),
    JVM1_INVOCATIONS.forall(inv =>
      directEvidenceFor(inv, attemptRecords, evidenceLog)
        .subseteq(executedByInvocation.get(inv))
    ),
  }

  // Combined safety invariant for single-pass checking.
  val allInvariants: bool = and {
    quiescentCollectionLossless,
    quiescentReclamation,
    noCyclicLockWait,
    snapshotRetentionAndImmutability,
    evidenceCompletenessSafety,
    hitsOnlyForLoadedClasses,
    attributionSoundness,
    attemptRetentionAndUnion,
    perContextIsolationAndClinitSeparation,
  }

  // =========================================================================
  // Reachability Witnesses (Positive Predicates + Negated Variants for TLC)
  // =========================================================================

  // 1. Concurrent contexts write to separate paged Probe tables and deliver
  //    distinct Complete DirectAttribution records with zero contamination.
  val witnessConcurrentContextsIsolated: bool =
    seenConcurrentContexts
    and directEvidenceFor(1, attemptRecords, evidenceLog).size() > 0
    and directEvidenceFor(2, attemptRecords, evidenceLog).size() > 0
    and directEvidenceFor(1, attemptRecords, evidenceLog)
          .intersect(directEvidenceFor(2, attemptRecords, evidenceLog)) == Set()

  // 2. A context allocates multiple pages in its paged Probe table.
  val witnessMultiPageAllocation: bool =
    seenMultiPageAllocation

  // 3. Pooled worker without active context writes to global Spillover after
  //    earlier Invocation 1 ended while Invocation 2 started; Spillover scope
  //    covers earlier Invocation 1 (ScopeJvm or ScopeRun).
  val witnessPooledWorkerSpillover: bool =
    seenPooledSpilloverAfterEarlierInvEnded
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.size() > 0
      and match ev.attribution {
        | UnresolvedSpillover(sc) => scopeMembers(sc).contains(1) and scopeMembers(sc).contains(2)
        | _ => false
      }
    )

  // 4. Spillover widens to the whole Test run (ScopeRun) when no narrower
  //    scope is justified (covering Invocation 3 as well).
  val witnessSpilloverWholeRun: bool =
    seenSpilloverWholeRunFallback
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.size() > 0
      and ev.attribution == UnresolvedSpillover(ScopeRun)
    )

  // 5. One-time <clinit> triggered while a test context is active records into
  //    SharedClinitAttribution (Shared execution evidence), distinct from
  //    Spillover and visible to both Invocations 1 and 2.
  val witnessSharedClinit: bool =
    seenClinitTriggeredUnderContext
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.size() > 0
      and match ev.attribution {
        | SharedClinitAttribution(_) => true
        | _ => false
      }
    )

  // 6. Context switch acquires ContextLock while StoreLock or ConsumerLock is held.
  val witnessContextSwitchLockInterleaving: bool =
    seenContextSwitchDuringLockHeld

  // 7. Cached frame writes to context table across Reset.
  val witnessCachedWriteAcrossReset: bool =
    seenCachedWriteAcrossReset

  // 8. Racing buffered flush during collection yields Unknown completeness.
  val witnessRacingWriteUnknown: bool =
    seenRacingFlushDuringCollect
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and not(ev.wasQuiescent)
      and ev.completeness == Unknown
    )

  // 9. Per-context retry keeps failed Attempt 1 and passed Attempt 2 hits
  //    separately and unions them into perTestAttemptUnion.
  val witnessRetryUnion: bool =
    seenRetryTwoAttempts
    and JVM1_INVOCATIONS.exists(inv => {
      val a1 = attemptRecords.get(attemptKey(inv, 1))
      val a2 = attemptRecords.get(attemptKey(inv, 2))
      a1.outcome == AttemptFailed
      and a2.outcome == AttemptPassed
      and a1.directHits.size() > 0
      and a2.directHits.size() > 0
      and a1.directHits != a2.directHits
      and perTestAttemptUnion(inv, attemptRecords) == a1.directHits.union(a2.directHits)
    })

  // 10. Delivery failures record Incomplete / Unknown explicitly.
  val witnessDeliveryFailure: bool =
    seenDeliveryKnownLoss or seenDeliveryUncertain

  // 11. Unhit class skipped during fused scan.
  val witnessUnhitClassSkipped: bool =
    seenUnhitClassSkipped

  // Negated witnesses for TLC exhaustive BFS reachability proofs
  val negWitnessConcurrentContextsIsolated: bool = not(witnessConcurrentContextsIsolated)
  val negWitnessMultiPageAllocation: bool = not(witnessMultiPageAllocation)
  val negWitnessPooledWorkerSpillover: bool = not(witnessPooledWorkerSpillover)
  val negWitnessSpilloverWholeRun: bool = not(witnessSpilloverWholeRun)
  val negWitnessSharedClinit: bool = not(witnessSharedClinit)
  val negWitnessContextSwitchLockInterleaving: bool = not(witnessContextSwitchLockInterleaving)
  val negWitnessCachedWriteAcrossReset: bool = not(witnessCachedWriteAcrossReset)
  val negWitnessRacingWriteUnknown: bool = not(witnessRacingWriteUnknown)
  val negWitnessRetryUnion: bool = not(witnessRetryUnion)
  val negWitnessDeliveryFailure: bool = not(witnessDeliveryFailure)
}
