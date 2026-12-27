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
package org.jacoco.tia;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable internal mapping for the standard probe prefix
 * {@code [0 .. N_std - 1]} of a class under a single {@link FilterPolicy} and
 * {@link CacheRuntimeInfo}.
 * <p>
 * May be shared across {@link EntryProbePolicy} layouts only after
 * independently verifying class bytes digest, standard probe count, ordered
 * standard probe meanings digest, and method layout.
 */
final class StandardProbeMapping {

	private final byte[] classBytesSha256;
	private final byte[] standardPrefixSha256;
	private final boolean skippedByAnalyzer;
	private final int standardProbeCount;
	private final MethodId[] methods;
	private final int[] methodProbeOffsets;
	private final boolean[] filteredMethods;
	private final int[] standardProbeToMethod;
	// Compressed sparse row (CSR) probe-to-line index, strictly internal:
	// probe p maps to probeLines[probeLineOffsets[p] .. probeLineOffsets[p+1]).
	private final int[] probeLineOffsets;
	private final int[] probeLines;
	// Compressed sparse row (CSR) pre-filter Kotlin SMAP fragment index,
	// strictly internal: when fragmentClassNames.length > 0, probe p maps to
	// (fragmentClassNames[probeFragmentClassIndices[i]], probeFragmentLines[i])
	// for i in [probeFragmentOffsets[p] .. probeFragmentOffsets[p + 1]).
	private final String[] fragmentClassNames;
	private final int[] probeFragmentOffsets;
	private final int[] probeFragmentClassIndices;
	private final int[] probeFragmentLines;
	private final boolean staticMappingSupported;

	StandardProbeMapping(final String className, final byte[] classBytesSha256,
			final byte[] standardPrefixSha256, final boolean skippedByAnalyzer,
			final int standardProbeCount, final MethodId[] methods,
			final int[] methodProbeOffsets, final boolean[] filteredMethods,
			final int[] standardProbeToMethod, final int[] probeLineOffsets,
			final int[] probeLines, final String[] fragmentClassNames,
			final int[] probeFragmentOffsets,
			final int[] probeFragmentClassIndices,
			final int[] probeFragmentLines,
			final boolean staticMappingSupported) {
		Objects.requireNonNull(className, "className must not be null");
		Objects.requireNonNull(classBytesSha256,
				"classBytesSha256 must not be null");
		Objects.requireNonNull(standardPrefixSha256,
				"standardPrefixSha256 must not be null");
		Objects.requireNonNull(methods, "methods must not be null");
		Objects.requireNonNull(methodProbeOffsets,
				"methodProbeOffsets must not be null");
		Objects.requireNonNull(filteredMethods,
				"filteredMethods must not be null");
		Objects.requireNonNull(standardProbeToMethod,
				"standardProbeToMethod must not be null");
		Objects.requireNonNull(probeLineOffsets,
				"probeLineOffsets must not be null");
		Objects.requireNonNull(probeLines, "probeLines must not be null");
		Objects.requireNonNull(fragmentClassNames,
				"fragmentClassNames must not be null");
		Objects.requireNonNull(probeFragmentOffsets,
				"probeFragmentOffsets must not be null");
		Objects.requireNonNull(probeFragmentClassIndices,
				"probeFragmentClassIndices must not be null");
		Objects.requireNonNull(probeFragmentLines,
				"probeFragmentLines must not be null");
		if (standardProbeCount < 0) {
			throw new IllegalArgumentException(
					"Negative standardProbeCount for " + className);
		}
		if (methodProbeOffsets.length != methods.length + 1
				|| methodProbeOffsets[methods.length] != standardProbeCount) {
			throw new IllegalArgumentException(
					"Inconsistent methodProbeOffsets for " + className);
		}
		if (filteredMethods.length != methods.length) {
			throw new IllegalArgumentException(
					"Inconsistent filteredMethods length for " + className);
		}
		if (staticMappingSupported) {
			if (standardProbeToMethod.length != standardProbeCount) {
				throw new IllegalArgumentException(
						"Inconsistent standardProbeToMethod length for "
								+ className);
			}
			validateLineIndex(className, standardProbeCount, probeLineOffsets,
					probeLines);
			validateFragmentIndex(className, standardProbeCount,
					fragmentClassNames, probeFragmentOffsets,
					probeFragmentClassIndices, probeFragmentLines);
		}
		this.classBytesSha256 = classBytesSha256;
		this.standardPrefixSha256 = standardPrefixSha256;
		this.skippedByAnalyzer = skippedByAnalyzer;
		this.standardProbeCount = standardProbeCount;
		this.methods = methods;
		this.methodProbeOffsets = methodProbeOffsets;
		this.filteredMethods = filteredMethods;
		this.standardProbeToMethod = standardProbeToMethod;
		this.probeLineOffsets = probeLineOffsets;
		this.probeLines = probeLines;
		this.fragmentClassNames = fragmentClassNames;
		this.probeFragmentOffsets = probeFragmentOffsets;
		this.probeFragmentClassIndices = probeFragmentClassIndices;
		this.probeFragmentLines = probeFragmentLines;
		this.staticMappingSupported = staticMappingSupported;
	}

	private static void validateLineIndex(final String className,
			final int standardProbeCount, final int[] probeLineOffsets,
			final int[] probeLines) {
		if (probeLineOffsets.length != standardProbeCount + 1
				|| probeLineOffsets[0] != 0
				|| probeLineOffsets[standardProbeCount] != probeLines.length) {
			throw new IllegalArgumentException(
					"Inconsistent CSR probeLineOffsets for " + className);
		}
		for (int i = 0; i < standardProbeCount; i++) {
			if (probeLineOffsets[i] > probeLineOffsets[i + 1]) {
				throw new IllegalArgumentException(
						"Non-monotonic CSR probeLineOffsets for " + className);
			}
		}
	}

	private static void validateFragmentIndex(final String className,
			final int standardProbeCount, final String[] fragmentClassNames,
			final int[] probeFragmentOffsets,
			final int[] probeFragmentClassIndices,
			final int[] probeFragmentLines) {
		if (fragmentClassNames.length == 0) {
			if (probeFragmentOffsets.length != 0
					|| probeFragmentClassIndices.length != 0
					|| probeFragmentLines.length != 0) {
				throw new IllegalArgumentException(
						"Non-empty CSR fragment arrays with no fragment classes for "
								+ className);
			}
			return;
		}
		for (final String fragmentClassName : fragmentClassNames) {
			if (fragmentClassName == null || fragmentClassName.isEmpty()) {
				throw new IllegalArgumentException(
						"Empty fragment class name for " + className);
			}
		}
		if (probeFragmentClassIndices.length != probeFragmentLines.length
				|| probeFragmentOffsets.length != standardProbeCount + 1
				|| probeFragmentOffsets[0] != 0
				|| probeFragmentOffsets[standardProbeCount] != probeFragmentLines.length) {
			throw new IllegalArgumentException(
					"Inconsistent CSR probeFragmentOffsets for " + className);
		}
		for (int i = 0; i < standardProbeCount; i++) {
			if (probeFragmentOffsets[i] > probeFragmentOffsets[i + 1]) {
				throw new IllegalArgumentException(
						"Non-monotonic CSR probeFragmentOffsets for "
								+ className);
			}
		}
		for (int i = 0; i < probeFragmentLines.length; i++) {
			final int classIdx = probeFragmentClassIndices[i];
			if (classIdx < 0 || classIdx >= fragmentClassNames.length) {
				throw new IllegalArgumentException(
						"Out-of-range fragment class index " + classIdx
								+ " for " + className);
			}
			if (probeFragmentLines[i] < 0) {
				throw new IllegalArgumentException("Negative fragment line "
						+ probeFragmentLines[i] + " for " + className);
			}
		}
	}

	boolean matchesClassBytesDigest(final byte[] candidateSha256) {
		return MessageDigest.isEqual(this.classBytesSha256, candidateSha256);
	}

	byte[] classBytesSha256() {
		return classBytesSha256;
	}

	byte[] standardPrefixSha256() {
		return standardPrefixSha256;
	}

	boolean isCompatibleStandardPrefix(final byte[] candidateClassBytesSha256,
			final int candidateStandardProbeCount,
			final byte[] candidateStandardPrefixSha256,
			final MethodId[] candidateMethods,
			final int[] candidateMethodProbeOffsets) {
		return matchesClassBytesDigest(candidateClassBytesSha256)
				&& this.standardProbeCount == candidateStandardProbeCount
				&& MessageDigest.isEqual(this.standardPrefixSha256,
						candidateStandardPrefixSha256)
				&& Arrays.equals(this.methods, candidateMethods)
				&& Arrays.equals(this.methodProbeOffsets,
						candidateMethodProbeOffsets);
	}

	boolean skippedByAnalyzer() {
		return skippedByAnalyzer;
	}

	int standardProbeCount() {
		return standardProbeCount;
	}

	int methodCount() {
		return methods.length;
	}

	MethodId methodAt(final int methodIndex) {
		return methods[methodIndex];
	}

	boolean staticMappingSupported() {
		return staticMappingSupported;
	}

	MethodId[] methods() {
		return methods;
	}

	int[] methodProbeOffsets() {
		return methodProbeOffsets;
	}

	boolean[] filteredMethods() {
		return filteredMethods;
	}

	int[] standardProbeToMethod() {
		return standardProbeToMethod;
	}

	int[] probeLineOffsets() {
		return probeLineOffsets;
	}

	int[] probeLines() {
		return probeLines;
	}

	String[] fragmentClassNames() {
		return fragmentClassNames;
	}

	int[] probeFragmentOffsets() {
		return probeFragmentOffsets;
	}

	int[] probeFragmentClassIndices() {
		return probeFragmentClassIndices;
	}

	int[] probeFragmentLines() {
		return probeFragmentLines;
	}

	Set<MethodId> resolveStandardMethodsStatic(final List<Integer> hitIds) {
		if (hitIds.isEmpty() || standardProbeCount == 0) {
			return Set.of();
		}
		final Set<MethodId> result = new HashSet<>();
		for (final int probeId : hitIds) {
			if (probeId < standardProbeCount) {
				final int methodIndex = standardProbeToMethod[probeId];
				if (methodIndex >= 0 && !filteredMethods[methodIndex]
						&& probeId >= methodProbeOffsets[methodIndex]
						&& probeId < methodProbeOffsets[methodIndex + 1]) {
					result.add(methods[methodIndex]);
				}
			}
		}
		return result;
	}

	Set<Integer> resolveStandardLinesStatic(final List<Integer> hitIds) {
		if (hitIds.isEmpty() || standardProbeCount == 0
				|| probeLines.length == 0) {
			return Set.of();
		}
		final Set<Integer> result = new HashSet<>();
		for (final int probeId : hitIds) {
			if (probeId < standardProbeCount) {
				final int start = probeLineOffsets[probeId];
				final int end = probeLineOffsets[probeId + 1];
				for (int i = start; i < end; i++) {
					result.add(Integer.valueOf(probeLines[i]));
				}
			}
		}
		return result;
	}

	Map<String, Set<Integer>> resolveFragmentsStatic(
			final List<Integer> hitIds) {
		if (fragmentClassNames.length == 0 || hitIds.isEmpty()
				|| standardProbeCount == 0) {
			return Map.of();
		}
		final Map<String, Set<Integer>> result = new HashMap<>();
		for (final int probeId : hitIds) {
			if (probeId < standardProbeCount) {
				final int start = probeFragmentOffsets[probeId];
				final int end = probeFragmentOffsets[probeId + 1];
				for (int i = start; i < end; i++) {
					final String declaringClass = fragmentClassNames[probeFragmentClassIndices[i]];
					result.computeIfAbsent(declaringClass, k -> new HashSet<>())
							.add(Integer.valueOf(probeFragmentLines[i]));
				}
			}
		}
		return result;
	}

}
