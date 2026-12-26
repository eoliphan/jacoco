// Executable formal specification for JaCoCo TIA test lifecycle, conservative
// attribution, retries, pooled worker tasks, delayed writes, and harness
// reconciliation with Expected executions.
//
// Scope (issue #26, parent #4):
//   - Test run, Test containers, JVMs, Expected executions, Test invocations
//     (at least two concurrent on JVM 1), and Test attempts with retries
//   - Separate Attempt evidence per attempt and Per-test execution evidence as
//     the union across all attempts (ADR-0007)
//   - Direct attribution, Shared attribution (container setup, distinct from
//     Unresolved attribution), and Unresolved attribution with Uncertainty scope
//     covering every plausible origin up to the whole Test run (ADR-0006, ADR-0008)
//   - Pooled background worker and orphaned tasks outliving their Test invocation
//   - Delayed writes (weak-memory buffered writes and pooled tasks) arriving
//     during another Test invocation and after the last Test invocation (ADR-0011)
//   - Snapshot retention until delivery succeeds or failure is recorded (ADR-0013)
//   - Harness reconciliation for JVMs that never report, producing Incomplete
//     evidence or Unknown completeness for the narrowest justified scope (ADR-0008, ADR-0009)
//   - Separate safety invariants for Attribution soundness and Evidence completeness,
//     plus sequential isolation without cross-test contamination
//
// Out of scope (tracked in #27 and downstream tickets):
//   Per-context Probe tables, <clinit> shared evidence, downstream Test selection,
//   and Java code.
module tia_runtime_attribution {

  // =========================================================================
  // Domains & Types
  // =========================================================================

  type JvmId = int
  type ContainerId = int
  type InvocationId = int
  type AttemptId = int
  type AttemptKey = int
  type ProbeId = int
  type SnapshotId = int

  pure val JVMS: Set[JvmId] = Set(1, 2)
  pure val CONTAINERS: Set[ContainerId] = Set(1, 2)
  // Invocations 1 and 2 belong to Container 1 on JVM 1 (concurrent, retries,
  // shared container setup, pooled worker, delayed writes).
  // Invocation 3 belongs to Container 2 on JVM 2 (exercises cross-JVM isolation
  // and missing/crashed JVM reconciliation).
  pure val INVOCATIONS: Set[InvocationId] = Set(1, 2, 3)
  pure val ATTEMPTS: Set[AttemptId] = Set(1, 2)
  pure val PROBES: Set[ProbeId] = Set(1, 2, 3)
  pure val MAX_SNAPSHOTS: int = 4

  pure def attemptKey(inv: InvocationId, att: AttemptId): AttemptKey =
    inv * 10 + att

  pure val ALL_ATTEMPT_KEYS: Set[AttemptKey] = Set(11, 12, 21, 22, 31, 32)

  pure def jvmOf(inv: InvocationId): JvmId =
    if (inv == 3) 2 else 1

  pure def jvmOfContainer(c: ContainerId): JvmId =
    if (c == 2) 2 else 1

  pure def containerInvocations(c: ContainerId): Set[InvocationId] =
    if (c == 1) Set(1, 2) else Set(3)

  pure def jvmInvocations(j: JvmId): Set[InvocationId] =
    if (j == 1) Set(1, 2) else Set(3)

  // ADR-0008 Uncertainty scope hierarchy (narrowest justified -> whole Test run)
  type UncertaintyScope =
    | ScopeInvocation(InvocationId)
    | ScopeContainer(ContainerId)
    | ScopeJvm(JvmId)
    | ScopeRun

  pure def scopeMembers(s: UncertaintyScope): Set[InvocationId] =
    match s {
      | ScopeInvocation(inv) => Set(inv)
      | ScopeContainer(c)    => containerInvocations(c)
      | ScopeJvm(j)          => jvmInvocations(j)
      | ScopeRun             => INVOCATIONS
    }

  // ADR-0006 Attribution kinds (Shared setup is distinct from Unresolved)
  type Attribution =
    | DirectAttribution(InvocationId)
    | SharedAttribution(ContainerId)
    | UnresolvedAttribution(UncertaintyScope)

  pure def attributionMembers(attr: Attribution): Set[InvocationId] =
    match attr {
      | DirectAttribution(inv)      => Set(inv)
      | SharedAttribution(c)        => containerInvocations(c)
      | UnresolvedAttribution(sc)   => scopeMembers(sc)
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

  type JvmLifecycle =
    | JvmRunning
    | JvmExitedClean
    | JvmMissingKnownCrash
    | JvmMissingUncertain

  // Ghost ground-truth origin of a probe write (never read by runtime actions)
  type TrueOrigin =
    | OriginInvocation(InvocationId)
    | OriginSharedSetup(ContainerId)

  type TruthHit = {
    probe: ProbeId,
    origin: TrueOrigin,
  }

  type DelayedWrite = {
    jvm: JvmId,
    probe: ProbeId,
    origin: TrueOrigin,
  }

  type PooledTask = {
    jvm: JvmId,
    originInv: InvocationId,
    probe: ProbeId,
  }

  type AttemptRecord = {
    inv: InvocationId,
    att: AttemptId,
    outcome: AttemptOutcome,
    directHits: Set[ProbeId],
    reported: bool,
    completeness: Completeness,
  }

  type JvmState = {
    lifecycle: JvmLifecycle,
    setupActive: bool,
    setupDone: bool,
    activeAttempts: Set[AttemptKey],
    intervalInvocations: Set[InvocationId],
    everStartedInvocations: Set[InvocationId],
    intervalConcurrent: bool,
    workerWriteInInterval: bool,
    hasUnquiescedResidual: bool,
    liveProbes: Set[ProbeId],
    missingScopeKnown: bool,
    // Per-JVM ghost flags for sequential isolation check
    hadSharedSetup: bool,
    hadConcurrency: bool,
    hadBackgroundWork: bool,
    hadNonQuiescentReset: bool,
  }

  type PendingSnapshot = {
    id: SnapshotId,
    jvm: JvmId,
    attemptKeyOpt: AttemptKey, // 0 when not tied to a single attempt
    hits: Set[ProbeId],
    attribution: Attribution,
    affectedScope: UncertaintyScope,
    wasQuiescent: bool,
    truthHits: Set[TruthHit],  // Ghost ground truth for soundness verification
  }

  type EvidenceRecord = {
    id: SnapshotId,
    jvm: JvmId,
    attemptKeyOpt: AttemptKey,
    hits: Set[ProbeId],
    attribution: Attribution,
    affectedScope: UncertaintyScope,
    outcome: DeliveryOutcome,
    completeness: Completeness,
    wasQuiescent: bool,
  }

  type CompletenessGap = {
    scope: UncertaintyScope,
    completeness: Completeness, // Incomplete or Unknown
  }

  // =========================================================================
  // State Variables
  // =========================================================================

  var jvms: JvmId -> JvmState
  var attemptRecords: AttemptKey -> AttemptRecord

  // Weak-memory buffered writes and pooled worker tasks
  var delayedWrites: Set[DelayedWrite]
  var pooledQueue: Set[PooledTask]

  // Snapshots and delivered/recorded evidence
  var nextSnapshotId: SnapshotId
  var pendingSnapshots: Set[PendingSnapshot]
  var createdSnapshotIds: Set[SnapshotId]
  var resolvedSnapshotIds: Set[SnapshotId]
  var evidenceLog: Set[EvidenceRecord]
  var completenessGaps: Set[CompletenessGap]

  // Harness reconciliation state
  var reconciled: bool
  var reconciledCompleteness: InvocationId -> Completeness

  // Ghost ground truth (used strictly by invariants and witnesses)
  var liveTrueOrigins: JvmId -> Set[TruthHit]
  var deliveredTruth: Set[TruthHit]
  var executedByInvocation: InvocationId -> Set[ProbeId]

  // Non-vacuity witness flags
  var seenConcurrentInvocations: bool
  var seenRetryTwoAttempts: bool
  var seenPooledTaskOutlivedTest: bool
  var seenWorkerWriteDuringOtherInv: bool
  var seenBufferedFlushDuringOtherInv: bool
  var seenDelayedWriteAfterLastInv: bool
  var seenContainerSharedSetup: bool
  var seenWholeRunFallback: bool
  var seenMissingJvmKnownCrash: bool
  var seenMissingJvmUncertain: bool
  var seenDeliveryKnownLoss: bool
  var seenDeliveryUncertain: bool

  // =========================================================================
  // Pure Helpers
  // =========================================================================

  pure def emptyJvmState: JvmState = {
    lifecycle: JvmRunning,
    setupActive: false,
    setupDone: false,
    activeAttempts: Set(),
    intervalInvocations: Set(),
    everStartedInvocations: Set(),
    intervalConcurrent: false,
    workerWriteInInterval: false,
    hasUnquiescedResidual: false,
    liveProbes: Set(),
    missingScopeKnown: true,
    hadSharedSetup: false,
    hadConcurrency: false,
    hadBackgroundWork: false,
    hadNonQuiescentReset: false,
  }

  pure def isJvmCleanSequential(js: JvmState, log: Set[EvidenceRecord]): bool =
    not(js.hadSharedSetup)
    and not(js.hadConcurrency)
    and not(js.hadBackgroundWork)
    and not(js.hadNonQuiescentReset)
    and not(log.exists(ev =>
      ev.outcome == DeliveredOk and ev.attribution == UnresolvedAttribution(ScopeRun)
    ))

  pure def emptyAttemptRecord(inv: InvocationId, att: AttemptId): AttemptRecord = {
    inv: inv,
    att: att,
    outcome: AttemptNotRun,
    directHits: Set(),
    reported: false,
    completeness: Unknown,
  }

  pure def isJvmQuiescent(
    j: JvmId,
    js: JvmState,
    dWrites: Set[DelayedWrite]
  ): bool =
    js.activeAttempts == Set()
    and dWrites.filter(dw => dw.jvm == j) == Set()

  // Per-test execution evidence: union of Direct attempt evidence across all
  // attempts of inv (ADR-0007).
  pure def perTestAttemptUnion(
    inv: InvocationId,
    records: AttemptKey -> AttemptRecord
  ): Set[ProbeId] =
    ATTEMPTS.fold(Set(), (acc, att) => {
      val rec = records.get(attemptKey(inv, att))
      acc.union(rec.directHits)
    })

  // Shared execution evidence applicable to inv (from delivered Shared records).
  pure def sharedEvidenceFor(
    inv: InvocationId,
    log: Set[EvidenceRecord]
  ): Set[ProbeId] =
    log.fold(Set(), (acc, rec) =>
      if (rec.outcome == DeliveredOk) {
        match rec.attribution {
          | SharedAttribution(c) =>
            if (containerInvocations(c).contains(inv)) acc.union(rec.hits) else acc
          | _ => acc
        }
      } else {
        acc
      }
    )

  // Unresolved execution evidence whose UncertaintyScope includes inv.
  pure def unresolvedEvidenceFor(
    inv: InvocationId,
    log: Set[EvidenceRecord]
  ): Set[ProbeId] =
    log.fold(Set(), (acc, rec) =>
      if (rec.outcome == DeliveredOk) {
        match rec.attribution {
          | UnresolvedAttribution(sc) =>
            if (scopeMembers(sc).contains(inv)) acc.union(rec.hits) else acc
          | _ => acc
        }
      } else {
        acc
      }
    )

  // Fast existential membership predicates (equivalent to membership in
  // perTestAttemptUnion / sharedEvidenceFor / unresolvedEvidenceFor, without
  // intermediate Set.fold union allocations during SMT checking).
  pure def hasDirectHit(
    inv: InvocationId,
    p: ProbeId,
    records: AttemptKey -> AttemptRecord
  ): bool =
    ATTEMPTS.exists(att => records.get(attemptKey(inv, att)).directHits.contains(p))

  pure def hasSharedHit(
    inv: InvocationId,
    p: ProbeId,
    log: Set[EvidenceRecord]
  ): bool =
    log.exists(rec =>
      rec.outcome == DeliveredOk
      and rec.hits.contains(p)
      and match rec.attribution {
        | SharedAttribution(c) => containerInvocations(c).contains(inv)
        | _ => false
      }
    )

  pure def hasUnresolvedHit(
    inv: InvocationId,
    p: ProbeId,
    log: Set[EvidenceRecord]
  ): bool =
    log.exists(rec =>
      rec.outcome == DeliveredOk
      and rec.hits.contains(p)
      and match rec.attribution {
        | UnresolvedAttribution(sc) => scopeMembers(sc).contains(inv)
        | _ => false
      }
    )

  // Total attributed evidence covering inv across Direct, Shared, and Unresolved.
  pure def effectiveEvidenceFor(
    inv: InvocationId,
    records: AttemptKey -> AttemptRecord,
    log: Set[EvidenceRecord]
  ): Set[ProbeId] =
    perTestAttemptUnion(inv, records)
      .union(sharedEvidenceFor(inv, log))
      .union(unresolvedEvidenceFor(inv, log))

  // Compute reconciled completeness for one expected invocation.
  pure def computeReconciledCompleteness(
    inv: InvocationId,
    records: AttemptKey -> AttemptRecord,
    gaps: Set[CompletenessGap],
    allJvms: JvmId -> JvmState
  ): Completeness = {
    val hasIncompleteGap =
      gaps.exists(g => g.completeness == Incomplete and scopeMembers(g.scope).contains(inv))
    val hasUnknownGap =
      gaps.exists(g => g.completeness == Unknown and scopeMembers(g.scope).contains(inv))
    val att1 = records.get(attemptKey(inv, 1))
    val att2 = records.get(attemptKey(inv, 2))
    val anyReported = att1.reported or att2.reported
    val anyAttemptIncomplete =
      (att1.reported and att1.completeness == Incomplete)
      or (att2.reported and att2.completeness == Incomplete)
    val anyAttemptUnknown =
      (att1.reported and att1.completeness == Unknown)
      or (att2.reported and att2.completeness == Unknown)
    val jvmLife = allJvms.get(jvmOf(inv)).lifecycle
    if (hasIncompleteGap or anyAttemptIncomplete or jvmLife == JvmMissingKnownCrash) {
      Incomplete
    } else if (hasUnknownGap or anyAttemptUnknown or jvmLife == JvmMissingUncertain or not(anyReported)) {
      Unknown
    } else {
      Complete
    }
  }

  // =========================================================================
  // Initialization
  // =========================================================================

  action init: bool = all {
    jvms' = JVMS.mapBy(_ => emptyJvmState),
    attemptRecords' = ALL_ATTEMPT_KEYS.mapBy(k => emptyAttemptRecord(k / 10, k % 10)),
    delayedWrites' = Set(),
    pooledQueue' = Set(),
    nextSnapshotId' = 1,
    pendingSnapshots' = Set(),
    createdSnapshotIds' = Set(),
    resolvedSnapshotIds' = Set(),
    evidenceLog' = Set(),
    completenessGaps' = Set(),
    reconciled' = false,
    reconciledCompleteness' = INVOCATIONS.mapBy(_ => Unknown),
    liveTrueOrigins' = JVMS.mapBy(_ => Set()),
    deliveredTruth' = Set(),
    executedByInvocation' = INVOCATIONS.mapBy(_ => Set()),
    seenConcurrentInvocations' = false,
    seenRetryTwoAttempts' = false,
    seenPooledTaskOutlivedTest' = false,
    seenWorkerWriteDuringOtherInv' = false,
    seenBufferedFlushDuringOtherInv' = false,
    seenDelayedWriteAfterLastInv' = false,
    seenContainerSharedSetup' = false,
    seenWholeRunFallback' = false,
    seenMissingJvmKnownCrash' = false,
    seenMissingJvmUncertain' = false,
    seenDeliveryKnownLoss' = false,
    seenDeliveryUncertain' = false,
  }

  // =========================================================================
  // Container Shared Setup (Shared Execution Evidence, ADR-0006)
  // =========================================================================

  // Shared container setup executes a probe hit before tests in container c start.
  action runContainerSetup(c: ContainerId, p: ProbeId): bool = {
    val j = jvmOfContainer(c)
    val js = jvms.get(j)
    val hit: TruthHit = { probe: p, origin: OriginSharedSetup(c) }
    all {
      CONTAINERS.contains(c),
      PROBES.contains(p),
      not(reconciled),
      js.lifecycle == JvmRunning,
      not(js.setupDone),
      not(js.setupActive),
      js.everStartedInvocations == Set(),
      js.activeAttempts == Set(),
      jvms' = jvms.put(j, {
        ...js,
        setupActive: true,
        liveProbes: js.liveProbes.union(Set(p)),
        hadSharedSetup: true,
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, liveTrueOrigins.get(j).union(Set(hit))),
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Collect and Reset container setup evidence under SharedAttribution(c),
  // kept distinct from UnresolvedAttribution.
  action collectContainerSetup(c: ContainerId): bool = {
    val j = jvmOfContainer(c)
    val js = jvms.get(j)
    val quiescent = isJvmQuiescent(j, js, delayedWrites)
    val snap: PendingSnapshot = {
      id: nextSnapshotId,
      jvm: j,
      attemptKeyOpt: 0,
      hits: js.liveProbes,
      attribution: SharedAttribution(c),
      affectedScope: ScopeContainer(c),
      wasQuiescent: quiescent,
      truthHits: liveTrueOrigins.get(j),
    }
    all {
      CONTAINERS.contains(c),
      not(reconciled),
      js.lifecycle == JvmRunning,
      js.setupActive,
      nextSnapshotId <= MAX_SNAPSHOTS,
      jvms' = jvms.put(j, {
        ...js,
        setupActive: false,
        setupDone: true,
        liveProbes: Set(),
        workerWriteInInterval: false,
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, Set()),
      nextSnapshotId' = nextSnapshotId + 1,
      pendingSnapshots' = pendingSnapshots.union(Set(snap)),
      createdSnapshotIds' = createdSnapshotIds.union(Set(snap.id)),
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Test Invocation & Attempt Lifecycle (Concurrent + Retries)
  // =========================================================================

  action startAttempt(inv: InvocationId, att: AttemptId): bool = {
    val j = jvmOf(inv)
    val js = jvms.get(j)
    val k = attemptKey(inv, att)
    val rec = attemptRecords.get(k)
    val prevRec = attemptRecords.get(attemptKey(inv, 1))
    val newActive = js.activeAttempts.union(Set(k))
    val newIntervalInvs = js.intervalInvocations.union(Set(inv))
    val nowConcurrent = js.intervalConcurrent or newActive.size() > 1 or newIntervalInvs.size() > 1
    all {
      INVOCATIONS.contains(inv),
      ATTEMPTS.contains(att),
      not(reconciled),
      js.lifecycle == JvmRunning,
      not(js.setupActive),
      rec.outcome == AttemptNotRun,
      // Attempt 2 (retry) requires Attempt 1 of the same invocation to have finished
      // (failed or passed; retries cannot overlap Attempt 1 of the same invocation).
      (att == 2) implies (prevRec.outcome == AttemptFailed or prevRec.outcome == AttemptPassed),
      attemptRecords' = attemptRecords.put(k, { ...rec, outcome: AttemptRunning }),
      jvms' = jvms.put(j, {
        ...js,
        activeAttempts: newActive,
        intervalInvocations: newIntervalInvs,
        everStartedInvocations: js.everStartedInvocations.union(Set(inv)),
        intervalConcurrent: nowConcurrent,
        hadConcurrency: if (newActive.size() > 1) true else js.hadConcurrency,
      }),
      seenConcurrentInvocations' =
        if (newActive.size() > 1) true else seenConcurrentInvocations,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Dedicated test thread writes a probe hit visibly to liveProbes.
  action testHitProbe(inv: InvocationId, att: AttemptId, p: ProbeId): bool = {
    val j = jvmOf(inv)
    val js = jvms.get(j)
    val k = attemptKey(inv, att)
    val hit: TruthHit = { probe: p, origin: OriginInvocation(inv) }
    all {
      INVOCATIONS.contains(inv),
      ATTEMPTS.contains(att),
      PROBES.contains(p),
      not(reconciled),
      js.lifecycle == JvmRunning,
      js.activeAttempts.contains(k),
      not(liveTrueOrigins.get(j).contains(hit)),
      jvms' = jvms.put(j, {
        ...js,
        liveProbes: js.liveProbes.union(Set(p)),
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, liveTrueOrigins.get(j).union(Set(hit))),
      executedByInvocation' =
        executedByInvocation.put(inv, executedByInvocation.get(inv).union(Set(p))),
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Dedicated test thread buffers a weak-memory / cached-frame probe write that
  // can flush after Reset (during another invocation or after the last invocation).
  action testBufferDelayedWrite(inv: InvocationId, att: AttemptId, p: ProbeId): bool = {
    val j = jvmOf(inv)
    val js = jvms.get(j)
    val k = attemptKey(inv, att)
    val dw: DelayedWrite = { jvm: j, probe: p, origin: OriginInvocation(inv) }
    all {
      INVOCATIONS.contains(inv),
      ATTEMPTS.contains(att),
      PROBES.contains(p),
      not(reconciled),
      js.lifecycle == JvmRunning,
      js.activeAttempts.contains(k),
      not(delayedWrites.contains(dw)),
      delayedWrites' = delayedWrites.union(Set(dw)),
      executedByInvocation' =
        executedByInvocation.put(inv, executedByInvocation.get(inv).union(Set(p))),
      jvms' = jvms,
      attemptRecords' = attemptRecords,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Buffered write flushes to shared liveProbes. Can occur during the originating
  // invocation, during another invocation, or after the last invocation ended.
  action flushDelayedWrite(dw: DelayedWrite): bool = {
    val j = dw.jvm
    val js = jvms.get(j)
    val hit: TruthHit = { probe: dw.probe, origin: dw.origin }
    val originInv: InvocationId = match dw.origin {
      | OriginInvocation(i) => i
      | OriginSharedSetup(_) => 0
    }
    val activeDuringOther =
      js.activeAttempts.exists(k => (k / 10) != originInv)
    val afterLastInv =
      js.activeAttempts == Set() and js.everStartedInvocations.size() > 0
    all {
      not(reconciled),
      delayedWrites.contains(dw),
      js.lifecycle == JvmRunning,
      delayedWrites' = delayedWrites.exclude(Set(dw)),
      jvms' = jvms.put(j, {
        ...js,
        liveProbes: js.liveProbes.union(Set(dw.probe)),
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, liveTrueOrigins.get(j).union(Set(hit))),
      seenBufferedFlushDuringOtherInv' =
        if (activeDuringOther) true else seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' =
        if (afterLastInv) true else seenDelayedWriteAfterLastInv,
      attemptRecords' = attemptRecords,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Pooled Worker & Tasks That Outlive Their Originating Test
  // =========================================================================

  // Active attempt submits an async task to the JVM's pooled worker.
  // The runtime does NOT intercept submission; the task may outlive the attempt.
  action submitPooledTask(inv: InvocationId, att: AttemptId, p: ProbeId): bool = {
    val j = jvmOf(inv)
    val js = jvms.get(j)
    val k = attemptKey(inv, att)
    val task: PooledTask = { jvm: j, originInv: inv, probe: p }
    all {
      INVOCATIONS.contains(inv),
      ATTEMPTS.contains(att),
      PROBES.contains(p),
      not(reconciled),
      js.lifecycle == JvmRunning,
      js.activeAttempts.contains(k),
      not(pooledQueue.contains(task)),
      pooledQueue' = pooledQueue.union(Set(task)),
      jvms' = jvms.put(j, { ...js, hadBackgroundWork: true }),
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Pooled worker thread executes a queued task and writes to liveProbes.
  // Because execution occurs on a background worker thread (not a dedicated test
  // thread), the runtime marks workerWriteInInterval = true on that JVM.
  action workerExecuteTask(task: PooledTask): bool = {
    val j = task.jvm
    val js = jvms.get(j)
    val hit: TruthHit = { probe: task.probe, origin: OriginInvocation(task.originInv) }
    val originStillActive =
      js.activeAttempts.exists(k => (k / 10) == task.originInv)
    val otherInvActive =
      js.activeAttempts.exists(k => (k / 10) != task.originInv)
    val afterLastInv =
      js.activeAttempts == Set() and js.everStartedInvocations.size() > 0
    all {
      not(reconciled),
      pooledQueue.contains(task),
      js.lifecycle == JvmRunning,
      pooledQueue' = pooledQueue.exclude(Set(task)),
      jvms' = jvms.put(j, {
        ...js,
        liveProbes: js.liveProbes.union(Set(task.probe)),
        workerWriteInInterval: true,
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, liveTrueOrigins.get(j).union(Set(hit))),
      executedByInvocation' =
        executedByInvocation.put(
          task.originInv,
          executedByInvocation.get(task.originInv).union(Set(task.probe))
        ),
      seenPooledTaskOutlivedTest' =
        if (not(originStillActive)) true else seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' =
        if (not(originStillActive) and otherInvActive) true else seenWorkerWriteDuringOtherInv,
      seenDelayedWriteAfterLastInv' =
        if (afterLastInv) true else seenDelayedWriteAfterLastInv,
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // End Attempt, Fused Collection + Reset, and Conservative Attribution
  // =========================================================================

  // End an active attempt (Passed or Failed), collect liveProbes into an
  // independent PendingSnapshot, and clear liveProbes in place.
  //
  // Attribution rule (ADR-0006, ADR-0008, ADR-0011):
  //   - Clean, non-concurrent, no worker write, no unquiesced residual ->
  //     DirectAttribution(inv) with affectedScope = ScopeInvocation(inv).
  //   - Otherwise (concurrent invocations, pooled worker write in interval, or
  //     unquiesced residual from an earlier non-quiescent Reset) ->
  //     UnresolvedAttribution(ScopeJvm(j)) (or ScopeRun when widenToRun is true),
  //     covering every plausible originating invocation on that JVM / Test run.
  action endAttemptAndCollect(
    inv: InvocationId,
    att: AttemptId,
    passed: bool,
    widenToRun: bool
  ): bool = {
    val j = jvmOf(inv)
    val js = jvms.get(j)
    val k = attemptKey(inv, att)
    val rec = attemptRecords.get(k)
    val remainingActive = js.activeAttempts.exclude(Set(k))
    val hasDelayedOnJvm = delayedWrites.exists(dw => dw.jvm == j)
    val quiescent = remainingActive == Set() and not(hasDelayedOnJvm)
    val isolated =
      not(js.intervalConcurrent)
      and not(js.workerWriteInInterval)
      and not(js.hasUnquiescedResidual)
      and remainingActive == Set()
    val unresolvedScope: UncertaintyScope =
      if (widenToRun) ScopeRun else ScopeJvm(j)
    val attr: Attribution =
      if (isolated) DirectAttribution(inv) else UnresolvedAttribution(unresolvedScope)
    val effScope: UncertaintyScope =
      if (isolated) ScopeInvocation(inv) else unresolvedScope
    val snap: PendingSnapshot = {
      id: nextSnapshotId,
      jvm: j,
      attemptKeyOpt: k,
      hits: js.liveProbes,
      attribution: attr,
      affectedScope: effScope,
      wasQuiescent: quiescent,
      truthHits: liveTrueOrigins.get(j),
    }
    val nextOutcome: AttemptOutcome = if (passed) AttemptPassed else AttemptFailed
    val nextIntervalInvs: Set[InvocationId] = remainingActive.map(ak => ak / 10)
    all {
      INVOCATIONS.contains(inv),
      ATTEMPTS.contains(att),
      not(reconciled),
      js.lifecycle == JvmRunning,
      js.activeAttempts.contains(k),
      nextSnapshotId <= MAX_SNAPSHOTS,
      // Only allow widening to ScopeRun when attribution is actually Unresolved
      widenToRun implies not(isolated),
      attemptRecords' = attemptRecords.put(k, { ...rec, outcome: nextOutcome }),
      jvms' = jvms.put(j, {
        ...js,
        activeAttempts: remainingActive,
        intervalInvocations: nextIntervalInvs,
        intervalConcurrent: remainingActive.size() > 1,
        workerWriteInInterval: false,
        // If Reset was NOT quiescent, earlier writers/buffers may flush in a later interval.
        hasUnquiescedResidual: not(quiescent),
        hadNonQuiescentReset: if (not(quiescent)) true else js.hadNonQuiescentReset,
        liveProbes: Set(),
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, Set()),
      nextSnapshotId' = nextSnapshotId + 1,
      pendingSnapshots' = pendingSnapshots.union(Set(snap)),
      createdSnapshotIds' = createdSnapshotIds.union(Set(snap.id)),
      seenWholeRunFallback' =
        if (not(isolated) and widenToRun) true else seenWholeRunFallback,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Drain delayed / orphaned writes observed after the last invocation on JVM j
  // (when no attempt is active). Attributed as UnresolvedAttribution(ScopeJvm(j))
  // or ScopeRun when JVM provenance is unavailable.
  action drainPostRunSpillover(j: JvmId, widenToRun: bool): bool = {
    val js = jvms.get(j)
    val quiescent = isJvmQuiescent(j, js, delayedWrites)
    val scope: UncertaintyScope = if (widenToRun) ScopeRun else ScopeJvm(j)
    val snap: PendingSnapshot = {
      id: nextSnapshotId,
      jvm: j,
      attemptKeyOpt: 0,
      hits: js.liveProbes,
      attribution: UnresolvedAttribution(scope),
      affectedScope: scope,
      wasQuiescent: quiescent,
      truthHits: liveTrueOrigins.get(j),
    }
    all {
      JVMS.contains(j),
      not(reconciled),
      js.lifecycle == JvmRunning,
      not(js.setupActive),
      js.activeAttempts == Set(),
      js.everStartedInvocations.size() > 0,
      js.liveProbes.size() > 0,
      nextSnapshotId <= MAX_SNAPSHOTS,
      jvms' = jvms.put(j, {
        ...js,
        liveProbes: Set(),
        workerWriteInInterval: false,
        hasUnquiescedResidual: not(quiescent),
        hadNonQuiescentReset: if (not(quiescent)) true else js.hadNonQuiescentReset,
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, Set()),
      nextSnapshotId' = nextSnapshotId + 1,
      pendingSnapshots' = pendingSnapshots.union(Set(snap)),
      createdSnapshotIds' = createdSnapshotIds.union(Set(snap.id)),
      seenWholeRunFallback' = if (widenToRun) true else seenWholeRunFallback,
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // =========================================================================
  // Snapshot Delivery Actions (ADR-0008, ADR-0013)
  // =========================================================================

  action deliverSnapshotOk(snap: PendingSnapshot): bool = {
    val comp: Completeness = if (snap.wasQuiescent) Complete else Unknown
    val ev: EvidenceRecord = {
      id: snap.id,
      jvm: snap.jvm,
      attemptKeyOpt: snap.attemptKeyOpt,
      hits: snap.hits,
      attribution: snap.attribution,
      affectedScope: snap.affectedScope,
      outcome: DeliveredOk,
      completeness: comp,
      wasQuiescent: snap.wasQuiescent,
    }
    val updatedAttempts: AttemptKey -> AttemptRecord =
      if (snap.attemptKeyOpt != 0) {
        val oldRec = attemptRecords.get(snap.attemptKeyOpt)
        val newDirectHits: Set[ProbeId] = match snap.attribution {
          | DirectAttribution(_) => oldRec.directHits.union(snap.hits)
          | _ => oldRec.directHits
        }
        attemptRecords.put(snap.attemptKeyOpt, {
          ...oldRec,
          directHits: newDirectHits,
          reported: true,
          completeness: comp,
        })
      } else {
        attemptRecords
      }
    val isSharedSetup = match snap.attribution {
      | SharedAttribution(_) => true
      | _ => false
    }
    val newGaps: Set[CompletenessGap] =
      if (comp == Unknown) {
        completenessGaps.union(Set({ scope: snap.affectedScope, completeness: Unknown }))
      } else {
        completenessGaps
      }
    val isRetryNowComplete =
      if (snap.attemptKeyOpt != 0 and (snap.attemptKeyOpt % 10) == 2) {
        val inv = snap.attemptKeyOpt / 10
        updatedAttempts.get(attemptKey(inv, 1)).reported
        and updatedAttempts.get(attemptKey(inv, 2)).reported
      } else {
        false
      }
    all {
      not(reconciled),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(Set(snap.id)),
      evidenceLog' = evidenceLog.union(Set(ev)),
      completenessGaps' = newGaps,
      attemptRecords' = updatedAttempts,
      deliveredTruth' = deliveredTruth.union(snap.truthHits),
      seenContainerSharedSetup' =
        if (isSharedSetup) true else seenContainerSharedSetup,
      seenRetryTwoAttempts' =
        if (isRetryNowComplete) true else seenRetryTwoAttempts,
      jvms' = jvms,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action deliverSnapshotFailKnownLoss(snap: PendingSnapshot): bool = {
    val ev: EvidenceRecord = {
      id: snap.id,
      jvm: snap.jvm,
      attemptKeyOpt: snap.attemptKeyOpt,
      hits: snap.hits,
      attribution: snap.attribution,
      affectedScope: snap.affectedScope,
      outcome: FailedKnownLoss,
      completeness: Incomplete,
      wasQuiescent: snap.wasQuiescent,
    }
    val updatedAttempts: AttemptKey -> AttemptRecord =
      if (snap.attemptKeyOpt != 0) {
        val oldRec = attemptRecords.get(snap.attemptKeyOpt)
        attemptRecords.put(snap.attemptKeyOpt, {
          ...oldRec,
          reported: true,
          completeness: Incomplete,
        })
      } else {
        attemptRecords
      }
    all {
      not(reconciled),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(Set(snap.id)),
      evidenceLog' = evidenceLog.union(Set(ev)),
      completenessGaps' =
        completenessGaps.union(Set({ scope: snap.affectedScope, completeness: Incomplete })),
      attemptRecords' = updatedAttempts,
      seenDeliveryKnownLoss' = true,
      jvms' = jvms,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  action deliverSnapshotFailUncertain(snap: PendingSnapshot): bool = {
    val ev: EvidenceRecord = {
      id: snap.id,
      jvm: snap.jvm,
      attemptKeyOpt: snap.attemptKeyOpt,
      hits: snap.hits,
      attribution: snap.attribution,
      affectedScope: snap.affectedScope,
      outcome: FailedUncertain,
      completeness: Unknown,
      wasQuiescent: snap.wasQuiescent,
    }
    val updatedAttempts: AttemptKey -> AttemptRecord =
      if (snap.attemptKeyOpt != 0) {
        val oldRec = attemptRecords.get(snap.attemptKeyOpt)
        attemptRecords.put(snap.attemptKeyOpt, {
          ...oldRec,
          reported: true,
          completeness: Unknown,
        })
      } else {
        attemptRecords
      }
    all {
      not(reconciled),
      pendingSnapshots.contains(snap),
      pendingSnapshots' = pendingSnapshots.exclude(Set(snap)),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(Set(snap.id)),
      evidenceLog' = evidenceLog.union(Set(ev)),
      completenessGaps' =
        completenessGaps.union(Set({ scope: snap.affectedScope, completeness: Unknown })),
      attemptRecords' = updatedAttempts,
      seenDeliveryUncertain' = true,
      jvms' = jvms,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    }
  }

  // =========================================================================
  // JVM Exit, Missing JVMs & Harness Reconciliation (ADR-0008, ADR-0009)
  // =========================================================================

  // JVM completes cleanly with all active work stopped, no uncollected hits,
  // and no pending snapshots.
  action jvmExitClean(j: JvmId): bool = {
    val js = jvms.get(j)
    all {
      JVMS.contains(j),
      not(reconciled),
      js.lifecycle == JvmRunning,
      not(js.setupActive),
      js.everStartedInvocations.size() > 0,
      js.activeAttempts == Set(),
      js.liveProbes == Set(),
      delayedWrites.filter(dw => dw.jvm == j) == Set(),
      pooledQueue.filter(t => t.jvm == j) == Set(),
      pendingSnapshots.filter(s => s.jvm == j) == Set(),
      jvms' = jvms.put(j, { ...js, lifecycle: JvmExitedClean }),
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // A JVM crashes or never reports for its Expected executions.
  //   knownCrash == true  -> Incomplete evidence for narrowest justified scope
  //   knownCrash == false -> Unknown completeness for narrowest justified scope
  //   scopeKnown == true  -> ScopeJvm(j) (narrowest justified)
  //   scopeKnown == false -> ScopeRun (whole Test run fallback)
  action jvmNeverReports(j: JvmId, knownCrash: bool, scopeKnown: bool): bool = {
    val js = jvms.get(j)
    val gapScope: UncertaintyScope = if (scopeKnown) ScopeJvm(j) else ScopeRun
    val gapComp: Completeness = if (knownCrash) Incomplete else Unknown
    val nextLife: JvmLifecycle =
      if (knownCrash) JvmMissingKnownCrash else JvmMissingUncertain
    // Any pending snapshots belonging to this dead JVM are lost and resolved as failed.
    val lostSnaps = pendingSnapshots.filter(s => s.jvm == j)
    val lostIds = lostSnaps.map(s => s.id)
    val lostEvs = lostSnaps.map(s => {
      id: s.id,
      jvm: s.jvm,
      attemptKeyOpt: s.attemptKeyOpt,
      hits: s.hits,
      attribution: s.attribution,
      affectedScope: gapScope,
      outcome: if (knownCrash) FailedKnownLoss else FailedUncertain,
      completeness: gapComp,
      wasQuiescent: s.wasQuiescent,
    })
    all {
      JVMS.contains(j),
      not(reconciled),
      js.lifecycle == JvmRunning,
      jvms' = jvms.put(j, {
        ...js,
        lifecycle: nextLife,
        activeAttempts: Set(),
        setupActive: false,
        liveProbes: Set(),
        missingScopeKnown: scopeKnown,
      }),
      liveTrueOrigins' = liveTrueOrigins.put(j, Set()),
      delayedWrites' = delayedWrites.filter(dw => dw.jvm != j),
      pooledQueue' = pooledQueue.filter(t => t.jvm != j),
      pendingSnapshots' = pendingSnapshots.exclude(lostSnaps),
      resolvedSnapshotIds' = resolvedSnapshotIds.union(lostIds),
      evidenceLog' = evidenceLog.union(lostEvs),
      completenessGaps' =
        completenessGaps.union(Set({ scope: gapScope, completeness: gapComp })),
      seenMissingJvmKnownCrash' =
        if (knownCrash) true else seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' =
        if (not(knownCrash)) true else seenMissingJvmUncertain,
      seenWholeRunFallback' =
        if (not(scopeKnown)) true else seenWholeRunFallback,
      attemptRecords' = attemptRecords,
      nextSnapshotId' = nextSnapshotId,
      createdSnapshotIds' = createdSnapshotIds,
      reconciled' = reconciled,
      reconciledCompleteness' = reconciledCompleteness,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Test harness reconciles all Expected executions once every JVM has reached
  // a terminal lifecycle state and no snapshots remain pending.
  action reconcileRun: bool = {
    val finalComp: InvocationId -> Completeness =
      INVOCATIONS.mapBy(inv =>
        computeReconciledCompleteness(inv, attemptRecords, completenessGaps, jvms)
      )
    all {
      not(reconciled),
      JVMS.forall(j => jvms.get(j).lifecycle != JvmRunning),
      pendingSnapshots == Set(),
      reconciled' = true,
      reconciledCompleteness' = finalComp,
      jvms' = jvms,
      attemptRecords' = attemptRecords,
      delayedWrites' = delayedWrites,
      pooledQueue' = pooledQueue,
      nextSnapshotId' = nextSnapshotId,
      pendingSnapshots' = pendingSnapshots,
      createdSnapshotIds' = createdSnapshotIds,
      resolvedSnapshotIds' = resolvedSnapshotIds,
      evidenceLog' = evidenceLog,
      completenessGaps' = completenessGaps,
      liveTrueOrigins' = liveTrueOrigins,
      deliveredTruth' = deliveredTruth,
      executedByInvocation' = executedByInvocation,
      seenConcurrentInvocations' = seenConcurrentInvocations,
      seenRetryTwoAttempts' = seenRetryTwoAttempts,
      seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
      seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
      seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
      seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
      seenContainerSharedSetup' = seenContainerSharedSetup,
      seenWholeRunFallback' = seenWholeRunFallback,
      seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
      seenMissingJvmUncertain' = seenMissingJvmUncertain,
      seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
      seenDeliveryUncertain' = seenDeliveryUncertain,
    }
  }

  // Test-only helper (not part of `step`): holds at the terminal reconciled state
  // so `reps`-based randomized tests in tia_runtime_attribution_test can check
  // `allInvariants` across fixed-length walks after reconciliation completes.
  action holdReconciled: bool = all {
    reconciled,
    jvms' = jvms,
    attemptRecords' = attemptRecords,
    delayedWrites' = delayedWrites,
    pooledQueue' = pooledQueue,
    nextSnapshotId' = nextSnapshotId,
    pendingSnapshots' = pendingSnapshots,
    createdSnapshotIds' = createdSnapshotIds,
    resolvedSnapshotIds' = resolvedSnapshotIds,
    evidenceLog' = evidenceLog,
    completenessGaps' = completenessGaps,
    reconciled' = reconciled,
    reconciledCompleteness' = reconciledCompleteness,
    liveTrueOrigins' = liveTrueOrigins,
    deliveredTruth' = deliveredTruth,
    executedByInvocation' = executedByInvocation,
    seenConcurrentInvocations' = seenConcurrentInvocations,
    seenRetryTwoAttempts' = seenRetryTwoAttempts,
    seenPooledTaskOutlivedTest' = seenPooledTaskOutlivedTest,
    seenWorkerWriteDuringOtherInv' = seenWorkerWriteDuringOtherInv,
    seenBufferedFlushDuringOtherInv' = seenBufferedFlushDuringOtherInv,
    seenDelayedWriteAfterLastInv' = seenDelayedWriteAfterLastInv,
    seenContainerSharedSetup' = seenContainerSharedSetup,
    seenWholeRunFallback' = seenWholeRunFallback,
    seenMissingJvmKnownCrash' = seenMissingJvmKnownCrash,
    seenMissingJvmUncertain' = seenMissingJvmUncertain,
    seenDeliveryKnownLoss' = seenDeliveryKnownLoss,
    seenDeliveryUncertain' = seenDeliveryUncertain,
  }

  // =========================================================================
  // Step Relation
  // =========================================================================

  action step: bool = any {
    {
      nondet c = CONTAINERS.oneOf()
      nondet p = PROBES.oneOf()
      runContainerSetup(c, p)
    },
    {
      nondet c = CONTAINERS.oneOf()
      collectContainerSetup(c)
    },
    {
      nondet inv = INVOCATIONS.oneOf()
      nondet att = ATTEMPTS.oneOf()
      startAttempt(inv, att)
    },
    {
      nondet inv = INVOCATIONS.oneOf()
      nondet att = ATTEMPTS.oneOf()
      nondet p = PROBES.oneOf()
      testHitProbe(inv, att, p)
    },
    {
      nondet inv = INVOCATIONS.oneOf()
      nondet att = ATTEMPTS.oneOf()
      nondet p = PROBES.oneOf()
      testBufferDelayedWrite(inv, att, p)
    },
    {
      all {
        delayedWrites.size() > 0,
        {
          nondet dw = delayedWrites.oneOf()
          flushDelayedWrite(dw)
        },
      }
    },
    {
      nondet inv = INVOCATIONS.oneOf()
      nondet att = ATTEMPTS.oneOf()
      nondet p = PROBES.oneOf()
      submitPooledTask(inv, att, p)
    },
    {
      all {
        pooledQueue.size() > 0,
        {
          nondet task = pooledQueue.oneOf()
          workerExecuteTask(task)
        },
      }
    },
    {
      nondet inv = INVOCATIONS.oneOf()
      nondet att = ATTEMPTS.oneOf()
      nondet passed = Set(true, false).oneOf()
      nondet widen = Set(true, false).oneOf()
      endAttemptAndCollect(inv, att, passed, widen)
    },
    {
      nondet j = JVMS.oneOf()
      nondet widen = Set(true, false).oneOf()
      drainPostRunSpillover(j, widen)
    },
    {
      all {
        pendingSnapshots.size() > 0,
        {
          nondet snap = pendingSnapshots.oneOf()
          any {
            deliverSnapshotOk(snap),
            deliverSnapshotFailKnownLoss(snap),
            deliverSnapshotFailUncertain(snap),
          }
        },
      }
    },
    {
      nondet j = JVMS.oneOf()
      jvmExitClean(j)
    },
    {
      nondet j = JVMS.oneOf()
      nondet knownCrash = Set(true, false).oneOf()
      nondet scopeKnown = Set(true, false).oneOf()
      jvmNeverReports(j, knownCrash, scopeKnown)
    },
    reconcileRun,
  }

  // =========================================================================
  // Safety Invariants (Attribution Soundness & Evidence Completeness SEPARATE)
  // =========================================================================

  // 1. Attribution soundness (ADR-0006):
  //    Every delivered observed probe hit has Direct attribution, applicable
  //    Shared attribution, or Unresolved attribution covering every plausible
  //    origin (up to ScopeRun). Shared setup attribution stays distinct from
  //    Unresolved attribution.
  val attributionSoundness: bool = and {
    deliveredTruth.forall(th =>
      match th.origin {
        | OriginInvocation(inv) =>
          hasDirectHit(inv, th.probe, attemptRecords)
          or hasSharedHit(inv, th.probe, evidenceLog)
          or hasUnresolvedHit(inv, th.probe, evidenceLog)
        | OriginSharedSetup(c) =>
          containerInvocations(c).forall(inv =>
            hasSharedHit(inv, th.probe, evidenceLog)
            or hasUnresolvedHit(inv, th.probe, evidenceLog)
          )
      }
    ),
    // Every delivered evidence record attributes its hits via one of the three
    // explicit Attribution variants with a non-empty invocation set.
    evidenceLog.forall(ev =>
      (ev.outcome == DeliveredOk) implies (attributionMembers(ev.attribution).size() > 0)
    ),
  }

  // 2. Evidence completeness safety (ADR-0008, ADR-0009, ADR-0013):
  //    Checked independently from Attribution soundness.
  //    - Known delivery loss -> Incomplete; uncertain delivery -> Unknown;
  //      non-quiescent collection never yields Complete.
  //    - Every missing JVM produces an explicit Incomplete (known crash) or
  //      Unknown (uncertain) completeness gap for the narrowest justified scope
  //      (ScopeJvm(j) when known, ScopeRun when unknown).
  //    - After reconciliation, no expected execution affected by a missing JVM,
  //      delivery loss, racing write, or unreported execution ever degrades to
  //      Complete (never substitutes an empty Complete result).
  val evidenceCompletenessSafety: bool = and {
    evidenceLog.forall(ev => and {
      (ev.outcome == FailedKnownLoss) implies (ev.completeness == Incomplete),
      (ev.outcome == FailedUncertain) implies (ev.completeness == Unknown),
      (not(ev.wasQuiescent) and ev.outcome == DeliveredOk) implies (ev.completeness == Unknown),
      (not(ev.wasQuiescent)) implies (ev.completeness != Complete),
      (ev.completeness == Complete) implies (ev.outcome == DeliveredOk and ev.wasQuiescent),
    }),
    // Missing JVMs always record an explicit gap at the narrowest justified scope.
    JVMS.forall(j => {
      val js = jvms.get(j)
      val expectedScope: UncertaintyScope =
        if (js.missingScopeKnown) ScopeJvm(j) else ScopeRun
      and {
        (js.lifecycle == JvmMissingKnownCrash) implies
          completenessGaps.contains({ scope: expectedScope, completeness: Incomplete }),
        (js.lifecycle == JvmMissingUncertain) implies
          completenessGaps.contains({ scope: expectedScope, completeness: Unknown }),
      }
    }),
    // Reconciled completeness never misreports missing, failed, or uncertain
    // executions as Complete, and preserves Complete for unaffected clean JVMs.
    reconciled implies INVOCATIONS.forall(inv => {
      val comp = reconciledCompleteness.get(inv)
      val j = jvmOf(inv)
      val js = jvms.get(j)
      val att1 = attemptRecords.get(attemptKey(inv, 1))
      val att2 = attemptRecords.get(attemptKey(inv, 2))
      val anyReported = att1.reported or att2.reported
      val coveredByIncomplete =
        completenessGaps.exists(g => g.completeness == Incomplete and scopeMembers(g.scope).contains(inv))
      val coveredByUnknown =
        completenessGaps.exists(g => g.completeness == Unknown and scopeMembers(g.scope).contains(inv))
      and {
        (js.lifecycle == JvmMissingKnownCrash) implies (comp == Incomplete),
        (js.lifecycle == JvmMissingUncertain and not(coveredByIncomplete)) implies (comp == Unknown),
        (not(anyReported)) implies (comp != Complete),
        coveredByIncomplete implies (comp == Incomplete),
        (coveredByUnknown and not(coveredByIncomplete)) implies (comp == Unknown),
        (comp == Complete) implies (
          js.lifecycle == JvmExitedClean
          and anyReported
          and not(coveredByIncomplete)
          and not(coveredByUnknown)
        ),
      }
    }),
  }

  // 3. Attempt retention and per-test union (ADR-0007):
  //    Attempt evidence is kept separately per attempt (failed attempts are never
  //    erased by retries), and perTestAttemptUnion is the exact union of all attempts.
  val attemptRetentionAndUnion: bool =
    INVOCATIONS.forall(inv => {
      val a1 = attemptRecords.get(attemptKey(inv, 1))
      val a2 = attemptRecords.get(attemptKey(inv, 2))
      val unionHits = perTestAttemptUnion(inv, attemptRecords)
      and {
        a1.directHits.subseteq(unionHits),
        a2.directHits.subseteq(unionHits),
        unionHits == a1.directHits.union(a2.directHits),
        // Every delivered Direct record for (inv, att) is retained in attemptRecords.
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

  // 4. Snapshot retention (ADR-0013):
  //    Every created snapshot remains in pendingSnapshots until delivery succeeds
  //    or failure is explicitly recorded in resolvedSnapshotIds / evidenceLog.
  val snapshotRetention: bool = and {
    createdSnapshotIds.forall(id => {
      val inPending = pendingSnapshots.exists(s => s.id == id)
      val isResolved = resolvedSnapshotIds.contains(id)
      (inPending and not(isResolved)) or (not(inPending) and isResolved)
    }),
    resolvedSnapshotIds.forall(id =>
      createdSnapshotIds.contains(id) and evidenceLog.exists(ev => ev.id == id)
    ),
  }

  // 5. Sequential isolation (per-JVM):
  //    Sequential tests on a JVM without shared setup, concurrent invocations,
  //    background work, non-quiescent resets, or run-wide spillover experience
  //    zero cross-test contamination.
  val sequentialIsolation: bool =
    JVMS.forall(j =>
      isJvmCleanSequential(jvms.get(j), evidenceLog) implies
        jvmInvocations(j).forall(inv =>
          PROBES.forall(p =>
            (hasDirectHit(inv, p, attemptRecords)
              or hasSharedHit(inv, p, evidenceLog)
              or hasUnresolvedHit(inv, p, evidenceLog))
            implies executedByInvocation.get(inv).contains(p)
          )
        )
    )

  // Combined safety invariant for single-pass checking.
  val allInvariants: bool = and {
    attributionSoundness,
    evidenceCompletenessSafety,
    attemptRetentionAndUnion,
    snapshotRetention,
    sequentialIsolation,
  }

  // =========================================================================
  // Reachability Witnesses (Positive Predicates + Negated Variants for TLC)
  // =========================================================================

  // 1. Two concurrent Test invocations ran simultaneously and produced Unresolved evidence.
  val witnessConcurrentInvocations: bool =
    seenConcurrentInvocations
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.attribution == UnresolvedAttribution(ScopeJvm(1))
    )

  // 2. Retries: an invocation ran Attempt 1 (failed) and Attempt 2 (passed)
  //    with distinct hits; both attempt records are kept and unioned into
  //    perTestAttemptUnion(inv).
  val witnessRetryUnion: bool =
    seenRetryTwoAttempts
    and INVOCATIONS.exists(inv => {
      val a1 = attemptRecords.get(attemptKey(inv, 1))
      val a2 = attemptRecords.get(attemptKey(inv, 2))
      a1.outcome == AttemptFailed
      and a2.outcome == AttemptPassed
      and a1.directHits.size() > 0
      and a2.directHits.size() > 0
      and a1.directHits != a2.directHits
      and perTestAttemptUnion(inv, attemptRecords) == a1.directHits.union(a2.directHits)
    })

  // 3. Pooled worker task outlived its originating invocation and wrote during
  //    another invocation, producing Unresolved attribution covering both.
  val witnessPooledWorkerDuringOtherInvocation: bool =
    seenPooledTaskOutlivedTest
    and seenWorkerWriteDuringOtherInv
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.size() > 0
      and ev.attribution == UnresolvedAttribution(ScopeJvm(1))
    )

  // 4. Buffered delayed write flushed during another invocation and was attributed
  //    conservatively via Unresolved attribution.
  val witnessBufferedWriteDuringOtherInvocation: bool =
    seenBufferedFlushDuringOtherInv
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.size() > 0
      and ev.attribution == UnresolvedAttribution(ScopeJvm(1))
    )

  // 5. Delayed write (buffered or orphaned pooled task) arrived after the last
  //    invocation finished and was drained into Unresolved attribution.
  val witnessDelayedWriteAfterLastInvocation: bool =
    seenDelayedWriteAfterLastInv
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.attemptKeyOpt == 0
      and ev.hits.size() > 0
      and (ev.attribution == UnresolvedAttribution(ScopeJvm(1))
           or ev.attribution == UnresolvedAttribution(ScopeRun))
    )

  // 6. Container shared setup recorded as SharedAttribution distinct from Unresolved.
  val witnessContainerSharedSetup: bool =
    seenContainerSharedSetup
    and evidenceLog.exists(ev =>
      ev.outcome == DeliveredOk
      and ev.hits.size() > 0
      and ev.attribution == SharedAttribution(1)
    )

  // 7. Unresolved attribution widens to the whole Test run (ScopeRun).
  val witnessWholeRunFallback: bool =
    seenWholeRunFallback
    and (
      evidenceLog.exists(ev => ev.attribution == UnresolvedAttribution(ScopeRun))
      or completenessGaps.exists(g => g.scope == ScopeRun)
    )

  // 8. JVM 2 crashed / never reported (known loss) -> Incomplete for ScopeJvm(2),
  //    while at least one clean invocation on JVM 1 remains Complete after reconciliation.
  val witnessMissingJvmKnownCrashScoped: bool =
    reconciled
    and seenMissingJvmKnownCrash
    and reconciledCompleteness.get(3) == Incomplete
    and jvmInvocations(1).exists(inv => reconciledCompleteness.get(inv) == Complete)

  // 9. JVM 2 never reported (uncertain cause) -> Unknown for ScopeJvm(2),
  //    while at least one clean invocation on JVM 1 remains Complete after reconciliation.
  val witnessMissingJvmUncertainScoped: bool =
    reconciled
    and seenMissingJvmUncertain
    and reconciledCompleteness.get(3) == Unknown
    and jvmInvocations(1).exists(inv => reconciledCompleteness.get(inv) == Complete)

  // 10. Clean sequential tests on JVM 1 without shared setup or background work
  //     have distinct Direct evidence and zero cross-test contamination.
  val witnessCleanSequentialIsolation: bool =
    isJvmCleanSequential(jvms.get(1), evidenceLog)
    and attemptRecords.get(attemptKey(1, 1)).reported
    and attemptRecords.get(attemptKey(2, 1)).reported
    and perTestAttemptUnion(1, attemptRecords).size() > 0
    and perTestAttemptUnion(2, attemptRecords).size() > 0
    and perTestAttemptUnion(1, attemptRecords).intersect(perTestAttemptUnion(2, attemptRecords)) == Set()

  // 11. Delivery failure (known loss or uncertain) recorded explicitly.
  val witnessDeliveryFailure: bool =
    seenDeliveryKnownLoss or seenDeliveryUncertain

  // Negated witnesses for TLC BFS reachability proofs
  val negWitnessConcurrentInvocations: bool = not(witnessConcurrentInvocations)
  val negWitnessRetryUnion: bool = not(witnessRetryUnion)
  val negWitnessPooledWorkerDuringOtherInvocation: bool = not(witnessPooledWorkerDuringOtherInvocation)
  val negWitnessBufferedWriteDuringOtherInvocation: bool = not(witnessBufferedWriteDuringOtherInvocation)
  val negWitnessDelayedWriteAfterLastInvocation: bool = not(witnessDelayedWriteAfterLastInvocation)
  val negWitnessContainerSharedSetup: bool = not(witnessContainerSharedSetup)
  val negWitnessWholeRunFallback: bool = not(witnessWholeRunFallback)
  val negWitnessMissingJvmKnownCrashScoped: bool = not(witnessMissingJvmKnownCrashScoped)
  val negWitnessMissingJvmUncertainScoped: bool = not(witnessMissingJvmUncertainScoped)
  val negWitnessCleanSequentialIsolation: bool = not(witnessCleanSequentialIsolation)
  val negWitnessDeliveryFailure: bool = not(witnessDeliveryFailure)
}
