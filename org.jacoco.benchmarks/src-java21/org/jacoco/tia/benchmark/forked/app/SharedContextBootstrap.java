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
package org.jacoco.tia.benchmark.forked.app;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

/**
 * Simulates shared heavy per-JVM initialization (Spring application context
 * wiring, dependency graph resolution, schema metadata indexing, and external
 * database/container readiness wait) executed once per forked JVM before its
 * JUnit 5 suites run.
 */
public final class SharedContextBootstrap {

	private static volatile ContextState activeContext;

	private SharedContextBootstrap() {
	}

	/**
	 * Initializes the shared per-JVM context and returns isolated phase timings
	 * separating CPU/heap bean-graph initialization from simulated external
	 * database/container readiness wait.
	 *
	 * @param modules
	 *            loaded application workload modules
	 * @param cpuUnits
	 *            deterministic CPU/heap bootstrap work units ({@code 0} skips
	 *            CPU bootstrap)
	 * @param externalWaitMs
	 *            simulated external database/container startup wait in
	 *            milliseconds ({@code 0} skips wait)
	 * @return initialized context state with isolated startup timings
	 */
	public static ContextState initialize(final WorkloadModule[] modules,
			final int cpuUnits, final long externalWaitMs) {
		final DomainWorkloadApp.OrderPricer pricer = new DomainWorkloadApp.OrderPricer();
		final DomainWorkloadApp.InventoryLedger ledger = new DomainWorkloadApp.InventoryLedger(
				128);
		final DomainWorkloadApp.RoutingEngine router = new DomainWorkloadApp.RoutingEngine();
		final DomainWorkloadApp.ValidationPipeline validator = new DomainWorkloadApp.ValidationPipeline();
		final DomainWorkloadApp.SchemaRegistry schemaRegistry = new DomainWorkloadApp.SchemaRegistry();
		final DomainWorkloadApp.AnalyticsAggregator analytics = new DomainWorkloadApp.AnalyticsAggregator();

		// Register base schema tables so tests always have deterministic
		// registry state even when heavy startup is disabled (unit-fast).
		for (int i = 0; i < 32; i++) {
			schemaRegistry.registerTable("tbl_" + i, 50 + i * 25);
		}

		final long cpuStartNs = System.nanoTime();
		long checksum = 0L;
		int beansInitialized = 0;
		final Map<String, Integer> beanRegistry = new HashMap<String, Integer>();

		if (cpuUnits > 0) {
			// 1. Initialize every loaded service module (simulating DI
			// singleton initialization across the application context).
			for (int i = 0; i < modules.length; i++) {
				final int initVal = modules[i].initialize(i + 1);
				beanRegistry.put(modules[i].moduleName(),
						Integer.valueOf(initVal));
				checksum ^= initVal;
				beansInitialized++;
			}

			// 2. Build simulated DI dependency graph, schema metadata, and
			// validation rules for the configured CPU work budget.
			for (int u = 0; u < cpuUnits; u++) {
				final String tableName = "ctx_table_" + (u & 255);
				schemaRegistry.registerTable(tableName, 100 + (u % 500));
				checksum += pricer.priceOrder(1 + (u % 25), 450L + (u % 100),
						u & 3, (u & 1) == 0);
				checksum += router.selectShard(u + 17, u % 10, 16);
				checksum += validator.rollingChecksum(u, 32);
				checksum += analytics.summarizeWindow(u, 24);
				if (modules.length > 0) {
					final WorkloadModule mod = modules[u % modules.length];
					checksum ^= mod.initialize(u + 31);
				}
				beanRegistry.put("bean_" + (u & 1023),
						Integer.valueOf((int) checksum));
			}
			beansInitialized += beanRegistry.size();
		}
		final long cpuEndNs = System.nanoTime();

		final long waitStartNs = System.nanoTime();
		if (externalWaitMs > 0L) {
			final long deadlineNs = waitStartNs + externalWaitMs * 1000000L;
			long remainingNs = deadlineNs - System.nanoTime();
			while (remainingNs > 0L) {
				LockSupport.parkNanos(remainingNs);
				remainingNs = deadlineNs - System.nanoTime();
			}
		}
		final long waitEndNs = System.nanoTime();

		final ContextState state = new ContextState(modules, pricer, ledger,
				router, validator, schemaRegistry, analytics, beanRegistry,
				beansInitialized, checksum, cpuEndNs - cpuStartNs,
				waitEndNs - waitStartNs);
		activeContext = state;
		return state;
	}

	/**
	 * Returns the active initialized context for the current forked JVM.
	 *
	 * @return active context state
	 */
	public static ContextState current() {
		final ContextState current = activeContext;
		if (current == null) {
			throw new IllegalStateException(
					"SharedContextBootstrap has not been initialized in this JVM");
		}
		return current;
	}

	/**
	 * Immutable holder for the shared per-JVM services and startup timing
	 * measurements.
	 */
	public static final class ContextState {

		public final WorkloadModule[] modules;
		public final DomainWorkloadApp.OrderPricer pricer;
		public final DomainWorkloadApp.InventoryLedger ledger;
		public final DomainWorkloadApp.RoutingEngine router;
		public final DomainWorkloadApp.ValidationPipeline validator;
		public final DomainWorkloadApp.SchemaRegistry schemaRegistry;
		public final DomainWorkloadApp.AnalyticsAggregator analytics;
		public final Map<String, Integer> beanRegistry;
		public final int beansInitialized;
		public final long checksum;
		public final long cpuInitNanos;
		public final long externalWaitNanos;

		ContextState(final WorkloadModule[] modules,
				final DomainWorkloadApp.OrderPricer pricer,
				final DomainWorkloadApp.InventoryLedger ledger,
				final DomainWorkloadApp.RoutingEngine router,
				final DomainWorkloadApp.ValidationPipeline validator,
				final DomainWorkloadApp.SchemaRegistry schemaRegistry,
				final DomainWorkloadApp.AnalyticsAggregator analytics,
				final Map<String, Integer> beanRegistry,
				final int beansInitialized, final long checksum,
				final long cpuInitNanos, final long externalWaitNanos) {
			this.modules = modules;
			this.pricer = pricer;
			this.ledger = ledger;
			this.router = router;
			this.validator = validator;
			this.schemaRegistry = schemaRegistry;
			this.analytics = analytics;
			this.beanRegistry = beanRegistry;
			this.beansInitialized = beansInitialized;
			this.checksum = checksum;
			this.cpuInitNanos = cpuInitNanos;
			this.externalWaitNanos = externalWaitNanos;
		}

		public long totalStartupNanos() {
			return cpuInitNanos + externalWaitNanos;
		}

	}

}
