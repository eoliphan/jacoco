// Deterministic scenario tests, reachability witness checks, and randomized
// safety invariant test for specs/tia_runtime_isolation.qnt (issue #27, parent #4).
module tia_runtime_isolation_test {
  import tia_runtime_isolation.* from "./tia_runtime_isolation"

  action deliverOkById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_SNAPSHOT, (acc, s) => if (s.id == snapId) s else acc)
    consumerStartDelivery(snap).then(consumerFinishSuccess)
  }

  action deliverFailKnownLossById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_SNAPSHOT, (acc, s) => if (s.id == snapId) s else acc)
    consumerStartDelivery(snap).then(consumerFailKnownLoss)
  }

  action deliverFailUncertainById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_SNAPSHOT, (acc, s) => if (s.id == snapId) s else acc)
    consumerStartDelivery(snap).then(consumerFailUncertain)
  }

  action loadClass(t: ThreadId, cls: ClassId): bool =
    threadRequestLookup(t, cls).then(threadCompleteLookup(t))

  action switchContext(t: ThreadId, targetCtx: ActiveContext): bool =
    threadRequestContextSwitch(t, targetCtx)
      .then(threadAcquireContextLock(t))
      .then(threadCompleteContextSwitch(t))

  action writeAndFlushContextProbe(t: ThreadId, ctx: ContextId, cls: ClassId, p: ProbeId): bool =
    threadBufferProbeWrite(t, { cls: cls, target: TargetContext(ctx), beforeReset: false }, p)
      .then(threadFlushProbeWrite(t, { cls: cls, probe: p, target: TargetContext(ctx), origin: OriginInvocation(ctx) }))

  // 1. Concurrent contexts write to separate paged Probe tables, allocate
  //    multiple pages, skip unhit classes, and deliver Complete DirectAttribution
  //    with zero cross-context contamination.
  run concurrentContextsIsolatedSeparateTablesTest =
    init
      .then(loadClass(1, 1))
      .then(loadClass(1, 2))
      .then(startAttempt(1, 1))
      .then(startAttempt(2, 1))
      .then(switchContext(1, SomeCtx(1)))
      .then(switchContext(2, SomeCtx(2)))
      // Context 1 allocates both Page 1 (Class 1) and Page 2 (Class 2), hits Class 1 Probe 1
      .then(threadEnterFrame(1, 1))
      .then(threadEnterFrame(1, 2))
      .then(writeAndFlushContextProbe(1, 1, 1, 1))
      // Concurrently, Context 2 enters Class 1 and hits Probe 2 in its own separate Probe table
      .then(threadEnterFrame(2, 1))
      .then(writeAndFlushContextProbe(2, 2, 1, 2))
      .expect(and {
        allInvariants,
        contextTables.get(1) == Set({ cls: 1, probe: 1 }),
        contextTables.get(2) == Set({ cls: 1, probe: 2 }),
        contextAllocatedPages.get(1) == Set(1, 2),
        contextAllocatedPages.get(2) == Set(1),
        spilloverProbes == Set(),
      })
      // Thread 1 finishes and collects Context 1 quiescently while Context 2 is STILL active!
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      .then(collectRequest(CollectContext(1), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectScanClass(2)) // Class 2 unhit -> skipped without clearing
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      // Thread 2 finishes and collects Context 2 quiescently
      .then(threadExitFrame(2))
      .then(switchContext(2, NoContext))
      .then(collectRequest(CollectContext(2), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectScanClass(2))
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessConcurrentContextsIsolated,
        witnessMultiPageAllocation,
        witnessUnhitClassSkipped,
        effectiveEvidenceFor(1, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 1 }),
        effectiveEvidenceFor(2, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(1, evidenceLog) == Set(),
        spilloverEvidenceFor(2, evidenceLog) == Set(),
        attemptRecords.get(attemptKey(1, 1)).completeness == Complete,
        attemptRecords.get(attemptKey(2, 1)).completeness == Complete,
      })

  // 2. Pooled worker without an active context writes to global Spillover after
  //    earlier Invocation 1 ended while Invocation 2 is running; Context 2's
  //    table is unpolluted and Spillover scope covers earlier Invocation 1.
  run pooledWorkerSpilloverCoversEarlierInvocationTest =
    init
      .then(loadClass(1, 1))
      .then(startAttempt(1, 1))
      .then(switchContext(1, SomeCtx(1)))
      .then(threadEnterFrame(1, 1))
      .then(writeAndFlushContextProbe(1, 1, 1, 1))
      .then(submitPooledTask(1, 1, 2))
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      .then(collectRequest(CollectContext(1), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      // Invocation 1 has finished; Invocation 2 starts in Context 2
      .then(startAttempt(2, 1))
      .then(switchContext(2, SomeCtx(2)))
      .then(threadEnterFrame(2, 1))
      .then(writeAndFlushContextProbe(2, 2, 1, 1))
      // Pooled worker (NoContext) runs Invocation 1's orphaned task -> Spillover
      .then(workerExecutePooledTask({ originInv: 1, cls: 1, probe: 2 }))
      .then(threadFlushProbeWrite(WORKER_THREAD, { cls: 1, probe: 2, target: TargetSpillover, origin: OriginInvocation(1) }))
      .expect(and {
        allInvariants,
        contextTables.get(2) == Set({ cls: 1, probe: 1 }),
        spilloverProbes == Set({ cls: 1, probe: 2 }),
      })
      .then(threadExitFrame(2))
      .then(switchContext(2, NoContext))
      .then(collectRequest(CollectContext(2), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(2))
      // Collect global Spillover -> UnresolvedSpillover(ScopeJvm) covering {1, 2}
      .then(collectRequest(CollectSpillover, false, true, false))
      .then(collectAcquireStoreLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(3))
      .expect(and {
        allInvariants,
        witnessPooledWorkerSpillover,
        directEvidenceFor(1, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 1 }),
        directEvidenceFor(2, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 1 }),
        spilloverEvidenceFor(1, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(2, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(3, evidenceLog) == Set(),
        effectiveEvidenceFor(1, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 1 }, { cls: 1, probe: 2 }),
      })

  // 3. Hit without an active context (unknown external origin) widens Spillover
  //    scope automatically to the whole Test run (ScopeRun, covering Invocation 3).
  run spilloverUnknownOriginWidensToWholeRunTest =
    init
      .then(loadClass(1, 1))
      .then(startAttempt(1, 1))
      // Thread 1 has NoContext (unbound) and hits Class 1 Probe 2 -> Spillover
      .then(threadEnterFrame(1, 1))
      .then(threadBufferProbeWrite(1, { cls: 1, target: TargetSpillover, beforeReset: false }, 2))
      .then(threadFlushProbeWrite(1, { cls: 1, probe: 2, target: TargetSpillover, origin: OriginExternalUnknown }))
      .then(threadExitFrame(1))
      // Even with widenToRun=false, spilloverHasUnknownOrigin forces ScopeRun
      .then(collectRequest(CollectSpillover, false, true, false))
      .then(collectAcquireStoreLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      .expect(and {
        allInvariants,
        witnessSpilloverWholeRun,
        spilloverEvidenceFor(1, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(2, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(3, evidenceLog) == Set({ cls: 1, probe: 2 }),
      })

  // 4. Pooled Spillover also widens to ScopeRun when no narrower scope is justified.
  run spilloverExplicitWholeRunFallbackTest =
    init
      .then(loadClass(1, 1))
      .then(startAttempt(1, 1))
      .then(switchContext(1, SomeCtx(1)))
      .then(threadEnterFrame(1, 1))
      .then(submitPooledTask(1, 1, 2))
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      .then(workerExecutePooledTask({ originInv: 1, cls: 1, probe: 2 }))
      .then(threadFlushProbeWrite(WORKER_THREAD, { cls: 1, probe: 2, target: TargetSpillover, origin: OriginInvocation(1) }))
      .then(collectRequest(CollectSpillover, false, true, true))
      .then(collectAcquireStoreLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      .expect(and {
        allInvariants,
        witnessSpilloverWholeRun,
        spilloverEvidenceFor(1, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(2, evidenceLog) == Set({ cls: 1, probe: 2 }),
        spilloverEvidenceFor(3, evidenceLog) == Set({ cls: 1, probe: 2 }),
      })

  // 5. One-time class initialization (<clinit>) triggered while Context 1 is
  //    active records into SharedClinitAttribution (Shared execution evidence),
  //    applies to both Invocations 1 and 2, and stays distinct from Spillover.
  run sharedClinitDistinctFromSpilloverTest =
    init
      .then(loadClass(1, 1))
      .then(startAttempt(1, 1))
      .then(switchContext(1, SomeCtx(1)))
      // Trigger <clinit> for Class 1 while Thread 1 holds Context 1
      .then(threadStartClinit(1, 1))
      .then(threadBufferClinitProbe(1, 1))
      .then(threadFlushProbeWrite(1, { cls: 1, probe: 1, target: TargetClinit, origin: OriginClinit(1) }))
      .then(threadFinishClinit(1))
      .expect(and {
        allInvariants,
        clinitProbes == Set({ cls: 1, probe: 1 }),
        contextTables.get(1) == Set(),
        spilloverProbes == Set(),
        clinitExecCount.get(1) == 1,
      })
      // Normal method in Context 1 hits Probe 2 -> Context 1's table only
      .then(threadEnterFrame(1, 1))
      .then(writeAndFlushContextProbe(1, 1, 1, 2))
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      // Collect <clinit> baseline and Context 1 separately
      .then(collectRequest(CollectClinit(1), false, true, false))
      .then(collectAcquireStoreLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      .then(collectRequest(CollectContext(1), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessSharedClinit,
        sharedClinitEvidenceFor(1, evidenceLog) == Set({ cls: 1, probe: 1 }),
        sharedClinitEvidenceFor(2, evidenceLog) == Set({ cls: 1, probe: 1 }),
        spilloverEvidenceFor(1, evidenceLog) == Set(),
        spilloverEvidenceFor(2, evidenceLog) == Set(),
        directEvidenceFor(1, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 2 }),
        directEvidenceFor(2, attemptRecords, evidenceLog) == Set(),
        effectiveEvidenceFor(1, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 1 }, { cls: 1, probe: 2 }),
        effectiveEvidenceFor(2, attemptRecords, evidenceLog) == Set({ cls: 1, probe: 1 }),
      })

  // 6. Lock ordering across ConsumerLock -> StoreLock -> ContextLock:
  //    consumer callback lookup and context switch interleave with collection
  //    without any cyclic lock wait.
  run contextSwitchAndLockOrderingNoDeadlockTest =
    init
      .then(loadClass(1, 1))
      .then(startAttempt(1, 1))
      .then(startAttempt(2, 1))
      .then(switchContext(1, SomeCtx(1)))
      .then(threadEnterFrame(1, 1))
      .then(writeAndFlushContextProbe(1, 1, 1, 1))
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      .then(collectRequest(CollectContext(1), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      // Consumer starts delivery (acquires ConsumerLock)
      .then({
        val snap = pendingSnapshots.fold(EMPTY_SNAPSHOT, (acc, s) => if (s.id == 1) s else acc)
        consumerStartDelivery(snap)
      })
      // While Consumer holds ConsumerLock, Thread 2 acquires ContextLock to bind Context 2
      .then(threadRequestContextSwitch(2, SomeCtx(2)))
      .then(threadAcquireContextLock(2))
      // Collector requests Context 2 (acquires StoreLock, waits on ContextLock held by Thread 2)
      .then(collectRequest(CollectContext(2), false, true, false))
      .then(collectAcquireStoreLock)
      // Consumer callback requests StoreLock (waits on CollectorActor -> ThreadActor(2): acyclic 2-hop chain!)
      .then(consumerRequestLookup(2))
      .expect(and {
        allInvariants,
        witnessContextSwitchLockInterleaving,
      })
      // Chain unwinds cleanly: Thread 2 releases ContextLock -> Collector finishes -> Consumer finishes
      .then(threadCompleteContextSwitch(2))
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectFinishAndReleaseLock)
      .then(consumerCompleteLookup)
      .then(consumerFinishSuccess)
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        seenLookupDuringDelivery,
        loadedClasses == Set(1, 2),
      })

  // 7. Cached frame writes across Reset and retries retain failed Attempt 1
  //    hits separately and union them with passed Attempt 2 hits (ADR-0007).
  run retryUnionAndCachedWriteAcrossResetTest =
    init
      .then(loadClass(1, 1))
      .then(loadClass(1, 2))
      .then(startAttempt(1, 1))
      .then(switchContext(1, SomeCtx(1)))
      .then(threadEnterFrame(1, 1))
      .then(writeAndFlushContextProbe(1, 1, 1, 1))
      // Mid-attempt collection while Thread 1 still holds cached ref for Class 1
      .then(collectRequest(CollectContext(1), false, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectScanClass(2))
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      // Thread 1 writes Probe 2 via cached ref across Reset without re-lookup
      .then(threadBufferProbeWrite(1, { cls: 1, target: TargetContext(1), beforeReset: true }, 2))
      .then(threadFlushProbeWrite(1, { cls: 1, probe: 2, target: TargetContext(1), origin: OriginInvocation(1) }))
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      // Finish failed Attempt 1
      .then(collectRequest(CollectContext(1), true, false, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectScanClass(2))
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(2))
      // Retry Attempt 2 hits Class 2 Probe 1 and passes
      .then(startAttempt(1, 2))
      .then(switchContext(1, SomeCtx(1)))
      .then(threadEnterFrame(1, 2))
      .then(writeAndFlushContextProbe(1, 1, 2, 1))
      .then(threadExitFrame(1))
      .then(switchContext(1, NoContext))
      .then(collectRequest(CollectContext(1), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectScanClass(2))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(3))
      .expect(and {
        allInvariants,
        witnessCachedWriteAcrossReset,
        witnessRetryUnion,
        attemptRecords.get(attemptKey(1, 1)).outcome == AttemptFailed,
        attemptRecords.get(attemptKey(1, 1)).directHits == Set({ cls: 1, probe: 1 }, { cls: 1, probe: 2 }),
        attemptRecords.get(attemptKey(1, 1)).completeness == Unknown,
        attemptRecords.get(attemptKey(1, 2)).outcome == AttemptPassed,
        attemptRecords.get(attemptKey(1, 2)).directHits == Set({ cls: 2, probe: 1 }),
        attemptRecords.get(attemptKey(1, 2)).completeness == Complete,
        perTestAttemptUnion(1, attemptRecords) == Set({ cls: 1, probe: 1 }, { cls: 1, probe: 2 }, { cls: 2, probe: 1 }),
      })

  // 8. Racing buffered flush during collection produces Unknown completeness,
  //    delivery failures record Incomplete / Unknown explicitly, and quiescent
  //    standalone resetAll reclaims all live probe tables cleanly.
  run racingWriteDeliveryFailuresAndQuiescentResetTest =
    init
      .then(loadClass(1, 1))
      .then(startAttempt(1, 1))
      .then(switchContext(1, SomeCtx(1)))
      .then(threadEnterFrame(1, 1))
      .then(writeAndFlushContextProbe(1, 1, 1, 1))
      // Buffer Probe 2 without flushing yet, exit frame
      .then(threadBufferProbeWrite(1, { cls: 1, target: TargetContext(1), beforeReset: false }, 2))
      .then(threadExitFrame(1))
      // Collector scans Class 1 (sees Probe 1), then buffered Probe 2 flushes BEFORE clear!
      .then(collectRequest(CollectContext(1), false, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(threadFlushProbeWrite(1, { cls: 1, probe: 2, target: TargetContext(1), origin: OriginInvocation(1) }))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(deliverOkById(1))
      // Delivery failure (known loss -> Incomplete) and uncertain (-> Unknown)
      .then(switchContext(1, NoContext))
      .then(collectRequest(CollectContext(1), true, true, false))
      .then(collectAcquireStoreLock)
      .then(collectAcquireContextLock)
      .then(collectScanClass(1))
      .then(collectFinishAndReleaseLock)
      .then(deliverFailKnownLossById(2))
      .then(collectRequest(CollectSpillover, false, true, false))
      .then(collectAcquireStoreLock)
      .then(collectScanClass(1))
      .then(collectFinishAndReleaseLock)
      .then(deliverFailUncertainById(3))
      // Quiescent standalone resetAll leaves zero stale bits across all tables
      .then(resetRequestLock)
      .then(resetAcquireLock)
      .then(resetClearAndReleaseLock)
      .expect(and {
        allInvariants,
        witnessRacingWriteUnknown,
        witnessDeliveryFailure,
        seenDeliveryKnownLoss,
        seenDeliveryUncertain,
        justCompletedQuiescentReset == ResetAll,
        attemptRecords.get(attemptKey(1, 1)).completeness == Incomplete,
      })

  // 9. Randomized safety invariant check across all 9 invariants (runs in CI `quint test`).
  run randomizedAllInvariantsTest =
    init
      .then(25.reps(_ => step.expect(allInvariants)))
}
