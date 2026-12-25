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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * JUnit Jupiter tests for {@link ItfTraceLoader} and the decoded ITF value
 * model.
 */
class ItfTraceLoaderTest {

	@Test
	void loads_hand_written_fixture_as_ordered_states_with_decoded_values()
			throws IOException {
		final ItfTrace trace = ItfTraceLoader.loadResource(
				ItfTraceLoaderTest.class, "sample-trace.itf.json");

		assertEquals(List.of("stepName", "quiescent", "count", "largeId",
				"hits", "writers", "summary", "tags", "pair"), trace.vars());
		assertEquals(OptionalInt.empty(), trace.loopIndex());
		assertEquals(3, trace.size());
		assertEquals(3, trace.states().size());

		final ItfState state0 = trace.state(0);
		final ItfState state1 = trace.state(1);
		final ItfState state2 = trace.state(2);

		assertEquals(0, state0.index());
		assertEquals(1, state1.index());
		assertEquals(2, state2.index());

		// State 0: primitives, big integer beyond signed 64-bit, empty set,
		// integer-keyed map, record, list, tuple
		assertEquals("init", state0.value("stepName").asString());
		assertTrue(state0.value("quiescent").asBoolean());
		assertEquals(0, state0.value("count").asInt());
		assertEquals(new BigInteger("9223372036854775808"),
				state0.value("largeId").asBigInteger());
		assertEquals(Set.of(), state0.value("hits").asSet());
		assertEquals(
				Map.of(ItfValue.of(1),
						ItfValue.recordOf(Map.of("phase", ItfValue.of("idle"),
								"buffered", ItfValue.setOf()))),
				state0.value("writers").asMap());
		assertEquals(
				ItfValue.recordOf(Map.of("sessionId", ItfValue.of(1),
						"complete", ItfValue.of(true))),
				state0.value("summary").asRecord());
		assertEquals(List.of(), state0.value("tags").asList());
		assertEquals(List.of(ItfValue.of("start"), ItfValue.of(0)),
				state0.value("pair").asTuple());

		// State 1: set of records (order-independent equality), negative big
		// integer, multi-entry integer-keyed map, list, tuple
		assertEquals("write-probe", state1.value("stepName").asString());
		assertFalse(state1.value("quiescent").asBoolean());
		assertEquals(2L, state1.value("count").asLong());
		assertEquals(new BigInteger("-18446744073709551616"),
				state1.value("largeId").asBigInteger());

		final ItfValue hit1 = ItfValue.recordOf(
				Map.of("cls", ItfValue.of(1), "probe", ItfValue.of(1)));
		final ItfValue hit3 = ItfValue.recordOf(
				Map.of("cls", ItfValue.of(1), "probe", ItfValue.of(3)));
		assertEquals(Set.of(hit1, hit3), state1.value("hits").asSet());

		final Map<ItfValue, ItfValue> state1Writers = state1.value("writers")
				.asMap();
		assertEquals(2, state1Writers.size());
		final ItfValue.RecordVal writer1 = state1Writers.get(ItfValue.of(1))
				.asRecord();
		assertEquals("active", writer1.field("phase").asString());
		assertEquals(Set.of(ItfValue.of(1), ItfValue.of(3)),
				writer1.field("buffered").asSet());
		assertEquals("idle", state1Writers.get(ItfValue.of(2)).asRecord()
				.field("phase").asString());
		assertEquals(List.of(ItfValue.of("probe"), ItfValue.of("buffered")),
				state1.value("tags").asList());
		assertEquals(List.of(ItfValue.of("active"), ItfValue.of(2)),
				state1.value("pair").asTuple());

		// State 2: negative integer, record-keyed map, updated record, empty
		// tuple
		assertEquals("collect-and-reset", state2.value("stepName").asString());
		assertTrue(state2.value("quiescent").asBoolean());
		assertEquals(-1, state2.value("count").asInt());
		assertEquals(BigInteger.ZERO, state2.value("largeId").asBigInteger());
		assertEquals(Set.of(), state2.value("hits").asSet());
		assertEquals(Map.of(hit1, ItfValue.of(true)),
				state2.value("writers").asMap());
		assertEquals(2,
				state2.value("summary").asRecord().field("sessionId").asInt());
		assertTrue(state2.value("summary").asRecord().field("complete")
				.asBoolean());
		assertEquals(List.of(ItfValue.of("reset")),
				state2.value("tags").asList());
		assertEquals(List.of(), state2.value("pair").asTuple());
	}

	@Test
	void decodes_plain_json_integers_escapes_optional_meta_params_and_loop() {
		final String json = """
				{
				  "vars": ["n", "text"],
				  "params": ["limit"],
				  "loop": 0,
				  "states": [
				    {
				      "n": -42,
				      "text": "line1\\n\\t\\"\\\\\\/\\b\\f\\r\\u0041\\uD83D\\uDE00",
				      "limit": 100
				    },
				    {
				      "n": 0,
				      "text": "",
				      "limit": 100
				    }
				  ]
				}
				""";

		final ItfTrace trace = ItfTraceLoader.parse(json);

		assertEquals(2, trace.size());
		assertEquals(OptionalInt.of(0), trace.loopIndex());
		assertEquals(0, trace.state(0).index());
		assertEquals(1, trace.state(1).index());
		assertEquals(-42, trace.state(0).value("n").asInt());
		assertEquals("line1\n\t\"\\/\b\f\rA\uD83D\uDE00",
				trace.state(0).value("text").asString());
		assertEquals(100, trace.state(0).value("limit").asInt());
		assertEquals(0, trace.state(1).value("n").asInt());
		assertEquals("", trace.state(1).value("text").asString());
	}

	@Test
	void loads_from_path_input_stream_and_reader(@TempDir final Path tempDir)
			throws IOException {
		final String json = """
				{"vars":["x"],"states":[{"#meta":{"index":0},"x":{"#bigint":"7"}}]}
				""";
		final Path file = tempDir.resolve("trace.itf.json");
		Files.writeString(file, json, StandardCharsets.UTF_8);

		final ItfTrace fromPath = ItfTraceLoader.load(file);
		final ItfTrace fromStream = ItfTraceLoader
				.load(new ByteArrayInputStream(
						json.getBytes(StandardCharsets.UTF_8)));
		final ItfTrace fromReader = ItfTraceLoader.load(new StringReader(json));

		assertEquals(fromPath, fromStream);
		assertEquals(fromPath, fromReader);
		assertEquals(7, fromPath.state(0).value("x").asInt());
	}

	@Test
	void rejects_invalid_utf8_bytes_from_input_stream() {
		final byte[] invalidUtf8 = new byte[] { '{', '"', (byte) 0xFF, '"',
				'}' };
		assertThrows(IOException.class, () -> ItfTraceLoader
				.load(new ByteArrayInputStream(invalidUtf8)));
	}

	@Test
	void rejects_non_ascii_digits_in_unicode_escape() {
		final String json = "{\"vars\":[\"x\"],\"states\":[{\"x\":\"\\u\u0660\u0660\u0664\u0661\"}]}";
		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(json));
		assertTrue(ex.getMessage().contains("Invalid hex digit"));
	}

	@Test
	void fails_when_resource_or_file_is_missing(@TempDir final Path tempDir) {
		final IOException missingResource = assertThrows(IOException.class,
				() -> ItfTraceLoader.loadResource(ItfTraceLoaderTest.class,
						"does-not-exist.itf.json"));
		assertTrue(missingResource.getMessage().contains("not found"));

		assertThrows(IOException.class,
				() -> ItfTraceLoader.load(tempDir.resolve("missing.itf.json")));
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   \n\t  ", "{",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":\"unterminated",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":\"\\u12\"}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":\"\\u123G\"}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":\"\\q\"}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":\"raw\nnewline\"}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":tru}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":-}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":01}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":1.}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":1e}]}",
			"{\"vars\":[\"x\",],\"states\":[{\"x\":1}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":1,}]}" })
	void fails_explicitly_on_malformed_or_truncated_json(final String input) {
		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(input));
		assertFalse(ex.getMessage().isBlank());
	}

	@Test
	void fails_explicitly_on_truncated_prefixes_of_valid_fixture()
			throws IOException {
		final String fullJson;
		try (var stream = ItfTraceLoaderTest.class
				.getResourceAsStream("sample-trace.itf.json")) {
			assertNotNull(stream);
			fullJson = new String(stream.readAllBytes(),
					StandardCharsets.UTF_8);
		}
		final int[] cutPoints = { 1, 10, fullJson.length() / 4,
				fullJson.length() / 2, fullJson.length() - 2 };
		for (final int cut : cutPoints) {
			final String truncated = fullJson.substring(0, cut);
			final ItfTraceException ex = assertThrows(ItfTraceException.class,
					() -> ItfTraceLoader.parse(truncated),
					"Expected failure for prefix length " + cut);
			assertFalse(ex.getMessage().isBlank());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "[]", "\"not-an-object\"", "42",
			"{\"vars\":[],\"states\":[{}]} trailing",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":1,\"x\":2}]}", "{}",
			"{\"vars\":[\"x\"]}", "{\"states\":[{}]}",
			"{\"vars\":\"x\",\"states\":[{}]}",
			"{\"vars\":[1],\"states\":[{}]}",
			"{\"vars\":[\"x\",\"x\"],\"states\":[{\"x\":1}]}",
			"{\"vars\":[\"x\"],\"states\":[]}",
			"{\"vars\":[\"x\"],\"states\":\"none\"}",
			"{\"vars\":[\"x\"],\"states\":[123]}",
			"{\"vars\":[\"x\"],\"states\":[{}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":1,\"extra\":2}]}",
			"{\"#meta\":\"bad\",\"vars\":[],\"states\":[{}]}",
			"{\"#meta\":{\"format\":\"JSON\"},\"vars\":[],\"states\":[{}]}",
			"{\"vars\":[],\"states\":[{\"#meta\":\"bad\"}]}",
			"{\"vars\":[],\"states\":[{\"#meta\":{\"index\":1}}]}",
			"{\"vars\":[],\"states\":[{\"#meta\":{\"index\":0}},{\"#meta\":{\"index\":2}}]}",
			"{\"vars\":[],\"states\":[{}],\"unknown\":1}",
			"{\"vars\":[\"x\"],\"params\":[\"x\"],\"states\":[{\"x\":1}]}",
			"{\"vars\":[],\"states\":[{}],\"loop\":1}",
			"{\"vars\":[],\"states\":[{}],\"loop\":-1}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#bigint\":42}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#bigint\":\"abc\"}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#bigint\":\"\"}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#bigint\":\"+1\"}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#bigint\":\"1.5\"}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#set\":{}}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#tup\":1}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#map\":{}}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#map\":[[1]]}}]}",
			"{\"vars\":[\"x\"],\"states\":[{\"x\":{\"#map\":[[1,\"a\"],[1,\"b\"]]}}]}" })
	void fails_explicitly_on_invalid_itf_structure(final String input) {
		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(input));
		assertFalse(ex.getMessage().isBlank());
	}

	@Test
	void fails_explicitly_when_json_nesting_exceeds_limit() {
		final int depth = 600;
		final StringBuilder deeplyNested = new StringBuilder(
				"{\"vars\":[\"x\"],\"states\":[{\"x\":");
		deeplyNested.append("[".repeat(depth));
		deeplyNested.append("]".repeat(depth));
		deeplyNested.append("}]}");

		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(deeplyNested.toString()));
		assertTrue(ex.getMessage().contains("nesting depth"));
	}

	@Test
	void fails_explicitly_on_unserializable_itf_value() {
		final String json = """
				{
				  "vars": ["domain"],
				  "states": [
				    {"#meta": {"index": 0}, "domain": {"#unserializable": "Int"}}
				  ]
				}
				""";

		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(json));
		assertTrue(ex.getMessage().contains("#unserializable"));
		assertTrue(ex.getMessage().contains("Int"));
	}

	@Test
	void fails_explicitly_on_unknown_itf_tag() {
		final String json = """
				{
				  "vars": ["value"],
				  "states": [
				    {"value": {"#customTag": [1, 2]}}
				  ]
				}
				""";

		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(json));
		assertTrue(ex.getMessage().contains("#customTag"));
	}

	@Test
	void fails_explicitly_on_tagged_object_mixed_with_other_keys() {
		final String json = """
				{
				  "vars": ["value"],
				  "states": [
				    {"value": {"#bigint": "1", "extra": true}}
				  ]
				}
				""";

		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(json));
		assertTrue(ex.getMessage().contains("tagged object"));
	}

	@Test
	void fails_explicitly_on_json_null_value() {
		final String json = """
				{
				  "vars": ["value"],
				  "states": [
				    {"value": null}
				  ]
				}
				""";

		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(json));
		assertTrue(ex.getMessage().contains("null"));
	}

	@Test
	void fails_explicitly_on_floating_point_json_number() {
		final String json = """
				{
				  "vars": ["ratio"],
				  "states": [
				    {"ratio": 3.14}
				  ]
				}
				""";

		final ItfTraceException ex = assertThrows(ItfTraceException.class,
				() -> ItfTraceLoader.parse(json));
		assertTrue(ex.getMessage().contains("3.14"));
	}

	@Test
	void value_accessors_fail_explicitly_on_wrong_type_or_missing_entries() {
		final ItfValue text = ItfValue.of("hello");
		assertThrows(IllegalStateException.class, text::asInt);
		assertThrows(IllegalStateException.class, text::asBoolean);
		assertThrows(IllegalStateException.class, text::asSet);
		assertThrows(IllegalStateException.class, text::asMap);
		assertThrows(IllegalStateException.class, text::asRecord);

		final ItfValue huge = ItfValue
				.of(new BigInteger("9223372036854775808"));
		assertThrows(ArithmeticException.class, huge::asLong);
		assertThrows(ArithmeticException.class, huge::asInt);

		final ItfValue.RecordVal rec = ItfValue
				.recordOf(Map.of("a", ItfValue.of(1)));
		assertTrue(rec.hasField("a"));
		assertFalse(rec.hasField("missing"));
		assertThrows(IllegalArgumentException.class,
				() -> rec.field("missing"));

		final ItfValue.MapVal map = ItfValue
				.mapOf(Map.of(ItfValue.of(1), ItfValue.of("one")));
		assertEquals(ItfValue.of("one"), map.value(ItfValue.of(1)));
		assertThrows(IllegalArgumentException.class,
				() -> map.value(ItfValue.of(2)));

		final ItfState state = new ItfState(0, Map.of("k", ItfValue.of(true)));
		assertTrue(state.hasVariable("k"));
		assertFalse(state.hasVariable("absent"));
		assertThrows(IllegalArgumentException.class,
				() -> state.value("absent"));
	}

	@Test
	void loads_repository_exported_quint_and_apalache_itf_traces()
			throws IOException {
		final Path tracesDir = Files.isDirectory(Path.of("specs/traces"))
				? Path.of("specs/traces")
				: Path.of("../specs/traces");
		assertTrue(Files.isDirectory(tracesDir),
				"Expected specs/traces directory at " + tracesDir);

		final List<Path> traceFiles;
		try (Stream<Path> paths = Files.list(tracesDir)) {
			traceFiles = paths.filter(
					p -> p.getFileName().toString().endsWith(".itf.json"))
					.sorted().toList();
		}
		assertFalse(traceFiles.isEmpty(),
				"Expected at least one .itf.json trace in " + tracesDir);

		for (final Path traceFile : traceFiles) {
			final ItfTrace trace = ItfTraceLoader.load(traceFile);
			assertTrue(trace.size() > 0,
					"Trace should have states: " + traceFile);
			assertFalse(trace.vars().isEmpty(),
					"Trace should declare vars: " + traceFile);
			for (int i = 0; i < trace.size(); i++) {
				assertEquals(i, trace.state(i).index(),
						"State index mismatch in " + traceFile);
			}
		}
	}

}
