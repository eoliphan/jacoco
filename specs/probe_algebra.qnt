// -*- mode: Bluespec; -*-
// Formal Spec 2 (Issues #28 & #29, parent #5):
// - #28: Tail Probe layout [0..N_std-1 | N_std..N_std+M_entry-1], stock single-predecessor
//   Control flow forest backward Coverage inference, standard coverage non-interference,
//   separate Method-entry observation resolution, missing-tail vs zero-hit distinction,
//   and Probe ID meaning-based compatibility (ADR-0001, ADR-0002, ADR-0003, ADR-0010, ADR-0014).
// - #29: Coverage filter composition (ignore, merge, replaceBranches with merges applied
//   before in-place replacements), static boolean-OR Probe mapping cache equivalence for
//   binary method and line hits under non-chaining compositions, replacement chaining and
//   iteration-order analysis, pre-filter Kotlin SMAP cross-class inline fragments, and
//   STANDARD vs TIA_SAFE filter policies (ADR-0010, ADR-0012, ADR-0014).
//
// Tooling: Quint 0.32.0 (CI formal-specs job runs typecheck, test, run --max-samples=10000
// against the default main module `probe_algebra`; bounded and inductive model checking
// run with Apalache).

// Pure domain types, stock single-predecessor Control flow forest analysis,
// tail Probe layout construction, separate Method-entry observation resolution,
// Probe ID meaning-based compatibility, Coverage filter algebra (ignore, merge,
// replaceBranches), static boolean-OR ProbeMappingCache, pre-filter Kotlin SMAP
// fragments, filter policies (STANDARD vs TIA_SAFE), and modeled ClassCfg topologies.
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

  // =========================================================================
  // 7. Coverage Filter Composition, Static OR Cache, Kotlin SMAP & Policies (#29)
  // =========================================================================

  // Filter policy distinguishing upstream coverage from TIA evidence (ADR-0012).
  // PolicyStandard applies all filters including generated-code exclusions
  // (RecordsFilter, EnumFilter, AnnotationGeneratedFilter).
  // PolicyTiaSafe suppresses generated-code exclusions so generated methods retain
  // runtime evidence, while keeping structural compiler filters active.
  type FilterPolicy =
    | PolicyStandard
    | PolicyTiaSafe

  pure val FILTER_POLICIES: Set[FilterPolicy] = Set(PolicyStandard, PolicyTiaSafe)

  // Reference to a specific outgoing branch (0 or 1) of an instruction, matching
  // Replacements.InstructionBranch.
  type BranchRef = {
    insnId: InsnId,
    branchId: BranchId,
  }

  // Replacement specification for one instruction's outgoing branches (0..2 branches),
  // matching Replacements.values() in Instruction.replaceBranches.
  type InsnReplacement = {
    hasNew0: bool,
    src0: Set[BranchRef],
    hasNew1: bool,
    src1: Set[BranchRef],
  }

  pure val NO_REPLACEMENT: InsnReplacement = {
    hasNew0: false,
    src0: Set(),
    hasNew1: false,
    src1: Set(),
  }

  pure val IDENTITY_MERGE_REP: InsnId -> InsnId =
    INSN_UNIVERSE.mapBy(i => i)

  pure val EMPTY_REPLACEMENTS: InsnId -> InsnReplacement =
    INSN_UNIVERSE.mapBy(_ => NO_REPLACEMENT)

  // Resolved filter operations on a class for a concrete FilterPolicy, modeling the
  // three IFilterOutput operations recorded in MethodCoverageCalculator:
  //   - ignored: instructions marked via output.ignore(from, to)
  //   - mergeRep: disjoint equivalence classes via output.merge(i1, i2), mapping each
  //     instruction to its unique representative (rep -> rep)
  //   - replaceTargets / replacements: branch replacements via output.replaceBranches(src, r)
  type FilterSpec = {
    ignored: Set[InsnId],
    mergeRep: InsnId -> InsnId,
    replaceTargets: Set[InsnId],
    replacements: InsnId -> InsnReplacement,
  }

  // Policy-parameterized filter scenario separating structural compiler ignores
  // (active under both policies) from generated-code ignores (STANDARD only, ADR-0012).
  type FilterScenario = {
    filterId: int,
    commonIgnored: Set[InsnId],
    generatedOnlyIgnored: Set[InsnId],
    mergeRep: InsnId -> InsnId,
    replaceTargets: Set[InsnId],
    replacements: InsnId -> InsnReplacement,
    forwardOrder: List[InsnId],
    reverseOrder: List[InsnId],
  }

  // Pre-filter Kotlin SMAP line mapping (KotlinSMAP.Mapping) and resolved cross-class
  // inline target (ClassAnalyzer.calculateFragments).
  type SmapMapping = {
    inputClassName: ClassName,
    inputStartLine: LineNo,
    repeatCount: int,
    outputStartLine: LineNo,
  }

  type SmapTarget = {
    inputClassName: ClassName,
    originalLine: LineNo,
  }

  pure val KOTLIN_INLINE_CALLEE: ClassName = "example/KotlinInlineCallee"

  pure val SMAP_TARGET_UNIVERSE: Set[SmapTarget] = Set(
    { inputClassName: KOTLIN_INLINE_CALLEE, originalLine: 100 },
    { inputClassName: KOTLIN_INLINE_CALLEE, originalLine: 101 },
    { inputClassName: KOTLIN_INLINE_CALLEE, originalLine: 200 }
  )

  // Per-(instruction, branch) static standard probe sets (static dual of CoveredState).
  type ProbeSetState = {
    p0: InsnId -> Set[ProbeId],
    p1: InsnId -> Set[ProbeId],
  }

  pure val EMPTY_PROBE_SETS: ProbeSetState = {
    p0: INSN_UNIVERSE.mapBy(_ => Set()),
    p1: INSN_UNIVERSE.mapBy(_ => Set()),
  }

  // Resolve a FilterScenario under a concrete FilterPolicy (STANDARD vs TIA_SAFE).
  pure def resolveFilterSpec(sc: FilterScenario, policy: FilterPolicy): FilterSpec = {
    val effIgnored =
      if (policy == PolicyStandard) sc.commonIgnored.union(sc.generatedOnlyIgnored)
      else sc.commonIgnored
    {
      ignored: effIgnored,
      mergeRep: sc.mergeRep,
      replaceTargets: sc.replaceTargets,
      replacements: sc.replacements,
    }
  }

  // Choose the replacement iteration order (forward or reverse permutation of replaceTargets).
  pure def replacementOrderOf(sc: FilterScenario, reversed: bool): List[InsnId] =
    if (reversed) sc.reverseOrder else sc.forwardOrder

  // =========================================================================
  // 7a. Operational Reference Semantics: MethodCoverageCalculator + ClassAnalyzer SMAP
  // =========================================================================

  // Phase 1: MethodCoverageCalculator.applyMerges()
  // Merges coveredBranches across every disjoint equivalence class to its representative
  // AND writes the merged Instruction back to every non-representative member (second loop
  // of applyMerges, lines 98-101) so subsequent replaceBranches reads merged coverage.
  pure def applyMergesOperational(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov0: CoveredState
  ): CoveredState = {
    c0: INSN_UNIVERSE.mapBy(i =>
      if (not(cfg.insns.contains(i))) false
      else cfg.insns.exists(j => fs.mergeRep.get(j) == fs.mergeRep.get(i) and cov0.c0.get(j))
    ),
    c1: INSN_UNIVERSE.mapBy(i =>
      if (not(cfg.insns.contains(i))) false
      else cfg.insns.exists(j => fs.mergeRep.get(j) == fs.mergeRep.get(i) and cov0.c1.get(j))
    ),
  }

  // Evaluate disjunction over a set of (insnId, branchId) references against live `cov`.
  pure def evalBranchRefs(cov: CoveredState, refs: Set[BranchRef]): bool =
    refs.exists(br =>
      if (br.branchId == 0) cov.c0.get(br.insnId)
      else cov.c1.get(br.insnId)
    )

  // Single in-place update inside MethodCoverageCalculator.applyReplacements().
  pure def applySingleReplacementOperational(
    cov: CoveredState,
    fs: FilterSpec,
    u: InsnId
  ): CoveredState =
    if (not(fs.replaceTargets.contains(u))) cov
    else {
      val r = fs.replacements.get(u)
      val new0 = r.hasNew0 and evalBranchRefs(cov, r.src0)
      val new1 = r.hasNew1 and evalBranchRefs(cov, r.src1)
      {
        c0: cov.c0.set(u, new0),
        c1: cov.c1.set(u, new1),
      }
    }

  // Phase 2: MethodCoverageCalculator.applyReplacements() over an explicit iteration order.
  // Each step reads from and mutates `cov` in place, matching HashMap.entrySet() iteration.
  pure def applyReplacementsOperational(
    cov1: CoveredState,
    fs: FilterSpec,
    order: List[InsnId]
  ): CoveredState =
    order.foldl(cov1, (acc, u) => applySingleReplacementOperational(acc, fs, u))

  // Complete operational pipeline (InstructionsBuilder -> applyMerges -> applyReplacements).
  pure def operationalFilteredCoveredState(
    cfg: ClassCfg,
    fs: FilterSpec,
    order: List[InsnId],
    probes: ProbeId -> bool
  ): CoveredState = {
    val cov0 = propagateCoverage(cfg, probes)
    val cov1 = applyMergesOperational(cfg, fs, cov0)
    applyReplacementsOperational(cov1, fs, order)
  }

  // Phase 3: Non-ignored representative instructions contributing to MethodCoverageImpl.
  // Non-representative merged nodes are added to `ignored` in applyMerges().
  pure def keptInsns(cfg: ClassCfg, fs: FilterSpec): Set[InsnId] =
    cfg.insns.filter(i => not(fs.ignored.contains(i)) and fs.mergeRep.get(i) == i)

  pure def effectiveHasBranch0(cfg: ClassCfg, fs: FilterSpec, i: InsnId): bool =
    if (fs.replaceTargets.contains(i)) fs.replacements.get(i).hasNew0
    else cfg.b0.get(i) != NoEdge

  pure def effectiveHasBranch1(cfg: ClassCfg, fs: FilterSpec, i: InsnId): bool =
    if (fs.replaceTargets.contains(i)) fs.replacements.get(i).hasNew1
    else cfg.b1.get(i) != NoEdge

  pure def filteredInsnCoverageOf(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    i: InsnId
  ): InsnCoverage = {
    val has0 = effectiveHasBranch0(cfg, fs, i)
    val has1 = effectiveHasBranch1(cfg, fs, i)
    val totalBranches = (if (has0) 1 else 0) + (if (has1) 1 else 0)
    val cov0 = has0 and cov.c0.get(i)
    val cov1 = has1 and cov.c1.get(i)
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

  pure def filteredLineCoverageOf(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    scopeKept: Set[InsnId],
    ln: LineNo
  ): LineCoverage = {
    val onLine = scopeKept.filter(i => cfg.insnLine.get(i) == ln)
    val agg = onLine.fold({ insn: COUNTER_ZERO, br: COUNTER_ZERO }, (acc, i) => {
      val ic = filteredInsnCoverageOf(cfg, fs, cov, i)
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

  pure def filteredLineSummaryOf(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    scopeKept: Set[InsnId]
  ): Counter =
    activeLinesOf(cfg, scopeKept).fold(COUNTER_ZERO, (acc, ln) => {
      val anyCovered = scopeKept.exists(i =>
        cfg.insnLine.get(i) == ln and filteredInsnCoverageOf(cfg, fs, cov, i).insnCounter.covered > 0
      )
      if (anyCovered) addCounter(acc, { missed: 0, covered: 1 })
      else addCounter(acc, { missed: 1, covered: 0 })
    })

  pure def filteredMethodSummaryOf(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    m: MethodId
  ): MethodSummary = {
    val mKept = keptInsns(cfg, fs).filter(i => cfg.insnMethod.get(i) == m)
    if (mKept.size() == 0) {
      {
        containsCode: false,
        insnCounter: COUNTER_ZERO,
        branchCounter: COUNTER_ZERO,
        lineCounter: COUNTER_ZERO,
        methodCounter: COUNTER_ZERO,
        complexityCounter: COUNTER_ZERO,
      }
    } else {
      val agg = mKept.fold({ insn: COUNTER_ZERO, br: COUNTER_ZERO, comp: COUNTER_ZERO }, (acc, i) => {
        val ic = filteredInsnCoverageOf(cfg, fs, cov, i)
        {
          insn: addCounter(acc.insn, ic.insnCounter),
          br: addCounter(acc.br, ic.branchCounter),
          comp: addCounter(acc.comp, insnComplexityContribution(ic.branchCounter)),
        }
      })
      val lineC = filteredLineSummaryOf(cfg, fs, cov, mKept)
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

  pure def filteredClassSummaryOf(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState
  ): ClassSummary = {
    val kept = keptInsns(cfg, fs)
    val execM = cfg.methods.filter(m => kept.exists(i => cfg.insnMethod.get(i) == m))
    val agg = execM.fold(
      { insn: COUNTER_ZERO, br: COUNTER_ZERO, meth: COUNTER_ZERO, comp: COUNTER_ZERO },
      (acc, m) => {
        val ms = filteredMethodSummaryOf(cfg, fs, cov, m)
        {
          insn: addCounter(acc.insn, ms.insnCounter),
          br: addCounter(acc.br, ms.branchCounter),
          meth: addCounter(acc.meth, ms.methodCounter),
          comp: addCounter(acc.comp, ms.complexityCounter),
        }
      }
    )
    val lineC = filteredLineSummaryOf(cfg, fs, cov, kept)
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

  // Full per-element filtered standard coverage equality across two (probes, order) pairs.
  pure def perElementFilteredCoverageEqual(
    cfg: ClassCfg,
    fs: FilterSpec,
    covA: CoveredState,
    covB: CoveredState
  ): bool = {
    val kept = keptInsns(cfg, fs)
    and {
      kept.forall(i => filteredInsnCoverageOf(cfg, fs, covA, i) == filteredInsnCoverageOf(cfg, fs, covB, i)),
      LINE_UNIVERSE.forall(ln =>
        filteredLineCoverageOf(cfg, fs, covA, kept, ln) == filteredLineCoverageOf(cfg, fs, covB, kept, ln)
      ),
      cfg.methods.forall(m => {
        val mKept = kept.filter(i => cfg.insnMethod.get(i) == m)
        and {
          filteredMethodSummaryOf(cfg, fs, covA, m) == filteredMethodSummaryOf(cfg, fs, covB, m),
          LINE_UNIVERSE.forall(ln =>
            filteredLineCoverageOf(cfg, fs, covA, mKept, ln) == filteredLineCoverageOf(cfg, fs, covB, mKept, ln)
          ),
        }
      }),
      filteredClassSummaryOf(cfg, fs, covA) == filteredClassSummaryOf(cfg, fs, covB),
    }
  }

  // Operational binary hit queries for TIA equivalence (AC2).
  pure def operationalInsnHit(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    i: InsnId
  ): bool =
    keptInsns(cfg, fs).contains(i) and filteredInsnCoverageOf(cfg, fs, cov, i).insnCounter.covered > 0

  pure def operationalMethodHit(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    m: MethodId
  ): bool =
    keptInsns(cfg, fs).exists(i =>
      cfg.insnMethod.get(i) == m and filteredInsnCoverageOf(cfg, fs, cov, i).insnCounter.covered > 0
    )

  pure def operationalClassLineHit(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    ln: LineNo
  ): bool =
    keptInsns(cfg, fs).exists(i =>
      cfg.insnLine.get(i) == ln and filteredInsnCoverageOf(cfg, fs, cov, i).insnCounter.covered > 0
    )

  pure def operationalMethodLineHit(
    cfg: ClassCfg,
    fs: FilterSpec,
    cov: CoveredState,
    m: MethodId,
    ln: LineNo
  ): bool =
    keptInsns(cfg, fs).exists(i =>
      cfg.insnMethod.get(i) == m and
      cfg.insnLine.get(i) == ln and
      filteredInsnCoverageOf(cfg, fs, cov, i).insnCounter.covered > 0
    )

  // Operational pre-filter Kotlin SMAP cross-class inline fragments (AC4, ClassAnalyzer.java:136,150-171).
  // Computed BEFORE filter.filter() / MethodCoverageCalculator; skips self-identity mappings.
  pure def smapMatchingInsns(
    cfg: ClassCfg,
    smaps: Set[SmapMapping],
    target: SmapTarget
  ): Set[InsnId] =
    cfg.insns.filter(i => {
      val ln = cfg.insnLine.get(i)
      ln != UNKNOWN_LINE and smaps.exists(mp => and {
        not(mp.inputClassName == cfg.className and mp.inputStartLine == mp.outputStartLine),
        mp.inputClassName == target.inputClassName,
        mp.outputStartLine <= ln,
        ln <= mp.outputStartLine + mp.repeatCount - 1,
        mp.inputStartLine + (ln - mp.outputStartLine) == target.originalLine,
      })
    })

  pure def operationalPreFilterSmapHit(
    cfg: ClassCfg,
    smaps: Set[SmapMapping],
    probes: ProbeId -> bool,
    target: SmapTarget
  ): bool = {
    val preCov = propagateCoverage(cfg, probes)
    smapMatchingInsns(cfg, smaps, target).exists(i => preCov.c0.get(i) or preCov.c1.get(i))
  }

  // =========================================================================
  // 7b. Static Boolean-OR Probe Mapping Cache (purely static; never reads `probes`)
  // =========================================================================

  pure def evalTargetProbeSets(target: BranchTarget, ps: ProbeSetState): Set[ProbeId] =
    match target {
      | NoEdge => Set()
      | EdgeToProbe(pid) => Set(pid)
      | EdgeToInsn(dst) => ps.p0.get(dst).union(ps.p1.get(dst))
    }

  pure def propagateProbeStep(cfg: ClassCfg, ps: ProbeSetState): ProbeSetState = {
    p0: INSN_UNIVERSE.mapBy(i => evalTargetProbeSets(cfg.b0.get(i), ps)),
    p1: INSN_UNIVERSE.mapBy(i => evalTargetProbeSets(cfg.b1.get(i), ps)),
  }

  pure def propagateProbeSets(cfg: ClassCfg): ProbeSetState =
    List(1, 2, 3, 4).foldl(EMPTY_PROBE_SETS, (acc, _) =>
      propagateProbeStep(cfg, acc)
    )

  // Static Phase 1: merge probe sets across each equivalence class (including non-representatives).
  pure def staticApplyMerges(cfg: ClassCfg, ps0: ProbeSetState, fs: FilterSpec): ProbeSetState = {
    p0: INSN_UNIVERSE.mapBy(i =>
      if (not(cfg.insns.contains(i))) Set()
      else cfg.insns.fold(Set(), (acc, j) =>
        if (fs.mergeRep.get(j) == fs.mergeRep.get(i)) acc.union(ps0.p0.get(j)) else acc
      )
    ),
    p1: INSN_UNIVERSE.mapBy(i =>
      if (not(cfg.insns.contains(i))) Set()
      else cfg.insns.fold(Set(), (acc, j) =>
        if (fs.mergeRep.get(j) == fs.mergeRep.get(i)) acc.union(ps0.p1.get(j)) else acc
      )
    ),
  }

  pure def evalBranchRefProbeSets(ps: ProbeSetState, refs: Set[BranchRef]): Set[ProbeId] =
    refs.fold(Set(), (acc, br) =>
      acc.union(if (br.branchId == 0) ps.p0.get(br.insnId) else ps.p1.get(br.insnId))
    )

  // Static Phase 2: simultaneous (order-independent) replacement evaluation against post-merge `ps1`.
  // Exact for all non-chaining filter compositions (isNonChainingFilter(fs)).
  pure def staticApplyReplacements(ps1: ProbeSetState, fs: FilterSpec): ProbeSetState = {
    p0: INSN_UNIVERSE.mapBy(i =>
      if (not(fs.replaceTargets.contains(i))) ps1.p0.get(i)
      else {
        val r = fs.replacements.get(i)
        if (r.hasNew0) evalBranchRefProbeSets(ps1, r.src0) else Set()
      }
    ),
    p1: INSN_UNIVERSE.mapBy(i =>
      if (not(fs.replaceTargets.contains(i))) ps1.p1.get(i)
      else {
        val r = fs.replacements.get(i)
        if (r.hasNew1) evalBranchRefProbeSets(ps1, r.src1) else Set()
      }
    ),
  }

  pure def staticFilteredProbeSetsFrom(
    cfg: ClassCfg,
    ps0: ProbeSetState,
    fs: FilterSpec
  ): ProbeSetState = {
    val ps1 = staticApplyMerges(cfg, ps0, fs)
    staticApplyReplacements(ps1, fs)
  }

  pure def staticFilteredProbeSets(cfg: ClassCfg, fs: FilterSpec): ProbeSetState =
    staticFilteredProbeSetsFrom(cfg, propagateProbeSets(cfg), fs)

  pure def cachedInsnProbesForKept(
    cfg: ClassCfg,
    fs: FilterSpec,
    ps2: ProbeSetState,
    kept: Set[InsnId],
    i: InsnId
  ): Set[ProbeId] =
    if (not(kept.contains(i))) Set()
    else {
      val s0 = if (effectiveHasBranch0(cfg, fs, i)) ps2.p0.get(i) else Set()
      val s1 = if (effectiveHasBranch1(cfg, fs, i)) ps2.p1.get(i) else Set()
      s0.union(s1)
    }

  pure def cachedInsnProbes(cfg: ClassCfg, fs: FilterSpec, ps2: ProbeSetState, i: InsnId): Set[ProbeId] =
    cachedInsnProbesForKept(cfg, fs, ps2, keptInsns(cfg, fs), i)

  pure def unionInsnProbes(insnProbes: InsnId -> Set[ProbeId], subset: Set[InsnId]): Set[ProbeId] =
    subset.fold(Set(), (acc, i) => acc.union(insnProbes.get(i)))

  pure def cachedMethodProbes(cfg: ClassCfg, fs: FilterSpec, ps2: ProbeSetState, m: MethodId): Set[ProbeId] = {
    val kept = keptInsns(cfg, fs)
    kept.fold(Set(), (acc, i) =>
      if (cfg.insnMethod.get(i) == m) acc.union(cachedInsnProbesForKept(cfg, fs, ps2, kept, i)) else acc
    )
  }

  pure def cachedClassLineProbes(cfg: ClassCfg, fs: FilterSpec, ps2: ProbeSetState, ln: LineNo): Set[ProbeId] = {
    val kept = keptInsns(cfg, fs)
    kept.fold(Set(), (acc, i) =>
      if (cfg.insnLine.get(i) == ln) acc.union(cachedInsnProbesForKept(cfg, fs, ps2, kept, i)) else acc
    )
  }

  pure def cachedMethodLineProbes(
    cfg: ClassCfg,
    fs: FilterSpec,
    ps2: ProbeSetState,
    m: MethodId,
    ln: LineNo
  ): Set[ProbeId] = {
    val kept = keptInsns(cfg, fs)
    kept.fold(Set(), (acc, i) =>
      if (cfg.insnMethod.get(i) == m and cfg.insnLine.get(i) == ln)
        acc.union(cachedInsnProbesForKept(cfg, fs, ps2, kept, i))
      else acc
    )
  }

  // Static pre-filter Kotlin SMAP fragment probe set (built from pre-filter `ps0`, independent of `fs` and policy).
  pure def cachedSmapProbesFrom(
    cfg: ClassCfg,
    ps0: ProbeSetState,
    smaps: Set[SmapMapping],
    target: SmapTarget
  ): Set[ProbeId] =
    smapMatchingInsns(cfg, smaps, target).fold(Set(), (acc, i) =>
      acc.union(ps0.p0.get(i)).union(ps0.p1.get(i))
    )

  pure def cachedSmapProbes(cfg: ClassCfg, smaps: Set[SmapMapping], target: SmapTarget): Set[ProbeId] =
    cachedSmapProbesFrom(cfg, propagateProbeSets(cfg), smaps, target)

  // Evaluate a cached static boolean-OR probe set against a probe hit vector.
  pure def evalProbeSet(probes: ProbeId -> bool, pids: Set[ProbeId]): bool =
    pids.exists(pid => probes.get(pid))

  // Policy-aware cache compatibility predicate (AC5, ADR-0010, ADR-0012, ADR-0014):
  // STANDARD and TIA_SAFE entries can NEVER be conflated or reused across policies.
  pure def cacheEntryCompatible(
    cacheLayout: ProbeLayout,
    cachePolicy: FilterPolicy,
    queryLayout: ProbeLayout,
    queryPolicy: FilterPolicy
  ): bool = and {
    cachePolicy == queryPolicy,
    compatibleForStandardPrefix(cacheLayout, queryLayout),
  }

  // =========================================================================
  // 7c. Non-Chaining Sufficient Restriction and Filter Well-Formedness (AC3)
  // =========================================================================

  pure def readsOfReplacement(r: InsnReplacement): Set[InsnId] = {
    val r0 = if (r.hasNew0) r.src0.map(br => br.insnId) else Set()
    val r1 = if (r.hasNew1) r.src1.map(br => br.insnId) else Set()
    r0.union(r1)
  }

  // Sufficient restriction for order-independence and exact static boolean-OR caching:
  // No replaced instruction `u` in `replaceTargets` reads another distinct replaced
  // instruction `v != u` in `replaceTargets`. Self-reads (`u -> u`) are safe because
  // `u` is visited once and reads its pre-replacement value before overwriting `u`.
  pure def isNonChainingFilter(fs: FilterSpec): bool =
    fs.replaceTargets.forall(u =>
      readsOfReplacement(fs.replacements.get(u)).exclude(Set(u)).intersect(fs.replaceTargets) == Set()
    )

  pure def listElements(xs: List[InsnId]): Set[InsnId] =
    xs.foldl(Set(), (acc, x) => acc.union(Set(x)))

  pure def isValidReplacementOrder(targets: Set[InsnId], order: List[InsnId]): bool = and {
    order.length() == targets.size(),
    listElements(order) == targets,
  }

  pure def isValidFilterSpec(cfg: ClassCfg, fs: FilterSpec): bool = and {
    fs.ignored.subseteq(cfg.insns),
    fs.replaceTargets.subseteq(cfg.insns),
    // Merge partition: per-method, idempotent representative (`mergeRep[rep] == rep`).
    cfg.insns.forall(i => {
      val rep = fs.mergeRep.get(i)
      and {
        cfg.insns.contains(rep),
        cfg.insnMethod.get(rep) == cfg.insnMethod.get(i),
        fs.mergeRep.get(rep) == rep,
      }
    }),
    INSN_UNIVERSE.forall(i =>
      not(cfg.insns.contains(i)) implies (fs.mergeRep.get(i) == i)
    ),
    // Every replacement BranchRef targets a valid instruction in the same method with branchId in {0, 1}.
    fs.replaceTargets.forall(u => {
      val r = fs.replacements.get(u)
      val allRefs = r.src0.union(r.src1)
      allRefs.forall(br => and {
        cfg.insns.contains(br.insnId),
        cfg.insnMethod.get(br.insnId) == cfg.insnMethod.get(u),
        br.branchId == 0 or br.branchId == 1,
      })
    }),
  }

  // =========================================================================
  // 7d. Modeled Filter Scenarios (Non-Chaining + Chaining) and Kotlin SMAP Tables
  // =========================================================================

  // Non-chaining filter IDs exercised by the main `probe_algebra` state machine:
  //   0: No filters (baseline stock #28 parity)
  //   1: Structural ignore + generated-code policy ignore (Records/Enum/@Generated, STANDARD vs TIA_SAFE)
  //   2: Disjoint merge equivalence classes (FinallyFilter)
  //   3: Merge before non-chaining multi-target replaceBranches + generated-code policy ignore
  //   4: Pre-filter Kotlin SMAP cross-class inline fragments + KotlinInlineFilter ignore
  //   5: Multi-target non-chaining replaceBranches with shared read target (KotlinSafeCallOperatorFilter)
  pure val FILTER_IDS: Set[int] = Set(0, 1, 2, 3, 4, 5)

  pure def validFilterIds(cfg: ClassCfg): Set[int] =
    if (cfg.cfgId == 0 or cfg.cfgId == 1) Set(0)
    else if (cfg.cfgId == 2) Set(0, 1, 2, 4)
    else if (cfg.cfgId == 3) Set(0, 1, 2, 3, 4, 5)
    else Set(0, 1, 3, 4)

  pure val filterScenarioNone: FilterScenario = {
    filterId: 0,
    commonIgnored: Set(),
    generatedOnlyIgnored: Set(),
    mergeRep: IDENTITY_MERGE_REP,
    replaceTargets: Set(),
    replacements: EMPTY_REPLACEMENTS,
    forwardOrder: List(),
    reverseOrder: List(),
  }

  pure def filterScenarioById(cfg: ClassCfg, fid: int): FilterScenario =
    if (fid == 0) {
      filterScenarioNone
    } else if (fid == 1) {
      // Structural ignore in m0 + generated-code ignore on m1 (STANDARD only; retained in TIA_SAFE).
      if (cfg.cfgId == 2) {
        {
          filterId: 1,
          commonIgnored: Set(2),
          generatedOnlyIgnored: Set(3),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      } else if (cfg.cfgId == 3) {
        {
          filterId: 1,
          commonIgnored: Set(3),
          generatedOnlyIgnored: Set(4),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      } else {
        // cfgId == 4: shared line 20 across m0 (i1) and m1 (i2); i1 ignored structurally, m1 (i2) generated-only.
        {
          filterId: 1,
          commonIgnored: Set(1),
          generatedOnlyIgnored: Set(2),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      }
    } else if (fid == 2) {
      // FinallyFilter-style disjoint equivalence-class merge.
      if (cfg.cfgId == 2) {
        {
          filterId: 2,
          commonIgnored: Set(0),
          generatedOnlyIgnored: Set(),
          mergeRep: IDENTITY_MERGE_REP.set(2, 1),
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      } else {
        // cfgId == 3: merge duplicate finally copy i3 (line 30, probe 2) into representative i2 (line 20, probe 1).
        {
          filterId: 2,
          commonIgnored: Set(),
          generatedOnlyIgnored: Set(),
          mergeRep: IDENTITY_MERGE_REP.set(3, 2),
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      }
    } else if (fid == 3) {
      // Merge applied BEFORE non-chaining multi-target replaceBranches + STANDARD/TIA_SAFE policy.
      if (cfg.cfgId == 3) {
        // Phase 1: merge i3 into i2 (both i2 and i3 get p1 | p2; i3 becomes ignored).
        // Phase 2: D = {0, 1}.
        //   u = 0 reads merged non-representative (3, 0) -> requires merge BEFORE replaceBranches!
        //   u = 1 self-reads (1, 1) dropping branch 0 (ExhaustiveSwitchFilter / KotlinWhenFilter).
        //   Non-chaining: Reads(0)\{0} = {3} not in D; Reads(1)\{1} = {} not in D.
        val r0: InsnReplacement = {
          hasNew0: true,
          src0: Set({ insnId: 3, branchId: 0 }),
          hasNew1: false,
          src1: Set(),
        }
        val r1: InsnReplacement = {
          hasNew0: true,
          src0: Set({ insnId: 1, branchId: 1 }),
          hasNew1: false,
          src1: Set(),
        }
        {
          filterId: 3,
          commonIgnored: Set(),
          generatedOnlyIgnored: Set(4),
          mergeRep: IDENTITY_MERGE_REP.set(3, 2),
          replaceTargets: Set(0, 1),
          replacements: EMPTY_REPLACEMENTS.set(0, r0).set(1, r1),
          forwardOrder: List(0, 1),
          reverseOrder: List(1, 0),
        }
      } else {
        // cfgId == 4: D = {0, 2} across m0 and m1; i0 reads ignored i1 and self; i2 self-reads branch 1.
        val r0: InsnReplacement = {
          hasNew0: true,
          src0: Set({ insnId: 0, branchId: 0 }, { insnId: 1, branchId: 0 }),
          hasNew1: true,
          src1: Set({ insnId: 0, branchId: 1 }),
        }
        val r2: InsnReplacement = {
          hasNew0: true,
          src0: Set({ insnId: 2, branchId: 1 }),
          hasNew1: false,
          src1: Set(),
        }
        {
          filterId: 3,
          commonIgnored: Set(1),
          generatedOnlyIgnored: Set(),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(0, 2),
          replacements: EMPTY_REPLACEMENTS.set(0, r0).set(2, r2),
          forwardOrder: List(0, 2),
          reverseOrder: List(2, 0),
        }
      }
    } else if (fid == 4) {
      // KotlinInlineFilter: ignores all inlined instructions at output line >= 20, while
      // pre-filter KotlinSMAP fragments still capture cross-class inline evidence (AC4).
      if (cfg.cfgId == 2) {
        {
          filterId: 4,
          commonIgnored: Set(2),
          generatedOnlyIgnored: Set(),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      } else if (cfg.cfgId == 3) {
        val r1: InsnReplacement = {
          hasNew0: true,
          src0: Set({ insnId: 1, branchId: 1 }),
          hasNew1: false,
          src1: Set(),
        }
        {
          filterId: 4,
          commonIgnored: Set(2, 3, 4),
          generatedOnlyIgnored: Set(),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(1),
          replacements: EMPTY_REPLACEMENTS.set(1, r1),
          forwardOrder: List(1),
          reverseOrder: List(1),
        }
      } else {
        // cfgId == 4: both i1 (m0, line 20) and i2 (m1, line 20) are inlined from KotlinInlineCallee.
        {
          filterId: 4,
          commonIgnored: Set(1, 2),
          generatedOnlyIgnored: Set(),
          mergeRep: IDENTITY_MERGE_REP,
          replaceTargets: Set(),
          replacements: EMPTY_REPLACEMENTS,
          forwardOrder: List(),
          reverseOrder: List(),
        }
      }
    } else {
      // fid == 5 (cfgId == 3): KotlinSafeCallOperatorFilter-style safe-call chain where
      // two replaced instructions (i0, i1) each self-read and share non-replaced nullTarget i3.
      val r0: InsnReplacement = {
        hasNew0: true,
        src0: Set({ insnId: 0, branchId: 0 }),
        hasNew1: true,
        src1: Set({ insnId: 3, branchId: 0 }),
      }
      val r1: InsnReplacement = {
        hasNew0: true,
        src0: Set({ insnId: 1, branchId: 1 }),
        hasNew1: true,
        src1: Set({ insnId: 3, branchId: 0 }),
      }
      {
        filterId: 5,
        commonIgnored: Set(),
        generatedOnlyIgnored: Set(4),
        mergeRep: IDENTITY_MERGE_REP,
        replaceTargets: Set(0, 1),
        replacements: EMPTY_REPLACEMENTS.set(0, r0).set(1, r1),
        forwardOrder: List(0, 1),
        reverseOrder: List(1, 0),
      }
    }

  // Kotlin SMAP table for a given (cfg, filterId). Non-empty for filterId == 4.
  // Includes a self-identity mapping (which ClassAnalyzer.calculateFragments must skip)
  // plus cross-class inline mappings to KOTLIN_INLINE_CALLEE.
  pure def smapMappingsFor(cfg: ClassCfg, fid: int): Set[SmapMapping] =
    if (fid != 4) {
      Set()
    } else if (cfg.cfgId == 2 or cfg.cfgId == 4) {
      Set(
        { inputClassName: cfg.className, inputStartLine: 10, repeatCount: 1, outputStartLine: 10 },
        { inputClassName: KOTLIN_INLINE_CALLEE, inputStartLine: 100, repeatCount: 1, outputStartLine: 20 }
      )
    } else if (cfg.cfgId == 3) {
      Set(
        { inputClassName: cfg.className, inputStartLine: 10, repeatCount: 1, outputStartLine: 10 },
        { inputClassName: KOTLIN_INLINE_CALLEE, inputStartLine: 100, repeatCount: 2, outputStartLine: 20 },
        { inputClassName: KOTLIN_INLINE_CALLEE, inputStartLine: 200, repeatCount: 1, outputStartLine: 30 }
      )
    } else {
      Set()
    }

  // =========================================================================
  // 7e. Explicit Chaining Replacement Scenarios (AC3 & AC6 Upstream Audit)
  // =========================================================================

  // Chain A (Order-sensitive upstream cross-filter composition on cfgId = 3):
  // Models StringSwitchFilter (ASTORE i0 reading switch (i1, 0), jump (i3, 0), case (i2, 0),
  // ignoring i1..i3) composed with ExhaustiveSwitchFilter / KotlinWhenFilter
  // (ignoreDefaultBranch on switch i1, shifting old branch (i1, 1) into new branch (i1, 0)).
  // Violates isNonChainingFilter (i0 -> i1, both in D = {0, 1}).
  // Under p0=true, p1=false, p2=false:
  //   - order [0, 1] yields i0=false, line 10=false, m0=false;
  //   - order [1, 0] yields i0=true,  line 10=true,  m0=true!
  pure val chainUpstreamStringSwitchExhaustive: FilterSpec = {
    val rAstore: InsnReplacement = {
      hasNew0: true,
      src0: Set({ insnId: 1, branchId: 0 }, { insnId: 3, branchId: 0 }),
      hasNew1: true,
      src1: Set({ insnId: 2, branchId: 0 }),
    }
    val rSwitchIgnoreDefault: InsnReplacement = {
      hasNew0: true,
      src0: Set({ insnId: 1, branchId: 1 }),
      hasNew1: false,
      src1: Set(),
    }
    {
      ignored: Set(1, 2, 3),
      mergeRep: IDENTITY_MERGE_REP,
      replaceTargets: Set(0, 1),
      replacements: EMPTY_REPLACEMENTS.set(0, rAstore).set(1, rSwitchIgnoreDefault),
    }
  }

  // Chain B (Mutual replacement cycle on cfgId = 3: i0 <-> i1, D = {0, 1}):
  // i0 reads (i1, 1); i1 reads (i0, 0). Neither order equals simultaneous static OR.
  pure val chainMutualCycle: FilterSpec = {
    val r0: InsnReplacement = {
      hasNew0: true,
      src0: Set({ insnId: 1, branchId: 1 }),
      hasNew1: false,
      src1: Set(),
    }
    val r1: InsnReplacement = {
      hasNew0: true,
      src0: Set({ insnId: 0, branchId: 0 }),
      hasNew1: false,
      src1: Set(),
    }
    {
      ignored: Set(2, 3),
      mergeRep: IDENTITY_MERGE_REP,
      replaceTargets: Set(0, 1),
      replacements: EMPTY_REPLACEMENTS.set(0, r0).set(1, r1),
    }
  }

  // Chain C (Benign idempotent upstream overlap on cfgId = 3):
  // Models StringSwitchFilter (i0 = ASTORE) + KotlinWhenStringFilter (i1 = switch) on a
  // single-hashCode Kotlin string `when`: both replace with branch 0 = (i1, 0) | (i3, 0),
  // branch 1 = (i2, 0). Violates strict isNonChainingFilter (i0 -> i1), yet both orders
  // agree by OR idempotence ((a | b) | b = a | b), showing non-chaining is sufficient
  // rather than strictly necessary.
  pure val chainUpstreamIdempotentOverlap: FilterSpec = {
    val rBoth: InsnReplacement = {
      hasNew0: true,
      src0: Set({ insnId: 1, branchId: 0 }, { insnId: 3, branchId: 0 }),
      hasNew1: true,
      src1: Set({ insnId: 2, branchId: 0 }),
    }
    {
      ignored: Set(1, 2, 3),
      mergeRep: IDENTITY_MERGE_REP,
      replaceTargets: Set(0, 1),
      replacements: EMPTY_REPLACEMENTS.set(0, rBoth).set(1, rBoth),
    }
  }

}

// ===========================================================================
// Primary executable specification module (matches filename stem `probe_algebra.qnt`
// so TIA CI `formal-specs` runs typecheck, test, and 10,000-sample simulation directly).
// ===========================================================================
module probe_algebra {
  import probe_algebra_model.*

  // =========================================================================
  // 8. State Variables and Transitions
  // =========================================================================

  var cfgId: int
  var tailMode: int
  var execPresent: bool
  var stdHits: ProbeId -> bool
  var tailPresent: bool
  var tailHits: ProbeId -> bool
  var peerKind: PeerKind
  var filterId: int
  var filterPolicy: FilterPolicy
  var cachePolicy: FilterPolicy
  var replOrderRev: bool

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
  val currentFilterScenario: FilterScenario = filterScenarioById(currentCfg, filterId)
  val currentFilterSpec: FilterSpec = resolveFilterSpec(currentFilterScenario, filterPolicy)
  val currentReplOrder: List[InsnId] = replacementOrderOf(currentFilterScenario, replOrderRev)
  val currentSmaps: Set[SmapMapping] = smapMappingsFor(currentCfg, filterId)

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
    filterId.in(FILTER_IDS),
    filterPolicy.in(FILTER_POLICIES),
    cachePolicy.in(FILTER_POLICIES),
    replOrderRev.in(Set(false, true)),
    tailMode.in(validTailModes(cfgById(cfgId))),
    filterId.in(validFilterIds(cfgById(cfgId))),
    (not(execPresent) or tailOrderForMode(tailMode).length() == 0) implies not(tailPresent),
  }

  action init: bool = {
    nondet cid = CFG_IDS.oneOf()
    val cfg = cfgById(cid)
    nondet tMode = validTailModes(cfg).oneOf()
    val mEntry = tailOrderForMode(tMode).length()
    nondet tAvail = Set(false, true).oneOf()
    nondet pk = PEER_KINDS.oneOf()
    nondet fid = validFilterIds(cfg).oneOf()
    nondet fPol = FILTER_POLICIES.oneOf()
    nondet cPol = FILTER_POLICIES.oneOf()
    nondet rev = Set(false, true).oneOf()
    all {
      cfgId' = cid,
      tailMode' = tMode,
      execPresent' = true,
      stdHits' = ZERO_STD_HITS,
      tailPresent' = (tAvail and mEntry > 0),
      tailHits' = ZERO_TAIL_HITS,
      peerKind' = pk,
      filterId' = fid,
      filterPolicy' = fPol,
      cachePolicy' = cPol,
      replOrderRev' = rev,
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
        filterId' = filterId,
        filterPolicy' = filterPolicy,
        cachePolicy' = cachePolicy,
        replOrderRev' = replOrderRev,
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
        filterId' = filterId,
        filterPolicy' = filterPolicy,
        cachePolicy' = cachePolicy,
        replOrderRev' = replOrderRev,
      }
    }
  }

  // Action 3: Hold the CFG and standard hit prefix FIXED, and vary the tail layout,
  // tail presence, and tail hit vector arbitrarily (directly exercises #28 AC3).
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
      filterId' = filterId,
      filterPolicy' = filterPolicy,
      cachePolicy' = cachePolicy,
      replOrderRev' = replOrderRev,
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
      filterId' = filterId,
      filterPolicy' = filterPolicy,
      cachePolicy' = cachePolicy,
      replOrderRev' = replOrderRev,
    }
  }

  // Action 5: Select a peer layout to check Probe ID meaning-based compatibility (#28 AC6).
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
      filterId' = filterId,
      filterPolicy' = filterPolicy,
      cachePolicy' = cachePolicy,
      replOrderRev' = replOrderRev,
    }
  }

  // Action 6: Vary filter scenario, filter policy (STANDARD vs TIA_SAFE), cache policy,
  // and replacement iteration order while holding CFG and execution observations fixed (#29).
  action varyFilterPolicyAndOrder: bool = {
    val cfg = currentCfg
    nondet newFid = validFilterIds(cfg).oneOf()
    nondet newFPol = FILTER_POLICIES.oneOf()
    nondet newCPol = FILTER_POLICIES.oneOf()
    nondet newRev = Set(false, true).oneOf()
    all {
      cfgId' = cfgId,
      tailMode' = tailMode,
      execPresent' = execPresent,
      stdHits' = stdHits,
      tailPresent' = tailPresent,
      tailHits' = tailHits,
      peerKind' = peerKind,
      filterId' = newFid,
      filterPolicy' = newFPol,
      cachePolicy' = newCPol,
      replOrderRev' = newRev,
    }
  }

  // Action 7: Switch to another CFG topology to explore all (N_std, M_entry) quadrants
  // and all filter/policy/order combinations.
  action switchClassTopology: bool = {
    nondet newCid = CFG_IDS.oneOf()
    val cfg = cfgById(newCid)
    nondet newMode = validTailModes(cfg).oneOf()
    val newMEntry = tailOrderForMode(newMode).length()
    nondet rawStdHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet newTailPresent = Set(false, true).oneOf()
    nondet rawTailHits = PROBE_ID_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet newPeer = PEER_KINDS.oneOf()
    nondet newFid = validFilterIds(cfg).oneOf()
    nondet newFPol = FILTER_POLICIES.oneOf()
    nondet newCPol = FILTER_POLICIES.oneOf()
    nondet newRev = Set(false, true).oneOf()
    all {
      cfgId' = newCid,
      tailMode' = newMode,
      execPresent' = true,
      stdHits' = maskStdHits(cfg.nStd, rawStdHits),
      tailPresent' = (newTailPresent and newMEntry > 0),
      tailHits' = maskTailHits(cfg.nStd, newMEntry, rawTailHits),
      peerKind' = newPeer,
      filterId' = newFid,
      filterPolicy' = newFPol,
      cachePolicy' = newCPol,
      replOrderRev' = newRev,
    }
  }

  action step: bool = any {
    recordStandardHit,
    recordTailHit,
    varyTailKeepingStandardFixed,
    resetExecutionObservation,
    selectPeerLayout,
    varyFilterPolicyAndOrder,
    switchClassTopology,
  }

  // =========================================================================
  // 8. Named Invariants (one named definition per requirement)
  // =========================================================================

  // #28 AC2: Active CFG is a valid single-predecessor Control flow forest and
  // unrolled backward propagation reaches an exact fixed point (both operational and static).
  val cfgForestWellFormed: bool = {
    val cfg = currentCfg
    val baseP = baselineProbeVectorOf(cfg, obs)
    val extP = extendedProbeVectorOf(extendedLayout, obs)
    val baseCov = propagateCoverage(cfg, baseP)
    val extCov = propagateCoverage(cfg, extP)
    val ps0 = propagateProbeSets(cfg)
    and {
      isValidSinglePredecessorForest(cfg),
      propagateStep(cfg, baseP, baseCov) == baseCov,
      propagateStep(cfg, extP, extCov) == extCov,
      propagateProbeStep(cfg, ps0) == ps0,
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

  // #28 AC3 (part 2) & #29 Coverage equivalence: For a fixed standard prefix and policy,
  // every modeled tail layout and tail hit vector gives identical per-element standard
  // coverage both unfiltered (stock #28) AND after filter composition (ignore, merge,
  // replaceBranches) under the active FilterPolicy.
  val standardCoverageNonInterference: bool = {
    val cfg = currentCfg
    val baseP = baselineProbeVectorOf(cfg, obs)
    val extP = extendedProbeVectorOf(extendedLayout, obs)
    val baseCov = propagateCoverage(cfg, baseP)
    val extCov = propagateCoverage(cfg, extP)
    val fs = currentFilterSpec
    val order = currentReplOrder
    and {
      baseCov == extCov,
      perElementStandardCoverageEqual(cfg, baseP, extP),
      (filterId > 0) implies {
        val baseFiltCov = applyReplacementsOperational(applyMergesOperational(cfg, fs, baseCov), fs, order)
        val extFiltCov = applyReplacementsOperational(applyMergesOperational(cfg, fs, extCov), fs, order)
        baseFiltCov == extFiltCov and perElementFilteredCoverageEqual(cfg, fs, baseFiltCov, extFiltCov)
      },
    }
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

  // #29 AC1, AC3: Active filter specification is well-formed, satisfies the sufficient
  // non-chaining restriction, and has valid forward and reverse replacement permutations.
  val filterSpecWellFormed: bool = {
    val cfg = currentCfg
    val sc = currentFilterScenario
    val fs = currentFilterSpec
    and {
      isValidFilterSpec(cfg, fs),
      isNonChainingFilter(fs),
      isValidReplacementOrder(fs.replaceTargets, sc.forwardOrder),
      isValidReplacementOrder(fs.replaceTargets, sc.reverseOrder),
    }
  }

  // #29 AC1, AC3: Merges apply before in-place replacements (propagating merged coverage
  // to all equivalence-class members), and every modeled non-chaining composition yields
  // identical filtered coverage across forward and reverse replacement iteration orders.
  val mergePrecedesReplacementAndOrderIndependent: bool = {
    val cfg = currentCfg
    val sc = currentFilterScenario
    val fs = currentFilterSpec
    val probes = extendedProbeVectorOf(extendedLayout, obs)
    val cov0 = propagateCoverage(cfg, probes)
    val cov1 = applyMergesOperational(cfg, fs, cov0)
    val covFwd = applyReplacementsOperational(cov1, fs, sc.forwardOrder)
    val covRev = applyReplacementsOperational(cov1, fs, sc.reverseOrder)
    and {
      // Every member of a merge equivalence class sees the representative's merged coverage after Phase 1.
      cfg.insns.forall(i => {
        val rep = fs.mergeRep.get(i)
        cov1.c0.get(i) == cov1.c0.get(rep) and cov1.c1.get(i) == cov1.c1.get(rep)
      }),
      // Order independence across all replacement permutations under non-chaining.
      covFwd == covRev,
      (fs.replaceTargets.size() > 1) implies perElementFilteredCoverageEqual(cfg, fs, covFwd, covRev),
    }
  }

  // #29 AC2: TIA equivalence — for all modeled non-chaining filter compositions under
  // matching policy and compatible standard prefix, cached static boolean-OR evaluation
  // matches operational MethodCoverageCalculator for binary instruction, method, class-line,
  // and method-line hits (under both replacement iteration orders).
  val cachedBinaryHitsMatchOperational: bool = {
    val cfg = currentCfg
    val fs = currentFilterSpec
    val probes = extendedProbeVectorOf(extendedLayout, obs)
    val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, probes)
    val ps2 = staticFilteredProbeSets(cfg, fs)
    val kept = keptInsns(cfg, fs)
    val insnP = INSN_UNIVERSE.mapBy(i => cachedInsnProbesForKept(cfg, fs, ps2, kept, i))
    val opHit = INSN_UNIVERSE.mapBy(i =>
      kept.contains(i) and (
        (effectiveHasBranch0(cfg, fs, i) and opCov.c0.get(i)) or
        (effectiveHasBranch1(cfg, fs, i) and opCov.c1.get(i))
      )
    )
    and {
      // Per-instruction binary hits agree for every kept instruction.
      kept.forall(i => evalProbeSet(probes, insnP.get(i)) == opHit.get(i)),
      // Binary method hits agree for every method.
      cfg.methods.forall(m => {
        val ms = kept.filter(i => cfg.insnMethod.get(i) == m)
        evalProbeSet(probes, unionInsnProbes(insnP, ms)) == ms.exists(i => opHit.get(i))
      }),
      // Binary class-level line hits agree for every source line.
      LINE_UNIVERSE.forall(ln => {
        val ls = kept.filter(i => cfg.insnLine.get(i) == ln)
        evalProbeSet(probes, unionInsnProbes(insnP, ls)) == ls.exists(i => opHit.get(i))
      }),
      // Binary method-level line hits agree for every (method, line) pair.
      cfg.methods.forall(m => {
        val ms = kept.filter(i => cfg.insnMethod.get(i) == m)
        LINE_UNIVERSE.forall(ln => {
          val mls = ms.filter(i => cfg.insnLine.get(i) == ln)
          evalProbeSet(probes, unionInsnProbes(insnP, mls)) == mls.exists(i => opHit.get(i))
        })
      }),
    }
  }

  // #29 AC4: Pre-filter Kotlin SMAP cross-class inline fragments are computed BEFORE
  // filtering, match the static boolean-OR cache, stay invariant across filter policies
  // and tail-probe variations, skip self-identity mappings, and stay strictly distinct
  // from filtered caller line results (which KotlinInlineFilter excludes).
  val kotlinInlineFragmentsPreFilterAndDistinct: bool = {
    val cfg = currentCfg
    val smaps = currentSmaps
    val baseP = baselineProbeVectorOf(cfg, obs)
    val extP = extendedProbeVectorOf(extendedLayout, obs)
    val fs = currentFilterSpec
    and {
      // Self-identity mapping on cfg.className line 10 never produces a cross-class fragment.
      smapMatchingInsns(cfg, smaps, { inputClassName: cfg.className, originalLine: 10 }) == Set(),
      // Every modeled cross-class SMAP target agrees between operational pre-filter SMAP,
      // static boolean-OR cache, and baseline standard-only probe vector (tail non-interference).
      (smaps.size() > 0) implies {
        val preExt = propagateCoverage(cfg, extP)
        val preBase = propagateCoverage(cfg, baseP)
        val ps0 = propagateProbeSets(cfg)
        SMAP_TARGET_UNIVERSE.forall(target => {
          val matched = smapMatchingInsns(cfg, smaps, target)
          val opExt = matched.exists(i => preExt.c0.get(i) or preExt.c1.get(i))
          val opBase = matched.exists(i => preBase.c0.get(i) or preBase.c1.get(i))
          val cachedExt = evalProbeSet(extP, matched.fold(Set(), (acc, i) =>
            acc.union(ps0.p0.get(i)).union(ps0.p1.get(i))
          ))
          opExt == opBase and cachedExt == opExt
        })
      },
      // When KotlinInlineFilter is active (filterId == 4), inlined caller lines (>= 20)
      // are excluded from filtered caller line coverage even while pre-filter SMAP hits remain observable.
      (filterId == 4) implies {
        val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, extP)
        and {
          not(operationalClassLineHit(cfg, fs, opCov, 20)),
          not(operationalClassLineHit(cfg, fs, opCov, 30)),
          not(operationalClassLineHit(cfg, fs, opCov, 40)),
        }
      },
    }
  }

  // #29 AC5: STANDARD and TIA_SAFE filter policies (ADR-0012) cannot be confused in a
  // cache lookup or equivalence comparison, and produce strictly distinct filtered results
  // whenever generated-only code is executed.
  val filterPoliciesCannotBeConfused: bool = {
    val cfg = currentCfg
    val sc = currentFilterScenario
    val l = extendedLayout
    val p = peerLayout
    val probes = extendedProbeVectorOf(l, obs)
    and {
      // Same layout with mismatched policies MUST be rejected.
      (cachePolicy != filterPolicy) implies not(cacheEntryCompatible(l, cachePolicy, l, filterPolicy)),
      // Same layout with matching policies is compatible.
      (cachePolicy == filterPolicy) implies cacheEntryCompatible(l, cachePolicy, l, filterPolicy),
      // Peer lookup requires BOTH matching policy AND standard-prefix Probe ID meaning compatibility.
      cacheEntryCompatible(l, cachePolicy, p, filterPolicy) ==
        (cachePolicy == filterPolicy and compatibleForStandardPrefix(l, p)),
      // Generated-code evidence retained under TIA_SAFE is excluded under STANDARD:
      // whenever a generated-only instruction executes, at least one method differs between policies.
      (sc.generatedOnlyIgnored.size() > 0) implies {
        val preCov = propagateCoverage(cfg, probes)
        val anyGenCovered = sc.generatedOnlyIgnored.exists(i => preCov.c0.get(i) or preCov.c1.get(i))
        anyGenCovered implies {
          val ps0 = propagateProbeSets(cfg)
          val stdFs = resolveFilterSpec(sc, PolicyStandard)
          val tiaFs = resolveFilterSpec(sc, PolicyTiaSafe)
          val stdPs2 = staticFilteredProbeSetsFrom(cfg, ps0, stdFs)
          val tiaPs2 = staticFilteredProbeSetsFrom(cfg, ps0, tiaFs)
          cfg.methods.exists(m =>
            evalProbeSet(probes, cachedMethodProbes(cfg, tiaFs, tiaPs2, m)) and
            not(evalProbeSet(probes, cachedMethodProbes(cfg, stdFs, stdPs2, m)))
          )
        }
      },
    }
  }

  // #29 / #5 US11 (ADR-0010): Tail Method-entry probe observations stay strictly decoupled
  // from standard cached probe sets and filter policies (never leak into standard cache
  // probe sets and remain observable even when STANDARD filters out a generated method).
  val tailEntryObservationsSeparateFromFilterCache: bool = {
    val cfg = currentCfg
    val l = extendedLayout
    (l.mEntry > 0) implies {
      val fs = currentFilterSpec
      val ps0 = propagateProbeSets(cfg)
      val ps2 = staticFilteredProbeSetsFrom(cfg, ps0, fs)
      val kept = keptInsns(cfg, fs)
      val insnP = INSN_UNIVERSE.mapBy(i => cachedInsnProbesForKept(cfg, fs, ps2, kept, i))
      val tids = tailProbeIds(l.nStd, l.mEntry)
      and {
        // No tail Probe ID ever enters any standard cached instruction, method, line, or SMAP probe set.
        kept.forall(i => insnP.get(i).intersect(tids) == Set()),
        (currentSmaps.size() > 0) implies SMAP_TARGET_UNIVERSE.forall(t =>
          cachedSmapProbesFrom(cfg, ps0, currentSmaps, t).intersect(tids) == Set()
        ),
      }
    }
  }

  // Combined safety invariant conjoining all #28 (7) and #29 (6) named invariants.
  val allInvariants: bool = and {
    cfgForestWellFormed,
    layoutPartitionWellFormed,
    standardMeaningsPreserved,
    standardCoverageNonInterference,
    methodEntryResolvesSeparately,
    missingTailIsUnavailableNotZeroHits,
    compatibilityDependsOnMeaningNotCount,
    filterSpecWellFormed,
    mergePrecedesReplacementAndOrderIndependent,
    cachedBinaryHitsMatchOperational,
    kotlinInlineFragmentsPreFilterAndDistinct,
    filterPoliciesCannotBeConfused,
    tailEntryObservationsSeparateFromFilterCache,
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

  // #29 Witnesses (9 reachability checks proving non-vacuity of filter/cache/SMAP/policy invariants).

  // Witness 11: Non-empty `ignore` excludes a covered instruction from filtered coverage.
  val witnessFilterIgnoreActive: bool = {
    val cfg = currentCfg
    val fs = currentFilterSpec
    val preCov = propagateCoverage(cfg, extendedProbeVector)
    fs.ignored.exists(i => preCov.c0.get(i) or preCov.c1.get(i))
  }

  // Witness 12: Non-representative merged instruction hit propagates to its representative.
  val witnessFilterMergePropagatesHit: bool = {
    val cfg = currentCfg
    val fs = currentFilterSpec
    val preCov = propagateCoverage(cfg, extendedProbeVector)
    cfg.insns.exists(i => {
      val rep = fs.mergeRep.get(i)
      i != rep and
      (preCov.c0.get(i) or preCov.c1.get(i)) and
      not(preCov.c0.get(rep) or preCov.c1.get(rep))
    })
  }

  // Witness 13: Merge runs before replaceBranches so a replacement reading a non-representative
  // merged instruction (i3 in filterId 3 on cfgId 3) becomes covered via its representative's hit (p1).
  val witnessMergeFeedsReplacement: bool = {
    val cfg = currentCfg
    val fs = currentFilterSpec
    val probes = extendedProbeVector
    val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, probes)
    and {
      cfgId == 3,
      filterId == 3,
      probes.get(1),
      not(probes.get(2)),
      operationalInsnHit(cfg, fs, opCov, 0),
    }
  }

  // Witness 14: Multi-target non-chaining replaceBranches (|replaceTargets| == 2) with reversed order.
  val witnessNonChainingMultiReplacement: bool = and {
    currentFilterSpec.replaceTargets.size() == 2,
    replOrderRev,
    isNonChainingFilter(currentFilterSpec),
  }

  // Witness 15 (AC4): Kotlin inline probe fires -> cross-class SMAP fragment HIT while
  // KotlinInlineFilter excludes the caller's filtered line (line 20 or line 30 == false).
  val witnessKotlinSmapHitWhileFilteredLineExcluded: bool = {
    val cfg = currentCfg
    val fs = currentFilterSpec
    val probes = extendedProbeVector
    val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, probes)
    and {
      filterId == 4,
      SMAP_TARGET_UNIVERSE.exists(t => operationalPreFilterSmapHit(cfg, currentSmaps, probes, t)),
      not(operationalClassLineHit(cfg, fs, opCov, 20)),
      not(operationalClassLineHit(cfg, fs, opCov, 30)),
    }
  }

  // Witness 16 (AC5): Generated method hit is retained under TIA_SAFE and excluded under STANDARD.
  val witnessPolicyTiaSafeRetainsStandardFilteredMethod: bool = {
    val cfg = currentCfg
    val sc = currentFilterScenario
    val probes = extendedProbeVector
    val preCov = propagateCoverage(cfg, probes)
    and {
      filterPolicy == PolicyTiaSafe,
      sc.generatedOnlyIgnored.size() > 0,
      sc.generatedOnlyIgnored.exists(i => preCov.c0.get(i) or preCov.c1.get(i)),
    }
  }

  // Witness 17 (AC5): Mismatched STANDARD vs TIA_SAFE policies rejected by cacheEntryCompatible.
  val witnessPolicyMismatchRejected: bool = and {
    cachePolicy != filterPolicy,
    not(cacheEntryCompatible(extendedLayout, cachePolicy, extendedLayout, filterPolicy)),
  }

  // Witness 18: Filtered standard coverage non-interference under non-trivial filter + tail hits.
  val witnessStandardCoverageFilteredNonInterference: bool = and {
    filterId > 0,
    extendedLayout.mEntry > 0,
    observeTailStatus(extendedLayout, obs) == TailHasHits,
    standardCoverageNonInterference,
  }

  // Witness 19: Non-trivial filter with covered method and line agreeing between cache and operational.
  val witnessCachedLineAndMethodHitMatch: bool = {
    val cfg = currentCfg
    val fs = currentFilterSpec
    val probes = extendedProbeVector
    val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, probes)
    and {
      filterId > 0,
      cfg.methods.exists(m => operationalMethodHit(cfg, fs, opCov, m)),
      LINE_UNIVERSE.exists(ln => operationalClassLineHit(cfg, fs, opCov, ln)),
      cachedBinaryHitsMatchOperational,
    }
  }

  // =========================================================================
  // 10. Deterministic Scenario Tests (`quint test specs/probe_algebra.qnt`)
  // =========================================================================

  pure def mkStdHits(active: Set[ProbeId]): ProbeId -> bool =
    STD_PROBE_UNIVERSE.mapBy(pid => active.contains(pid))

  pure def mkTailHits(active: Set[ProbeId]): ProbeId -> bool =
    PROBE_ID_UNIVERSE.mapBy(pid => active.contains(pid))

  // Helper action to set an exact state for deterministic #28 scenario tests (filterId = 0).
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
    filterId' = 0,
    filterPolicy' = PolicyStandard,
    cachePolicy' = PolicyStandard,
    replOrderRev' = false,
  }

  // Helper action to set an exact filtered state for deterministic #29 scenario tests.
  action setFilteredScenario(
    cid: int,
    tMode: int,
    newObs: ExecutionObservation,
    pk: PeerKind,
    fid: int,
    fPol: FilterPolicy,
    cPol: FilterPolicy,
    rev: bool
  ): bool = all {
    cfgId' = cid,
    tailMode' = tMode,
    execPresent' = newObs.execPresent,
    stdHits' = newObs.stdHits,
    tailPresent' = newObs.tailPresent,
    tailHits' = newObs.tailHits,
    peerKind' = pk,
    filterId' = fid,
    filterPolicy' = fPol,
    cachePolicy' = cPol,
    replOrderRev' = rev,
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

  // Scenario 12 (#29 AC1, AC2, AC3): Merge runs BEFORE in-place replaceBranches,
  // non-representative merged instruction i3 feeds replacement on i0, BOTH forward [0, 1]
  // and reverse [1, 0] orders agree identically, and static OR cache matches operational
  // binary method and line hits.
  run mergeBeforeReplaceNonChainingBothOrdersTest =
    setFilteredScenario(3, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(1)),
      tailPresent: true,
      tailHits: mkTailHits(Set(5)),
    }, PeerStandardOnly, 3, PolicyStandard, PolicyStandard, false)
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opFwd = operationalFilteredCoveredState(cfg, fs, List(0, 1), extendedProbeVector)
      val opRev = operationalFilteredCoveredState(cfg, fs, List(1, 0), extendedProbeVector)
      val ps2 = staticFilteredProbeSets(cfg, fs)
      and {
        typeOK,
        allInvariants,
        witnessMergeFeedsReplacement,
        opFwd == opRev,
        // Probe 1 hits i2 -> merges into i3 -> feeds i0 (line 10) AND covers i2 (line 20).
        // Meanwhile i1 (line 10) dropped branch 0 so i1 is missed, yet line 10 is covered via i0!
        operationalInsnHit(cfg, fs, opFwd, 0),
        not(operationalInsnHit(cfg, fs, opFwd, 1)),
        operationalInsnHit(cfg, fs, opFwd, 2),
        operationalClassLineHit(cfg, fs, opFwd, 10),
        operationalClassLineHit(cfg, fs, opFwd, 20),
        not(operationalClassLineHit(cfg, fs, opFwd, 30)),
        operationalMethodHit(cfg, fs, opFwd, 0),
        not(operationalMethodHit(cfg, fs, opFwd, 1)),
        // Static OR cache exact match:
        cachedClassLineProbes(cfg, fs, ps2, 10) == Set(0, 1, 2),
        cachedClassLineProbes(cfg, fs, ps2, 20) == Set(1, 2),
        cachedClassLineProbes(cfg, fs, ps2, 30) == Set(),
        cachedMethodProbes(cfg, fs, ps2, 0) == Set(0, 1, 2),
        cachedMethodProbes(cfg, fs, ps2, 1) == Set(),
        // Tail probe 5 resolves m1 entry separately without affecting standard cache!
        observeMethodEntry(extendedLayout, obs, 1) == EntryHit,
      }
    })
    .then(setFilteredScenario(3, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(2)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerStandardOnly, 3, PolicyTiaSafe, PolicyTiaSafe, true))
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opRev = operationalFilteredCoveredState(cfg, fs, List(1, 0), extendedProbeVector)
      and {
        typeOK,
        allInvariants,
        witnessNonChainingMultiReplacement,
        // Probe 2 hits non-representative i3 -> merges into i2 (line 20) AND feeds i0 (line 10);
        // i3 itself (line 30) is ignored as non-representative!
        operationalClassLineHit(cfg, fs, opRev, 10),
        operationalClassLineHit(cfg, fs, opRev, 20),
        not(operationalClassLineHit(cfg, fs, opRev, 30)),
        operationalMethodHit(cfg, fs, opRev, 0),
      }
    })

  // Scenario 13 (#29 AC1, AC2, AC5): Shared source line across two methods with ignore + policy switch.
  // On cfgId 4, line 20 has i1 (m0, structurally ignored) and i2 (m1, generated-only ignored).
  run ignoreAndSharedLineCrossMethodFilterTest =
    setFilteredScenario(4, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(1, 2)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerExactCopy, 1, PolicyStandard, PolicyStandard, false)
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, extendedProbeVector)
      and {
        typeOK,
        allInvariants,
        witnessFilterIgnoreActive,
        // Under STANDARD: i1 ignored structurally, i2 ignored as generated -> line 20 is missed,
        // while i0 (line 10, backward-inferred from i1 -> probe 1) is still covered!
        operationalClassLineHit(cfg, fs, opCov, 10),
        not(operationalClassLineHit(cfg, fs, opCov, 20)),
        operationalMethodHit(cfg, fs, opCov, 0),
        not(operationalMethodHit(cfg, fs, opCov, 1)),
      }
    })
    .then(setFilteredScenario(4, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(1, 2)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerExactCopy, 1, PolicyTiaSafe, PolicyTiaSafe, false))
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, extendedProbeVector)
      and {
        typeOK,
        allInvariants,
        witnessPolicyTiaSafeRetainsStandardFilteredMethod,
        // Under TIA_SAFE: i1 stays structurally ignored, while m1 (i2) is retained ->
        // class line 20 AND m1 line 20 AND m1 method hit are covered, while m0 line 20 stays false!
        operationalClassLineHit(cfg, fs, opCov, 20),
        not(operationalMethodLineHit(cfg, fs, opCov, 0, 20)),
        operationalMethodLineHit(cfg, fs, opCov, 1, 20),
        operationalMethodHit(cfg, fs, opCov, 1),
      }
    })

  // Scenario 14 (#29 AC2, AC3): KotlinSafeCallOperatorFilter-style multi-target non-chaining
  // replacements reading a shared non-replaced nullTarget (i3).
  run kotlinSafeCallSharedNullTargetNonChainingTest =
    setFilteredScenario(3, 1, {
      execPresent: true,
      stdHits: mkStdHits(Set(2)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerStandardOnly, 5, PolicyStandard, PolicyStandard, true)
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opFwd = operationalFilteredCoveredState(cfg, fs, List(0, 1), extendedProbeVector)
      val opRev = operationalFilteredCoveredState(cfg, fs, List(1, 0), extendedProbeVector)
      val ps2 = staticFilteredProbeSets(cfg, fs)
      and {
        typeOK,
        allInvariants,
        witnessNonChainingMultiReplacement,
        opFwd == opRev,
        operationalInsnHit(cfg, fs, opFwd, 0),
        operationalInsnHit(cfg, fs, opFwd, 1),
        evalProbeSet(extendedProbeVector, cachedClassLineProbes(cfg, fs, ps2, 10)),
      }
    })

  // Scenario 15 (#29 AC4): Kotlin inline fragments computed BEFORE filtering stay distinct
  // from filtered line results (KotlinInlineFilter excludes lines >= 20, yet pre-filter SMAP
  // captures cross-class inline hits and skips self-identity mappings).
  run kotlinInlineSmapPreFilterDistinctFromFilteredLinesTest =
    setFilteredScenario(3, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(2)),
      tailPresent: true,
      tailHits: mkTailHits(Set(4)),
    }, PeerStandardOnly, 4, PolicyStandard, PolicyStandard, false)
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, extendedProbeVector)
      val smap200: SmapTarget = { inputClassName: KOTLIN_INLINE_CALLEE, originalLine: 200 }
      val smap100: SmapTarget = { inputClassName: KOTLIN_INLINE_CALLEE, originalLine: 100 }
      val selfTarget: SmapTarget = { inputClassName: cfg.className, originalLine: 10 }
      and {
        typeOK,
        allInvariants,
        witnessKotlinSmapHitWhileFilteredLineExcluded,
        // Probe 2 hits inlined i3 (output line 30 -> KotlinInlineCallee line 200):
        // SMAP fragment is HIT (both operational and cached), while filtered caller line 30
        // and filtered m0 are MISSED because KotlinInlineFilter ignored lines >= 20!
        operationalPreFilterSmapHit(cfg, currentSmaps, extendedProbeVector, smap200),
        evalProbeSet(extendedProbeVector, cachedSmapProbes(cfg, currentSmaps, smap200)),
        not(operationalPreFilterSmapHit(cfg, currentSmaps, extendedProbeVector, smap100)),
        not(operationalPreFilterSmapHit(cfg, currentSmaps, extendedProbeVector, selfTarget)),
        not(operationalClassLineHit(cfg, fs, opCov, 30)),
        not(operationalMethodHit(cfg, fs, opCov, 0)),
      }
    })

  // Scenario 16 (#29 AC5): STANDARD and TIA_SAFE policies cannot be confused in a comparison.
  run standardVsTiaSafePolicyDistinctionTest =
    setFilteredScenario(3, 3, {
      execPresent: true,
      stdHits: mkStdHits(Set(3)),
      tailPresent: true,
      tailHits: ZERO_TAIL_HITS,
    }, PeerExactCopy, 1, PolicyTiaSafe, PolicyStandard, false)
    .expect({
      val cfg = currentCfg
      val stdFs = resolveFilterSpec(currentFilterScenario, PolicyStandard)
      val tiaFs = resolveFilterSpec(currentFilterScenario, PolicyTiaSafe)
      val stdPs2 = staticFilteredProbeSets(cfg, stdFs)
      val tiaPs2 = staticFilteredProbeSets(cfg, tiaFs)
      and {
        typeOK,
        allInvariants,
        witnessPolicyMismatchRejected,
        witnessPolicyTiaSafeRetainsStandardFilteredMethod,
        not(cacheEntryCompatible(extendedLayout, PolicyStandard, extendedLayout, PolicyTiaSafe)),
        not(cacheEntryCompatible(extendedLayout, PolicyTiaSafe, extendedLayout, PolicyStandard)),
        cacheEntryCompatible(extendedLayout, PolicyTiaSafe, extendedLayout, PolicyTiaSafe),
        // Generated method m1 (probe 3) is hit under TIA_SAFE and excluded under STANDARD.
        evalProbeSet(extendedProbeVector, cachedMethodProbes(cfg, tiaFs, tiaPs2, 1)),
        not(evalProbeSet(extendedProbeVector, cachedMethodProbes(cfg, stdFs, stdPs2, 1))),
      }
    })

  // Scenario 17 (#29 AC3, AC6): Exercises the upstream StringSwitchFilter + ExhaustiveSwitchFilter /
  // KotlinWhenFilter replacement chain (ASTORE i0 -> switch i1) across both iteration orders,
  // showing order sensitivity on binary method & line hits and disagreement with static OR cache.
  run chainingUpstreamStringSwitchExhaustiveOrderBreaksEquivalenceTest =
    setFilteredScenario(3, 0, {
      execPresent: true,
      stdHits: mkStdHits(Set(0)),
      tailPresent: false,
      tailHits: ZERO_TAIL_HITS,
    }, PeerExactCopy, 0, PolicyStandard, PolicyStandard, false)
    .expect({
      val cfg = currentCfg
      val chainFs = chainUpstreamStringSwitchExhaustive
      val probes = extendedProbeVector
      val covOrder01 = operationalFilteredCoveredState(cfg, chainFs, List(0, 1), probes)
      val covOrder10 = operationalFilteredCoveredState(cfg, chainFs, List(1, 0), probes)
      val ps2 = staticFilteredProbeSets(cfg, chainFs)
      and {
        // Structural well-formedness holds, while the sufficient non-chaining restriction is violated!
        isValidFilterSpec(cfg, chainFs),
        not(isNonChainingFilter(chainFs)),
        // Under p0=true, p1=false, p2=false:
        //   Order [0, 1] (ASTORE before switch) reads old (i1, 0) = false -> line 10 & m0 MISSED!
        not(operationalClassLineHit(cfg, chainFs, covOrder01, 10)),
        not(operationalMethodHit(cfg, chainFs, covOrder01, 0)),
        //   Order [1, 0] (switch before ASTORE) shifts old (i1, 1) = true into new (i1, 0) ->
        //   ASTORE reads new (i1, 0) = true -> line 10 & m0 COVERED!
        operationalClassLineHit(cfg, chainFs, covOrder10, 10),
        operationalMethodHit(cfg, chainFs, covOrder10, 0),
        // Static boolean-OR cache disagrees with order [1, 0]!
        not(evalProbeSet(probes, cachedClassLineProbes(cfg, chainFs, ps2, 10))),
        not(evalProbeSet(probes, cachedMethodProbes(cfg, chainFs, ps2, 0))),
      }
    })

  // Scenario 18 (#29 AC3, AC6): Exercises (a) mutual replacement cycle (order-sensitive,
  // breaks static OR) and (b) upstream StringSwitchFilter + KotlinWhenStringFilter single-case
  // overlap (violates strict non-chaining yet order-independent by OR idempotence, showing
  // non-chaining is a sufficient restriction rather than strictly necessary).
  run chainingMutualCycleAndIdempotentOverlapTest =
    setFilteredScenario(3, 0, {
      execPresent: true,
      stdHits: mkStdHits(Set(1)),
      tailPresent: false,
      tailHits: ZERO_TAIL_HITS,
    }, PeerExactCopy, 0, PolicyStandard, PolicyStandard, false)
    .expect({
      val cfg = currentCfg
      val probes = extendedProbeVector
      val cyc = chainMutualCycle
      val cyc01 = operationalFilteredCoveredState(cfg, cyc, List(0, 1), probes)
      val cyc10 = operationalFilteredCoveredState(cfg, cyc, List(1, 0), probes)
      val cycPs2 = staticFilteredProbeSets(cfg, cyc)
      val idem = chainUpstreamIdempotentOverlap
      val idem01 = operationalFilteredCoveredState(cfg, idem, List(0, 1), probes)
      val idem10 = operationalFilteredCoveredState(cfg, idem, List(1, 0), probes)
      val idemPs2 = staticFilteredProbeSets(cfg, idem)
      and {
        // Mutual cycle: violates non-chaining; under p1=true, p0=false:
        //   old(i0, 0) = true, old(i1, 1) = false.
        //   Order [0, 1]: i0 becomes false, then i1 reads NEW i0 = false -> m0 MISSED!
        //   Order [1, 0]: i1 reads OLD i0 = true -> i1 becomes true -> m0 COVERED!
        //   Static OR evaluates both against pre-replacement -> i1 = true -> disagrees with [0, 1]!
        isValidFilterSpec(cfg, cyc),
        not(isNonChainingFilter(cyc)),
        not(operationalMethodHit(cfg, cyc, cyc01, 0)),
        operationalMethodHit(cfg, cyc, cyc10, 0),
        evalProbeSet(probes, cachedMethodProbes(cfg, cyc, cycPs2, 0)),
        // Idempotent upstream overlap (StringSwitchFilter + KotlinWhenStringFilter):
        //   violates strict non-chaining, yet both orders agree and match static OR!
        isValidFilterSpec(cfg, idem),
        not(isNonChainingFilter(idem)),
        idem01 == idem10,
        operationalMethodHit(cfg, idem, idem01, 0) ==
          evalProbeSet(probes, cachedMethodProbes(cfg, idem, idemPs2, 0)),
      }
    })

  // Scenario 19 (ADR-0010): Filtered standard coverage non-interference + separate tail
  // Method-entry resolution under active filters and both policies.
  run tailEntryNonInterferenceUnderFiltersTest =
    setFilteredScenario(3, 3, {
      execPresent: true,
      stdHits: ZERO_STD_HITS,
      tailPresent: true,
      tailHits: mkTailHits(Set(4, 5)),
    }, PeerStandardOnly, 3, PolicyStandard, PolicyStandard, true)
    .expect({
      val cfg = currentCfg
      val fs = currentFilterSpec
      val opCov = operationalFilteredCoveredState(cfg, fs, currentReplOrder, extendedProbeVector)
      and {
        typeOK,
        allInvariants,
        witnessStandardCoverageFilteredNonInterference,
        not(operationalMethodHit(cfg, fs, opCov, 0)),
        not(operationalMethodHit(cfg, fs, opCov, 1)),
        observeMethodEntry(extendedLayout, obs, 0) == EntryHit,
        observeMethodEntry(extendedLayout, obs, 1) == EntryHit,
      }
    })

  // Scenario 20: Randomized safety invariant check executed by `quint test` in CI
  // (`formal-specs` invokes `quint run` without `--invariant`, so this ensures CI
  // checks `typeOK` and all 13 safety invariants across 10,000 randomized traces).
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

// ===========================================================================
// Rejected Design 5 (#29 AC3, AC6): Chaining replaceBranches breaks order independence
// ===========================================================================
// Models the upstream StringSwitchFilter (ASTORE i0) + ExhaustiveSwitchFilter /
// KotlinWhenFilter (switch i1) chain. HashMap iteration order [0, 1] vs [1, 0] produces
// different binary line and method hits.
module probe_algebra_rejected_chaining_order {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    rejStdHits' = maskStdHits(4, sHits)
  }

  // Expected to FAIL: under p0=true, p1=false, p2=false, order [0, 1] gives m0/line 10 false
  // whereas order [1, 0] gives m0/line 10 true.
  val rejectedChainingOrderIndependence: bool = {
    val cfg = cfgBranchingForest
    val fs = chainUpstreamStringSwitchExhaustive
    val probes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 4 and rejStdHits.get(pid))
    val cov01 = operationalFilteredCoveredState(cfg, fs, List(0, 1), probes)
    val cov10 = operationalFilteredCoveredState(cfg, fs, List(1, 0), probes)
    and {
      operationalMethodHit(cfg, fs, cov01, 0) == operationalMethodHit(cfg, fs, cov10, 0),
      operationalClassLineHit(cfg, fs, cov01, 10) == operationalClassLineHit(cfg, fs, cov10, 10),
    }
  }
}

// ===========================================================================
// Rejected Design 6 (#29 AC3, AC6): Chaining replaceBranches breaks static OR cache equivalence
// ===========================================================================
// Even with a simultaneous static boolean-OR cache, a chaining replacement composition
// disagrees with operational MethodCoverageCalculator under HashMap iteration order [1, 0].
module probe_algebra_rejected_chaining_static_or {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool
  var rejOrderRev: bool

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
    rejOrderRev' = false,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    nondet rev = Set(false, true).oneOf()
    all {
      rejStdHits' = maskStdHits(4, sHits),
      rejOrderRev' = rev,
    }
  }

  // Expected to FAIL: when rejOrderRev == true (order [1, 0]) and p0=true, p1=false, p2=false,
  // operational analysis reports m0 & line 10 hit while static OR cache reports false.
  val rejectedChainingStaticOrMatchesAllOrders: bool = {
    val cfg = cfgBranchingForest
    val fs = chainUpstreamStringSwitchExhaustive
    val order = if (rejOrderRev) List(1, 0) else List(0, 1)
    val probes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 4 and rejStdHits.get(pid))
    val opCov = operationalFilteredCoveredState(cfg, fs, order, probes)
    val ps2 = staticFilteredProbeSets(cfg, fs)
    and {
      evalProbeSet(probes, cachedMethodProbes(cfg, fs, ps2, 0)) ==
        operationalMethodHit(cfg, fs, opCov, 0),
      evalProbeSet(probes, cachedClassLineProbes(cfg, fs, ps2, 10)) ==
        operationalClassLineHit(cfg, fs, opCov, 10),
    }
  }
}

// ===========================================================================
// Rejected Design 7 (#29 AC1): Applying replaceBranches BEFORE merge (wrong phase order)
// ===========================================================================
// Stock MethodCoverageCalculator applies merges before in-place replacements and copies
// merged instructions back to non-representatives. Reversing the phases misses merged hits
// when a replacement reads a merged instruction.
module probe_algebra_rejected_replace_before_merge {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    rejStdHits' = maskStdHits(4, sHits)
  }

  // Expected to FAIL: on filterId 3 (cfgBranchingForest), when p1=true and p0=p2=false,
  // stock (merge -> replace) covers i0 (line 10) via merged i3, whereas wrong (replace -> merge)
  // leaves i0 and line 10 missed!
  val rejectedReplaceBeforeMergeMatchesStock: bool = {
    val cfg = cfgBranchingForest
    val sc = filterScenarioById(cfg, 3)
    val fs = resolveFilterSpec(sc, PolicyStandard)
    val probes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 4 and rejStdHits.get(pid))
    val cov0 = propagateCoverage(cfg, probes)
    val stockCov = applyReplacementsOperational(applyMergesOperational(cfg, fs, cov0), fs, sc.forwardOrder)
    val wrongCov = applyMergesOperational(cfg, fs, applyReplacementsOperational(cov0, fs, sc.forwardOrder))
    operationalClassLineHit(cfg, fs, wrongCov, 10) == operationalClassLineHit(cfg, fs, stockCov, 10)
  }
}

// ===========================================================================
// Rejected Design 8 (#29 AC4): Computing Kotlin SMAP fragments AFTER filtering
// ===========================================================================
// Computing SMAP fragments after KotlinInlineFilter instead of before filtering wipes out
// cross-class inline evidence because KotlinInlineFilter ignores generated inline lines.
module probe_algebra_rejected_postfilter_smap {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    rejStdHits' = maskStdHits(4, sHits)
  }

  // Expected to FAIL: when p2=true (inlined line 30), stock pre-filter SMAP records a hit on
  // KotlinInlineCallee line 200, whereas faulty post-filter SMAP drops it because line 30 is ignored.
  val rejectedPostFilterSmapMatchesPreFilter: bool = {
    val cfg = cfgBranchingForest
    val sc = filterScenarioById(cfg, 4)
    val fs = resolveFilterSpec(sc, PolicyStandard)
    val smaps = smapMappingsFor(cfg, 4)
    val target: SmapTarget = { inputClassName: KOTLIN_INLINE_CALLEE, originalLine: 200 }
    val probes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 4 and rejStdHits.get(pid))
    val stockHit = operationalPreFilterSmapHit(cfg, smaps, probes, target)
    val postCov = operationalFilteredCoveredState(cfg, fs, sc.forwardOrder, probes)
    val kept = keptInsns(cfg, fs)
    val faultyPostFilterHit =
      smapMatchingInsns(cfg, smaps, target).intersect(kept).exists(i =>
        filteredInsnCoverageOf(cfg, fs, postCov, i).insnCounter.covered > 0
      )
    faultyPostFilterHit == stockHit
  }
}

// ===========================================================================
// Rejected Design 9 (#29 AC5): Confusing STANDARD and TIA_SAFE policies in cache lookup
// ===========================================================================
// Reusing a PolicyStandard cache entry for a PolicyTiaSafe query (or ignoring filterPolicy
// in the cache key) silently drops generated-code runtime evidence (ADR-0012).
module probe_algebra_rejected_policy_confusion {
  import probe_algebra_model.*

  var rejStdHits: ProbeId -> bool

  action init: bool = all {
    rejStdHits' = ZERO_STD_HITS,
  }

  action step: bool = {
    nondet sHits = STD_PROBE_UNIVERSE.setOfMaps(Set(false, true)).oneOf()
    rejStdHits' = maskStdHits(4, sHits)
  }

  // Expected to FAIL: when generated method m1 executes (p3=true), PolicyTiaSafe operational
  // analysis reports m1 hit while a mismatched PolicyStandard cache falsely reports false.
  val rejectedPolicyIgnoredCacheEquivalence: bool = {
    val cfg = cfgBranchingForest
    val sc = filterScenarioById(cfg, 1)
    val stdFs = resolveFilterSpec(sc, PolicyStandard)
    val tiaFs = resolveFilterSpec(sc, PolicyTiaSafe)
    val probes = PROBE_ID_UNIVERSE.mapBy(pid => pid < 4 and rejStdHits.get(pid))
    val tiaOpCov = operationalFilteredCoveredState(cfg, tiaFs, sc.forwardOrder, probes)
    val stdPs2 = staticFilteredProbeSets(cfg, stdFs)
    evalProbeSet(probes, cachedMethodProbes(cfg, stdFs, stdPs2, 1)) ==
      operationalMethodHit(cfg, tiaFs, tiaOpCov, 1)
  }
}
