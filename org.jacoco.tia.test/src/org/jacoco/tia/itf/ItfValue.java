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

import java.math.BigInteger;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Decoded value in an Informal Trace Format (ITF) trace state.
 */
public sealed interface ItfValue permits ItfValue.BoolVal, ItfValue.IntVal,
		ItfValue.StrVal, ItfValue.ListVal, ItfValue.TupleVal, ItfValue.SetVal,
		ItfValue.MapVal, ItfValue.RecordVal {

	/**
	 * Returns a boolean ITF value.
	 *
	 * @param value
	 *            boolean value
	 * @return boolean ITF value
	 */
	static BoolVal of(final boolean value) {
		return new BoolVal(value);
	}

	/**
	 * Returns an integer ITF value.
	 *
	 * @param value
	 *            integer value
	 * @return integer ITF value
	 */
	static IntVal of(final long value) {
		return new IntVal(BigInteger.valueOf(value));
	}

	/**
	 * Returns an arbitrary-precision integer ITF value.
	 *
	 * @param value
	 *            integer value
	 * @return integer ITF value
	 */
	static IntVal of(final BigInteger value) {
		return new IntVal(value);
	}

	/**
	 * Returns a string ITF value.
	 *
	 * @param value
	 *            string value
	 * @return string ITF value
	 */
	static StrVal of(final String value) {
		return new StrVal(value);
	}

	/**
	 * Returns a list (sequence) ITF value.
	 *
	 * @param elements
	 *            ordered elements
	 * @return list ITF value
	 */
	static ListVal listOf(final ItfValue... elements) {
		return new ListVal(List.of(elements));
	}

	/**
	 * Returns a list (sequence) ITF value.
	 *
	 * @param elements
	 *            ordered elements
	 * @return list ITF value
	 */
	static ListVal listOf(final List<ItfValue> elements) {
		return new ListVal(elements);
	}

	/**
	 * Returns a tuple ITF value.
	 *
	 * @param elements
	 *            ordered tuple elements
	 * @return tuple ITF value
	 */
	static TupleVal tupleOf(final ItfValue... elements) {
		return new TupleVal(List.of(elements));
	}

	/**
	 * Returns a tuple ITF value.
	 *
	 * @param elements
	 *            ordered tuple elements
	 * @return tuple ITF value
	 */
	static TupleVal tupleOf(final List<ItfValue> elements) {
		return new TupleVal(elements);
	}

	/**
	 * Returns a set ITF value.
	 *
	 * @param elements
	 *            set elements
	 * @return set ITF value
	 */
	static SetVal setOf(final ItfValue... elements) {
		return new SetVal(List.of(elements));
	}

	/**
	 * Returns a set ITF value.
	 *
	 * @param elements
	 *            set elements
	 * @return set ITF value
	 */
	static SetVal setOf(final Collection<ItfValue> elements) {
		return new SetVal(elements);
	}

	/**
	 * Returns a map ITF value.
	 *
	 * @param entries
	 *            key-value entries
	 * @return map ITF value
	 */
	static MapVal mapOf(final Map<ItfValue, ItfValue> entries) {
		return new MapVal(entries);
	}

	/**
	 * Returns a record ITF value.
	 *
	 * @param fields
	 *            field name to value entries
	 * @return record ITF value
	 */
	static RecordVal recordOf(final Map<String, ItfValue> fields) {
		return new RecordVal(fields);
	}

	/**
	 * Unwraps this value as a boolean.
	 *
	 * @return boolean value
	 */
	default boolean asBoolean() {
		if (this instanceof BoolVal(final boolean value)) {
			return value;
		}
		throw wrongType("boolean");
	}

	/**
	 * Unwraps this value as an arbitrary-precision integer.
	 *
	 * @return integer value
	 */
	default BigInteger asBigInteger() {
		if (this instanceof IntVal(final BigInteger value)) {
			return value;
		}
		throw wrongType("integer");
	}

	/**
	 * Unwraps this value as an exact {@code long}.
	 *
	 * @return exact {@code long} value
	 */
	default long asLong() {
		return asBigInteger().longValueExact();
	}

	/**
	 * Unwraps this value as an exact {@code int}.
	 *
	 * @return exact {@code int} value
	 */
	default int asInt() {
		return asBigInteger().intValueExact();
	}

	/**
	 * Unwraps this value as a string.
	 *
	 * @return string value
	 */
	default String asString() {
		if (this instanceof StrVal(final String value)) {
			return value;
		}
		throw wrongType("string");
	}

	/**
	 * Unwraps this value as an immutable list of elements.
	 *
	 * @return list elements
	 */
	default List<ItfValue> asList() {
		if (this instanceof ListVal(final List<ItfValue> elements)) {
			return elements;
		}
		throw wrongType("list");
	}

	/**
	 * Unwraps this value as an immutable tuple of elements.
	 *
	 * @return tuple elements
	 */
	default List<ItfValue> asTuple() {
		if (this instanceof TupleVal(final List<ItfValue> elements)) {
			return elements;
		}
		throw wrongType("tuple");
	}

	/**
	 * Unwraps this value as an immutable set of elements.
	 *
	 * @return set elements
	 */
	default Set<ItfValue> asSet() {
		if (this instanceof SetVal(final Set<ItfValue> elements)) {
			return elements;
		}
		throw wrongType("set");
	}

	/**
	 * Unwraps this value as an immutable map.
	 *
	 * @return map entries
	 */
	default Map<ItfValue, ItfValue> asMap() {
		if (this instanceof MapVal(final Map<ItfValue, ItfValue> entries)) {
			return entries;
		}
		throw wrongType("map");
	}

	/**
	 * Unwraps this value as a record.
	 *
	 * @return record value
	 */
	default RecordVal asRecord() {
		if (this instanceof final RecordVal record) {
			return record;
		}
		throw wrongType("record");
	}

	private IllegalStateException wrongType(final String expected) {
		return new IllegalStateException("Expected ITF " + expected
				+ ", but found " + getClass().getSimpleName());
	}

	/**
	 * ITF boolean value.
	 *
	 * @param value
	 *            boolean value
	 */
	record BoolVal(boolean value) implements ItfValue {
	}

	/**
	 * ITF arbitrary-precision integer value (decoded from {@code #bigint} or a
	 * JSON integer).
	 *
	 * @param value
	 *            integer value
	 */
	record IntVal(BigInteger value) implements ItfValue {

		/**
		 * Validates that {@code value} is non-null.
		 */
		public IntVal {
			Objects.requireNonNull(value, "value must not be null");
		}

		/**
		 * Returns this integer as an exact {@code int}.
		 *
		 * @return exact {@code int} value
		 */
		public int intValueExact() {
			return value.intValueExact();
		}

		/**
		 * Returns this integer as an exact {@code long}.
		 *
		 * @return exact {@code long} value
		 */
		public long longValueExact() {
			return value.longValueExact();
		}
	}

	/**
	 * ITF string value.
	 *
	 * @param value
	 *            string value
	 */
	record StrVal(String value) implements ItfValue {

		/**
		 * Validates that {@code value} is non-null.
		 */
		public StrVal {
			Objects.requireNonNull(value, "value must not be null");
		}
	}

	/**
	 * ITF list (sequence) value.
	 *
	 * @param elements
	 *            ordered elements
	 */
	record ListVal(List<ItfValue> elements) implements ItfValue {

		/**
		 * Defensively copies {@code elements} into an immutable list.
		 */
		public ListVal {
			Objects.requireNonNull(elements, "elements must not be null");
			elements = List.copyOf(elements);
		}
	}

	/**
	 * ITF tuple value (decoded from {@code #tup}).
	 *
	 * @param elements
	 *            ordered tuple elements
	 */
	record TupleVal(List<ItfValue> elements) implements ItfValue {

		/**
		 * Defensively copies {@code elements} into an immutable list.
		 */
		public TupleVal {
			Objects.requireNonNull(elements, "elements must not be null");
			elements = List.copyOf(elements);
		}
	}

	/**
	 * ITF set value (decoded from {@code #set}). Equality is order-independent
	 * set equality while iteration order preserves the decoded order.
	 *
	 * @param elements
	 *            set elements
	 */
	record SetVal(Set<ItfValue> elements) implements ItfValue {

		/**
		 * Creates a set value from any collection of non-null elements.
		 *
		 * @param elements
		 *            set elements
		 */
		public SetVal(final Collection<ItfValue> elements) {
			this(copyNonNullSet(elements));
		}

		/**
		 * Defensively copies {@code elements} into an unmodifiable
		 * insertion-ordered set.
		 */
		public SetVal {
			elements = copyNonNullSet(elements);
		}

		private static Set<ItfValue> copyNonNullSet(
				final Collection<ItfValue> source) {
			Objects.requireNonNull(source, "elements must not be null");
			final LinkedHashSet<ItfValue> copy = new LinkedHashSet<>(
					source.size());
			for (final ItfValue element : source) {
				copy.add(Objects.requireNonNull(element,
						"set element must not be null"));
			}
			return Collections.unmodifiableSet(copy);
		}
	}

	/**
	 * ITF map value (decoded from {@code #map}) supporting arbitrary
	 * {@link ItfValue} keys.
	 *
	 * @param entries
	 *            key-value mappings
	 */
	record MapVal(Map<ItfValue, ItfValue> entries) implements ItfValue {

		/**
		 * Defensively copies {@code entries} into an unmodifiable
		 * insertion-ordered map.
		 */
		public MapVal {
			Objects.requireNonNull(entries, "entries must not be null");
			final LinkedHashMap<ItfValue, ItfValue> copy = new LinkedHashMap<>(
					entries.size());
			for (final Map.Entry<ItfValue, ItfValue> entry : entries
					.entrySet()) {
				final ItfValue key = Objects.requireNonNull(entry.getKey(),
						"map key must not be null");
				final ItfValue value = Objects.requireNonNull(entry.getValue(),
						"map value must not be null");
				copy.put(key, value);
			}
			entries = Collections.unmodifiableMap(copy);
		}

		/**
		 * Returns the mapped value for {@code key}, failing explicitly if
		 * absent.
		 *
		 * @param key
		 *            map key
		 * @return associated value
		 */
		public ItfValue value(final ItfValue key) {
			Objects.requireNonNull(key, "key must not be null");
			final ItfValue found = entries.get(key);
			if (found == null) {
				throw new IllegalArgumentException(
						"Missing key in ITF map: " + key);
			}
			return found;
		}
	}

	/**
	 * ITF record value (decoded from a plain JSON object without {@code #}
	 * tags).
	 *
	 * @param fields
	 *            field name to value mappings
	 */
	record RecordVal(Map<String, ItfValue> fields) implements ItfValue {

		/**
		 * Defensively copies {@code fields} into an unmodifiable
		 * insertion-ordered map.
		 */
		public RecordVal {
			Objects.requireNonNull(fields, "fields must not be null");
			final LinkedHashMap<String, ItfValue> copy = new LinkedHashMap<>(
					fields.size());
			for (final Map.Entry<String, ItfValue> entry : fields.entrySet()) {
				final String name = Objects.requireNonNull(entry.getKey(),
						"record field name must not be null");
				final ItfValue value = Objects.requireNonNull(entry.getValue(),
						"record field value must not be null");
				copy.put(name, value);
			}
			fields = Collections.unmodifiableMap(copy);
		}

		/**
		 * Returns the value of {@code name}, failing explicitly if absent.
		 *
		 * @param name
		 *            field name
		 * @return field value
		 */
		public ItfValue field(final String name) {
			Objects.requireNonNull(name, "name must not be null");
			final ItfValue found = fields.get(name);
			if (found == null) {
				throw new IllegalArgumentException(
						"Missing field '" + name + "' in ITF record");
			}
			return found;
		}

		/**
		 * Returns whether this record contains a field with the given name.
		 *
		 * @param name
		 *            field name
		 * @return {@code true} if present
		 */
		public boolean hasField(final String name) {
			Objects.requireNonNull(name, "name must not be null");
			return fields.containsKey(name);
		}
	}

}
