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
package org.jacoco.tia.fuzz;

/**
 * Runtime control hooks invoked by generated fuzz target classes.
 */
public final class FuzzRuntimeControl {

	private static final ThreadLocal<Boolean> FAIL_CLINIT = ThreadLocal
			.withInitial(() -> Boolean.FALSE);

	private static final ThreadLocal<Integer> CLINIT_REMAINING_LOOPS = ThreadLocal
			.withInitial(() -> Integer.valueOf(1));

	private FuzzRuntimeControl() {
	}

	/**
	 * Controls whether generated {@code <clinit>} methods receive {@code null}
	 * from {@link #clinitGuard()} so they fail with an implicit
	 * {@link NullPointerException} before reaching any standard probe.
	 *
	 * @param fail
	 *            {@code true} to trigger an implicit exception in
	 *            {@code <clinit>}
	 */
	public static void setFailClinit(final boolean fail) {
		FAIL_CLINIT.set(Boolean.valueOf(fail));
		CLINIT_REMAINING_LOOPS.set(Integer.valueOf(1));
	}

	/**
	 * Resets all thread-local fuzz control flags.
	 */
	public static void reset() {
		FAIL_CLINIT.remove();
		CLINIT_REMAINING_LOOPS.remove();
	}

	/**
	 * Returns {@code true} once per {@code <clinit>} execution and
	 * {@code false} thereafter, enabling bounded loops back to instruction 0
	 * inside parameterless static initializers.
	 *
	 * @return {@code true} while another loop iteration remains
	 */
	public static boolean nextClinitIteration() {
		final int remaining = CLINIT_REMAINING_LOOPS.get().intValue();
		if (remaining > 0) {
			CLINIT_REMAINING_LOOPS.set(Integer.valueOf(remaining - 1));
			return true;
		}
		return false;
	}

	/**
	 * Returns {@code null} when {@code failClinit} is set, otherwise
	 * {@code "ok"}.
	 *
	 * @return guard string or {@code null}
	 */
	public static String clinitGuard() {
		return FAIL_CLINIT.get().booleanValue() ? null : "ok";
	}

	/**
	 * Throws an {@link IllegalStateException} when {@code value == 0};
	 * otherwise returns {@code value}. Used to test first-line callee failures.
	 *
	 * @param value
	 *            trigger value
	 * @return {@code value} when non-zero
	 */
	public static int checkOrThrow(final int value) {
		if (value == 0) {
			throw new IllegalStateException("fuzz-callee-failure");
		}
		return value;
	}

	/**
	 * Non-trivial integer sink used to anchor generated basic blocks.
	 *
	 * @param value
	 *            input value
	 * @return transformed value
	 */
	public static int sink(final int value) {
		return value ^ 0x5A;
	}

}
