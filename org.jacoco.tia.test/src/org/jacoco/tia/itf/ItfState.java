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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable decoded state at a single step of an ITF trace.
 *
 * @param index
 *            zero-based state index in the trace
 * @param values
 *            immutable mapping from state variable name to decoded
 *            {@link ItfValue}
 */
public record ItfState(int index, Map<String, ItfValue> values) {

	/**
	 * Validates the state index and defensively copies {@code values}.
	 */
	public ItfState {
		if (index < 0) {
			throw new IllegalArgumentException(
					"index must not be negative: " + index);
		}
		Objects.requireNonNull(values, "values must not be null");
		final LinkedHashMap<String, ItfValue> copy = new LinkedHashMap<>(
				values.size());
		for (final Map.Entry<String, ItfValue> entry : values.entrySet()) {
			final String name = Objects.requireNonNull(entry.getKey(),
					"variable name must not be null");
			final ItfValue value = Objects.requireNonNull(entry.getValue(),
					"variable value must not be null");
			copy.put(name, value);
		}
		values = Collections.unmodifiableMap(copy);
	}

	/**
	 * Returns the decoded value for the named state variable, failing
	 * explicitly if absent.
	 *
	 * @param variableName
	 *            state variable name
	 * @return decoded ITF value
	 */
	public ItfValue value(final String variableName) {
		Objects.requireNonNull(variableName, "variableName must not be null");
		final ItfValue found = values.get(variableName);
		if (found == null) {
			throw new IllegalArgumentException("State " + index
					+ " has no variable named '" + variableName + "'");
		}
		return found;
	}

	/**
	 * Returns whether this state contains the named variable.
	 *
	 * @param variableName
	 *            state variable name
	 * @return {@code true} if present
	 */
	public boolean hasVariable(final String variableName) {
		Objects.requireNonNull(variableName, "variableName must not be null");
		return values.containsKey(variableName);
	}

}
