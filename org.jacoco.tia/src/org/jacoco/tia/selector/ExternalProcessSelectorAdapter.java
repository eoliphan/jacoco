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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import org.jacoco.tia.ClassEvidence;
import org.jacoco.tia.MethodId;
import org.jacoco.tia.ReconciledInvocationEvidence;

/**
 * {@link ExternalSelectorAdapter} bridging JaCoCo TIA execution evidence to an
 * external selector process over a versioned UTF-8 stdin/stdout protocol
 * (ADR-0005).
 *
 * <p>
 * When no command is configured, the executable cannot be launched, the process
 * times out or exits non-zero, or the selector's reported version does not
 * match {@link ExternalSelectorConfig#pinnedVersion()}, this adapter returns an
 * explicit unavailable result so the comparison harness reports a visible skip
 * with no passing selection result.
 * </p>
 */
public final class ExternalProcessSelectorAdapter
		implements ExternalSelectorAdapter {

	/** Adapter identifier recorded in {@link SelectorProvenance}. */
	public static final String ADAPTER_ID = "external-process";

	private static final String PROTOCOL_VERSION = "1";
	private static final String VERSION_PREFIX = "VERSION=";
	private static final String SELECTED_PREFIX = "SELECTED=";

	private final ExternalSelectorConfig config;
	private final CommandExecutor executor;

	/**
	 * Seam for executing the external selector command.
	 */
	@FunctionalInterface
	public interface CommandExecutor {

		/**
		 * Executes the given command with UTF-8 stdin payload and timeout.
		 *
		 * @param command
		 *            command line tokens
		 * @param stdin
		 *            UTF-8 request payload
		 * @param timeoutMillis
		 *            timeout in milliseconds
		 * @return process execution outcome
		 * @throws IOException
		 *             if the process cannot be started or I/O fails
		 * @throws InterruptedException
		 *             if waiting for the process is interrupted
		 */
		CommandOutcome execute(List<String> command, String stdin,
				long timeoutMillis) throws IOException, InterruptedException;
	}

	/**
	 * Raw outcome returned by a {@link CommandExecutor}.
	 *
	 * @param exitCode
	 *            process exit code (ignored when {@code timedOut} is
	 *            {@code true})
	 * @param stdout
	 *            captured UTF-8 standard output
	 * @param stderr
	 *            captured UTF-8 standard error
	 * @param timedOut
	 *            {@code true} when execution exceeded the configured timeout
	 */
	public record CommandOutcome(int exitCode, String stdout, String stderr,
			boolean timedOut) {

		/**
		 * Validates non-null output strings.
		 */
		public CommandOutcome {
			Objects.requireNonNull(stdout, "stdout must not be null");
			Objects.requireNonNull(stderr, "stderr must not be null");
		}
	}

	/**
	 * Creates an adapter backed by {@link ProcessBuilder}.
	 *
	 * @param config
	 *            external selector configuration
	 */
	public ExternalProcessSelectorAdapter(final ExternalSelectorConfig config) {
		this(config, ExternalProcessSelectorAdapter::executeProcess);
	}

	/**
	 * Creates an adapter with a custom {@link CommandExecutor}.
	 *
	 * @param config
	 *            external selector configuration
	 * @param executor
	 *            command executor seam
	 */
	public ExternalProcessSelectorAdapter(final ExternalSelectorConfig config,
			final CommandExecutor executor) {
		this.config = Objects.requireNonNull(config, "config must not be null");
		this.executor = Objects.requireNonNull(executor,
				"executor must not be null");
	}

	@Override
	public SelectorAvailability checkAvailability() {
		if (config.command().isEmpty()) {
			return SelectorAvailability.unavailable(provenance(null),
					"External selector command is not configured ("
							+ ExternalSelectorConfig.PROP_COMMAND + ")");
		}
		final String payload = encodeVersionRequest();
		final CommandOutcome outcome;
		try {
			outcome = executor.execute(config.command(), payload,
					config.timeoutMillis());
		} catch (final IOException e) {
			return SelectorAvailability.unavailable(provenance(null),
					"Failed to launch external selector: " + e.getMessage());
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			return SelectorAvailability.unavailable(provenance(null),
					"External selector availability check interrupted: "
							+ e.getMessage());
		}
		final String failure = checkOutcomeFailure(outcome);
		if (failure != null) {
			return SelectorAvailability.unavailable(provenance(null), failure);
		}
		final ParsedResponse parsed = parseResponse(outcome.stdout());
		if (parsed.observedVersion == null) {
			return SelectorAvailability.unavailable(provenance(null),
					"External selector did not report a VERSION line");
		}
		final SelectorProvenance observed = provenance(parsed.observedVersion);
		if (!observed.matchesPinnedVersion()) {
			return SelectorAvailability.unavailable(observed,
					"External selector version mismatch: pinned="
							+ config.pinnedVersion() + ", observed="
							+ parsed.observedVersion);
		}
		return SelectorAvailability.available(observed);
	}

	@Override
	public SelectionResult selectTests(final SelectionRequest request) {
		Objects.requireNonNull(request, "request must not be null");
		if (config.command().isEmpty()) {
			return SelectionResult.unavailable(provenance(null),
					"External selector command is not configured ("
							+ ExternalSelectorConfig.PROP_COMMAND + ")");
		}
		final String payload = encodeSelectRequest(request);
		final CommandOutcome outcome;
		try {
			outcome = executor.execute(config.command(), payload,
					config.timeoutMillis());
		} catch (final IOException e) {
			return SelectionResult.unavailable(provenance(null),
					"Failed to launch external selector: " + e.getMessage());
		} catch (final InterruptedException e) {
			Thread.currentThread().interrupt();
			return SelectionResult.unavailable(provenance(null),
					"External selector invocation interrupted: "
							+ e.getMessage());
		}
		final String failure = checkOutcomeFailure(outcome);
		if (failure != null) {
			return SelectionResult.unavailable(provenance(null), failure);
		}
		final ParsedResponse parsed = parseResponse(outcome.stdout());
		if (parsed.observedVersion == null) {
			return SelectionResult.unavailable(provenance(null),
					"External selector did not report a VERSION line");
		}
		final SelectorProvenance observed = provenance(parsed.observedVersion);
		if (!observed.matchesPinnedVersion()) {
			return SelectionResult.unavailable(observed,
					"External selector version mismatch: pinned="
							+ config.pinnedVersion() + ", observed="
							+ parsed.observedVersion);
		}
		return SelectionResult.selected(observed, parsed.selectedInvocations);
	}

	private SelectorProvenance provenance(final String observedVersion) {
		return new SelectorProvenance(config.selectorName(),
				config.pinnedVersion(), observedVersion, config.configuration(),
				ADAPTER_ID);
	}

	private String checkOutcomeFailure(final CommandOutcome outcome) {
		if (outcome.timedOut()) {
			return "External selector timed out after " + config.timeoutMillis()
					+ " ms";
		}
		if (outcome.exitCode() != 0) {
			final String stderrTrimmed = outcome.stderr().trim();
			return "External selector failed with exit code "
					+ outcome.exitCode()
					+ (stderrTrimmed.isEmpty() ? "" : ": " + stderrTrimmed);
		}
		return null;
	}

	private String encodeVersionRequest() {
		final StringBuilder sb = new StringBuilder();
		appendHeader(sb, "VERSION");
		return sb.toString();
	}

	private String encodeSelectRequest(final SelectionRequest request) {
		final StringBuilder sb = new StringBuilder();
		appendHeader(sb, "SELECT");
		sb.append("CORPUS_ID=").append(request.corpusScope().corpusId())
				.append('\n');
		sb.append("REVISION=").append(request.corpusScope().revision())
				.append('\n');
		sb.append("MUTANT_ID=").append(request.mutant().mutantId())
				.append('\n');
		for (final ChangedTarget target : request.mutant().changedTargets()) {
			sb.append("CHANGED_TARGET\t").append(target.className())
					.append('\t').append(target.memberName()).append('\t')
					.append(target.memberDescriptor()).append('\t')
					.append(formatLines(target.changedLines())).append('\n');
		}
		for (final ReconciledInvocationEvidence inv : request.baselineEvidence()
				.invocations().values()) {
			final String invId = inv.invocationId();
			sb.append("INVOCATION\t").append(invId).append('\t')
					.append(inv.completeness().name()).append('\n');
			appendMethodBucket(sb, "DIRECT_METHOD", invId,
					inv.directClassEvidence());
			appendMethodBucket(sb, "SHARED_METHOD", invId,
					inv.sharedClassEvidence());
			appendMethodBucket(sb, "UNRESOLVED_METHOD", invId,
					inv.unresolvedClassEvidence());
			appendEnteredMethods(sb, invId, inv.effectiveClassEvidence());
			appendInlineFragments(sb, invId, inv.effectiveHitFragments());
		}
		return sb.toString();
	}

	private void appendHeader(final StringBuilder sb, final String op) {
		sb.append("PROTOCOL=").append(PROTOCOL_VERSION).append('\n');
		sb.append("OP=").append(op).append('\n');
		sb.append("SELECTOR_NAME=").append(config.selectorName()).append('\n');
		sb.append("PINNED_VERSION=").append(config.pinnedVersion())
				.append('\n');
		for (final Map.Entry<String, String> entry : config.configuration()
				.entrySet()) {
			sb.append("CONFIG\t").append(entry.getKey()).append('\t')
					.append(entry.getValue()).append('\n');
		}
	}

	private static void appendMethodBucket(final StringBuilder sb,
			final String tag, final String invocationId,
			final Map<?, ClassEvidence> bucket) {
		for (final ClassEvidence ce : bucket.values()) {
			for (final MethodId method : ce.hitMethods()) {
				sb.append(tag).append('\t').append(invocationId).append('\t')
						.append(ce.className()).append('\t')
						.append(method.name()).append('\t')
						.append(method.descriptor()).append('\n');
			}
		}
	}

	private static void appendEnteredMethods(final StringBuilder sb,
			final String invocationId,
			final Map<?, ClassEvidence> effectiveBucket) {
		for (final ClassEvidence ce : effectiveBucket.values()) {
			for (final MethodId method : ce.enteredMethods()) {
				sb.append("ENTERED_METHOD\t").append(invocationId).append('\t')
						.append(ce.className()).append('\t')
						.append(method.name()).append('\t')
						.append(method.descriptor()).append('\n');
			}
		}
	}

	private static void appendInlineFragments(final StringBuilder sb,
			final String invocationId,
			final Map<String, Set<Integer>> fragments) {
		for (final Map.Entry<String, Set<Integer>> entry : fragments
				.entrySet()) {
			if (!entry.getValue().isEmpty()) {
				sb.append("INLINE_FRAGMENT\t").append(invocationId).append('\t')
						.append(entry.getKey()).append('\t')
						.append(formatLines(entry.getValue())).append('\n');
			}
		}
	}

	private static String formatLines(final Set<Integer> lines) {
		final StringJoiner joiner = new StringJoiner(",");
		for (final Integer line : new TreeSet<>(lines)) {
			joiner.add(line.toString());
		}
		return joiner.toString();
	}

	private static ParsedResponse parseResponse(final String stdout) {
		String observedVersion = null;
		final Set<String> selected = new LinkedHashSet<>();
		for (final String rawLine : stdout.split("\\R")) {
			final String line = rawLine.trim();
			if (line.startsWith(VERSION_PREFIX)) {
				final String ver = line.substring(VERSION_PREFIX.length())
						.trim();
				if (!ver.isEmpty()) {
					observedVersion = ver;
				}
			} else if (line.startsWith(SELECTED_PREFIX)) {
				final String invId = line.substring(SELECTED_PREFIX.length())
						.trim();
				if (!invId.isEmpty()) {
					selected.add(invId);
				}
			}
		}
		return new ParsedResponse(observedVersion, selected);
	}

	private static CommandOutcome executeProcess(final List<String> command,
			final String stdin, final long timeoutMillis)
			throws IOException, InterruptedException {
		final Process process = new ProcessBuilder(command).start();
		final ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
		final ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
		final Thread stdoutReader = startStreamDrainer(process.getInputStream(),
				stdoutBuf);
		final Thread stderrReader = startStreamDrainer(process.getErrorStream(),
				stderrBuf);
		try (OutputStream out = process.getOutputStream()) {
			out.write(stdin.getBytes(StandardCharsets.UTF_8));
			out.flush();
		} catch (final IOException ignored) {
			// Process may exit before reading all stdin; exit code and stderr
			// will capture the error.
		}
		final boolean finished = process.waitFor(timeoutMillis,
				TimeUnit.MILLISECONDS);
		if (!finished) {
			process.destroyForcibly();
			process.waitFor(5, TimeUnit.SECONDS);
		}
		stdoutReader.join(5000L);
		stderrReader.join(5000L);
		final int exitCode = finished ? process.exitValue() : -1;
		return new CommandOutcome(exitCode,
				stdoutBuf.toString(StandardCharsets.UTF_8),
				stderrBuf.toString(StandardCharsets.UTF_8), !finished);
	}

	private static Thread startStreamDrainer(final InputStream in,
			final ByteArrayOutputStream out) {
		final Thread thread = new Thread(() -> {
			final byte[] buffer = new byte[4096];
			try (InputStream stream = in) {
				int read;
				while ((read = stream.read(buffer)) != -1) {
					out.write(buffer, 0, read);
				}
			} catch (final IOException ignored) {
				// Stream closed on process termination.
			}
		});
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

	private record ParsedResponse(String observedVersion,
			Set<String> selectedInvocations) {
	}

}
