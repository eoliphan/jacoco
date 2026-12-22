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
package org.jacoco.doc.coverage;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Verifies per-package coverage rules against an aggregated JaCoCo XML report.
 */
public final class AggregateCoverageVerifier {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private AggregateCoverageVerifier() {
	}

	/**
	 * Result of verifying an aggregate coverage XML report.
	 */
	public static final class VerificationResult {

		private final List<String> lines;
		private final List<String> failures;

		VerificationResult(final List<String> lines,
				final List<String> failures) {
			this.lines = Collections
					.unmodifiableList(new ArrayList<String>(lines));
			this.failures = Collections
					.unmodifiableList(new ArrayList<String>(failures));
		}

		public boolean isPassed() {
			return failures.isEmpty();
		}

		public List<String> getFailures() {
			return failures;
		}

		public String formatSummary() {
			final StringBuilder sb = new StringBuilder();
			for (final String line : lines) {
				sb.append(line).append('\n');
			}
			for (final String failure : failures) {
				sb.append(failure).append('\n');
			}
			return sb.toString();
		}
	}

	private static final class Counter {
		long missed;
		long covered;

		Counter(final long missed, final long covered) {
			this.missed = missed;
			this.covered = covered;
		}

		long total() {
			return missed + covered;
		}

		String formatPercent() {
			final BigDecimal ratio = BigDecimal.valueOf(covered)
					.multiply(HUNDRED).divide(BigDecimal.valueOf(total()), 2,
							RoundingMode.HALF_UP);
			return String.format(Locale.ROOT, "%.2f%% (%d/%d)",
					Double.valueOf(ratio.doubleValue()), Long.valueOf(covered),
					Long.valueOf(total()));
		}
	}

	public static void main(final String[] args) throws IOException {
		final int exitCode = run(args, System.out, System.err);
		if (exitCode != 0) {
			throw new IllegalStateException(
					"Aggregate self-coverage verification failed (see output above)");
		}
	}

	public static int run(final String[] args, final PrintStream out,
			final PrintStream err) throws IOException {
		Path reportPath = null;
		Path configPath = null;
		Path summaryOut = null;
		final List<String> overrides = new ArrayList<String>();
		for (int i = 0; i < args.length; i++) {
			final String arg = args[i];
			if (arg == null) {
				err.println("Null argument at index " + i);
				return 1;
			}
			if ("--report".equals(arg) && i + 1 < args.length) {
				reportPath = requirePathArg(arg, args[++i]);
			} else if (arg.startsWith("--report=")) {
				reportPath = requirePathArg("--report",
						arg.substring("--report=".length()));
			} else if ("--config".equals(arg) && i + 1 < args.length) {
				configPath = requirePathArg(arg, args[++i]);
			} else if (arg.startsWith("--config=")) {
				configPath = requirePathArg("--config",
						arg.substring("--config=".length()));
			} else if ("--summary-out".equals(arg) && i + 1 < args.length) {
				final String val = args[++i];
				if (val != null && !val.trim().isEmpty()) {
					summaryOut = Paths.get(val);
				}
			} else if (arg.startsWith("--summary-out=")) {
				final String val = arg.substring("--summary-out=".length());
				if (!val.trim().isEmpty()) {
					summaryOut = Paths.get(val);
				}
			} else if ("--override".equals(arg) && i + 1 < args.length) {
				overrides.add(args[++i]);
			} else if (arg.startsWith("--override=")) {
				overrides.add(arg.substring("--override=".length()));
			} else {
				err.println("Unknown or incomplete argument: " + arg);
				return 1;
			}
		}
		if (reportPath == null || configPath == null) {
			err.println(
					"Usage: AggregateCoverageVerifier --report <jacoco.xml> --config <thresholds.properties> [--summary-out <file>] [--override <pkg:COUNTER=value>]");
			return 1;
		}
		final VerificationResult result;
		try {
			result = verify(reportPath, configPath, overrides);
		} catch (final IllegalArgumentException e) {
			err.println("FAIL config: " + e.getMessage());
			return 1;
		}
		final String summary = result.formatSummary();
		if (summaryOut != null) {
			final Path parent = summaryOut.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			Files.write(summaryOut, summary.getBytes(StandardCharsets.UTF_8));
		}
		if (result.isPassed()) {
			out.print(summary);
			return 0;
		}
		err.print(summary);
		return 1;
	}

	public static VerificationResult verify(final Path reportPath,
			final Path configPath, final List<String> overrides)
			throws IOException {
		if (configPath == null || !Files.isRegularFile(configPath)) {
			return new VerificationResult(Collections.<String> emptyList(),
					Collections.singletonList(
							"FAIL config: threshold configuration not found: "
									+ configPath));
		}
		final Properties props = new Properties();
		try (InputStream in = Files.newInputStream(configPath)) {
			props.load(in);
		}
		final List<String> configuredPackages = parsePackageList(
				props.getProperty("packages", ""));
		if (configuredPackages.isEmpty()) {
			return new VerificationResult(Collections.<String> emptyList(),
					Collections.singletonList(
							"FAIL config: no expected packages configured in "
									+ configPath));
		}
		applyOverrides(props, configuredPackages, overrides);
		if (reportPath == null || !Files.isRegularFile(reportPath)) {
			return new VerificationResult(Collections.<String> emptyList(),
					Collections.singletonList(
							"FAIL report: aggregate coverage XML report not found: "
									+ reportPath));
		}
		final Map<String, Map<String, Counter>> packages;
		try {
			packages = parseReport(reportPath);
		} catch (final IOException e) {
			return new VerificationResult(Collections.<String> emptyList(),
					Collections
							.singletonList("FAIL report: " + e.getMessage()));
		}
		final List<String> summary = new ArrayList<String>();
		final List<String> failures = new ArrayList<String>();

		for (final String pkg : configuredPackages) {
			final Map<String, Counter> counters = packages.get(pkg);
			if (counters == null) {
				failures.add("FAIL " + pkg
						+ ": missing from aggregate coverage report");
				continue;
			}
			final String lineRule = props
					.getProperty("package." + pkg + ".LINE");
			final String branchRule = props
					.getProperty("package." + pkg + ".BRANCH");
			final String lineDesc = evaluateCounter(pkg, "LINE", lineRule,
					counters, failures);
			final String branchDesc = evaluateCounter(pkg, "BRANCH", branchRule,
					counters, failures);
			summary.add(
					pkg + " | LINE: " + lineDesc + " | BRANCH: " + branchDesc);
		}

		return new VerificationResult(summary, failures);
	}

	private static List<String> parsePackageList(final String packagesProp) {
		final List<String> result = new ArrayList<String>();
		for (final String rawPkg : packagesProp.split(",")) {
			final String pkg = rawPkg.trim();
			if (!pkg.isEmpty()) {
				result.add(pkg);
			}
		}
		return result;
	}

	private static Path requirePathArg(final String flag, final String value) {
		if (value == null || value.trim().isEmpty()) {
			return null;
		}
		return Paths.get(value);
	}

	private static void applyOverrides(final Properties props,
			final List<String> configuredPackages,
			final List<String> overrides) {
		if (overrides == null) {
			return;
		}
		for (final String raw : overrides) {
			if (raw == null || raw.trim().isEmpty()) {
				continue;
			}
			for (final String entry : raw.split(",")) {
				final String trimmed = entry.trim();
				if (trimmed.isEmpty()) {
					continue;
				}
				final int eqIdx = trimmed.indexOf('=');
				final int colonIdx = trimmed.indexOf(':');
				if (colonIdx <= 0 || eqIdx <= colonIdx + 1
						|| eqIdx >= trimmed.length() - 1) {
					throw new IllegalArgumentException(
							"Invalid threshold override (expected <package>:<LINE|BRANCH>=<value>): "
									+ trimmed);
				}
				final String pkg = trimmed.substring(0, colonIdx).trim();
				final String counter = trimmed.substring(colonIdx + 1, eqIdx)
						.trim();
				final String value = trimmed.substring(eqIdx + 1).trim();
				if (!configuredPackages.contains(pkg)) {
					throw new IllegalArgumentException(
							"Unknown package in override (not listed in packages): "
									+ pkg);
				}
				if (!"LINE".equals(counter) && !"BRANCH".equals(counter)) {
					throw new IllegalArgumentException(
							"Unsupported counter type in override (expected LINE or BRANCH): "
									+ counter);
				}
				props.setProperty("package." + pkg + "." + counter, value);
			}
		}
	}

	private static String evaluateCounter(final String pkg,
			final String counterType, final String rule,
			final Map<String, Counter> counters, final List<String> failures) {
		if (rule == null || rule.trim().isEmpty()) {
			failures.add("FAIL " + pkg + " " + counterType
					+ ": missing rule in threshold configuration");
			return "MISSING RULE";
		}
		final String trimmedRule = rule.trim();
		final Counter counter = counters.get(counterType);
		if ("branchless".equals(trimmedRule)) {
			if (!"BRANCH".equals(counterType)) {
				failures.add("FAIL " + pkg + " " + counterType
						+ ": 'branchless' rule is only valid for BRANCH");
				return "INVALID RULE";
			}
			if (counter == null || counter.total() == 0) {
				return "N/A (branchless)";
			}
			return counter.formatPercent() + " (recorded)";
		}
		if (counter == null || counter.total() <= 0) {
			failures.add("FAIL " + pkg + " " + counterType
					+ ": missing required counter data");
			return "MISSING";
		}
		if ("record".equals(trimmedRule)) {
			return counter.formatPercent() + " (recorded)";
		}
		final BigDecimal required;
		try {
			required = new BigDecimal(trimmedRule);
		} catch (final NumberFormatException e) {
			failures.add("FAIL " + pkg + " " + counterType
					+ ": invalid threshold '" + trimmedRule + "'");
			return "INVALID RULE";
		}
		if (required.compareTo(BigDecimal.ZERO) < 0
				|| required.compareTo(HUNDRED) > 0) {
			failures.add("FAIL " + pkg + " " + counterType
					+ ": threshold out of range [0, 100]: " + required);
			return "INVALID RULE";
		}
		final BigDecimal lhs = BigDecimal.valueOf(counter.covered)
				.multiply(HUNDRED);
		final BigDecimal rhs = required
				.multiply(BigDecimal.valueOf(counter.total()));
		if (lhs.compareTo(rhs) < 0) {
			failures.add("FAIL " + pkg + " " + counterType + ": observed "
					+ counter.formatPercent() + " < required " + required
					+ "%");
		}
		return counter.formatPercent() + " (min " + required + "%)";
	}

	private static Map<String, Map<String, Counter>> parseReport(
			final Path reportPath) throws IOException {
		try {
			final DocumentBuilderFactory factory = DocumentBuilderFactory
					.newInstance();
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setFeature(
					"http://xml.org/sax/features/external-general-entities",
					false);
			factory.setFeature(
					"http://xml.org/sax/features/external-parameter-entities",
					false);
			factory.setFeature(
					"http://apache.org/xml/features/nonvalidating/load-external-dtd",
					false);
			factory.setXIncludeAware(false);
			factory.setExpandEntityReferences(false);
			final DocumentBuilder builder = factory.newDocumentBuilder();
			builder.setEntityResolver(new EntityResolver() {
				@Override
				public InputSource resolveEntity(final String publicId,
						final String systemId) {
					return new InputSource(new StringReader(""));
				}
			});
			builder.setErrorHandler(new ErrorHandler() {
				@Override
				public void warning(final SAXParseException e) {
					// ignore warnings
				}

				@Override
				public void error(final SAXParseException e)
						throws SAXException {
					throw e;
				}

				@Override
				public void fatalError(final SAXParseException e)
						throws SAXException {
					throw e;
				}
			});
			final Document doc;
			try (InputStream in = Files.newInputStream(reportPath)) {
				doc = builder.parse(in);
			}
			final Element root = doc.getDocumentElement();
			if (root == null || !"report".equals(root.getTagName())) {
				throw new IOException(
						"Expected <report> root element in aggregate coverage report: "
								+ reportPath);
			}
			final Map<String, Map<String, Counter>> result = new LinkedHashMap<String, Map<String, Counter>>();
			collectPackages(root, result);
			return result;
		} catch (final IOException e) {
			throw e;
		} catch (final Exception e) {
			throw new IOException("Failed to parse aggregate report: "
					+ reportPath + ": " + e.getMessage(), e);
		}
	}

	private static void collectPackages(final Element parent,
			final Map<String, Map<String, Counter>> result) {
		final NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			final Node node = children.item(i);
			if (node.getNodeType() != Node.ELEMENT_NODE) {
				continue;
			}
			final Element element = (Element) node;
			final String tag = element.getTagName();
			if ("group".equals(tag)) {
				collectPackages(element, result);
			} else if ("package".equals(tag)) {
				final String name = element.getAttribute("name").replace('/',
						'.');
				Map<String, Counter> counters = result.get(name);
				if (counters == null) {
					counters = new LinkedHashMap<String, Counter>();
					result.put(name, counters);
				}
				readDirectCounters(element, counters);
			}
		}
	}

	private static void readDirectCounters(final Element pkgElement,
			final Map<String, Counter> counters) {
		final NodeList children = pkgElement.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			final Node node = children.item(i);
			if (node.getNodeType() != Node.ELEMENT_NODE) {
				continue;
			}
			final Element element = (Element) node;
			if (!"counter".equals(element.getTagName())) {
				continue;
			}
			final String type = element.getAttribute("type");
			final long missed = Long.parseLong(element.getAttribute("missed"));
			final long covered = Long
					.parseLong(element.getAttribute("covered"));
			if (missed < 0 || covered < 0) {
				throw new IllegalArgumentException(
						"Negative counter values (" + type + ": missed="
								+ missed + ", covered=" + covered + ")");
			}
			final Counter existing = counters.get(type);
			if (existing == null) {
				counters.put(type, new Counter(missed, covered));
			} else {
				existing.missed += missed;
				existing.covered += covered;
			}
		}
	}

}
