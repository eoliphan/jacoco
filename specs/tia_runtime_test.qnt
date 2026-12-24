// Deterministic scenario tests, witness checks, and randomized invariant tests
// for specs/tia_runtime.qnt (issue #25, parent #4).
module tia_runtime_test {
  import tia_runtime.* from "./tia_runtime"

  action startDeliveryById(snapId: SnapshotId): bool = {
    val snap = pendingSnapshots.fold(EMPTY_SNAPSHOT, (acc, s) => if (s.id == snapId) s else acc)
    consumerStartDelivery(snap)
  }

  // Nominal quiescent collection: writer writes, flushes, stops; unhit class is
  // skipped without clearing; snapshot is delivered as Complete with zero stale hits.
  run nominalQuiescentCollectionTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(writerRequestLookup(2, 2))
      .then(writerCompleteLookup(2))
      .then(writerExitFrame(2))
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectScanClass(2))
      .then(collectFinishAndReleaseLock)
      .expect(and {
        allInvariants,
        justCompletedQuiescentReset,
        liveProbes == Set(),
        seenUnhitClassSkipped,
        pendingSnapshots.size() == 1,
        storeLockHolder == NoHolder,
      })
      .then(startDeliveryById(1))
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        witnessNominalQuiescentComplete,
        pendingSnapshots == Set(),
        lastDelivery.id == 1,
        lastDelivery.completeness == Complete,
        lastDelivery.hits == Set({ cls: 1, probe: 1 }),
      })

  // Cached probe array held across Reset: active frame writes probe 1, Reset runs
  // while frame remains active, same frame writes probe 2 without re-lookup, then
  // subsequent quiescent collection captures probe 2 losslessly.
  run cachedFrameWriteAcrossResetTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      // Reset while writer 1 remains WActive holding cached boolean[] for class 1
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .expect(and {
        allInvariants,
        writers.get(1).phase == WActive,
        writers.get(1).cachedBeforeReset == Set(1),
        pendingSnapshots.exists(s => s.id == 1 and not(s.wasQuiescent)),
      })
      .then(startDeliveryById(1))
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        lastDelivery.id == 1,
        lastDelivery.completeness == Unknown,
      })
      // Same active frame writes probe 2 across Reset without calling getExecutionData
      .then(writerBufferProbeWrite(1, 1, 2))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 2 }))
      .then(writerExitFrame(1))
      .expect(and {
        allInvariants,
        witnessCachedWriteAcrossReset,
      })
      // Next quiescent collection captures probe 2 losslessly and leaves zero stale bits
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(startDeliveryById(2))
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        liveProbes == Set(),
        lastDelivery.id == 2,
        lastDelivery.completeness == Complete,
        lastDelivery.hits == Set({ cls: 1, probe: 2 }),
      })

  // ADR-0011 race: writer exits frame with an unflushed buffered write; that
  // buffered write flushes between collectScanClass and collectClearClass and
  // is wiped by Reset. Result must be Unknown, never Complete.
  run bufferedWriteFlushesMidCollectRaceTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerBufferProbeWrite(1, 1, 2))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      // Writer stopped, but probe 2 is still in weak-memory writeBuffer
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      // Buffered write flushes right between read and clear
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 2 }))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(startDeliveryById(1))
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        witnessRacingWriteUnknown,
        lastDelivery.id == 1,
        lastDelivery.outcome == DeliveredOk,
        lastDelivery.completeness == Unknown,
        lastDelivery.hits == Set({ cls: 1, probe: 1 }),
      })

  // Quiescent start invalidated when a writer re-enters an already-loaded class
  // lock-free before Reset finishes.
  run writerResumesBeforeResetFinishesTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .expect(collector.wasQuiescent)
      .then(collectScanClass(1))
      // Writer resumes lock-free via already-loaded class during Reset
      .then(writerEnterLoadedClass(1, 1))
      .then(writerBufferProbeWrite(1, 1, 2))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 2 }))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(startDeliveryById(1))
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        lastDelivery.id == 1,
        lastDelivery.completeness == Unknown,
        not(lastDelivery.wasQuiescent),
      })

  // ADR-0013 / ADR-0008: known delivery loss is recorded as Incomplete, never empty Complete.
  run deliveryKnownLossIncompleteTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .expect(pendingSnapshots.size() == 1)
      .then(startDeliveryById(1))
      .then(consumerFailKnownLoss)
      .expect(and {
        allInvariants,
        witnessFailedDeliveryKnownLoss,
        pendingSnapshots == Set(),
        lastDelivery.id == 1,
        lastDelivery.outcome == FailedKnownLoss,
        lastDelivery.completeness == Incomplete,
        lastDelivery.hits == Set({ cls: 1, probe: 1 }),
      })

  // ADR-0013 / ADR-0008: uncertain delivery outcome is recorded as Unknown, never empty Complete.
  run deliveryUncertainUnknownTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(startDeliveryById(1))
      .then(consumerFailUncertain)
      .expect(and {
        allInvariants,
        witnessFailedDeliveryUncertain,
        pendingSnapshots == Set(),
        lastDelivery.id == 1,
        lastDelivery.outcome == FailedUncertain,
        lastDelivery.completeness == Unknown,
        lastDelivery.hits == Set({ cls: 1, probe: 1 }),
      })

  // Store lock release before delivery: concurrent writer lookup, consumer callback
  // lookup (ConsumerLock -> StoreLock), subsequent probe write, and standalone Reset
  // all succeed without deadlock or mutating the pending snapshot.
  run lockFreeDeliveryAndSnapshotImmutabilityTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(startDeliveryById(1))
      // While ConsumerActor holds ConsumerLock delivering snapshot 1:
      // 1) Another writer calls getExecutionData(2) without blocking
      .then(writerRequestLookup(2, 2))
      .then(writerCompleteLookup(2))
      // 2) Consumer callback itself calls getExecutionData(1) (ConsumerLock -> StoreLock)
      .then(consumerRequestLookup(1))
      .then(consumerCompleteLookup)
      // 3) Later probe writes and a standalone Reset occur before delivery completes
      .then(writerBufferProbeWrite(2, 2, 2))
      .then(writerFlushProbeWrite(2, { cls: 2, probe: 2 }))
      .then(writerExitFrame(2))
      .then(resetRequestLock)
      .then(resetAcquireLock)
      .then(resetClearAndReleaseLock)
      // 4) Snapshot 1 finishes delivery unchanged
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        witnessLookupDuringDelivery,
        witnessResetDuringDelivery,
        lastDelivery.id == 1,
        lastDelivery.completeness == Complete,
        lastDelivery.hits == Set({ cls: 1, probe: 1 }),
        liveProbes == Set(),
      })

  // Quiescent standalone reset leaves zero stale bits.
  run quiescentStandaloneResetTest =
    init
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(resetRequestLock)
      .then(resetAcquireLock)
      .then(resetClearAndReleaseLock)
      .expect(and {
        allInvariants,
        justCompletedQuiescentReset,
        liveProbes == Set(),
      })

  // Session ID updated without StoreLock is captured with the snapshot.
  run sessionIdCapturedWithSnapshotTest =
    init
      .then(setSessionId(2))
      .then(writerRequestLookup(1, 1))
      .then(writerCompleteLookup(1))
      .then(writerBufferProbeWrite(1, 1, 1))
      .then(writerFlushProbeWrite(1, { cls: 1, probe: 1 }))
      .then(writerExitFrame(1))
      .then(collectRequestLock)
      .then(collectAcquireLock)
      .then(collectScanClass(1))
      .then(collectClearClass)
      .then(collectFinishAndReleaseLock)
      .then(startDeliveryById(1))
      .then(consumerFinishSuccess)
      .expect(and {
        allInvariants,
        lastDelivery.id == 1,
        lastDelivery.sessionId == 2,
      })

  // Randomized safety invariant check executed by `quint test` in CI.
  run randomizedAllInvariantsTest =
    init
      .then(15.reps(_ => step.expect(allInvariants)))
}
