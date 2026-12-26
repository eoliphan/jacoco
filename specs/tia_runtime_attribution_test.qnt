// Deterministic scenario tests, reachability witness checks, and randomized
// safety invariant tests for specs/tia_runtime_attribution.qnt (issue #26, parent #4).
module tia_runtime_attribution_test {
  import tia_runtime_attribution.* from "./tia_runtime_attribution"

  pure val EMPTY_PENDING: PendingSnapshot = {
    id: 0,
    jvm: 1,
    attemptKeyOpt: 0,
    hits: Set(),
    attribution: DirectAttribution(1),
    affectedScope: ScopeInvocation(1),
    wasQuiescent: false,
    truthHits: Set(),
  }

  action deliverOkById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_PENDING, (acc, s) => if (s.id == snapId) s else acc)
    deliverSnapshotOk(snap)
  }

  action deliverFailKnownLossById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_PENDING, (acc, s) => if (s.id == snapId) s else acc)
    deliverSnapshotFailKnownLoss(snap)
  }

  action deliverFailUncertainById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_PENDING, (acc, s) => if (s.id == snapId) s else acc)
    deliverSnapshotFailUncertain(snap)
  }

  // 1. Sequential isolation: sequential tests without shared setup or background
  //    work get Direct attribution, zero cross-test contamination, and Complete.
  run sequentialIsolationNoContaminationTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      .then(jvmExitClean(1))
      .then(startAttempt(3, 1))
      .then(testHitProbe(3, 1, 3))
      .then(endAttemptAndCollect(3, 1, true, false))
      .then(deliverOkById(3))
      .then(jvmExitClean(2))
      .then(reconcileRun)
      .expect(and {
        allInvariants,
        witnessCleanSequentialIsolation,
        effectiveEvidenceFor(1, attemptRecords, evidenceLog) == Set(1),
        effectiveEvidenceFor(2, attemptRecords, evidenceLog) == Set(2),
        effectiveEvidenceFor(3, attemptRecords, evidenceLog) == Set(3),
        reconciledCompleteness.get(1) == Complete,
        reconciledCompleteness.get(2) == Complete,
        reconciledCompleteness.get(3) == Complete,
      })

  // 2. Retries (ADR-0007): failed Attempt 1 hits probe 1, passed Attempt 2 hits
  //    probe 2; attempt evidence is kept separately and unioned for Invocation 1.
  run retryRetainsAttemptEvidenceAndUnionsTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, false, false))
      .then(deliverOkById(1))
      .then(startAttempt(1, 2))
      .then(testHitProbe(1, 2, 2))
      .then(endAttemptAndCollect(1, 2, true, false))
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessRetryUnion,
        attemptRecords.get(attemptKey(1, 1)).outcome == AttemptFailed,
        attemptRecords.get(attemptKey(1, 1)).directHits == Set(1),
        attemptRecords.get(attemptKey(1, 2)).outcome == AttemptPassed,
        attemptRecords.get(attemptKey(1, 2)).directHits == Set(2),
        perTestAttemptUnion(1, attemptRecords) == Set(1, 2),
      })

  // 3. Container shared setup (ADR-0006): SharedAttribution(1) applies to both
  //    Invocations 1 and 2 in Container 1 and remains distinct from Unresolved.
  run containerSharedSetupDistinctFromUnresolvedTest =
    init
      .then(runContainerSetup(1, 3))
      .then(collectContainerSetup(1))
      .then(deliverOkById(1))
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(2))
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(3))
      .expect(and {
        allInvariants,
        witnessContainerSharedSetup,
        sharedEvidenceFor(1, evidenceLog) == Set(3),
        sharedEvidenceFor(2, evidenceLog) == Set(3),
        sharedEvidenceFor(3, evidenceLog) == Set(),
        unresolvedEvidenceFor(1, evidenceLog) == Set(),
        unresolvedEvidenceFor(2, evidenceLog) == Set(),
        effectiveEvidenceFor(1, attemptRecords, evidenceLog) == Set(1, 3),
        effectiveEvidenceFor(2, attemptRecords, evidenceLog) == Set(2, 3),
      })

  // 4. Two concurrent Test invocations on JVM 1 produce conservative Unresolved
  //    attribution covering both invocations and Unknown completeness for overlap.
  run concurrentInvocationsUnresolvedAttributionTest =
    init
      .then(startAttempt(1, 1))
      .then(startAttempt(2, 1))
      .then(testHitProbe(1, 1, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessConcurrentInvocations,
        unresolvedEvidenceFor(1, evidenceLog) == Set(1, 2),
        unresolvedEvidenceFor(2, evidenceLog) == Set(1, 2),
        unresolvedEvidenceFor(3, evidenceLog) == Set(),
        attemptRecords.get(attemptKey(1, 1)).completeness == Unknown,
      })

  // 5. Pooled worker task outlives Invocation 1 and writes during Invocation 2:
  //    Invocation 2's collection cannot claim DirectAttribution(2); it records
  //    UnresolvedAttribution(ScopeJvm(1)) so Invocation 1 keeps probe 3.
  run pooledWorkerOutlivesTestWritesDuringOtherInvocationTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(submitPooledTask(1, 1, 3))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      // Invocation 1 ended; its pooled task is still queued. Now Invocation 2 runs.
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(workerExecuteTask({ jvm: 1, originInv: 1, probe: 3 }))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessPooledWorkerDuringOtherInvocation,
        attemptRecords.get(attemptKey(1, 1)).directHits == Set(1),
        attemptRecords.get(attemptKey(2, 1)).directHits == Set(),
        unresolvedEvidenceFor(1, evidenceLog) == Set(2, 3),
        unresolvedEvidenceFor(2, evidenceLog) == Set(2, 3),
        effectiveEvidenceFor(1, attemptRecords, evidenceLog) == Set(1, 2, 3),
      })

  // 6. Weak-memory / cached-array buffered write from Invocation 1 flushes
  //    during Invocation 2 after a non-quiescent Reset.
  run bufferedWriteFlushesDuringOtherInvocationTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(testBufferDelayedWrite(1, 1, 3))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .expect(and {
        allInvariants,
        attemptRecords.get(attemptKey(1, 1)).completeness == Unknown,
        jvms.get(1).hasUnquiescedResidual,
      })
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(flushDelayedWrite({ jvm: 1, probe: 3, origin: OriginInvocation(1) }))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessBufferedWriteDuringOtherInvocation,
        unresolvedEvidenceFor(1, evidenceLog) == Set(2, 3),
        unresolvedEvidenceFor(2, evidenceLog) == Set(2, 3),
      })

  // 7. Delayed write (orphaned pooled task + buffered write) arrives AFTER the
  //    last invocation on JVM 1 ends and is drained under Unresolved attribution.
  run delayedWriteAfterLastInvocationDrainedTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(submitPooledTask(1, 1, 3))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      // All invocations on JVM 1 have finished; orphaned task executes late.
      .then(workerExecuteTask({ jvm: 1, originInv: 1, probe: 3 }))
      .then(drainPostRunSpillover(1, false))
      .then(deliverOkById(3))
      .expect(and {
        allInvariants,
        witnessDelayedWriteAfterLastInvocation,
        unresolvedEvidenceFor(1, evidenceLog) == Set(3),
        unresolvedEvidenceFor(2, evidenceLog) == Set(3),
        unresolvedEvidenceFor(3, evidenceLog) == Set(),
      })

  // 8. Unresolved attribution widens to the whole Test run (ScopeRun) when no
  //    narrower JVM bound is justified.
  run wholeRunFallbackScopeTest =
    init
      .then(startAttempt(1, 1))
      .then(submitPooledTask(1, 1, 3))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(workerExecuteTask({ jvm: 1, originInv: 1, probe: 3 }))
      .then(drainPostRunSpillover(1, true))
      .then(deliverOkById(2))
      .expect(and {
        allInvariants,
        witnessWholeRunFallback,
        unresolvedEvidenceFor(1, evidenceLog) == Set(3),
        unresolvedEvidenceFor(2, evidenceLog) == Set(3),
        unresolvedEvidenceFor(3, evidenceLog) == Set(3),
      })

  // 9. Missing JVM (known crash) scopes Incomplete narrowly to ScopeJvm(2),
  //    leaving JVM 1's clean expected executions Complete.
  run missingJvmKnownCrashNarrowScopeTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      .then(jvmExitClean(1))
      .then(jvmNeverReports(2, true, true))
      .then(reconcileRun)
      .expect(and {
        allInvariants,
        witnessMissingJvmKnownCrashScoped,
        reconciledCompleteness.get(1) == Complete,
        reconciledCompleteness.get(2) == Complete,
        reconciledCompleteness.get(3) == Incomplete,
      })

  // 10. Missing JVM (uncertain disappearance) scopes Unknown narrowly to
  //     ScopeJvm(2), leaving JVM 1's clean expected executions Complete.
  run missingJvmUncertainNarrowScopeTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverOkById(2))
      .then(jvmExitClean(1))
      .then(jvmNeverReports(2, false, true))
      .then(reconcileRun)
      .expect(and {
        allInvariants,
        witnessMissingJvmUncertainScoped,
        reconciledCompleteness.get(1) == Complete,
        reconciledCompleteness.get(2) == Complete,
        reconciledCompleteness.get(3) == Unknown,
      })

  // 11. Missing JVM with unknown assignment scope widens Incomplete to ScopeRun.
  run missingJvmUnknownScopeWidensToRunTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverOkById(1))
      .then(jvmExitClean(1))
      .then(jvmNeverReports(2, true, false))
      .then(reconcileRun)
      .expect(and {
        allInvariants,
        witnessWholeRunFallback,
        reconciledCompleteness.get(1) == Incomplete,
        reconciledCompleteness.get(2) == Incomplete,
        reconciledCompleteness.get(3) == Incomplete,
      })

  // 12. Delivery failure records Incomplete (known loss) and Unknown (uncertain)
  //     explicitly without degrading to Complete.
  run deliveryFailuresExplicitCompletenessTest =
    init
      .then(startAttempt(1, 1))
      .then(testHitProbe(1, 1, 1))
      .then(endAttemptAndCollect(1, 1, true, false))
      .then(deliverFailKnownLossById(1))
      .then(startAttempt(2, 1))
      .then(testHitProbe(2, 1, 2))
      .then(endAttemptAndCollect(2, 1, true, false))
      .then(deliverFailUncertainById(2))
      .then(jvmExitClean(1))
      .then(startAttempt(3, 1))
      .then(testHitProbe(3, 1, 3))
      .then(endAttemptAndCollect(3, 1, true, false))
      .then(deliverOkById(3))
      .then(jvmExitClean(2))
      .then(reconcileRun)
      .expect(and {
        allInvariants,
        witnessDeliveryFailure,
        reconciledCompleteness.get(1) == Incomplete,
        reconciledCompleteness.get(2) == Unknown,
        reconciledCompleteness.get(3) == Complete,
      })

  // 13. Randomized safety check across all 5 invariants (runs in CI `quint test`).
  run randomizedAllInvariantsTest =
    init
      .then(25.reps(_ => any { step, holdReconciled }.expect(allInvariants)))
}
