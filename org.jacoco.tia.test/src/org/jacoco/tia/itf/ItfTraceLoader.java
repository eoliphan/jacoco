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

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;

import org.jacoco.tia.itf.JsonParser.JsonArray;
import org.jacoco.tia.itf.JsonParser.JsonBool;
import org.jacoco.tia.itf.JsonParser.JsonNode;
import org.jacoco.tia.itf.JsonParser.JsonNull;
import org.jacoco.tia.itf.JsonParser.JsonNumber;
import org.jacoco.tia.itf.JsonParser.JsonObject;
import org.jacoco.tia.itf.JsonParser.JsonString;

/**
 * Loads Quint / Apalache Informal Trace Format (ITF) JSON traces into ordered
 * {@link ItfTrace} instances.
 */
public final class ItfTraceLoader {

	private static final String META_KEY = "#meta";
	private static final String VARS_KEY = "vars";
	private static final String PARAMS_KEY = "params";
	private static final String STATES_KEY = "states";
	private static final String LOOP_KEY = "loop";

	private static final String BIGINT_TAG = "#bigint";
	private static final String SET_TAG = "#set";
	private static final String MAP_TAG = "#map";
	private static final String TUPLE_TAG = "#tup";
	private static final String UNSERIALIZABLE_TAG = "#unserializable";

	private static final Set<String> ALLOWED_TOP_LEVEL_KEYS = Set.of(META_KEY,
			VARS_KEY, PARAMS_KEY, STATES_KEY, LOOP_KEY);

	private static final Pattern BIGINT_PATTERN = Pattern.compile("^-?[0-9]+$");

	private ItfTraceLoader() {
	}

	/**
	 * Parses an ITF trace from a JSON string.
	 *
	 * @param json
	 *            ITF JSON content
	 * @return decoded trace with ordered states
	 * @throws ItfTraceException
	 *             if the input is empty, malformed, truncated, structurally
	 *             invalid, or contains an unsupported ITF value
	 */
	public static ItfTrace parse(final String json) {
		Objects.requireNonNull(json, "json must not be null");
		final JsonNode root = JsonParser.parse(json);
		if (!(root instanceof final JsonObject traceObj)) {
			throw new ItfTraceException(
					"ITF trace root must be a JSON object, found "
							+ describeJsonNode(root));
		}
		return decodeTrace(traceObj);
	}

	/**
	 * Loads an ITF trace from a UTF-8 file on disk.
	 *
	 * @param path
	 *            path to the ITF JSON file
	 * @return decoded trace with ordered states
	 * @throws IOException
	 *             if reading the file fails
	 * @throws ItfTraceException
	 *             if the content is not a valid ITF trace
	 */
	public static ItfTrace load(final Path path) throws IOException {
		Objects.requireNonNull(path, "path must not be null");
		return parse(Files.readString(path, StandardCharsets.UTF_8));
	}

	/**
	 * Loads an ITF trace from a UTF-8 {@link InputStream}.
	 *
	 * @param input
	 *            stream containing ITF JSON
	 * @return decoded trace with ordered states
	 * @throws IOException
	 *             if reading the stream fails
	 * @throws ItfTraceException
	 *             if the content is not a valid ITF trace
	 */
	public static ItfTrace load(final InputStream input) throws IOException {
		Objects.requireNonNull(input, "input must not be null");
		final byte[] bytes = input.readAllBytes();
		final String content = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes)).toString();
		return parse(content);
	}

	/**
	 * Loads an ITF trace from a {@link Reader}.
	 *
	 * @param reader
	 *            reader providing ITF JSON
	 * @return decoded trace with ordered states
	 * @throws IOException
	 *             if reading fails
	 * @throws ItfTraceException
	 *             if the content is not a valid ITF trace
	 */
	public static ItfTrace load(final Reader reader) throws IOException {
		Objects.requireNonNull(reader, "reader must not be null");
		final StringBuilder out = new StringBuilder();
		final char[] buffer = new char[4096];
		int read;
		while ((read = reader.read(buffer)) != -1) {
			out.append(buffer, 0, read);
		}
		return parse(out.toString());
	}

	/**
	 * Loads an ITF trace from a UTF-8 classpath resource resolved relative to
	 * {@code anchor}.
	 *
	 * @param anchor
	 *            class used to resolve the resource
	 * @param resourceName
	 *            classpath resource name
	 * @return decoded trace with ordered states
	 * @throws IOException
	 *             if the resource is missing or cannot be read
	 * @throws ItfTraceException
	 *             if the content is not a valid ITF trace
	 */
	public static ItfTrace loadResource(final Class<?> anchor,
			final String resourceName) throws IOException {
		Objects.requireNonNull(anchor, "anchor must not be null");
		Objects.requireNonNull(resourceName, "resourceName must not be null");
		try (InputStream stream = anchor.getResourceAsStream(resourceName)) {
			if (stream == null) {
				throw new IOException(
						"ITF trace resource not found: " + resourceName
								+ " (relative to " + anchor.getName() + ")");
			}
			return load(stream);
		}
	}

	private static ItfTrace decodeTrace(final JsonObject traceObj) {
		final Map<String, JsonNode> fields = traceObj.fields();
		for (final String key : fields.keySet()) {
			if (!ALLOWED_TOP_LEVEL_KEYS.contains(key)) {
				throw new ItfTraceException(
						"Unknown top-level field in ITF trace: '" + key + "'");
			}
		}

		validateTopLevelMeta(fields.get(META_KEY));

		final List<String> vars = decodeNameArray(fields.get(VARS_KEY),
				VARS_KEY, true);
		final Set<String> varSet = new LinkedHashSet<>(vars);

		final List<String> params = decodeNameArray(fields.get(PARAMS_KEY),
				PARAMS_KEY, false);
		final Set<String> paramSet = new LinkedHashSet<>(params);
		for (final String param : paramSet) {
			if (varSet.contains(param)) {
				throw new ItfTraceException("Name '" + param
						+ "' cannot appear in both 'vars' and 'params'");
			}
		}

		final JsonNode statesNode = fields.get(STATES_KEY);
		if (statesNode == null) {
			throw new ItfTraceException(
					"ITF trace is missing required field 'states'");
		}
		if (!(statesNode instanceof final JsonArray statesArray)) {
			throw new ItfTraceException(
					"ITF trace field 'states' must be a JSON array, found "
							+ describeJsonNode(statesNode));
		}
		if (statesArray.elements().isEmpty()) {
			throw new ItfTraceException(
					"ITF trace field 'states' must contain at least one state");
		}

		final List<ItfState> states = new ArrayList<>(
				statesArray.elements().size());
		for (int i = 0; i < statesArray.elements().size(); i++) {
			final JsonNode element = statesArray.elements().get(i);
			if (!(element instanceof final JsonObject stateObj)) {
				throw new ItfTraceException("ITF state at index " + i
						+ " must be a JSON object, found "
						+ describeJsonNode(element));
			}
			states.add(decodeState(i, stateObj, vars, varSet, paramSet));
		}

		final OptionalInt loopIndex = decodeLoopIndex(fields.get(LOOP_KEY),
				states.size());

		return new ItfTrace(vars, states, loopIndex);
	}

	private static void validateTopLevelMeta(final JsonNode metaNode) {
		if (metaNode == null) {
			return;
		}
		if (!(metaNode instanceof final JsonObject metaObj)) {
			throw new ItfTraceException(
					"Top-level '#meta' must be a JSON object, found "
							+ describeJsonNode(metaNode));
		}
		final JsonNode formatNode = metaObj.fields().get("format");
		if (formatNode != null) {
			if (!(formatNode instanceof final JsonString formatStr)
					|| !"ITF".equals(formatStr.value())) {
				final String actual = formatNode instanceof final JsonString s
						? "\"" + s.value() + "\""
						: describeJsonNode(formatNode);
				throw new ItfTraceException(
						"Unsupported ITF '#meta.format': expected \"ITF\", found "
								+ actual);
			}
		}
	}

	private static List<String> decodeNameArray(final JsonNode node,
			final String fieldName, final boolean required) {
		if (node == null) {
			if (required) {
				throw new ItfTraceException(
						"ITF trace is missing required field '" + fieldName
								+ "'");
			}
			return List.of();
		}
		if (!(node instanceof final JsonArray array)) {
			throw new ItfTraceException("ITF trace field '" + fieldName
					+ "' must be a JSON array, found "
					+ describeJsonNode(node));
		}
		final List<String> names = new ArrayList<>(array.elements().size());
		final Set<String> seen = new LinkedHashSet<>();
		for (int i = 0; i < array.elements().size(); i++) {
			final JsonNode element = array.elements().get(i);
			if (!(element instanceof final JsonString str)) {
				throw new ItfTraceException(
						"ITF trace field '" + fieldName + "' element at index "
								+ i + " must be a string, found "
								+ describeJsonNode(element));
			}
			final String name = str.value();
			if (!seen.add(name)) {
				throw new ItfTraceException("Duplicate entry '" + name
						+ "' in ITF trace field '" + fieldName + "'");
			}
			names.add(name);
		}
		return names;
	}

	private static OptionalInt decodeLoopIndex(final JsonNode loopNode,
			final int stateCount) {
		if (loopNode == null) {
			return OptionalInt.empty();
		}
		final int loop = requireExactInt(loopNode, "ITF trace field 'loop'");
		if (loop < 0 || loop >= stateCount) {
			throw new ItfTraceException("ITF trace field 'loop' index " + loop
					+ " is out of range for " + stateCount + " states");
		}
		return OptionalInt.of(loop);
	}

	private static ItfState decodeState(final int expectedIndex,
			final JsonObject stateObj, final List<String> vars,
			final Set<String> varSet, final Set<String> paramSet) {
		final Map<String, JsonNode> fields = stateObj.fields();
		validateStateMeta(expectedIndex, fields.get(META_KEY));

		for (final String key : fields.keySet()) {
			if (!META_KEY.equals(key) && !varSet.contains(key)
					&& !paramSet.contains(key)) {
				throw new ItfTraceException("ITF state " + expectedIndex
						+ " contains undeclared variable '" + key + "'");
			}
		}

		final Map<String, ItfValue> decoded = new LinkedHashMap<>(
				fields.size());
		for (final String varName : vars) {
			final JsonNode valueNode = fields.get(varName);
			if (valueNode == null) {
				throw new ItfTraceException("ITF state " + expectedIndex
						+ " is missing declared variable '" + varName + "'");
			}
			decoded.put(varName, decodeValue(valueNode,
					"states[" + expectedIndex + "]." + varName));
		}
		for (final String paramName : paramSet) {
			final JsonNode valueNode = fields.get(paramName);
			if (valueNode != null) {
				decoded.put(paramName, decodeValue(valueNode,
						"states[" + expectedIndex + "]." + paramName));
			}
		}
		return new ItfState(expectedIndex, decoded);
	}

	private static void validateStateMeta(final int expectedIndex,
			final JsonNode metaNode) {
		if (metaNode == null) {
			return;
		}
		if (!(metaNode instanceof final JsonObject metaObj)) {
			throw new ItfTraceException("ITF state " + expectedIndex
					+ " '#meta' must be a JSON object, found "
					+ describeJsonNode(metaNode));
		}
		final JsonNode indexNode = metaObj.fields().get("index");
		if (indexNode != null) {
			final int declaredIndex = requireExactInt(indexNode,
					"ITF state " + expectedIndex + " '#meta.index'");
			if (declaredIndex != expectedIndex) {
				throw new ItfTraceException(
						"ITF state at position " + expectedIndex
								+ " declares out-of-order '#meta.index' "
								+ declaredIndex);
			}
		}
	}

	private static int requireExactInt(final JsonNode node,
			final String location) {
		if (!(node instanceof final JsonNumber num) || !num.integer()) {
			throw new ItfTraceException(location + " must be an integer, found "
					+ describeJsonNode(node));
		}
		try {
			return num.toBigInteger().intValueExact();
		} catch (final ArithmeticException e) {
			throw new ItfTraceException(
					location + " integer is out of 32-bit range: " + num.raw(),
					e);
		}
	}

	private static ItfValue decodeValue(final JsonNode node,
			final String path) {
		return switch (node) {
		case final JsonBool bool -> ItfValue.of(bool.value);
		case final JsonString str -> ItfValue.of(str.value());
		case final JsonNumber num -> {
			if (!num.integer()) {
				throw new ItfTraceException("Unsupported ITF value at " + path
						+ ": non-integer JSON number '" + num.raw() + "'");
			}
			yield ItfValue.of(num.toBigInteger());
		}
		case JsonNull ignored -> throw new ItfTraceException(
				"Unsupported ITF value at " + path + ": null");
		case final JsonArray array -> {
			final List<ItfValue> elements = new ArrayList<>(
					array.elements().size());
			for (int i = 0; i < array.elements().size(); i++) {
				elements.add(decodeValue(array.elements().get(i),
						path + "[" + i + "]"));
			}
			yield new ItfValue.ListVal(elements);
		}
		case final JsonObject obj -> decodeObjectValue(obj, path);
		};
	}

	private static ItfValue decodeObjectValue(final JsonObject obj,
			final String path) {
		final Map<String, JsonNode> fields = obj.fields();
		String tagKey = null;
		for (final String key : fields.keySet()) {
			if (key.startsWith("#")) {
				if (tagKey != null || fields.size() != 1) {
					throw new ItfTraceException("Unsupported ITF tagged object "
							+ "at " + path + ": tagged object with key '" + key
							+ "' must not contain other keys");
				}
				tagKey = key;
			}
		}
		if (tagKey == null) {
			final Map<String, ItfValue> recordFields = new LinkedHashMap<>(
					fields.size());
			for (final Map.Entry<String, JsonNode> entry : fields.entrySet()) {
				recordFields.put(entry.getKey(), decodeValue(entry.getValue(),
						path + "." + entry.getKey()));
			}
			return new ItfValue.RecordVal(recordFields);
		}
		final JsonNode payload = fields.get(tagKey);
		return switch (tagKey) {
		case BIGINT_TAG -> decodeBigInt(payload, path);
		case SET_TAG -> decodeSet(payload, path);
		case MAP_TAG -> decodeMap(payload, path);
		case TUPLE_TAG -> decodeTuple(payload, path);
		case UNSERIALIZABLE_TAG ->
			throw new ItfTraceException("Unsupported ITF value at " + path
					+ ": #unserializable (" + describePayload(payload) + ")");
		default -> throw new ItfTraceException(
				"Unsupported ITF value tag '" + tagKey + "' at " + path);
		};
	}

	private static ItfValue.IntVal decodeBigInt(final JsonNode payload,
			final String path) {
		if (!(payload instanceof final JsonString str)) {
			throw new ItfTraceException("Malformed ITF '#bigint' at " + path
					+ ": expected integer string, found "
					+ describeJsonNode(payload));
		}
		final String raw = str.value();
		if (!BIGINT_PATTERN.matcher(raw).matches()) {
			throw new ItfTraceException("Malformed ITF '#bigint' at " + path
					+ ": invalid integer literal '" + raw + "'");
		}
		return ItfValue.of(new BigInteger(raw));
	}

	private static ItfValue.SetVal decodeSet(final JsonNode payload,
			final String path) {
		if (!(payload instanceof final JsonArray array)) {
			throw new ItfTraceException("Malformed ITF '#set' at " + path
					+ ": expected JSON array, found "
					+ describeJsonNode(payload));
		}
		final Set<ItfValue> elements = new LinkedHashSet<>(
				array.elements().size());
		for (int i = 0; i < array.elements().size(); i++) {
			elements.add(decodeValue(array.elements().get(i),
					path + ".#set[" + i + "]"));
		}
		return new ItfValue.SetVal(elements);
	}

	private static ItfValue.TupleVal decodeTuple(final JsonNode payload,
			final String path) {
		if (!(payload instanceof final JsonArray array)) {
			throw new ItfTraceException("Malformed ITF '#tup' at " + path
					+ ": expected JSON array, found "
					+ describeJsonNode(payload));
		}
		final List<ItfValue> elements = new ArrayList<>(
				array.elements().size());
		for (int i = 0; i < array.elements().size(); i++) {
			elements.add(decodeValue(array.elements().get(i),
					path + ".#tup[" + i + "]"));
		}
		return new ItfValue.TupleVal(elements);
	}

	private static ItfValue.MapVal decodeMap(final JsonNode payload,
			final String path) {
		if (!(payload instanceof final JsonArray entries)) {
			throw new ItfTraceException("Malformed ITF '#map' at " + path
					+ ": expected JSON array of [key, value] pairs, found "
					+ describeJsonNode(payload));
		}
		final Map<ItfValue, ItfValue> map = new LinkedHashMap<>(
				entries.elements().size());
		for (int i = 0; i < entries.elements().size(); i++) {
			final JsonNode entryNode = entries.elements().get(i);
			if (!(entryNode instanceof final JsonArray pair)
					|| pair.elements().size() != 2) {
				throw new ItfTraceException(
						"Malformed ITF '#map' entry at " + path + ".#map[" + i
								+ "]: expected 2-element [key, value] array");
			}
			final ItfValue key = decodeValue(pair.elements().get(0),
					path + ".#map[" + i + "][0]");
			final ItfValue value = decodeValue(pair.elements().get(1),
					path + ".#map[" + i + "][1]");
			if (map.containsKey(key)) {
				throw new ItfTraceException("Duplicate key in ITF '#map' at "
						+ path + ".#map[" + i + "]: " + key);
			}
			map.put(key, value);
		}
		return new ItfValue.MapVal(map);
	}

	private static String describePayload(final JsonNode payload) {
		if (payload instanceof final JsonString str) {
			return str.value();
		}
		return describeJsonNode(payload);
	}

	private static String describeJsonNode(final JsonNode node) {
		return switch (node) {
		case JsonObject ignored -> "JSON object";
		case JsonArray ignored -> "JSON array";
		case JsonString ignored -> "JSON string";
		case final JsonNumber num ->
			num.integer() ? "JSON integer" : "JSON number (" + num.raw() + ")";
		case JsonBool ignored -> "JSON boolean";
		case JsonNull ignored -> "JSON null";
		};
	}

}
