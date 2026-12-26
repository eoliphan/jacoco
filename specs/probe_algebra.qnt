// -*- mode: Bluespec; -*-
// Formal Spec 2 (Issue #28, parent #5):
// Tail Probe layout [0..N_std-1 | N_std..N_std+M_entry-1], stock single-predecessor
// Control flow forest backward Coverage inference, standard coverage non-interference,
// separate Method-entry observation resolution, missing-tail vs zero-hit distinction,
// and Probe ID meaning-based compatibility (ADR-0001, ADR-0002, ADR-0003, ADR-0010, ADR-0014).
//
// Out of scope for #28 (tracked in #29 / #5):
// Coverage filter composition (ignore, merge, replaceBranches) and Kotlin SMAP fragments.
//
// Tooling: Quint 0.32.0 (CI formal-specs job runs typecheck, test, run --max-samples=10000
// against the default main module `probe_algebra`; bounded model checking runs with Apalache).

// Pure domain types, stock single-predecessor Control flow forest analysis,
// tail Probe layout construction, separate Method-entry observation resolution,
// Probe ID meaning-based compatibility, and modeled ClassCfg topologies.
module probe_algebra_model {

  // =========================================================================
  // 1. Domain Types and Bounds
  // =========================================================================

  type ClassId = int
  type ClassName = str
  type MethodId = int
  type InsnId = int
  type BranchId = int
  type LineNo = int
  type ProbeId = int

  // Unknown line sentinel matching ISourceNode.UNKNOWN_LINE (-1).
  pure val UNKNOWN_LINE: LineNo = -1
  pure val NO_METHOD: MethodId = -1

  // Bounded finite universes (constant bounds for Apalache SMT encoding).
  pure val MAX_INSNS: int = 5
  pure val MAX_STD_PROBES: int = 4
  pure val MAX_ENTRY_PROBES: int = 2
  pure val MAX_TOTAL_PROBES: int = 6

  pure val INSN_UNIVERSE: Set[InsnId] = 0.to(MAX_INSNS - 1)
  pure val STD_PROBE_UNIVERSE: Set[ProbeId] = 0.to(MAX_STD_PROBES - 1)
  pure val PROBE_ID_UNIVERSE: Set[ProbeId] = 0.to(MAX_TOTAL_PROBES - 1)
  pure val LINE_UNIVERSE: Set[LineNo] = Set(10, 20, 30, 40)

  // Instrumentation policy tag carried in the versioned layout fingerprint (ADR-0014).
  type InstrPolicy =
    | PolicyStandardOnly
    | PolicyTailEntryAll
    | PolicyTailEntrySelective
    | PolicyTailEntryReordered
    | PolicyPermutedStandard
    | PolicySplitShifted
    | PolicyPrefixEntry

  // Outgoing control-flow target of an instruction branch in stock InstructionsBuilder:
  // NoEdge (unused branch slot), EdgeToInsn(target) (single-predecessor CFG edge),
  // or EdgeToProbe(pid) (direct standard probe in [0..N_std-1]).
  type BranchTarget =
    | NoEdge
    | EdgeToInsn(InsnId)
    | EdgeToProbe(ProbeId)

  // Semantic meaning of a single Probe ID within a class's Probe layout (ADR-0010, ADR-0014).
  type ProbeMeaning =
    | StdProbe({ methodId: MethodId, insnId: InsnId, branchId: BranchId })
    | EntryProbe({ methodId: MethodId })
    | NoProbe

  // Versioned Probe layout for a class (ADR-0010, ADR-0014).
  // Standard probes occupy [0..nStd-1]; tail method-entry probes occupy [nStd..nStd+mEntry-1].
  // `meanings` has constant domain PROBE_ID_UNIVERSE with `NoProbe` outside [0..nStd+mEntry-1].
  type ProbeLayout = {
    classId: ClassId,
    className: ClassName,
    formatVersion: int,
    policy: InstrPolicy,
    nStd: int,
    mEntry: int,
    meanings: ProbeId -> ProbeMeaning,
  }

  // Versioned Probe layout fingerprint derived from policy and ordered Probe ID meanings (ADR-0014).
  type LayoutFingerprint = {
    formatVersion: int,
    policy: InstrPolicy,
    nStd: int,
    mEntry: int,
    meanings: ProbeId -> ProbeMeaning,
  }

  // Single-predecessor Control flow forest specification for a class.
  // Each instruction i in `insns` has up to two outgoing branches `b0[i]` and `b1[i]`.
  // Unused indices outside `insns` carry NO_METHOD, UNKNOWN_LINE, and NoEdge.
  type ClassCfg = {
    cfgId: int,
    classId: ClassId,
    className: ClassName,
    methods: Set[MethodId],
    insns: Set[InsnId],
    insnMethod: InsnId -> MethodId,
    insnLine: InsnId -> LineNo,
    b0: InsnId -> BranchTarget,
    b1: InsnId -> BranchTarget,
    nStd: int,
    stdMeanings: ProbeId -> ProbeMeaning,
  }

  // Flat boolean coverage state of each instruction's outgoing branches (0 and 1).
  type CoveredState = {
    c0: InsnId -> bool,
    c1: InsnId -> bool,
  }

  // JaCoCo missed/covered counter pair (CounterImpl).
  type Counter = {
    missed: int,
    covered: int,
  }

  // Per-instruction standard coverage (Instruction.java).
  type InsnCoverage = {
    c0: bool,
    c1: bool,
    insnCounter: Counter,
    branchCounter: Counter,
  }

  // Per-line standard coverage (LineImpl / SourceNodeImpl).
  type LineCoverage = {
    insnCounter: Counter,
    branchCounter: Counter,
    covered: bool,
  }

  // Per-method standard coverage counters (MethodCoverageImpl).
  type MethodSummary = {
    containsCode: bool,
    insnCounter: Counter,
    branchCounter: Counter,
    lineCounter: Counter,
    methodCounter: Counter,
    complexityCounter: Counter,
  }

  // Per-class standard coverage counters (ClassCoverageImpl).
  type ClassSummary = {
    insnCounter: Counter,
    branchCounter: Counter,
    lineCounter: Counter,
    methodCounter: Counter,
    complexityCounter: Counter,
    classCounter: Counter,
  }

  // Execution data observed for a class.
  // When `execPresent == false`, stock Analyzer sees `probes == null`.
  // When `tailPresent == false`, the tail range is absent (standard-only execution data),
  // distinct from `tailPresent == true` with all tail probes false.
  type ExecutionObservation = {
    execPresent: bool,
    stdHits: ProbeId -> bool,
    tailPresent: bool,
    tailHits: ProbeId -> bool,
  }

  // Class-level tail observation availability (AC5).
  type TailStatus =
    | TailUnavailable
    | TailNoHits
    | TailHasHits

  // Per-method Method-entry observation (AC4, AC5).
  // EntryUnavailable is strictly distinct from EntryNotHit.
  type EntryObservation =
    | EntryUnavailable
    | EntryNotHit
    | EntryHit

  // Selector for peer layouts used to test Probe ID meaning-based compatibility (AC6).
  type PeerKind =
    | PeerExactCopy
    | PeerStandardOnly
    | PeerAlternateTail
    | PeerSwappedTailSameCount
    | PeerPermutedStdSameCount
    | PeerSplitShiftSameCount
    | PeerDifferentClassId
    | PeerDifferentClassName

  // =========================================================================
  // 2. Pure Helpers: Ranges, Counters, and Layout Construction
  // =========================================================================

  pure def idRange(start: int, count: int): Set[int] =
    PROBE_ID_UNIVERSE.filter(i => start <= i and i < start + count)

  pure def stdProbeIds(nStd: int): Set[ProbeId] =
    idRange(0, nStd)

  pure def tailProbeIds(nStd: int, mEntry: int): Set[ProbeId] =
    idRange(nStd, mEntry)

  pure def allProbeIds(nStd: int, mEntry: int): Set[ProbeId] =
    idRange(0, nStd + mEntry)

  pure def totalProbes(layout: ProbeLayout): int =
    layout.nStd + layout.mEntry

  pure val COUNTER_ZERO: Counter =
    { missed: 0, covered: 0 }

  pure def addCounter(a: Counter, b: Counter): Counter =
    { missed: a.missed + b.missed, covered: a.covered + b.covered }

  pure def maxInt(a: int, b: int): int =
    if (a >= b) a else b

  pure def layoutFingerprint(layout: ProbeLayout): LayoutFingerprint = {
    formatVersion: layout.formatVersion,
    policy: layout.policy,
    nStd: layout.nStd,
    mEntry: layout.mEntry,
    meanings: layout.meanings,
  }

  pure def sameFingerprint(a: LayoutFingerprint, b: LayoutFingerprint): bool = and {
    a.formatVersion == b.formatVersion,
    a.policy == b.policy,
    a.nStd == b.nStd,
    a.mEntry == b.mEntry,
    PROBE_ID_UNIVERSE.forall(pid => a.meanings.get(pid) == b.meanings.get(pid)),
  }

  // Methods of a class that actually contain bytecode instructions (MethodCoverageImpl.containsCode).
  pure def executableMethods(cfg: ClassCfg): Set[MethodId] =
    cfg.methods.filter(m => cfg.insns.exists(i => cfg.insnMethod.get(i) == m))

  // Build the baseline standard-only Probe layout [0..N_std-1] (M_entry == 0).
  pure def buildBaselineLayout(cfg: ClassCfg): ProbeLayout = {
    classId: cfg.classId,
    className: cfg.className,
    formatVersion: 1,
    policy: PolicyStandardOnly,
    nStd: cfg.nStd,
    mEntry: 0,
    meanings: PROBE_ID_UNIVERSE.mapBy(pid =>
      if (pid < cfg.nStd) cfg.stdMeanings.get(pid) else NoProbe
    ),
  }

  // Build a tail-appended Probe layout [0..N_std-1 | N_std..N_std+M_entry-1].
  // `tailOrder` lists the distinct executable target methods assigned to tail indices
  // N_std, N_std+1, ..., N_std + length(tailOrder) - 1.
  pure def buildTailLayout(
    cfg: ClassCfg,
    tailOrder: List[MethodId],
    policy: InstrPolicy
  ): ProbeLayout = {
    val nStd = cfg.nStd
    val mEntry = tailOrder.length()
    val meanings = PROBE_ID_UNIVERSE.mapBy(pid =>
      if (pid < nStd) {
        cfg.stdMeanings.get(pid)
      } else if (pid < nStd + mEntry) {
        EntryProbe({ methodId: tailOrder.nth(pid - nStd) })
      } else {
        NoProbe
      }
    )
    {
      classId: cfg.classId,
      className: cfg.className,
      formatVersion: 1,
      policy: policy,
      nStd: nStd,
      mEntry: mEntry,
      meanings: meanings,
    }
  }

  // Construct the baseline standard-only probe vector over [0..N_std-1].
  pure def baselineProbeVectorOf(
    cfg: ClassCfg,
    obs: ExecutionObservation
  ): ProbeId -> bool =
    PROBE_ID_UNIVERSE.mapBy(pid =>
      obs.execPresent and pid < cfg.nStd and obs.stdHits.get(pid)
    )

  // Construct the extended probe vector over [0..N_std-1 | N_std..N_std+M_entry-1].
  // When `obs.execPresent == false`, stock Analyzer sees `probes == null` (all false).
  // When `obs.tailPresent == false`, only [0..N_std-1] is active.
  pure def extendedProbeVectorOf(
    layout: ProbeLayout,
    obs: ExecutionObservation
  ): ProbeId -> bool = {
    val activeLen = if (obs.tailPresent) layout.nStd + layout.mEntry else layout.nStd
    PROBE_ID_UNIVERSE.mapBy(pid =>
      if (not(obs.execPresent) or pid >= activeLen) {
        false
      } else if (pid < layout.nStd) {
        obs.stdHits.get(pid)
      } else {
        obs.tailHits.get(pid)
      }
    )
  }

  // =========================================================================
  // 3. Stock Single-Predecessor Control Flow Forest Analysis (AC2)
  // =========================================================================

  pure val EMPTY_COVERED: CoveredState = {
    c0: INSN_UNIVERSE.mapBy(_ => false),
    c1: INSN_UNIVERSE.mapBy(_ => false),
  }

  // Evaluate a single outgoing branch target against `probes` and current `cov`.
  pure def evalBranchTarget(
    target: BranchTarget,
    probes: ProbeId -> bool,
    cov: CoveredState
  ): bool =
    match target {
      | NoEdge => false
      | EdgeToProbe(pid) => probes.get(pid)
      | EdgeToInsn(dst) => cov.c0.get(dst) or cov.c1.get(dst)
    }

  // Single backward propagation pass matching Instruction.propagateExecutedBranch.
  pure def propagateStep(
    cfg: ClassCfg,
    probes: ProbeId -> bool,
    cov: CoveredState
  ): CoveredState = {
    c0: INSN_UNIVERSE.mapBy(i => evalBranchTarget(cfg.b0.get(i), probes, cov)),
    c1: INSN_UNIVERSE.mapBy(i => evalBranchTarget(cfg.b1.get(i), probes, cov)),
  }

  // Fixed-point backward propagation across the single-predecessor forest.
  // For any acyclic forest of height <= 4, 4 passes always reach the least fixed point
  // (checked by invariant `cfgForestWellFormed`).
  pure def propagateCoverage(
    cfg: ClassCfg,
    probes: ProbeId -> bool
  ): CoveredState =
    List(1, 2, 3, 4).foldl(EMPTY_COVERED, (acc, _) =>
      propagateStep(cfg, probes, acc)
    )

  // Structural check: is `cfg` a valid single-predecessor Control flow forest?
  pure def targetInsnSet(t: BranchTarget): Set[InsnId] =
    match t {
      | EdgeToInsn(dst) => Set(dst)
      | _ => Set()
    }

  pure def stepReach(cfg: ClassCfg, reach: InsnId -> Set[InsnId]): InsnId -> Set[InsnId] =
    INSN_UNIVERSE.mapBy(i => {
      val d0 = targetInsnSet(cfg.b0.get(i))
      val d1 = targetInsnSet(cfg.b1.get(i))
      val direct = d0.union(d1)
      val ind0 = d0.fold(Set(), (acc, t) => acc.union(reach.get(t)))
      val ind1 = d1.fold(Set(), (acc, t) => acc.union(reach.get(t)))
      direct.union(ind0).union(ind1)
    })

  pure def reachableViaInsnEdges(cfg: ClassCfg): InsnId -> Set[InsnId] =
    List(1, 2, 3, 4).foldl(INSN_UNIVERSE.mapBy(_ => Set()), (acc, _) =>
      stepReach(cfg, acc)
    )

  pure def predecessorCount(cfg: ClassCfg, target: InsnId): int =
    cfg.insns.fold(0, (acc, i) =>
      acc +
      (if (cfg.b0.get(i) == EdgeToInsn(target)) 1 else 0) +
      (if (cfg.b1.get(i) == EdgeToInsn(target)) 1 else 0)
    )

  pure def probeBindingCount(cfg: ClassCfg, pid: ProbeId): int =
    cfg.insns.fold(0, (acc, i) =>
      acc +
      (if (cfg.b0.get(i) == EdgeToProbe(pid)) 1 else 0) +
      (if (cfg.b1.get(i) == EdgeToProbe(pid)) 1 else 0)
    )

  pure def targetWellFormed(cfg: ClassCfg, src: InsnId, t: BranchTarget): bool =
    match t {
      | NoEdge => true
      | EdgeToInsn(dst) =>
          cfg.insns.contains(dst) and cfg.insnMethod.get(dst) == cfg.insnMethod.get(src)
      | EdgeToProbe(pid) =>
          0 <= pid and pid < cfg.nStd
    }

  pure def isValidSinglePredecessorForest(cfg: ClassCfg): bool = {
    val reach = reachableViaInsnEdges(cfg)
    and {
      cfg.nStd >= 0,
      cfg.nStd <= MAX_STD_PROBES,
      cfg.insns.subseteq(INSN_UNIVERSE),
      // Active instructions belong to declared methods; inactive slots have NoEdge.
      cfg.insns.forall(i => and {
        cfg.methods.contains(cfg.insnMethod.get(i)),
        targetWellFormed(cfg, i, cfg.b0.get(i)),
        targetWellFormed(cfg, i, cfg.b1.get(i)),
      }),
      INSN_UNIVERSE.forall(i =>
        not(cfg.insns.contains(i)) implies (cfg.b0.get(i) == NoEdge and cfg.b1.get(i) == NoEdge)
      ),
      // Single-predecessor property: every instruction has at most 1 incoming EdgeToInsn.
      cfg.insns.forall(t => predecessorCount(cfg, t) <= 1),
      // Acyclicity: no instruction reaches itself along EdgeToInsn edges.
      cfg.insns.forall(i => not(reach.get(i).contains(i))),
      // Bijection on standard probes: each pid in [0..nStd-1] binds to exactly one (insn, branch),
      // and cfg.stdMeanings agrees with the CFG's EdgeToProbe bindings.
      stdProbeIds(cfg.nStd).forall(pid => probeBindingCount(cfg, pid) == 1),
      stdProbeIds(cfg.nStd).forall(pid =>
        match cfg.stdMeanings.get(pid) {
          | StdProbe(sp) => and {
              cfg.insns.contains(sp.insnId),
              cfg.insnMethod.get(sp.insnId) == sp.methodId,
              (sp.branchId == 0 and cfg.b0.get(sp.insnId) == EdgeToProbe(pid)) or
              (sp.branchId == 1 and cfg.b1.get(sp.insnId) == EdgeToProbe(pid)),
            }
          | _ => false
        }
      ),
    }
  }

  // Per-instruction counters matching Instruction.getInstructionCounter / getBranchCounter.
  pure def insnCoverageOf(
    cfg: ClassCfg,
    cov: CoveredState,
    i: InsnId
  ): InsnCoverage = {
    val has0 = cfg.b0.get(i) != NoEdge
    val has1 = cfg.b1.get(i) != NoEdge
    val totalBranches = (if (has0) 1 else 0) + (if (has1) 1 else 0)
    val cov0 = cov.c0.get(i)
    val cov1 = cov.c1.get(i)
    val covCount = (if (cov0) 1 else 0) + (if (cov1) 1 else 0)
    val insnC = if (cov0 or cov1) { missed: 0, covered: 1 } else { missed: 1, covered: 0 }
    val branchC =
      if (totalBranches < 2) COUNTER_ZERO
      else { missed: totalBranches - covCount, covered: covCount }
    {
      c0: cov0,
      c1: cov1,
      insnCounter: insnC,
      branchCounter: branchC,
    }
  }

  // Complexity contribution of a single instruction (MethodCoverageImpl.increment).
  pure def insnComplexityContribution(branchC: Counter): Counter = {
    val total = branchC.missed + branchC.covered
    if (total > 1) {
      val c = maxInt(0, branchC.covered - 1)
      val m = maxInt(0, total - c - 1)
      { missed: m, covered: c }
    } else {
      COUNTER_ZERO
    }
  }

  // Active source lines for a subset of instructions (excluding UNKNOWN_LINE).
  pure def activeLinesOf(cfg: ClassCfg, scopeInsns: Set[InsnId]): Set[LineNo] =
    LINE_UNIVERSE.filter(ln => scopeInsns.exists(i => cfg.insnLine.get(i) == ln))

  // Per-line standard coverage (SourceNodeImpl.incrementLine).
  pure def lineCoverageOf(
    cfg: ClassCfg,
    cov: CoveredState,
    scopeInsns: Set[InsnId],
    ln: LineNo
  ): LineCoverage = {
    val onLine = scopeInsns.filter(i => cfg.insnLine.get(i) == ln)
    val agg = onLine.fold({ insn: COUNTER_ZERO, br: COUNTER_ZERO }, (acc, i) => {
      val ic = insnCoverageOf(cfg, cov, i)
      {
        insn: addCounter(acc.insn, ic.insnCounter),
        br: addCounter(acc.br, ic.branchCounter),
      }
    })
    {
      insnCounter: agg.insn,
      branchCounter: agg.br,
      covered: agg.insn.covered > 0,
    }
  }

  pure def lineSummaryOf(
    cfg: ClassCfg,
    cov: CoveredState,
    scopeInsns: Set[InsnId]
  ): Counter =
    activeLinesOf(cfg, scopeInsns).fold(COUNTER_ZERO, (acc, ln) => {
      val anyCovered = scopeInsns.exists(i =>
        cfg.insnLine.get(i) == ln and (cov.c0.get(i) or cov.c1.get(i))
      )
      if (anyCovered) addCounter(acc, { missed: 0, covered: 1 })
      else addCounter(acc, { missed: 1, covered: 0 })
    })

  // Per-method standard coverage matching MethodCoverageCalculator + MethodCoverageImpl.
  pure def methodSummaryOf(
    cfg: ClassCfg,
    cov: CoveredState,
    m: MethodId
  ): MethodSummary = {
    val mInsns = cfg.insns.filter(i => cfg.insnMethod.get(i) == m)
    if (mInsns.size() == 0) {
      {
        containsCode: false,
        insnCounter: COUNTER_ZERO,
        branchCounter: COUNTER_ZERO,
        lineCounter: COUNTER_ZERO,
        methodCounter: COUNTER_ZERO,
        complexityCounter: COUNTER_ZERO,
      }
    } else {
      val agg = mInsns.fold({ insn: COUNTER_ZERO, br: COUNTER_ZERO, comp: COUNTER_ZERO }, (acc, i) => {
        val ic = insnCoverageOf(cfg, cov, i)
        {
          insn: addCounter(acc.insn, ic.insnCounter),
          br: addCounter(acc.br, ic.branchCounter),
          comp: addCounter(acc.comp, insnComplexityContribution(ic.branchCounter)),
        }
      })
      val lineC = lineSummaryOf(cfg, cov, mInsns)
      val methodC = if (agg.insn.covered > 0) { missed: 0, covered: 1 } else { missed: 1, covered: 0 }
      {
        containsCode: true,
        insnCounter: agg.insn,
        branchCounter: agg.br,
        lineCounter: lineC,
        methodCounter: methodC,
        complexityCounter: addCounter(agg.comp, methodC),
      }
    }
  }

  // Class-level standard coverage matching ClassAnalyzer + ClassCoverageImpl.
  pure def classSummaryOf(
    cfg: ClassCfg,
    cov: CoveredState
  ): ClassSummary = {
    val execM = executableMethods(cfg)
    val agg = execM.fold(
      { insn: COUNTER_ZERO, br: COUNTER_ZERO, meth: COUNTER_ZERO, comp: COUNTER_ZERO },
      (acc, m) => {
        val ms = methodSummaryOf(cfg, cov, m)
        {
          insn: addCounter(acc.insn, ms.insnCounter),
          br: addCounter(acc.br, ms.branchCounter),
          meth: addCounter(acc.meth, ms.methodCounter),
          comp: addCounter(acc.comp, ms.complexityCounter),
        }
      }
    )
    val lineC = lineSummaryOf(cfg, cov, cfg.insns)
    val classC =
      if (execM.size() == 0) COUNTER_ZERO
      else if (agg.meth.covered > 0) { missed: 0, covered: 1 }
      else { missed: 1, covered: 0 }
    {
      insnCounter: agg.insn,
      branchCounter: agg.br,
      lineCounter: lineC,
      methodCounter: agg.meth,
      complexityCounter: agg.comp,
      classCounter: classC,
    }
  }

  // Full per-element standard coverage equivalence predicate across two probe vectors:
  // checks every instruction's covered branches and counters, every class & method line,
  // every method summary, and the class summary.
  pure def perElementStandardCoverageEqual(
    cfg: ClassCfg,
    probesA: ProbeId -> bool,
    probesB: ProbeId -> bool
  ): bool = {
    val covA = propagateCoverage(cfg, probesA)
    val covB = propagateCoverage(cfg, probesB)
    and {
      covA == covB,
      cfg.insns.forall(i => insnCoverageOf(cfg, covA, i) == insnCoverageOf(cfg, covB, i)),
      activeLinesOf(cfg, cfg.insns).forall(ln =>
        lineCoverageOf(cfg, covA, cfg.insns, ln) == lineCoverageOf(cfg, covB, cfg.insns, ln)
      ),
      cfg.methods.forall(m => {
        val mInsns = cfg.insns.filter(i => cfg.insnMethod.get(i) == m)
        and {
          methodSummaryOf(cfg, covA, m) == methodSummaryOf(cfg, covB, m),
          activeLinesOf(cfg, mInsns).forall(ln =>
            lineCoverageOf(cfg, covA, mInsns, ln) == lineCoverageOf(cfg, covB, mInsns, ln)
          ),
        }
      }),
      classSummaryOf(cfg, covA) == classSummaryOf(cfg, covB),
    }
  }

  // =========================================================================
  // 4. Separate Method-Entry Observation Resolution & Tail Availability (AC4, AC5)
  // =========================================================================

  // Class-level tail availability from a layout and an execution observation.
  // A missing tail (`not(execPresent)`, `not(tailPresent)`, or `mEntry == 0`)
  // yields `TailUnavailable`, strictly distinct from `TailNoHits`.
  pure def observeTailStatus(layout: ProbeLayout, obs: ExecutionObservation): TailStatus =
    if (not(obs.execPresent) or not(obs.tailPresent) or layout.mEntry <= 0) {
      TailUnavailable
    } else {
      val tids = tailProbeIds(layout.nStd, layout.mEntry)
      if (tids.exists(pid => obs.tailHits.get(pid))) {
        TailHasHits
      } else {
        TailNoHits
      }
    }

  // Per-method entry observation resolved strictly from tail probes [nStd..nStd+mEntry-1],
  // completely separate from standard counters.
  pure def observeMethodEntry(
    layout: ProbeLayout,
    obs: ExecutionObservation,
    m: MethodId
  ): EntryObservation =
    if (not(obs.execPresent) or not(obs.tailPresent) or layout.mEntry <= 0) {
      EntryUnavailable
    } else {
      val matchingTailIds = tailProbeIds(layout.nStd, layout.mEntry).filter(pid =>
        layout.meanings.get(pid) == EntryProbe({ methodId: m })
      )
      if (matchingTailIds.size() == 0) {
        EntryUnavailable
      } else if (matchingTailIds.exists(pid => obs.tailHits.get(pid))) {
        EntryHit
      } else {
        EntryNotHit
      }
    }

  // =========================================================================
  // 5. Probe Layout Compatibility by Probe ID Meaning (AC6, ADR-0010, ADR-0014)
  // =========================================================================

  pure def hasProbe(layout: ProbeLayout, pid: ProbeId): bool =
    0 <= pid and pid < totalProbes(layout) and layout.meanings.get(pid) != NoProbe

  // Compatibility for a requested set of Probe IDs depends on class identity and
  // the meaning of each Probe ID in `ids`, NOT on total Probe count alone.
  pure def compatibleForIds(a: ProbeLayout, b: ProbeLayout, ids: Set[ProbeId]): bool = and {
    a.classId == b.classId,
    a.className == b.className,
    ids.forall(pid =>
      hasProbe(a, pid) and hasProbe(b, pid) and a.meanings.get(pid) == b.meanings.get(pid)
    ),
  }

  // Standard prefix compatibility: allows comparing/reusing standard coverage over [0..N_std-1]
  // even when total probe counts differ due to an appended tail (ADR-0010, ADR-0014).
  pure def compatibleForStandardPrefix(a: ProbeLayout, b: ProbeLayout): bool = and {
    a.classId == b.classId,
    a.className == b.className,
    a.nStd == b.nStd,
    compatibleForIds(a, b, stdProbeIds(a.nStd)),
  }

  // Method-entry compatibility for a target method `m`: requires both layouts to assign
  // the same tail Probe ID to `EntryProbe(m)` (not merely equal probe count).
  pure def compatibleForMethodEntry(a: ProbeLayout, b: ProbeLayout, m: MethodId): bool = and {
    a.classId == b.classId,
    a.className == b.className,
    tailProbeIds(a.nStd, a.mEntry).exists(pid =>
      tailProbeIds(b.nStd, b.mEntry).contains(pid) and
      hasProbe(a, pid) and hasProbe(b, pid) and
      a.meanings.get(pid) == EntryProbe({ methodId: m }) and
      b.meanings.get(pid) == EntryProbe({ methodId: m })
    ),
  }

  // Full layout compatibility: same class identity, same standard/tail split, and identical
  // ProbeMeaning for every Probe ID in [0..total-1].
  pure def compatibleForFullLayout(a: ProbeLayout, b: ProbeLayout): bool = and {
    a.classId == b.classId,
    a.className == b.className,
    a.nStd == b.nStd,
    a.mEntry == b.mEntry,
    compatibleForIds(a, b, allProbeIds(a.nStd, a.mEntry)),
  }

  // =========================================================================
  // 6. Modeled Class CFG Topologies (covering all 4 (N_std, M_entry) quadrants)
  // =========================================================================

  pure val CFG_IDS: Set[int] = Set(0, 1, 2, 3, 4)

  pure val EMPTY_STD_MEANINGS: ProbeId -> ProbeMeaning =
    STD_PROBE_UNIVERSE.mapBy(_ => NoProbe)

  // Topology 0: Empty class / abstract-only interface (N_std = 0, no executable methods).
  // Exercises (N_std = 0, M_entry = 0).
  pure val cfgEmptyAbstract: ClassCfg = {
    cfgId: 0,
    classId: 100,
    className: "example/EmptyInterface",
    methods: Set(0),
    insns: Set(),
    insnMethod: Map(0 -> NO_METHOD, 1 -> NO_METHOD, 2 -> NO_METHOD, 3 -> NO_METHOD, 4 -> NO_METHOD),
    insnLine: Map(0 -> UNKNOWN_LINE, 1 -> UNKNOWN_LINE, 2 -> UNKNOWN_LINE, 3 -> UNKNOWN_LINE, 4 -> UNKNOWN_LINE),
    b0: Map(0 -> NoEdge, 1 -> NoEdge, 2 -> NoEdge, 3 -> NoEdge, 4 -> NoEdge),
    b1: Map(0 -> NoEdge, 1 -> NoEdge, 2 -> NoEdge, 3 -> NoEdge, 4 -> NoEdge),
    nStd: 0,
    stdMeanings: EMPTY_STD_MEANINGS,
  }

  // Topology 1: Executable method with zero standard probes (N_std = 0, 1 executable method).
  // Exercises both (N_std = 0, M_entry = 0) and (N_std = 0, M_entry > 0).
  pure val cfgEmptyStdExecutable: ClassCfg = {
    cfgId: 1,
    classId: 101,
    className: "example/NoStdProbeClass",
    methods: Set(0),
    insns: Set(0, 1),
    insnMethod: Map(0 -> 0, 1 -> 0, 2 -> NO_METHOD, 3 -> NO_METHOD, 4 -> NO_METHOD),
    insnLine: Map(0 -> 10, 1 -> 20, 2 -> UNKNOWN_LINE, 3 -> UNKNOWN_LINE, 4 -> UNKNOWN_LINE),
    b0: Map(0 -> EdgeToInsn(1), 1 -> NoEdge, 2 -> NoEdge, 3 -> NoEdge, 4 -> NoEdge),
    b1: Map(0 -> NoEdge, 1 -> NoEdge, 2 -> NoEdge, 3 -> NoEdge, 4 -> NoEdge),
    nStd: 0,
    stdMeanings: EMPTY_STD_MEANINGS,
  }

  // Topology 2: Multi-hop linear chain + implicit-exception method + -g:none method + abstract method.
  //   m0 (executable): i0(line 10) -> i1(line 10) -> i2(line 20) -> probe 0
  //   m1 (executable, -g:none): i3(UNKNOWN_LINE) -> probe 1
  //   m2 (abstract/native): no instructions
  // Exercises deep backward propagation, shared source line, UNKNOWN_LINE, and abstract exclusion.
  pure val cfgLinearChainAndAbstract: ClassCfg = {
    cfgId: 2,
    classId: 102,
    className: "example/LinearAndImplicitEx",
    methods: Set(0, 1, 2),
    insns: Set(0, 1, 2, 3),
    insnMethod: Map(0 -> 0, 1 -> 0, 2 -> 0, 3 -> 1, 4 -> NO_METHOD),
    insnLine: Map(0 -> 10, 1 -> 10, 2 -> 20, 3 -> UNKNOWN_LINE, 4 -> UNKNOWN_LINE),
    b0: Map(0 -> EdgeToInsn(1), 1 -> EdgeToInsn(2), 2 -> EdgeToProbe(0), 3 -> EdgeToProbe(1), 4 -> NoEdge),
    b1: Map(0 -> NoEdge, 1 -> NoEdge, 2 -> NoEdge, 3 -> NoEdge, 4 -> NoEdge),
    nStd: 2,
    stdMeanings: Map(
      0 -> StdProbe({ methodId: 0, insnId: 2, branchId: 0 }),
      1 -> StdProbe({ methodId: 1, insnId: 3, branchId: 0 }),
      2 -> NoProbe,
      3 -> NoProbe
    ),
  }

  // Topology 3: Multi-tree Control flow forest with conditional branch + second method.
  //   m0 (forest of 2 trees):
  //     Tree A: i0(line 10) -> i1(line 10, 2 branches: b0 -> i2(line 20) -> probe 1, b1 -> probe 0)
  //     Tree B (e.g., exception handler): i3(line 30) -> probe 2
  //   m1: i4(line 40) -> probe 3
  // Exercises branching (C1), cyclomatic complexity, multi-tree forest, and multi-method tail.
  pure val cfgBranchingForest: ClassCfg = {
    cfgId: 3,
    classId: 103,
    className: "example/BranchingForest",
    methods: Set(0, 1),
    insns: Set(0, 1, 2, 3, 4),
    insnMethod: Map(0 -> 0, 1 -> 0, 2 -> 0, 3 -> 0, 4 -> 1),
    insnLine: Map(0 -> 10, 1 -> 10, 2 -> 20, 3 -> 30, 4 -> 40),
    b0: Map(0 -> EdgeToInsn(1), 1 -> EdgeToInsn(2), 2 -> EdgeToProbe(1), 3 -> EdgeToProbe(2), 4 -> EdgeToProbe(3)),
    b1: Map(0 -> NoEdge, 1 -> EdgeToProbe(0), 2 -> NoEdge, 3 -> NoEdge, 4 -> NoEdge),
    nStd: 4,
    stdMeanings: Map(
      0 -> StdProbe({ methodId: 0, insnId: 1, branchId: 1 }),
      1 -> StdProbe({ methodId: 0, insnId: 2, branchId: 0 }),
      2 -> StdProbe({ methodId: 0, insnId: 3, branchId: 0 }),
      3 -> StdProbe({ methodId: 1, insnId: 4, branchId: 0 })
    ),
  }

  // Topology 4: Two branching methods sharing a source line across methods (class-level line merge).
  //   m0: i0(line 10, 2 branches: b0 -> probe 0, b1 -> i1(line 20) -> probe 1)
  //   m1: i2(line 20, 2 branches: b0 -> probe 2, b1 -> probe 3)
  pure val cfgSharedLineBranching: ClassCfg = {
    cfgId: 4,
    classId: 104,
    className: "example/SharedLineBranching",
    methods: Set(0, 1),
    insns: Set(0, 1, 2),
    insnMethod: Map(0 -> 0, 1 -> 0, 2 -> 1, 3 -> NO_METHOD, 4 -> NO_METHOD),
    insnLine: Map(0 -> 10, 1 -> 20, 2 -> 20, 3 -> UNKNOWN_LINE, 4 -> UNKNOWN_LINE),
    b0: Map(0 -> EdgeToProbe(0), 1 -> EdgeToProbe(1), 2 -> EdgeToProbe(2), 3 -> NoEdge, 4 -> NoEdge),
    b1: Map(0 -> EdgeToInsn(1), 1 -> NoEdge, 2 -> EdgeToProbe(3), 3 -> NoEdge, 4 -> NoEdge),
    nStd: 4,
    stdMeanings: Map(
      0 -> StdProbe({ methodId: 0, insnId: 0, branchId: 0 }),
      1 -> StdProbe({ methodId: 0, insnId: 1, branchId: 0 }),
      2 -> StdProbe({ methodId: 1, insnId: 2, branchId: 0 }),
      3 -> StdProbe({ methodId: 1, insnId: 2, branchId: 1 })
    ),
  }

  pure def cfgById(id: int): ClassCfg =
    if (id == 0) cfgEmptyAbstract
    else if (id == 1) cfgEmptyStdExecutable
    else if (id == 2) cfgLinearChainAndAbstract
    else if (id == 3) cfgBranchingForest
    else cfgSharedLineBranching

  // Valid tail layout modes for a given ClassCfg.
  // 0: empty tail [] (PolicyStandardOnly)
  // 1: selective tail [m0] (PolicyTailEntrySelective)
  // 2: selective tail [m1] (PolicyTailEntrySelective)
  // 3: full tail [m0, m1] (PolicyTailEntryAll)
  // 4: reordered full tail [m1, m0] (PolicyTailEntryReordered)
  pure def validTailModes(cfg: ClassCfg): Set[int] =
    if (cfg.cfgId == 0) Set(0)
    else if (cfg.cfgId == 1) Set(0, 1)
    else Set(0, 1, 2, 3, 4)

  pure def tailOrderForMode(mode: int): List[MethodId] =
    if (mode == 0) List()
    else if (mode == 1) List(0)
    else if (mode == 2) List(1)
    else if (mode == 3) List(0, 1)
    else List(1, 0)

  pure def policyForTailMode(mode: int): InstrPolicy =
    if (mode == 0) PolicyStandardOnly
    else if (mode == 1 or mode == 2) PolicyTailEntrySelective
    else if (mode == 3) PolicyTailEntryAll
    else PolicyTailEntryReordered

  pure def buildLayoutForMode(cfg: ClassCfg, mode: int): ProbeLayout =
    buildTailLayout(cfg, tailOrderForMode(mode), policyForTailMode(mode))

  // Construct peer layouts for compatibility checks (AC6, ADR-0010, ADR-0014).
  pure val PEER_KINDS: Set[PeerKind] = Set(
    PeerExactCopy,
    PeerStandardOnly,
    PeerAlternateTail,
    PeerSwappedTailSameCount,
    PeerPermutedStdSameCount,
    PeerSplitShiftSameCount,
    PeerDifferentClassId,
    PeerDifferentClassName
  )

  pure def buildPeerLayout(cfg: ClassCfg, current: ProbeLayout, kind: PeerKind): ProbeLayout =
    match kind {
      | PeerExactCopy => current
      | PeerStandardOnly => buildBaselineLayout(cfg)
      | PeerAlternateTail => {
          val altMode =
            if (cfg.cfgId == 0) 0
            else if (cfg.cfgId == 1) (if (current.mEntry == 0) 1 else 0)
            else if (current.mEntry == 0) 3
            else if (current.mEntry == 1) 3
            else 1
          buildLayoutForMode(cfg, altMode)
        }
      | PeerSwappedTailSameCount =>
          if (current.mEntry == 2) {
            // Same (classId, className, nStd, mEntry, totalProbes), swapped tail target methods.
            val swapped = PROBE_ID_UNIVERSE.mapBy(pid =>
              if (pid == current.nStd) current.meanings.get(current.nStd + 1)
              else if (pid == current.nStd + 1) current.meanings.get(current.nStd)
              else current.meanings.get(pid)
            )
            { ...current, policy: PolicyTailEntryReordered, meanings: swapped }
          } else if (current.mEntry == 1 and cfg.cfgId >= 2) {
            // Same totalProbes, single tail probe reassigned to the other executable method.
            val otherM = if (current.meanings.get(current.nStd) == EntryProbe({ methodId: 0 })) 1 else 0
            val reassigned = PROBE_ID_UNIVERSE.mapBy(pid =>
              if (pid == current.nStd) EntryProbe({ methodId: otherM })
              else current.meanings.get(pid)
            )
            { ...current, policy: PolicyTailEntrySelective, meanings: reassigned }
          } else {
            current
          }
      | PeerPermutedStdSameCount =>
          if (current.nStd >= 2) {
            // Same (classId, className, nStd, mEntry, totalProbes), standard probes 0 and 1 swapped.
            val swapped = PROBE_ID_UNIVERSE.mapBy(pid =>
              if (pid == 0) current.meanings.get(1)
              else if (pid == 1) current.meanings.get(0)
              else current.meanings.get(pid)
            )
            { ...current, policy: PolicyPermutedStandard, meanings: swapped }
          } else {
            current
          }
      | PeerSplitShiftSameCount =>
          if (current.nStd >= 1 and cfg.cfgId >= 1) {
            // Same totalProbes (nStd + mEntry), but moves the last standard probe slot into the tail.
            val newNStd = current.nStd - 1
            val newMEntry = current.mEntry + 1
            val shifted = PROBE_ID_UNIVERSE.mapBy(pid =>
              if (pid == newNStd) EntryProbe({ methodId: 0 })
              else current.meanings.get(pid)
            )
            {
              ...current,
              policy: PolicySplitShifted,
              nStd: newNStd,
              mEntry: newMEntry,
              meanings: shifted,
            }
          } else {
            current
          }
      | PeerDifferentClassId =>
          { ...current, classId: current.classId + 999 }
      | PeerDifferentClassName =>
          { ...current, className: "example/AliasedOtherClass" }
    }

  pure val ZERO_STD_HITS: ProbeId -> bool = STD_PROBE_UNIVERSE.mapBy(_ => false)
  pure val ZERO_TAIL_HITS: ProbeId -> bool = PROBE_ID_UNIVERSE.mapBy(_ => false)

  pure def maskStdHits(nStd: int, hits: ProbeId -> bool): ProbeId -> bool =
    STD_PROBE_UNIVERSE.mapBy(pid => pid < nStd and hits.get(pid))

  pure def maskTailHits(nStd: int, mEntry: int, hits: ProbeId -> bool): ProbeId -> bool =
    PROBE_ID_UNIVERSE.mapBy(pid => nStd <= pid and pid < nStd + mEntry and hits.get(pid))

}

// ===========================================================================
// Primary executable specification module (matches filename stem `probe_algebra.qnt`
// so TIA CI `formal-specs` runs typecheck, test, and 10,000-sample simulation directly).
// ===========================================================================
module probe_algebra {
  import probe_algebra_model.*

  // =========================================================================
  // 7. State Variables and Transitions
  // =========================================================================

  var cfgId: int
  var tailMode: int
  var execPresent: bool
  var stdHits: ProbeId -> bool
  var tailPresent: bool
  var tailHits: ProbeId -> bool
  var peerKind: PeerKind

  // Derived views of current state.
  val obs: ExecutionObservation = {
    execPresent: execPresent,
    stdHits: stdHits,
    tailPresent: tailPresent,
    tailHits: tailHits,
  }
  val currentCfg: ClassCfg = cfgById(cfgId)
  val baselineLayout: ProbeLayout = buildBaselineLayout(currentCfg)
  val extendedLayout: ProbeLayout = buildLayoutForMode(currentCfg, tailMode)
  val peerLayout: ProbeLayout = buildPeerLayout(currentCfg, extendedLayout, peerKind)

  val baselineProbeVector: ProbeId -> bool =
    baselineProbeVectorOf(currentCfg, obs)

  val extendedProbeVector: ProbeId -> bool =
    extendedProbeVectorOf(extendedLayout, obs)

  // Inductive domain invariant pinning every state variable to its exact finite domain
  // (enables unbounded inductive verification via `quint verify --inductive-invariant=typeOK`).
  val typeOK: bool = and {
    cfgId.in(CFG_IDS),
    tailMode.in(Set(0, 1, 2, 3, 4)),
    execPresent.in(Set(false, true)),
    stdHits.in(STD_PROBE_UNIVERSE.setOfMaps(Set(false, true))),
    tailPresent.in(Set(false, true)),
    tailHits.in(PROBE_ID_UNIVERSE.setOfMaps(Set(false, true))),
    peerKind.in(PEER_KINDS),
    tailMode.in(validTailModes(cfgById(cfgId))),
    (not(execPresent) or tailOrderForMode(tailMode).length() == 0) implies not(tailPresent),
  }

  action init: bool = {
    nondet cid = CFG_IDS.oneOf()
    val cfg = cfgById(cid)
    nondet tMode = validTailModes(cfg).oneOf()
    val mEntry = tailOrderForMode(tMode).length()
    nondet tAvail = Set(false, true).oneOf()
    nondet pk = PEER_KINDS.oneOf()
    all {
      cfgId' = cid,
      tailMode' = tMode,
      execPresent' = true,
      stdHits' = ZERO_STD_HITS,
      tailPresent' = (tAvail and mEntry > 0),
      tailHits' = ZERO_TAIL_HITS,
      peerKind' = pk,
    }
  }

  // Action 1: Record a standard probe hit in [0..N_std-1].
  action recordStandardHit: bool = {
    val cfg = currentCfg
    val sids = stdProbeIds(cfg.nStd)
    all {
      execPresent,
      sids.size() > 0,
      nondet pid = sids.oneOf()
      all {
        cfgId' = cfgId,
        tailMode' = tailMode,
        execPresent' = execPresent,
        stdHits' = stdHits.set(pid, true),
        tailPresent' = tailPresent,
        tailHits' = tailHits,
        peerKind' = peerKind,
      }
    }
  }

  // Action 2: Record a tail Method-entry probe hit in [N_std..N_std+M_entry-1].
  action recordTailHit: bool = {
    val layout = extendedLayout
    val tids = tailProbeIds(layout.nStd, layout.mEntry)
    all {
      execPresent,
      tailPresent,
      tids.size() > 0,
      nondet pid = tids.oneOf()
      all {
        cfgId' = cfgId,
        tailMode' = tailMode,
        execPresent' = execPresent,
        stdHits' = stdHits,
        tailPresent' = tailPresent,
        tailHits' = tailHits.set(pid, true),
        peerKind' = peerKind,
      }
    }
  }

  // Action 3: Hold the CFG and standard hit prefix FIXED, and vary the tail layout,
  // tail presence, and tail hit vector arbitrarily (directly exercises AC3).
  action varyTailKeepingStandardFixed: bool = {
    val cfg = currentCfg
    nondet newMode = validTailModes(cfg).oneOf()
    val newMEntry = tailOrderForMode(newMode).length()
    nondet newTailPresent = Set(false, true).oneOf()
    nondet rawTailHits = PROBE_ID_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    all {
      cfgId' = cfgId,
      tailMode' = newMode,
      execPresent' = execPresent,
      stdHits' = stdHits,
      tailPresent' = (execPresent and newTailPresent and newMEntry > 0),
      tailHits' = maskTailHits(cfg.nStd, newMEntry, rawTailHits),
      peerKind' = peerKind,
    }
  }

  // Action 4: Reset probe hits and toggle execution-data / tail availability (models
  // new recording interval, missing execution data, missing tail, or zero-hit tail).
  action resetExecutionObservation: bool = {
    val mEntry = extendedLayout.mEntry
    nondet newExecPresent = Set(false, true).oneOf()
    nondet newTailPresent = Set(false, true).oneOf()
    all {
      cfgId' = cfgId,
      tailMode' = tailMode,
      execPresent' = newExecPresent,
      stdHits' = ZERO_STD_HITS,
      tailPresent' = (newExecPresent and newTailPresent and mEntry > 0),
      tailHits' = ZERO_TAIL_HITS,
      peerKind' = peerKind,
    }
  }

  // Action 5: Select a peer layout to check Probe ID meaning-based compatibility (AC6).
  action selectPeerLayout: bool = {
    nondet pk = PEER_KINDS.oneOf()
    all {
      cfgId' = cfgId,
      tailMode' = tailMode,
      execPresent' = execPresent,
      stdHits' = stdHits,
      tailPresent' = tailPresent,
      tailHits' = tailHits,
      peerKind' = pk,
    }
  }

  // Action 6: Switch to another CFG topology to explore all (N_std, M_entry) quadrants.
  action switchClassTopology: bool = {
    nondet newCid = CFG_IDS.oneOf()
    val cfg = cfgById(newCid)
    nondet newMode = validTailModes(cfg).oneOf()
    val newMEntry = tailOrderForMode(newMode).length()
    nondet rawStdHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet newTailPresent = Set(false, true).oneOf()
    nondet rawTailHits = PROBE_ID_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet newPeer = PEER_KINDS.oneOf()
    all {
      cfgId' = newCid,
      tailMode' = newMode,
      execPresent' = true,
      stdHits' = maskStdHits(cfg.nStd, rawStdHits),
      tailPresent' = (newTailPresent and newMEntry > 0),
      tailHits' = maskTailHits(cfg.nStd, newMEntry, rawTailHits),
      peerKind' = newPeer,
    }
  }

  action step: bool = any {
    recordStandardHit,
    recordTailHit,
    varyTailKeepingStandardFixed,
    resetExecutionObservation,
    selectPeerLayout,
    switchClassTopology,
  }

  // =========================================================================
  // 8. Named Invariants (one named definition per requirement)
  // =========================================================================

  // AC2: Active CFG is a valid single-predecessor Control flow forest and
  // unrolled backward propagation reaches an exact fixed point.
  val cfgForestWellFormed: bool = {
    val cfg = currentCfg
    val baseP = baselineProbeVectorOf(cfg, obs)
    val extP = extendedProbeVectorOf(extendedLayout, obs)
    val baseCov = propagateCoverage(cfg, baseP)
    val extCov = propagateCoverage(cfg, extP)
    and {
      isValidSinglePredecessorForest(cfg),
      propagateStep(cfg, baseP, baseCov) == baseCov,
      propagateStep(cfg, extP, extCov) == extCov,
    }
  }

  // AC1: Probe array partitions cleanly into [0..N_std-1 | N_std..N_std+M_entry-1]
  // with disjoint standard and tail ID ranges, and tail probes target distinct
  // executable methods only (never abstract/non-code methods).
  val layoutPartitionWellFormed: bool = {
    val cfg = currentCfg
    val l = extendedLayout
    val sids = stdProbeIds(l.nStd)
    val tids = tailProbeIds(l.nStd, l.mEntry)
    val execM = executableMethods(cfg)
    and {
      l.nStd >= 0,
      l.mEntry >= 0,
      l.nStd + l.mEntry <= MAX_TOTAL_PROBES,
      sids.intersect(tids) == Set(),
      sids.union(tids) == allProbeIds(l.nStd, l.mEntry),
      PROBE_ID_UNIVERSE.forall(pid =>
        if (pid < l.nStd) {
          match l.meanings.get(pid) {
            | StdProbe(_) => true
            | _ => false
          }
        } else if (pid < l.nStd + l.mEntry) {
          match l.meanings.get(pid) {
            | EntryProbe(e) => execM.contains(e.methodId)
            | _ => false
          }
        } else {
          l.meanings.get(pid) == NoProbe
        }
      ),
      // Distinct tail probe IDs target distinct executable methods.
      tids.forall(p1 => tids.forall(p2 =>
        (p1 != p2) implies (l.meanings.get(p1) != l.meanings.get(p2))
      )),
    }
  }

  // AC3 (part 1): For a fixed standard prefix, every modeled tail layout preserves
  // every standard Probe ID meaning on [0..N_std-1].
  val standardMeaningsPreserved: bool = {
    val baseL = baselineLayout
    val extL = extendedLayout
    and {
      extL.nStd == baseL.nStd,
      stdProbeIds(baseL.nStd).forall(pid =>
        extL.meanings.get(pid) == baseL.meanings.get(pid)
      ),
      compatibleForStandardPrefix(baseL, extL),
    }
  }

  // AC3 (part 2): For a fixed standard prefix, every modeled tail layout and tail hit
  // vector gives identical per-element standard coverage (instruction, branch, line,
  // method, complexity, and class).
  val standardCoverageNonInterference: bool = {
    val cfg = currentCfg
    val baseP = baselineProbeVectorOf(cfg, obs)
    val extP = extendedProbeVectorOf(extendedLayout, obs)
    perElementStandardCoverageEqual(cfg, baseP, extP)
  }

  // AC4: Method-entry observations resolve directly to their target methods,
  // separately from standard coverage counters.
  val methodEntryResolvesSeparately: bool = {
    val cfg = currentCfg
    val l = extendedLayout
    val tids = tailProbeIds(l.nStd, l.mEntry)
    val execM = executableMethods(cfg)
    val extCov = propagateCoverage(cfg, extendedProbeVectorOf(l, obs))
    val allStdUnhit = stdProbeIds(l.nStd).forall(pid => not(obs.stdHits.get(pid)))
    cfg.methods.forall(m => {
      val entryObs = observeMethodEntry(l, obs, m)
      val tailForM = tids.filter(pid => l.meanings.get(pid) == EntryProbe({ methodId: m }))
      and {
        // Non-executable (abstract/native) methods never have an entry observation.
        not(execM.contains(m)) implies (entryObs == EntryUnavailable),
        // When tail is present and m has a tail probe, entryObs matches that exact tail probe bit.
        (obs.execPresent and obs.tailPresent and tailForM.size() == 1) implies (
          tailForM.forall(pid =>
            entryObs == (if (obs.tailHits.get(pid)) EntryHit else EntryNotHit)
          )
        ),
        // When m has no tail probe in the layout, entryObs is EntryUnavailable.
        (tailForM.size() == 0) implies (entryObs == EntryUnavailable),
        // If every standard probe in the class is unhit, an EntryHit on m does NOT mark m covered in standard counters.
        (entryObs == EntryHit and allStdUnhit) implies (
          methodSummaryOf(cfg, extCov, m).methodCounter == { missed: 1, covered: 0 }
        ),
      }
    })
  }

  // AC5: A missing tail is unavailable and strictly differs from a present tail with zero hits.
  val missingTailIsUnavailableNotZeroHits: bool = {
    val cfg = currentCfg
    val l = extendedLayout
    val status = observeTailStatus(l, obs)
    val tids = tailProbeIds(l.nStd, l.mEntry)
    val allTailFalse = tids.forall(pid => not(obs.tailHits.get(pid)))
    and {
      // Missing tail (standard-only exec data, empty tail, or absent exec data) -> TailUnavailable, all methods EntryUnavailable.
      (not(obs.execPresent) or not(obs.tailPresent) or l.mEntry == 0) implies and {
        status == TailUnavailable,
        status != TailNoHits,
        cfg.methods.forall(m => observeMethodEntry(l, obs, m) == EntryUnavailable),
      },
      // Present tail with zero hits -> TailNoHits (distinct from TailUnavailable), instrumented methods EntryNotHit.
      (obs.execPresent and obs.tailPresent and l.mEntry > 0 and allTailFalse) implies and {
        status == TailNoHits,
        status != TailUnavailable,
        tids.forall(pid =>
          match l.meanings.get(pid) {
            | EntryProbe(e) =>
                observeMethodEntry(l, obs, e.methodId) == EntryNotHit and
                observeMethodEntry(l, obs, e.methodId) != EntryUnavailable
            | _ => false
          }
        ),
      },
    }
  }

  // AC6: Compatibility depends on the meaning of each Probe ID and class identity,
  // and NOT on the Probe count alone (ADR-0010, ADR-0014).
  val compatibilityDependsOnMeaningNotCount: bool = {
    val cfg = currentCfg
    val a = extendedLayout
    val b = peerLayout
    val sameIdentity = a.classId == b.classId and a.className == b.className
    val sameCount = totalProbes(a) == totalProbes(b)
    val sharedIds = allProbeIds(a.nStd, a.mEntry).intersect(allProbeIds(b.nStd, b.mEntry))
    val anySharedMeaningDiffers = sharedIds.exists(pid => a.meanings.get(pid) != b.meanings.get(pid))
    val sameStdMeanings =
      a.nStd == b.nStd and
      stdProbeIds(a.nStd).forall(pid => a.meanings.get(pid) == b.meanings.get(pid))
    and {
      // Different classId or className is always incompatible.
      not(sameIdentity) implies and {
        not(compatibleForStandardPrefix(a, b)),
        not(compatibleForFullLayout(a, b)),
        cfg.methods.forall(m => not(compatibleForMethodEntry(a, b, m))),
      },
      // Equal total probe count with any differing Probe ID meaning MUST be rejected for full compatibility.
      (sameIdentity and sameCount and anySharedMeaningDiffers) implies and {
        not(compatibleForFullLayout(a, b)),
        not(sameFingerprint(layoutFingerprint(a), layoutFingerprint(b))),
      },
      // Identical standard prefix meanings are standard-prefix compatible even when total counts differ.
      (sameIdentity and sameStdMeanings) implies compatibleForStandardPrefix(a, b),
      // A standard-only peer (mEntry == 0) never supplies method-entry compatibility for an extended layout.
      (a.mEntry > 0 and b.mEntry == 0) implies and {
        not(compatibleForFullLayout(a, b)),
        cfg.methods.forall(m => not(compatibleForMethodEntry(a, b, m))),
      },
    }
  }

  // Combined safety invariant conjoining all 7 named invariants.
  val allInvariants: bool = and {
    cfgForestWellFormed,
    layoutPartitionWellFormed,
    standardMeaningsPreserved,
    standardCoverageNonInterference,
    methodEntryResolvesSeparately,
    missingTailIsUnavailableNotZeroHits,
    compatibilityDependsOnMeaningNotCount,
  }

  // =========================================================================
  // 9. Named Witnesses (reachability checks proving non-vacuity)
  // =========================================================================

  // Quadrant 1: N_std == 0, M_entry == 0.
  val witnessEmptyStdEmptyTail: bool =
    extendedLayout.nStd == 0 and extendedLayout.mEntry == 0

  // Quadrant 2: N_std == 0, M_entry > 0 with active tail.
  val witnessEmptyStdNonemptyTail: bool =
    extendedLayout.nStd == 0 and extendedLayout.mEntry > 0 and obs.execPresent and obs.tailPresent

  // Quadrant 3: N_std > 0, M_entry == 0.
  val witnessNonemptyStdEmptyTail: bool =
    extendedLayout.nStd > 0 and extendedLayout.mEntry == 0

  // Quadrant 4: N_std > 0, M_entry > 0 with active tail.
  val witnessNonemptyStdNonemptyTail: bool =
    extendedLayout.nStd > 0 and extendedLayout.mEntry > 0 and obs.execPresent and obs.tailPresent

  // Backward inference through single-predecessor chain: an instruction with no direct
  // probe edge of its own becomes covered via a descendant probe hit.
  val witnessBackwardInferenceThroughChain: bool = {
    val cfg = currentCfg
    val cov = propagateCoverage(cfg, extendedProbeVectorOf(extendedLayout, obs))
    and {
      cfgId == 2 or cfgId == 3,
      insnCoverageOf(cfg, cov, 0).insnCounter.covered == 1,
    }
  }

  // Implicit-exception scenario: method 0 is entered (EntryHit via tail probe) while
  // standard coverage counters still report method 0 as missed (0 covered).
  val witnessImplicitExceptionEntryOnly: bool = {
    val cfg = currentCfg
    val cov = propagateCoverage(cfg, extendedProbeVectorOf(extendedLayout, obs))
    and {
      cfg.methods.contains(0),
      executableMethods(cfg).contains(0),
      observeMethodEntry(extendedLayout, obs, 0) == EntryHit,
      methodSummaryOf(cfg, cov, 0).methodCounter == { missed: 1, covered: 0 },
    }
  }

  // Missing tail (TailUnavailable) when the layout defines tail entry probes.
  val witnessMissingTailUnavailable: bool = and {
    extendedLayout.mEntry > 0,
    obs.execPresent,
    not(obs.tailPresent),
    observeTailStatus(extendedLayout, obs) == TailUnavailable,
  }

  // Present tail with zero hits (TailNoHits, distinct from TailUnavailable).
  val witnessZeroHitTailAvailable: bool = and {
    extendedLayout.mEntry > 0,
    obs.execPresent,
    obs.tailPresent,
    observeTailStatus(extendedLayout, obs) == TailNoHits,
  }

  // Same (classId, className, totalProbes) with different Probe ID meanings rejected.
  val witnessSameCountDifferentMeaningRejected: bool = and {
    extendedLayout.classId == peerLayout.classId,
    extendedLayout.className == peerLayout.className,
    totalProbes(extendedLayout) == totalProbes(peerLayout),
    not(compatibleForFullLayout(extendedLayout, peerLayout)),
  }

  // Different totalProbes (standard-only vs extended) still compatible on standard prefix.
  val witnessDifferentCountPrefixCompatible: bool = and {
    extendedLayout.classId == peerLayout.classId,
    extendedLayout.className == peerLayout.className,
    totalProbes(extendedLayout) != totalProbes(peerLayout),
    compatibleForStandardPrefix(extendedLayout, peerLayout),
    not(compatibleForFullLayout(extendedLayout, peerLayout)),
  }

  // =========================================================================
  // 10. Deterministic Scenario Tests (`quint test specs/probe_algebra.qnt`)
  // =========================================================================

  pure def mkStdHits(active: Set[ProbeId]): ProbeId -> bool =
    STD_PROBE_UNIVERSE.mapBy(pid => active.contains(pid))

  pure def mkTailHits(active: Set[ProbeId]): ProbeId -> bool =
    PROBE_ID_UNIVERSE.mapBy(pid => active.contains(pid))

  // Helper action to set an exact state for deterministic scenario tests.
  action setScenario(
    cid: int,
    tMode: int,
    newObs: ExecutionObservation,
    pk: PeerKind
  ): bool = all {
    cfgId' = cid,
    tailMode' = tMode,
    execPresent' = newObs.execPresent,
    stdHits' = newObs.stdHits,
    tailPresent' = newObs.tailPresent,
    tailHits' = newObs.tailHits,
    peerKind' = pk,
  }

  // Scenario 1 (AC1): Empty standard prefix + empty tail (abstract-only class).
  run emptyStdAndEmptyTailTest =
    setScenario(0, 0, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: false,
      tailHits: ZERO_TAIL_HITS,
    }, PeerExactCopy)
    .expect({
      val cov = propagateCoverage(currentCfg, extendedProbeVector)
      and {
        allInvariants,
        witnessEmptyStdEmptyTail,
        totalProbes(extendedLayout) == 0,
        classSummaryOf(currentCfg, cov).classCounter == COUNTER_ZERO,
        observeTailStatus(extendedLayout, obs) == TailUnavailable,
        observeMethodEntry(extendedLayout, obs, 0) == EntryUnavailable,
      }
    })

  // Scenario 2 (AC1, AC4): Empty standard prefix + nonempty tail (N_std = 0, M_entry = 1).
  run emptyStdAndNonemptyTailTest =
    setScenario(1, 1, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: true,
      tailHits: mkTailHits(Set(0)),
    }, PeerStandardOnly)
    .expect({
      val cov = propagateCoverage(currentCfg, extendedProbeVector)
      and {
        allInvariants,
        witnessEmptyStdNonemptyTail,
        extendedLayout.nStd == 0,
        extendedLayout.mEntry == 1,
        methodSummaryOf(currentCfg, cov, 0).methodCounter == { missed: 1, covered: 0 },
        observeMethodEntry(extendedLayout, obs, 0) == EntryHit,
        compatibleForStandardPrefix(extendedLayout, peerLayout),
        not(compatibleForFullLayout(extendedLayout, peerLayout)),
      }
    })

  // Scenario 3 (AC2, AC3): Single-predecessor forest backward propagation on branching CFG.
  // Hitting probe 1 covers i2 -> (i1, b0) -> (i0, b0) while (i1, b1) remains missed.
  // Adding tail hits on both methods leaves every standard counter identical.
  run backwardForestInferenceAndNonInterferenceTest =
    setScenario(3, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(1)),
      tailPresent: true,
      tailHits: mkTailHits(Set(4, 5)),
    }, PeerStandardOnly)
    .expect({
      val cfg = currentCfg
      val cov = propagateCoverage(cfg, extendedProbeVector)
      val m0 = methodSummaryOf(cfg, cov, 0)
      val m1 = methodSummaryOf(cfg, cov, 1)
      and {
        allInvariants,
        witnessNonemptyStdNonemptyTail,
        witnessBackwardInferenceThroughChain,
        // i0, i1, i2 covered; i3, i4 missed.
        insnCoverageOf(cfg, cov, 0).c0,
        not(insnCoverageOf(cfg, cov, 0).c1),
        insnCoverageOf(cfg, cov, 1).c0,
        not(insnCoverageOf(cfg, cov, 1).c1),
        insnCoverageOf(cfg, cov, 1).branchCounter == { missed: 1, covered: 1 },
        insnCoverageOf(cfg, cov, 2).c0,
        not(insnCoverageOf(cfg, cov, 3).c0),
        not(insnCoverageOf(cfg, cov, 4).c0),
        // m0: 3 covered / 1 missed insn, 1 covered / 1 missed branch, lines 10 & 20 covered, line 30 missed.
        m0.insnCounter == { missed: 1, covered: 3 },
        m0.branchCounter == { missed: 1, covered: 1 },
        m0.lineCounter == { missed: 1, covered: 2 },
        m0.methodCounter == { missed: 0, covered: 1 },
        // m1: entered via tail probe 5, yet standard method counter stays missed (0 covered).
        m1.methodCounter == { missed: 1, covered: 0 },
        observeMethodEntry(extendedLayout, obs, 1) == EntryHit,
      }
    })

  // Scenario 4 (AC3, AC4): Implicit exception aborts m0 before standard probe 0;
  // tail entry probe records EntryHit for m0 while standard coverage stays 0,
  // and abstract method m2 stays excluded and EntryUnavailable.
  run implicitExceptionEntrySeparateFromStandardTest =
    setScenario(2, 3, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: true,
      tailHits: mkTailHits(Set(2)),
    }, PeerExactCopy)
    .expect({
      val cfg = currentCfg
      val cov = propagateCoverage(cfg, extendedProbeVector)
      and {
        allInvariants,
        witnessImplicitExceptionEntryOnly,
        methodSummaryOf(cfg, cov, 0).methodCounter == { missed: 1, covered: 0 },
        methodSummaryOf(cfg, cov, 0).insnCounter == { missed: 3, covered: 0 },
        methodSummaryOf(cfg, cov, 1).methodCounter == { missed: 1, covered: 0 },
        methodSummaryOf(cfg, cov, 1).lineCounter == COUNTER_ZERO,
        not(methodSummaryOf(cfg, cov, 2).containsCode),
        classSummaryOf(cfg, cov).classCounter == { missed: 1, covered: 0 },
        observeMethodEntry(extendedLayout, obs, 0) == EntryHit,
        observeMethodEntry(extendedLayout, obs, 1) == EntryNotHit,
        observeMethodEntry(extendedLayout, obs, 2) == EntryUnavailable,
      }
    })

  // Scenario 5 (AC5): Missing tail vs present tail with zero hits.
  run missingTailDiffersFromZeroHitTailTest =
    setScenario(2, 3, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: false,
      tailHits: ZERO_TAIL_HITS,
    }, PeerStandardOnly)
    .expect(and {
      allInvariants,
      witnessMissingTailUnavailable,
      observeTailStatus(extendedLayout, obs) == TailUnavailable,
      observeMethodEntry(extendedLayout, obs, 0) == EntryUnavailable,
      observeMethodEntry(extendedLayout, obs, 1) == EntryUnavailable,
    })
    .then(setScenario(2, 3, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerStandardOnly))
    .expect(and {
      allInvariants,
      witnessZeroHitTailAvailable,
      observeTailStatus(extendedLayout, obs) == TailNoHits,
      observeMethodEntry(extendedLayout, obs, 0) == EntryNotHit,
      observeMethodEntry(extendedLayout, obs, 1) == EntryNotHit,
    })

  // Scenario 6 (AC5): Selective tail layout: m0 has an entry probe (not hit -> EntryNotHit),
  // while m1 is omitted from entry probes (-> EntryUnavailable).
  run selectiveTailUnavailableForOmittedMethodTest =
    setScenario(2, 1, {
      execPresent: true,
      stdHits: mkStdHits(Set(0)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerStandardOnly)
    .expect(and {
      allInvariants,
      observeTailStatus(extendedLayout, obs) == TailNoHits,
      observeMethodEntry(extendedLayout, obs, 0) == EntryNotHit,
      observeMethodEntry(extendedLayout, obs, 1) == EntryUnavailable,
    })

  // Scenario 7 (AC6): Same probe count with swapped tail targets MUST be rejected for
  // full and entry compatibility, while standard prefix remains compatible.
  run sameCountSwappedTailRejectedTest =
    setScenario(2, 3, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: true,
      tailHits: mkTailHits(Set(2)),
    }, PeerSwappedTailSameCount)
    .expect(and {
      allInvariants,
      witnessSameCountDifferentMeaningRejected,
      totalProbes(extendedLayout) == totalProbes(peerLayout),
      compatibleForStandardPrefix(extendedLayout, peerLayout),
      not(compatibleForFullLayout(extendedLayout, peerLayout)),
      not(compatibleForMethodEntry(extendedLayout, peerLayout, 0)),
      not(compatibleForMethodEntry(extendedLayout, peerLayout, 1)),
    })

  // Scenario 8 (AC6): Same probe count with permuted standard probes OR shifted split
  // MUST be rejected on both standard prefix and full compatibility.
  run sameCountPermutedStdAndSplitShiftRejectedTest =
    setScenario(2, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(0)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerPermutedStdSameCount)
    .expect(and {
      allInvariants,
      witnessSameCountDifferentMeaningRejected,
      totalProbes(extendedLayout) == totalProbes(peerLayout),
      not(compatibleForStandardPrefix(extendedLayout, peerLayout)),
      not(compatibleForFullLayout(extendedLayout, peerLayout)),
    })
    .then(setScenario(2, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(0)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerSplitShiftSameCount))
    .expect(and {
      allInvariants,
      witnessSameCountDifferentMeaningRejected,
      totalProbes(extendedLayout) == totalProbes(peerLayout),
      not(compatibleForStandardPrefix(extendedLayout, peerLayout)),
      not(compatibleForFullLayout(extendedLayout, peerLayout)),
    })

  // Scenario 9 (AC6): Different probe count (standard-only vs extended) IS compatible
  // on the shared standard prefix, while full and entry compatibility are false.
  run differentCountStandardPrefixCompatibleTest =
    setScenario(3, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(0, 3)),
      tailPresent: true,
      tailHits: mkTailHits(Set(4)),
    }, PeerStandardOnly)
    .expect(and {
      allInvariants,
      witnessDifferentCountPrefixCompatible,
      totalProbes(extendedLayout) == 6,
      totalProbes(peerLayout) == 4,
      compatibleForStandardPrefix(extendedLayout, peerLayout),
      not(compatibleForFullLayout(extendedLayout, peerLayout)),
      not(compatibleForMethodEntry(extendedLayout, peerLayout, 0)),
    })

  // Scenario 10 (AC6, ADR-0002): Class ID mismatch or Class Name aliasing rejected even
  // with identical probe count and identical Probe ID meanings.
  run classIdentityMismatchRejectedTest =
    setScenario(2, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(0)),
      tailPresent: true,
      tailHits: mkTailHits(Set(2)),
    }, PeerDifferentClassId)
    .expect(and {
      allInvariants,
      not(compatibleForStandardPrefix(extendedLayout, peerLayout)),
      not(compatibleForFullLayout(extendedLayout, peerLayout)),
    })
    .then(setScenario(2, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(0)),
      tailPresent: true,
      tailHits: mkTailHits(Set(2)),
    }, PeerDifferentClassName))
    .expect(and {
      allInvariants,
      not(compatibleForStandardPrefix(extendedLayout, peerLayout)),
      not(compatibleForFullLayout(extendedLayout, peerLayout)),
    })

  // Scenario 11 (AC3): Absent execution data (`probes == null`) gives identical zero
  // standard coverage and EntryUnavailable across all tail layouts.
  run absentExecutionDataTest =
    setScenario(4, 3, {
      execPresent: false,
      stdHits: ZERO_STD_HITS,
      tailPresent: false,
      tailHits: ZERO_TAIL_HITS,
    }, PeerStandardOnly)
    .expect({
      val cov = propagateCoverage(currentCfg, extendedProbeVector)
      and {
        allInvariants,
        classSummaryOf(currentCfg, cov).insnCounter.covered == 0,
        observeTailStatus(extendedLayout, obs) == TailUnavailable,
        observeMethodEntry(extendedLayout, obs, 0) == EntryUnavailable,
      }
    })

  // Scenario 12: Randomized safety invariant check executed by `quint test` in CI
  // (`formal-specs` invokes `quint run` without `--invariant`, so this ensures CI
  // checks `typeOK` and all 7 safety invariants across 10,000 randomized traces).
  run randomizedAllInvariantsTest =
    init
      .expect(typeOK and allInvariants)
      .then(20.reps(_ => step.expect(typeOK and allInvariants)))

}

// ===========================================================================
// Rejected Design 1: Prefix-placed Method-entry probes [0..M_entry-1 | M_entry..M_entry+N_std-1]
// ===========================================================================
// Placing Method-entry probes before standard probes shifts every standard Probe ID
// by +M_entry, breaking standard Probe ID meanings and corrupting stock analysis.
module probe_algebra_rejected_prefix_entry {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool
  var rejEntryHits: ProbeId -> bool

  pure def buildPrefixEntryLayout(cfg: ClassCfg, entryOrder: List[MethodId]): ProbeLayout = {
    val nStd = cfg.nStd
    val mEntry = entryOrder.length()
    val meanings = PROBE_ID_UNIVERSE.mapBy(pid =>
      if (pid < mEntry) EntryProbe({ methodId: entryOrder.nth(pid) })
      else if (pid < mEntry + nStd) cfg.stdMeanings.get(pid - mEntry)
      else NoProbe
    )
    {
      classId: cfg.classId,
      className: cfg.className,
      formatVersion: 1,
      policy: PolicyPrefixEntry,
      nStd: nStd,
      mEntry: mEntry,
      meanings: meanings,
    }
  }

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
    rejEntryHits' = ZERO_TAIL_HITS,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet eHits = PROBE_ID_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    all {
      rejStdHits' = maskStdHits(2, sHits),
      rejEntryHits' = maskTailHits(0, 2, eHits),
    }
  }

  // Expected to FAIL: prefix entry layout shifts standard probe IDs, violating
  // standard Probe ID meaning preservation and stock standard coverage non-interference.
  val rejectedPrefixStandardNonInterference: bool = {
    val cfg = cfgLinearChainAndAbstract
    val baseL = buildBaselineLayout(cfg)
    val prefL = buildPrefixEntryLayout(cfg, List(0, 1))
    val baseProbes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 2 and rejStdHits.get(pid))
    val prefProbes = PROBE_ID_UNIVERSE.mapBy(pid =>
      if (pid < 2) rejEntryHits.get(pid)
      else if (pid < 4) rejStdHits.get(pid - 2)
      else false
    )
    and {
      stdProbeIds(cfg.nStd).forall(pid => prefL.meanings.get(pid) == baseL.meanings.get(pid)),
      perElementStandardCoverageEqual(cfg, baseProbes, prefProbes),
    }
  }
}

// ===========================================================================
// Rejected Design 2: Folding tail Method-entry hits into standard instruction coverage
// ===========================================================================
// Treating a tail Method-entry hit as covering a method's standard counter perturbs
// standard method coverage on implicit-exception aborts.
module probe_algebra_rejected_entry_folded_into_std {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool
  var rejTailHits: ProbeId -> bool

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
    rejTailHits' = ZERO_TAIL_HITS,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet tHits = PROBE_ID_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    all {
      rejStdHits' = maskStdHits(2, sHits),
      rejTailHits' = maskTailHits(2, 2, tHits),
    }
  }

  // Expected to FAIL: when tail probe 2 fires while standard probe 0 stays false,
  // folding method-entry hits into method 0's standard counter disagrees with stock analysis.
  val rejectedFoldedStandardNonInterference: bool = {
    val cfg = cfgLinearChainAndAbstract
    val baseProbes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 2 and rejStdHits.get(pid))
    val baseCov = propagateCoverage(cfg, baseProbes)
    val baseM0 = methodSummaryOf(cfg, baseCov, 0)
    // Faulty design: if method 0's tail entry probe (id 2) fired, mark m0 standard methodCounter covered.
    val faultyM0 =
      if (rejTailHits.get(2)) { ...baseM0, methodCounter: { missed: 0, covered: 1 } }
      else baseM0
    faultyM0 == baseM0
  }
}

// ===========================================================================
// Rejected Design 3: Treating a missing tail as EntryNotHit (false)
// ===========================================================================
// Coercing absent tail probes to `false` conflates missing tail observations with
// observed zero hits, violating ADR-0010 and ADR-0014.
module probe_algebra_rejected_missing_tail_as_false {
  import probe_algebra_model.*

  var rejTailPresent: bool
  var rejTailHits: ProbeId -> bool

  pure def faultyObserveMethodEntry(
    layout: ProbeLayout,
    tailPresent: bool,
    tailHits: ProbeId -> bool,
    m: MethodId
  ): EntryObservation = {
    val tids = tailProbeIds(layout.nStd, layout.mEntry).filter(pid =>
      layout.meanings.get(pid) == EntryProbe({ methodId: m })
    )
    if (tids.size() == 0) {
      EntryUnavailable
    } else if (tailPresent and tids.exists(pid => tailHits.get(pid))) {
      EntryHit
    } else {
      // Faulty design: returns EntryNotHit even when tailPresent == false!
      EntryNotHit
    }
  }

  action init: bool = all {
    rejTailPresent' = true,
    rejTailHits' = ZERO_TAIL_HITS,
  }

  action step: bool = {
    nondet tp = Set(false, true).oneOf()
    nondet th = PROBE_ID_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    all {
      rejTailPresent' = tp,
      rejTailHits' = maskTailHits(2, 2, th),
    }
  }

  // Expected to FAIL: when tailPresent == false, faultyObserveMethodEntry returns
  // EntryNotHit instead of EntryUnavailable.
  val rejectedMissingTailDistinction: bool = {
    val layout = buildLayoutForMode(cfgLinearChainAndAbstract, 3)
    not(rejTailPresent) implies (
      faultyObserveMethodEntry(layout, rejTailPresent, rejTailHits, 0) == EntryUnavailable
    )
  }
}

// ===========================================================================
// Rejected Design 4: Checking Probe layout compatibility by Probe count only
// ===========================================================================
// Comparing only (classId, className, totalProbes) produces both false positives
// (accepting swapped/permuted Probe ID meanings with equal count) and false negatives
// (rejecting a compatible standard prefix when an extended tail is present).
module probe_algebra_rejected_count_only_compat {
  import probe_algebra_model.*

  var rejPeerKind: PeerKind

  pure def countOnlyCompatible(a: ProbeLayout, b: ProbeLayout): bool = and {
    a.classId == b.classId,
    a.className == b.className,
    totalProbes(a) == totalProbes(b),
  }

  action init: bool = all {
    rejPeerKind' = PeerExactCopy,
  }

  action step: bool = {
    nondet pk = PEER_KINDS.oneOf()
    rejPeerKind' = pk
  }

  // Expected to FAIL (false positive): count-only check accepts swapped tail or
  // permuted standard layouts that have different Probe ID meanings.
  val rejectedCountOnlyRejectsMismatchedMeanings: bool = {
    val cfg = cfgLinearChainAndAbstract
    val a = buildLayoutForMode(cfg, 3)
    val b = buildPeerLayout(cfg, a, rejPeerKind)
    countOnlyCompatible(a, b) implies compatibleForFullLayout(a, b)
  }

  // Expected to FAIL (false negative): count-only check rejects standard-only vs
  // extended layout even though every standard Probe ID meaning matches.
  val rejectedCountOnlyAllowsCompatiblePrefix: bool = {
    val cfg = cfgLinearChainAndAbstract
    val a = buildLayoutForMode(cfg, 3)
    val b = buildPeerLayout(cfg, a, rejPeerKind)
    compatibleForStandardPrefix(a, b) implies countOnlyCompatible(a, b)
  }
}
