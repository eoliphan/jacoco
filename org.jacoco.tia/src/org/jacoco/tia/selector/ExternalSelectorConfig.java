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
package org.jacoco.tia.selector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Configuration for {@link ExternalProcessSelectorAdapter}, recording the
 * selector name, pinned version, launch command, selector-specific settings,
 * and execution timeout.
 *
 * @param selectorName
 *            logical name of the external selector
 * @param pinnedVersion
 *            expected pinned selector version
 * @param command
 *            immutable command line tokens (empty when no external selector is
 *            configured)
 * @param configuration
 *            immutable sorted map of recorded selector configuration properties
 * @param timeoutMillis
 *            per-invocation timeout in milliseconds (must be positive)
 */
public record ExternalSelectorConfig(String selectorName, String pinnedVersion,
		List<String> command, Map<String, String> configuration,
		long timeoutMillis) {

	/** System property key for the selector name. */
	public static final String PROP_NAME = "tia.selector.name";
	/** System property key for the pinned selector version. */
	public static final String PROP_VERSION = "tia.selector.version";
	/** System property key for the external selector executable path. */
	public static final String PROP_COMMAND = "tia.selector.command";
	/** System property key for comma-separated selector command arguments. */
	public static final String PROP_ARGS = "tia.selector.args";
	/** System property prefix for recorded selector configuration entries. */
	public static final String PROP_CONFIG_PREFIX = "tia.selector.config.";
	/** System property key for per-invocation timeout in milliseconds. */
	public static final String PROP_TIMEOUT_MILLIS = "tia.selector.timeoutMillis";

	private static final String DEFAULT_NAME = "external-selector";
	private static final String DEFAULT_VERSION = "unpinned";
	private static final long DEFAULT_TIMEOUT_MILLIS = 30_000L;

	/**
	 * Validates all fields and copies collections defensively.
	 */
	public ExternalSelectorConfig {
		Objects.requireNonNull(selectorName, "selectorName must not be null");
		Objects.requireNonNull(pinnedVersion, "pinnedVersion must not be null");
		Objects.requireNonNull(command, "command must not be null");
		Objects.requireNonNull(configuration, "configuration must not be null");
		if (selectorName.isBlank()) {
			throw new IllegalArgumentException(
					"selectorName must not be blank");
		}
		if (pinnedVersion.isBlank()) {
			throw new IllegalArgumentException(
					"pinnedVersion must not be blank");
		}
		if (timeoutMillis <= 0L) {
			throw new IllegalArgumentException(
					"timeoutMillis must be positive: " + timeoutMillis);
		}
		command = List.copyOf(command);
		for (final String token : command) {
			if (token.isBlank()) {
				throw new IllegalArgumentException(
						"command must not contain blank entries");
			}
		}
		final Map<String, String> sorted = new TreeMap<>();
		for (final Map.Entry<String, String> entry : configuration.entrySet()) {
			Objects.requireNonNull(entry.getKey(),
					"configuration key must not be null");
			Objects.requireNonNull(entry.getValue(),
					"configuration value must not be null");
			if (entry.getKey().isBlank()) {
				throw new IllegalArgumentException(
						"configuration key must not be blank");
			}
			sorted.put(entry.getKey(), entry.getValue());
		}
		configuration = Collections.unmodifiableMap(sorted);
	}

	/**
	 * Parses an {@link ExternalSelectorConfig} from standard properties (for
	 * example {@link System#getProperties()}).
	 *
	 * @param properties
	 *            properties source
	 * @return parsed configuration
	 */
	public static ExternalSelectorConfig fromProperties(
			final Properties properties) {
		Objects.requireNonNull(properties, "properties must not be null");
		final String name = nonBlankOrDefault(properties.getProperty(PROP_NAME),
				DEFAULT_NAME);
		final String version = nonBlankOrDefault(
				properties.getProperty(PROP_VERSION), DEFAULT_VERSION);
		final String commandBin = properties.getProperty(PROP_COMMAND);
		final List<String> commandTokens = new ArrayList<>();
		if (commandBin != null && !commandBin.isBlank()) {
			commandTokens.add(commandBin.trim());
			final String argsProp = properties.getProperty(PROP_ARGS);
			if (argsProp != null && !argsProp.isBlank()) {
				for (final String arg : argsProp.split(",")) {
					if (!arg.isBlank()) {
						commandTokens.add(arg.trim());
					}
				}
			}
		}

		final Map<String, String> selectorConfig = new TreeMap<>();
		for (final String key : properties.stringPropertyNames()) {
			if (key.startsWith(PROP_CONFIG_PREFIX)) {
				final String subKey = key
						.substring(PROP_CONFIG_PREFIX.length());
				if (!subKey.isBlank()) {
					selectorConfig.put(subKey, properties.getProperty(key));
				}
			}
		}

		final long timeoutMillis;
		final String timeoutProp = properties.getProperty(PROP_TIMEOUT_MILLIS);
		if (timeoutProp == null || timeoutProp.isBlank()) {
			timeoutMillis = DEFAULT_TIMEOUT_MILLIS;
		} else {
			try {
				timeoutMillis = Long.parseLong(timeoutProp.trim());
			} catch (final NumberFormatException e) {
				throw new IllegalArgumentException(
						"Invalid " + PROP_TIMEOUT_MILLIS + ": " + timeoutProp,
						e);
			}
		}

		return new ExternalSelectorConfig(name, version, commandTokens,
				selectorConfig, timeoutMillis);
	}

	private static String nonBlankOrDefault(final String value,
			final String fallback) {
		if (value == null || value.isBlank()) {
			return fallback;
		}
		return value.trim();
	}

}
