/*******************************************************************************
 * Copyright (c) 2009, 2026 Mountainminds GmbH & Co. KG and Contributors
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Erich Oliphant - initial API and implementation
 *
 *******************************************************************************/
package org.jacoco.tia.benchmark.forked;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jacoco.tia.benchmark.forked.app.SharedContextBootstrap;
import org.jacoco.tia.benchmark.forked.app.WorkloadModule;
import org.junit.jupiter.api.Test;

/**
 * Representative JUnit 5 test suites ({@code 16} test classes x {@code 15}
 * {@code @Test} methods = {@code 240} tests) partitioned deterministically
 * across {@code 1, 2, 4, 8} forked JVMs.
 *
 * <p>
 * Class names intentionally omit the {@code *Test} suffix so Maven Surefire
 * does not execute the benchmark workload directly during {@code mvn verify};
 * instead, {@link ForkedJvmWorker} discovers and runs the assigned partition
 * through the JUnit 5 Platform {@code Launcher}.
 * </p>
 */
public final class ForkedBenchmarkSuites {

	public static final int SUITE_CLASS_COUNT = 16;

	public static final int TESTS_PER_SUITE_CLASS = 15;

	public static final int TOTAL_TEST_COUNT = SUITE_CLASS_COUNT
			* TESTS_PER_SUITE_CLASS;

	private static volatile int workUnitsPerTest = 10;

	private static volatile int modulesPerTest = 12;

	private static final Class<?>[] ALL_SUITE_CLASSES = new Class<?>[] {
			Suite01.class, Suite02.class, Suite03.class, Suite04.class,
			Suite05.class, Suite06.class, Suite07.class, Suite08.class,
			Suite09.class, Suite10.class, Suite11.class, Suite12.class,
			Suite13.class, Suite14.class, Suite15.class, Suite16.class };

	private ForkedBenchmarkSuites() {
	}

	/**
	 * Configures deterministic per-test work intensity inside a forked worker
	 * JVM before launching the JUnit 5 test plan.
	 *
	 * @param workUnits
	 *            deterministic inner work units per test
	 * @param modulesTouched
	 *            number of loaded {@link WorkloadModule} instances touched per
	 *            non-zero-hit test
	 */
	public static void configure(final int workUnits,
			final int modulesTouched) {
		if (workUnits <= 0) {
			throw new IllegalArgumentException(
					"workUnits must be positive: " + workUnits);
		}
		if (modulesTouched <= 0) {
			throw new IllegalArgumentException(
					"modulesTouched must be positive: " + modulesTouched);
		}
		workUnitsPerTest = workUnits;
		modulesPerTest = modulesTouched;
	}

	/**
	 * Returns all 16 JUnit 5 suite classes in deterministic order.
	 *
	 * @return defensive copy of all suite classes
	 */
	public static Class<?>[] allSuiteClasses() {
		return ALL_SUITE_CLASSES.clone();
	}

	/**
	 * Returns the suite class at {@code index} in {@code [0, 15]}.
	 *
	 * @param index
	 *            zero-based suite class index
	 * @return suite class
	 */
	public static Class<?> suiteClass(final int index) {
		return ALL_SUITE_CLASSES[index];
	}

	/**
	 * Shared base class implementing 15 distinct JUnit 5 {@code @Test} methods
	 * per suite class, touching domain services plus a deterministic slice of
	 * loaded {@link WorkloadModule} classes (plus one pure-Java zero-hit test
	 * per suite class for ADR-0008 completeness coverage).
	 */
	abstract static class AbstractSuite {

		private final int suiteIndex;

		AbstractSuite(final int suiteIndex) {
			this.suiteIndex = suiteIndex;
		}

		@Test
		void pricingStandardTier() {
			runDomainAndModules(0, true, false, false, false, false, false);
		}

		@Test
		void pricingExpressDiscount() {
			runDomainAndModules(1, true, false, true, false, false, false);
		}

		@Test
		void inventoryReservationFlow() {
			runDomainAndModules(2, false, true, false, false, false, false);
		}

		@Test
		void inventoryRestockAndAudit() {
			runDomainAndModules(3, false, true, false, true, false, false);
		}

		@Test
		void routingPrimaryShardSelection() {
			runDomainAndModules(4, false, false, true, false, false, false);
		}

		@Test
		void routingFallbackAndHealthScore() {
			runDomainAndModules(5, false, false, true, true, false, false);
		}

		@Test
		void validationTokenAndChecksum() {
			runDomainAndModules(6, false, false, false, true, false, false);
		}

		@Test
		void schemaIndexedJoinEstimate() {
			runDomainAndModules(7, false, false, false, false, true, false);
		}

		@Test
		void schemaFullScanJoinEstimate() {
			runDomainAndModules(8, true, false, false, false, true, false);
		}

		@Test
		void analyticsWindowAggregation() {
			runDomainAndModules(9, false, false, false, false, false, true);
		}

		@Test
		void orderCheckoutEndToEnd() {
			runDomainAndModules(10, true, true, true, true, false, false);
		}

		@Test
		void reportingPipelineEndToEnd() {
			runDomainAndModules(11, false, true, false, true, true, true);
		}

		@Test
		void highPriorityRoutingAndPricing() {
			runDomainAndModules(12, true, false, true, false, true, true);
		}

		@Test
		void fullStackReconciliation() {
			runDomainAndModules(13, true, true, true, true, true, true);
		}

		@Test
		void zeroInstrumentedHitPureComputation() {
			// Executes pure JDK math without touching any instrumented
			// org.jacoco.tia.benchmark.forked.app.* class (ADR-0008 zero-hit
			// COMPLETE evidence).
			final int rounds = Math.max(100, workUnitsPerTest * 400);
			int acc = 0x12345 ^ (suiteIndex * 97);
			for (int i = 0; i < rounds; i++) {
				acc = Integer.rotateLeft(acc, 3) ^ (i * 19 + suiteIndex);
			}
			assertTrue(acc != 0 || rounds > 0);
		}

		private void runDomainAndModules(final int caseIndex,
				final boolean usePricer, final boolean useLedger,
				final boolean useRouter, final boolean useValidator,
				final boolean useSchema, final boolean useAnalytics) {
			final SharedContextBootstrap.ContextState ctx = SharedContextBootstrap
					.current();
			final int units = workUnitsPerTest;
			final int baseSeed = suiteIndex * 1009 + caseIndex * 131 + 7;
			long checksum = 0L;

			final int domainLoops = Math.max(1, units * 8);
			for (int i = 0; i < domainLoops; i++) {
				final int iterSeed = baseSeed + i;
				if (usePricer) {
					checksum += ctx.pricer.priceOrder(1 + (iterSeed % 40),
							350L + (iterSeed % 200), iterSeed & 3,
							(iterSeed & 1) == 0);
				}
				if (useLedger) {
					final int reserved = ctx.ledger.reserve(iterSeed,
							1 + (iterSeed % 5));
					checksum += ctx.ledger.restock(iterSeed, reserved);
					if ((i & 7) == 0) {
						checksum += ctx.ledger.auditChecksum(4);
					}
				}
				if (useRouter) {
					final int shard = ctx.router.selectShard(iterSeed,
							iterSeed % 10, 16);
					checksum += ctx.router.scoreRoute(20 + (shard * 5),
							(iterSeed % 6) * 80, (iterSeed & 15) != 0);
				}
				if (useValidator) {
					final boolean valid = ctx.validator
							.validateToken("ord_" + (iterSeed & 0xFF), 4);
					checksum += valid ? 1L : 0L;
					checksum += ctx.validator.rollingChecksum(iterSeed, 16);
				}
				if (useSchema) {
					checksum += ctx.schemaRegistry.estimateJoinCost(
							"tbl_" + (iterSeed & 31),
							"tbl_" + ((iterSeed + 7) & 31),
							(iterSeed & 1) == 0);
				}
				if (useAnalytics) {
					checksum += ctx.analytics.summarizeWindow(iterSeed, 20);
				}
			}

			// Exercise a deterministic overlapping slice of loaded
			// WorkloadModule classes so every test produces distinct hit-class
			// footprints while ProbeMappingCache reuses cached mappings across
			// tests in the same forked JVM.
			final WorkloadModule[] modules = ctx.modules;
			if (modules.length > 0) {
				final int count = Math.min(modules.length, modulesPerTest);
				// Deterministic stride creates realistic overlap across tests
				// within each fork while keeping each test's module set
				// distinct.
				final int start = ((suiteIndex * 11) + (caseIndex * 5))
						% modules.length;
				final int moduleIters = Math.max(4, units * 40);
				for (int m = 0; m < count; m++) {
					final int idx = (start + m * 3) % modules.length;
					checksum ^= modules[idx].execute(baseSeed + m, moduleIters);
				}
			}

			assertTrue(checksum != Long.MIN_VALUE);
		}

	}

	public static class Suite01 extends AbstractSuite {
		public Suite01() {
			super(0);
		}
	}

	public static class Suite02 extends AbstractSuite {
		public Suite02() {
			super(1);
		}
	}

	public static class Suite03 extends AbstractSuite {
		public Suite03() {
			super(2);
		}
	}

	public static class Suite04 extends AbstractSuite {
		public Suite04() {
			super(3);
		}
	}

	public static class Suite05 extends AbstractSuite {
		public Suite05() {
			super(4);
		}
	}

	public static class Suite06 extends AbstractSuite {
		public Suite06() {
			super(5);
		}
	}

	public static class Suite07 extends AbstractSuite {
		public Suite07() {
			super(6);
		}
	}

	public static class Suite08 extends AbstractSuite {
		public Suite08() {
			super(7);
		}
	}

	public static class Suite09 extends AbstractSuite {
		public Suite09() {
			super(8);
		}
	}

	public static class Suite10 extends AbstractSuite {
		public Suite10() {
			super(9);
		}
	}

	public static class Suite11 extends AbstractSuite {
		public Suite11() {
			super(10);
		}
	}

	public static class Suite12 extends AbstractSuite {
		public Suite12() {
			super(11);
		}
	}

	public static class Suite13 extends AbstractSuite {
		public Suite13() {
			super(12);
		}
	}

	public static class Suite14 extends AbstractSuite {
		public Suite14() {
			super(13);
		}
	}

	public static class Suite15 extends AbstractSuite {
		public Suite15() {
			super(14);
		}
	}

	public static class Suite16 extends AbstractSuite {
		public Suite16() {
			super(15);
		}
	}

}
