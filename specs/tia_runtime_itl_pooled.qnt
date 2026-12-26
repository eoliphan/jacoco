// Rejected-design counterexample model: InheritableThreadLocal context
// propagation on reused pooled worker threads.
//
// Purpose (issue #26, parent #4):
//   Demonstrates why InheritableThreadLocal (ITL) is UNSOUND for attributing
//   probe hits executed on pooled worker threads (ForkJoinPool / ExecutorService).
//
// In this rejected variant:
//   - Each Test invocation sets its InvocationId in an InheritableThreadLocal
//     on the test thread.
//   - The first task submission lazily spawns the pooled worker thread, which
//     inherits the submitting test's InvocationId once at thread creation time.
//   - Subsequent task submissions from later Test invocations reuse the same
//     pooled worker thread; InheritableThreadLocal does NOT update on task reuse.
//   - When the worker executes Test 2's task, it reads the stale ITL value
//     SomeInv(1) and attributes probe 2 exclusively as DirectAttribution(1).
//   - Test 2 silently loses its observed hit (violating attributionSoundness)
//     and Test 1 is falsely contaminated with probe 2.
module tia_runtime_itl_pooled {

  type InvocationId = int
  type ProbeId = int

  pure val INVOCATIONS: Set[InvocationId] = Set(1, 2)
  pure val PROBES: Set[ProbeId] = Set(1, 2)

  type OptInv =
    | NoInv
    | SomeInv(InvocationId)

  type PooledTask = {
    originInv: InvocationId,
    probe: ProbeId,
  }

  var activeTest: OptInv
  var workerCreated: bool
  var workerItl: OptInv
  var taskQueue: Set[PooledTask]
  var directEvidence: InvocationId -> Set[ProbeId]
  var unresolvedEvidence: Set[ProbeId]
  var observedTruth: Set[PooledTask]

  action init: bool = all {
    activeTest' = NoInv,
    workerCreated' = false,
    workerItl' = NoInv,
    taskQueue' = Set(),
    directEvidence' = INVOCATIONS.mapBy(_ => Set()),
    unresolvedEvidence' = Set(),
    observedTruth' = Set(),
  }

  action startInvocation(inv: InvocationId): bool = all {
    INVOCATIONS.contains(inv),
    activeTest == NoInv,
    activeTest' = SomeInv(inv),
    workerCreated' = workerCreated,
    workerItl' = workerItl,
    taskQueue' = taskQueue,
    directEvidence' = directEvidence,
    unresolvedEvidence' = unresolvedEvidence,
    observedTruth' = observedTruth,
  }

  action endInvocation: bool = all {
    activeTest != NoInv,
    activeTest' = NoInv,
    workerCreated' = workerCreated,
    workerItl' = workerItl,
    taskQueue' = taskQueue,
    directEvidence' = directEvidence,
    unresolvedEvidence' = unresolvedEvidence,
    observedTruth' = observedTruth,
  }

  // Submitting a task lazily creates the pooled worker on first use (copying
  // the parent thread's ITL once) and reuses the existing worker thereafter
  // without updating workerItl.
  action submitPooledTask(p: ProbeId): bool = {
    val submittingInv: InvocationId = match activeTest {
      | SomeInv(i) => i
      | NoInv => 0
    }
    val task: PooledTask = { originInv: submittingInv, probe: p }
    all {
      PROBES.contains(p),
      activeTest != NoInv,
      not(taskQueue.contains(task)),
      taskQueue' = taskQueue.union(Set(task)),
      workerCreated' = true,
      workerItl' = if (not(workerCreated)) activeTest else workerItl,
      activeTest' = activeTest,
      directEvidence' = directEvidence,
      unresolvedEvidence' = unresolvedEvidence,
      observedTruth' = observedTruth,
    }
  }

  // Pooled worker executes a task and attributes the probe hit using its sticky
  // InheritableThreadLocal value (workerItl).
  action workerRunTask(task: PooledTask): bool = all {
    workerCreated,
    taskQueue.contains(task),
    taskQueue' = taskQueue.exclude(Set(task)),
    observedTruth' = observedTruth.union(Set(task)),
    directEvidence' = match workerItl {
      | SomeInv(itlInv) =>
        directEvidence.put(itlInv, directEvidence.get(itlInv).union(Set(task.probe)))
      | NoInv => directEvidence
    },
    unresolvedEvidence' = match workerItl {
      | SomeInv(_) => unresolvedEvidence
      | NoInv => unresolvedEvidence.union(Set(task.probe))
    },
    activeTest' = activeTest,
    workerCreated' = workerCreated,
    workerItl' = workerItl,
  }

  action step: bool = any {
    {
      nondet inv = INVOCATIONS.oneOf()
      startInvocation(inv)
    },
    endInvocation,
    {
      nondet p = PROBES.oneOf()
      submitPooledTask(p)
    },
    {
      all {
        taskQueue.size() > 0,
        {
          nondet task = taskQueue.oneOf()
          workerRunTask(task)
        },
      }
    },
  }

  // Safety property violated by InheritableThreadLocal on reused pooled workers:
  // every observed probe hit must remain attributed to its originating Test
  // invocation (directly or via unresolved spillover).
  val attributionSoundness: bool =
    observedTruth.forall(th =>
      directEvidence.get(th.originInv).contains(th.probe)
      or unresolvedEvidence.contains(th.probe)
    )

  // Deterministic counterexample test proving InheritableThreadLocal violates
  // attributionSoundness when a pooled worker created during Test 1 is reused
  // for a task submitted by Test 2.
  run itlPooledWorkerCounterexampleTest =
    init
      // 1. Test 1 runs and submits probe 1; pooled worker is lazily created and
      //    inherits workerItl = SomeInv(1).
      .then(startInvocation(1))
      .then(submitPooledTask(1))
      .then(workerRunTask({ originInv: 1, probe: 1 }))
      .then(endInvocation)
      .expect(and {
        attributionSoundness,
        workerCreated,
        workerItl == SomeInv(1),
        directEvidence.get(1) == Set(1),
        directEvidence.get(2) == Set(),
      })
      // 2. Test 2 runs and submits probe 2; pooled worker is reused with stale
      //    workerItl = SomeInv(1), misattributing probe 2 to Test 1 only.
      .then(startInvocation(2))
      .then(submitPooledTask(2))
      .then(workerRunTask({ originInv: 2, probe: 2 }))
      .expect(and {
        not(attributionSoundness),
        workerItl == SomeInv(1),
        directEvidence.get(1) == Set(1, 2),
        directEvidence.get(2) == Set(),
        unresolvedEvidence == Set(),
      })
}
