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
package org.jacoco.tia.mutation;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Test-only harness double process used exclusively by
 * {@link MutationSelectionHarnessIntegrationTest} to verify
 * {@link org.jacoco.tia.selector.ExternalProcessSelectorAdapter} protocol
 * plumbing, pinned-version checks, static-vs-runtime separation, and
 * planted-miss failure reporting across an OS process boundary.
 *
 * <p>
 * This class is a test harness fixture and is NOT an external selector
 * implementation.
 * </p>
 */
public final class TestHarnessSelectorProcess {

	private TestHarnessSelectorProcess() {
	}

	public static void main(final String[] args) throws Exception {
		String reportedVersion = "harness-stub-1.0.0";
		boolean includeStaticConstants = true;
		final Set<String> plantedOmissions = new LinkedHashSet<>();

		for (final String arg : args) {
			if (arg.startsWith("--version=")) {
				reportedVersion = arg.substring("--version=".length());
			} else if ("--runtime-only".equals(arg)) {
				includeStaticConstants = false;
			} else if (arg.startsWith("--omit-method=")) {
				plantedOmissions.add(arg.substring("--omit-method=".length()));
			}
		}

		String op = "";
		final List<Target> targets = new ArrayList<>();
		final Set<String> allInvocations = new LinkedHashSet<>();
		final Map<String, Set<String>> methodsByInvocation = new LinkedHashMap<>();
		final Map<String, Map<String, Set<Integer>>> fragmentsByInvocation = new LinkedHashMap<>();

		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.startsWith("OP=")) {
					op = line.substring("OP=".length()).trim();
				} else if (line.startsWith("CHANGED_TARGET\t")) {
					final String[] p = line.split("\t", -1);
					final Set<Integer> lines = new LinkedHashSet<>();
					if (p.length > 4 && !p[4].isBlank()) {
						for (final String s : p[4].split(",")) {
							if (!s.isBlank()) {
								lines.add(Integer.valueOf(s));
							}
						}
					}
					targets.add(new Target(p[1], p[2], p[3], lines));
				} else if (line.startsWith("INVOCATION\t")) {
					final String[] p = line.split("\t", -1);
					allInvocations.add(p[1]);
				} else if (line.startsWith("DIRECT_METHOD\t")
						|| line.startsWith("SHARED_METHOD\t")
						|| line.startsWith("UNRESOLVED_METHOD\t")
						|| line.startsWith("ENTERED_METHOD\t")) {
					final String[] p = line.split("\t", -1);
					final String invId = p[1];
					final String methodKey = p[2] + "#" + p[3] + p[4];
					methodsByInvocation
							.computeIfAbsent(invId, k -> new LinkedHashSet<>())
							.add(methodKey);
				} else if (line.startsWith("INLINE_FRAGMENT\t")) {
					final String[] p = line.split("\t", -1);
					final String invId = p[1];
					final String declaringClass = p[2];
					final Set<Integer> lines = fragmentsByInvocation
							.computeIfAbsent(invId, k -> new LinkedHashMap<>())
							.computeIfAbsent(declaringClass,
									k -> new LinkedHashSet<>());
					for (final String s : p[3].split(",")) {
						if (!s.isBlank()) {
							lines.add(Integer.valueOf(s));
						}
					}
				}
			}
		}

		System.out.println("VERSION=" + reportedVersion);
		if (!"SELECT".equals(op)) {
			return;
		}

		final Set<String> selected = new LinkedHashSet<>();
		for (final Target target : targets) {
			for (final String invId : allInvocations) {
				if (matchesRuntimeEvidence(target,
						methodsByInvocation.getOrDefault(invId, Set.of()),
						fragmentsByInvocation.getOrDefault(invId, Map.of()))) {
					selected.add(invId);
				}
				if (includeStaticConstants
						&& matchesDeclaredStaticConstant(target, invId)) {
					selected.add(invId);
				}
			}
		}

		for (final String invId : selected) {
			if (!isOmitted(invId, plantedOmissions)) {
				System.out.println("SELECTED=" + invId);
			}
		}
	}

	private static boolean matchesRuntimeEvidence(final Target target,
			final Set<String> observedMethods,
			final Map<String, Set<Integer>> observedFragments) {
		if (!target.memberName.isEmpty()
				&& !target.memberDescriptor.isEmpty()) {
			final String key = target.className + "#" + target.memberName
					+ target.memberDescriptor;
			if (observedMethods.contains(key)) {
				return true;
			}
		}
		if (!target.lines.isEmpty()) {
			final Set<Integer> fragLines = observedFragments
					.getOrDefault(target.className, Set.of());
			for (final Integer changedLine : target.lines) {
				if (fragLines.contains(changedLine)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean matchesDeclaredStaticConstant(final Target target,
			final String invId) {
		if (FixtureCorpusMutants.JAVA_INLINED_CONST.equals(target.className)
				&& invId.contains("javaInlinedConstantTest")) {
			return true;
		}
		if (FixtureCorpusMutants.KOTLIN_INLINED_CONST.equals(target.className)
				&& invId.contains("kotlinInlinedConstantTest")) {
			return true;
		}
		return false;
	}

	private static boolean isOmitted(final String invId,
			final Set<String> omittedMethodNames) {
		for (final String omitted : omittedMethodNames) {
			if (invId.contains("method:" + omitted + "(")) {
				return true;
			}
		}
		return false;
	}

	private record Target(String className, String memberName,
			String memberDescriptor, Set<Integer> lines) {
	}

}
