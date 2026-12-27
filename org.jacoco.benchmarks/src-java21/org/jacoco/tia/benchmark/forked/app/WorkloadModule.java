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

/**
 * Contract implemented by deterministic application workload modules loaded and
 * instrumented inside forked benchmark JVMs.
 */
public interface WorkloadModule {

	/**
	 * Returns the unique logical name of this workload module.
	 *
	 * @return module name
	 */
	String moduleName();

	/**
	 * Performs one-time initialization work during shared JVM context startup.
	 *
	 * @param seed
	 *            deterministic initialization seed
	 * @return checksum verifying initialization executed
	 */
	int initialize(int seed);

	/**
	 * Executes representative branching, looping, and arithmetic workload
	 * paths.
	 *
	 * @param seed
	 *            deterministic input seed
	 * @param iterations
	 *            number of inner workload iterations
	 * @return deterministic checksum
	 */
	int execute(int seed, int iterations);

}
