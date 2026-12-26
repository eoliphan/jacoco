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
package org.jacoco.tia.itf;

import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;

/**
 * Immutable decoded Informal Trace Format (ITF) trace containing declared
 * variable names and an ordered, non-empty sequence of states.
 *
 * @param vars
 *            declared state variable names in order
 * @param states
 *            ordered, non-empty list of decoded states
 * @param loopIndex
 *            optional zero-based lasso loop target state index
 */
public record ItfTrace(List<String> vars, List<ItfState> states,
		OptionalInt loopIndex) {

	/**
	 * Validates trace invariants and defensively copies collections.
	 */
	public ItfTrace {
		Objects.requireNonNull(vars, "vars must not be null");
		Objects.requireNonNull(states, "states must not be null");
		Objects.requireNonNull(loopIndex, "loopIndex must not be null");
		vars = List.copyOf(vars);
		states = List.copyOf(states);
		if (states.isEmpty()) {
			throw new IllegalArgumentException(
					"ITF trace must contain at least one state");
		}
		if (loopIndex.isPresent()) {
			final int target = loopIndex.getAsInt();
			if (target < 0 || target >= states.size()) {
				throw new IllegalArgumentException(
						"loopIndex out of range: " + target);
			}
		}
	}

	/**
	 * Returns the number of states in this trace.
	 *
	 * @return state count
	 */
	public int size() {
		return states.size();
	}

	/**
	 * Returns the state at the given zero-based index.
	 *
	 * @param index
	 *            zero-based state index
	 * @return decoded state
	 */
	public ItfState state(final int index) {
		return states.get(index);
	}

}
