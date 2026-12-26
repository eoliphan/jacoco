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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict RFC 8259 JSON parser used by {@link ItfTraceLoader}.
 */
final class JsonParser {

	private static final int MAX_DEPTH = 512;

	private final String input;
	private int pos;
	private int line = 1;
	private int col = 1;
	private int depth;

	private JsonParser(final String input) {
		this.input = input;
	}

	static JsonNode parse(final String input) {
		final JsonParser parser = new JsonParser(input);
		parser.skipWhitespace();
		if (parser.isAtEnd()) {
			throw new ItfTraceException("ITF trace input is empty");
		}
		final JsonNode root = parser.parseValue();
		parser.skipWhitespace();
		if (!parser.isAtEnd()) {
			throw parser.error("Unexpected trailing content '" + parser.peek()
					+ "' after JSON document");
		}
		return root;
	}

	private JsonNode parseValue() {
		skipWhitespace();
		if (isAtEnd()) {
			throw error("Unexpected end of input while expecting a JSON value");
		}
		final char ch = peek();
		return switch (ch) {
		case '{' -> parseObject();
		case '[' -> parseArray();
		case '"' -> new JsonString(parseString());
		case 't' -> parseLiteral("true", JsonBool.TRUE);
		case 'f' -> parseLiteral("false", JsonBool.FALSE);
		case 'n' -> parseLiteral("null", JsonNull.INSTANCE);
		default -> {
			if (ch == '-' || isDigit(ch)) {
				yield parseNumber();
			}
			throw error("Unexpected character '" + ch + "'");
		}
		};
	}

	private JsonObject parseObject() {
		enterContainer();
		try {
			advance(); // consume '{'
			skipWhitespace();
			final LinkedHashMap<String, JsonNode> fields = new LinkedHashMap<>();
			if (!isAtEnd() && peek() == '}') {
				advance();
				return new JsonObject(Collections.unmodifiableMap(fields));
			}
			while (true) {
				skipWhitespace();
				if (isAtEnd()) {
					throw error(
							"Unterminated JSON object: expected field name or '}'");
				}
				if (peek() != '"') {
					throw error("Expected quoted field name in JSON object, "
							+ "found '" + peek() + "'");
				}
				final int keyLine = line;
				final int keyCol = col;
				final String key = parseString();
				skipWhitespace();
				if (isAtEnd() || peek() != ':') {
					throw error(
							"Expected ':' after object field '" + key + "'");
				}
				advance(); // consume ':'
				final JsonNode value = parseValue();
				if (fields.containsKey(key)) {
					throw new ItfTraceException(
							"Duplicate JSON object key '" + key + "' at line "
									+ keyLine + ", column " + keyCol);
				}
				fields.put(key, value);
				skipWhitespace();
				if (isAtEnd()) {
					throw error(
							"Unterminated JSON object: expected ',' or '}'");
				}
				final char sep = peek();
				if (sep == ',') {
					advance();
				} else if (sep == '}') {
					advance();
					return new JsonObject(Collections.unmodifiableMap(fields));
				} else {
					throw error("Expected ',' or '}' in JSON object, found '"
							+ sep + "'");
				}
			}
		} finally {
			depth--;
		}
	}

	private JsonArray parseArray() {
		enterContainer();
		try {
			advance(); // consume '['
			skipWhitespace();
			final List<JsonNode> elements = new ArrayList<>();
			if (!isAtEnd() && peek() == ']') {
				advance();
				return new JsonArray(Collections.unmodifiableList(elements));
			}
			while (true) {
				elements.add(parseValue());
				skipWhitespace();
				if (isAtEnd()) {
					throw error("Unterminated JSON array: expected ',' or ']'");
				}
				final char sep = peek();
				if (sep == ',') {
					advance();
				} else if (sep == ']') {
					advance();
					return new JsonArray(
							Collections.unmodifiableList(elements));
				} else {
					throw error("Expected ',' or ']' in JSON array, found '"
							+ sep + "'");
				}
			}
		} finally {
			depth--;
		}
	}

	private String parseString() {
		advance(); // consume opening '"'
		final StringBuilder out = new StringBuilder();
		while (!isAtEnd()) {
			final char ch = peek();
			if (ch < 0x20) {
				throw error("Unescaped control character 0x"
						+ Integer.toHexString(ch) + " inside JSON string");
			}
			advance();
			if (ch == '"') {
				return out.toString();
			}
			if (ch == '\\') {
				if (isAtEnd()) {
					throw error("Unterminated escape sequence in JSON string");
				}
				final char esc = advance();
				switch (esc) {
				case '"' -> out.append('"');
				case '\\' -> out.append('\\');
				case '/' -> out.append('/');
				case 'b' -> out.append('\b');
				case 'f' -> out.append('\f');
				case 'n' -> out.append('\n');
				case 'r' -> out.append('\r');
				case 't' -> out.append('\t');
				case 'u' -> out.append(parseUnicodeEscape());
				default -> throw error("Invalid escape sequence '\\" + esc
						+ "' in JSON string");
				}
			} else {
				out.append(ch);
			}
		}
		throw error("Unterminated JSON string");
	}

	private char parseUnicodeEscape() {
		int codeUnit = 0;
		for (int i = 0; i < 4; i++) {
			if (isAtEnd()) {
				throw error("Truncated unicode escape sequence in JSON string");
			}
			final char ch = advance();
			final int digit = asciiHexDigit(ch);
			if (digit < 0) {
				throw error("Invalid hex digit '" + ch
						+ "' in unicode escape sequence");
			}
			codeUnit = (codeUnit << 4) | digit;
		}
		return (char) codeUnit;
	}

	private static int asciiHexDigit(final char ch) {
		if (ch >= '0' && ch <= '9') {
			return ch - '0';
		}
		if (ch >= 'a' && ch <= 'f') {
			return ch - 'a' + 10;
		}
		if (ch >= 'A' && ch <= 'F') {
			return ch - 'A' + 10;
		}
		return -1;
	}

	private JsonNode parseLiteral(final String expected, final JsonNode node) {
		for (int i = 0; i < expected.length(); i++) {
			if (isAtEnd()) {
				throw error(
						"Truncated JSON literal, expected '" + expected + "'");
			}
			final char ch = advance();
			if (ch != expected.charAt(i)) {
				throw error(
						"Invalid JSON literal, expected '" + expected + "'");
			}
		}
		return node;
	}

	private JsonNumber parseNumber() {
		final int start = pos;
		if (peek() == '-') {
			advance();
			if (isAtEnd()) {
				throw error("Truncated JSON number after '-'");
			}
		}
		if (peek() == '0') {
			advance();
			if (!isAtEnd() && isDigit(peek())) {
				throw error("Leading zeros are not allowed in JSON numbers");
			}
		} else if (isDigit1To9(peek())) {
			advance();
			while (!isAtEnd() && isDigit(peek())) {
				advance();
			}
		} else {
			throw error("Invalid JSON number at '" + peek() + "'");
		}
		boolean integer = true;
		if (!isAtEnd() && peek() == '.') {
			integer = false;
			advance();
			if (isAtEnd() || !isDigit(peek())) {
				throw error(
						"Expected digit after decimal point in JSON number");
			}
			while (!isAtEnd() && isDigit(peek())) {
				advance();
			}
		}
		if (!isAtEnd() && (peek() == 'e' || peek() == 'E')) {
			integer = false;
			advance();
			if (!isAtEnd() && (peek() == '+' || peek() == '-')) {
				advance();
			}
			if (isAtEnd() || !isDigit(peek())) {
				throw error("Expected digit in JSON number exponent");
			}
			while (!isAtEnd() && isDigit(peek())) {
				advance();
			}
		}
		return new JsonNumber(input.substring(start, pos), integer);
	}

	private void enterContainer() {
		depth++;
		if (depth > MAX_DEPTH) {
			throw error("JSON nesting depth exceeds maximum of " + MAX_DEPTH);
		}
	}

	private void skipWhitespace() {
		while (!isAtEnd()) {
			final char ch = peek();
			if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
				advance();
			} else {
				break;
			}
		}
	}

	private boolean isAtEnd() {
		return pos >= input.length();
	}

	private char peek() {
		return input.charAt(pos);
	}

	private char advance() {
		final char ch = input.charAt(pos++);
		if (ch == '\n') {
			line++;
			col = 1;
		} else {
			col++;
		}
		return ch;
	}

	private static boolean isDigit(final char ch) {
		return ch >= '0' && ch <= '9';
	}

	private static boolean isDigit1To9(final char ch) {
		return ch >= '1' && ch <= '9';
	}

	private ItfTraceException error(final String message) {
		return new ItfTraceException(
				message + " at line " + line + ", column " + col);
	}

	sealed interface JsonNode permits JsonObject, JsonArray, JsonString,
			JsonNumber, JsonBool, JsonNull {
	}

	record JsonObject(Map<String, JsonNode> fields) implements JsonNode {
	}

	record JsonArray(List<JsonNode> elements) implements JsonNode {
	}

	record JsonString(String value) implements JsonNode {
	}

	record JsonNumber(String raw, boolean integer) implements JsonNode {
		BigInteger toBigInteger() {
			return new BigInteger(raw);
		}
	}

	enum JsonBool implements JsonNode {
		TRUE(true), FALSE(false);

		final boolean value;

		JsonBool(final boolean value) {
			this.value = value;
		}
	}

	enum JsonNull implements JsonNode {
		INSTANCE
	}

}
