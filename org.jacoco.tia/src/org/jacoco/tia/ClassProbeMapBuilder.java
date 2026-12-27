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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jacoco.core.analysis.ISourceNode;
import org.jacoco.core.internal.analysis.filter.Filters;
import org.jacoco.core.internal.analysis.filter.IFilter;
import org.jacoco.core.internal.analysis.filter.IFilterContext;
import org.jacoco.core.internal.analysis.filter.IFilterOutput;
import org.jacoco.core.internal.analysis.filter.KotlinSMAP;
import org.jacoco.core.internal.analysis.filter.Replacements;
import org.jacoco.core.internal.data.CRC64;
import org.jacoco.core.internal.flow.ClassProbesAdapter;
import org.jacoco.core.internal.flow.ClassProbesVisitor;
import org.jacoco.core.internal.flow.IFrame;
import org.jacoco.core.internal.flow.LabelInfo;
import org.jacoco.core.internal.flow.MethodProbesAdapter;
import org.jacoco.core.internal.flow.MethodProbesVisitor;
import org.jacoco.core.internal.flow.ProbeLayoutFingerprintBuilder;
import org.jacoco.core.internal.flow.ProbeLayoutFingerprintBuilder.ProbeMeaning;
import org.jacoco.core.internal.instr.InstrSupport;
import org.jacoco.core.internal.instr.ProbeCounter;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/**
 * Builds immutable {@link ClassProbeMap} instances and versioned
 * {@link ProbeLayoutFingerprint} digests from original class bytecode.
 */
final class ClassProbeMapBuilder {

	private static final byte[] STANDARD_PREFIX_TAG = "jacoco-tia-standard-prefix"
			.getBytes(StandardCharsets.UTF_8);

	private ClassProbeMapBuilder() {
	}

	static byte[] sha256(final byte[] bytes) {
		final MessageDigest digest = newSha256();
		digest.update(bytes);
		return digest.digest();
	}

	static ProbeLayoutFingerprint computeFingerprint(
			final byte[] originalClassBytes,
			final EntryProbePolicy entryProbePolicy) {
		final LayoutAnalysis layout = analyzeStandaloneLayout(
				originalClassBytes, entryProbePolicy);
		return layout.fingerprint;
	}

	static boolean hasCompatibleStandardPrefix(final byte[] originalClassBytesA,
			final EntryProbePolicy entryProbePolicyA,
			final byte[] originalClassBytesB,
			final EntryProbePolicy entryProbePolicyB) {
		final LayoutAnalysis layoutA = analyzeStandaloneLayout(
				originalClassBytesA, entryProbePolicyA);
		final LayoutAnalysis layoutB = analyzeStandaloneLayout(
				originalClassBytesB, entryProbePolicyB);
		return layoutA.classId == layoutB.classId
				&& layoutA.className.equals(layoutB.className)
				&& layoutA.classVersion == layoutB.classVersion
				&& layoutA.standardProbeCount == layoutB.standardProbeCount
				&& MessageDigest.isEqual(layoutA.standardPrefixSha256,
						layoutB.standardPrefixSha256)
				&& Arrays.equals(layoutA.standardDescriptors,
						layoutB.standardDescriptors);
	}

	private static LayoutAnalysis analyzeStandaloneLayout(
			final byte[] originalClassBytes,
			final EntryProbePolicy entryProbePolicy) {
		if (originalClassBytes.length < 8) {
			throw new IllegalArgumentException(
					"Class bytes are too short to be a valid class file");
		}
		try {
			final long classId = CRC64.classId(originalClassBytes);
			final ClassReader reader = safeClassReaderFor(originalClassBytes);
			return analyzeLayout(reader, classId, FilterPolicy.STANDARD,
					entryProbePolicy, false);
		} catch (final InstrumentedClassException e) {
			throw new IllegalArgumentException(e.getMessage(), e);
		} catch (final RuntimeException | AssertionError e) {
			throw new IllegalArgumentException(
					"Unable to parse class bytes: " + e.getMessage(), e);
		}
	}

	static MetadataOutcome analyzeMetadata(final byte[] originalClassBytes,
			final long classId, final EntryProbePolicy entryProbePolicy) {
		final ClassReader reader;
		try {
			reader = safeClassReaderFor(originalClassBytes);
		} catch (final RuntimeException e) {
			return MetadataOutcome.failure(
					UnavailableReason.INVALID_CLASS_BYTES,
					"Unable to read class bytes: " + e.getMessage());
		}

		final LayoutAnalysis analysis;
		try {
			analysis = analyzeLayout(reader, classId, FilterPolicy.STANDARD,
					entryProbePolicy, false);
		} catch (final InstrumentedClassException e) {
			return MetadataOutcome.failure(
					UnavailableReason.INSTRUMENTED_CLASS_BYTES, e.getMessage());
		} catch (final RuntimeException | AssertionError e) {
			return MetadataOutcome.failure(
					UnavailableReason.INVALID_CLASS_BYTES,
					"Unable to analyze class bytes: " + e.getMessage());
		}

		return MetadataOutcome.success(new LayoutMetadata(analysis.className,
				analysis.standardProbeCount, analysis.totalProbeCount,
				analysis.fingerprint, analysis.standardPrefixSha256,
				analysis.methods, analysis.methodProbeOffsets,
				analysis.tailProbeToMethod));
	}

	static BuildOutcome build(final byte[] originalClassBytes,
			final byte[] classBytesSha256, final long classId,
			final CacheRuntimeInfo runtimeInfo, final FilterPolicy filterPolicy,
			final EntryProbePolicy entryProbePolicy) {
		final ClassReader reader;
		try {
			reader = safeClassReaderFor(originalClassBytes);
		} catch (final RuntimeException e) {
			return BuildOutcome.failure(UnavailableReason.INVALID_CLASS_BYTES,
					"Unable to read class bytes: " + e.getMessage());
		}

		final LayoutAnalysis analysis;
		try {
			analysis = analyzeLayout(reader, classId, filterPolicy,
					entryProbePolicy, true);
		} catch (final InstrumentedClassException e) {
			return BuildOutcome.failure(
					UnavailableReason.INSTRUMENTED_CLASS_BYTES, e.getMessage());
		} catch (final RuntimeException | AssertionError e) {
			return BuildOutcome.failure(UnavailableReason.INVALID_CLASS_BYTES,
					"Unable to analyze class bytes: " + e.getMessage());
		}

		final ProbeMappingKey key = ProbeMappingKey.of(runtimeInfo,
				filterPolicy, entryProbePolicy, classId, analysis.className,
				analysis.totalProbeCount, analysis.fingerprint);
		final StandardProbeMapping standardMapping = new StandardProbeMapping(
				analysis.className, classBytesSha256,
				analysis.standardPrefixSha256, analysis.skippedByAnalyzer,
				analysis.standardProbeCount, analysis.methods,
				analysis.methodProbeOffsets, analysis.filteredMethods,
				analysis.standardProbeToMethod, analysis.probeLineOffsets,
				analysis.probeLines, analysis.fragmentClassNames,
				analysis.probeFragmentOffsets,
				analysis.probeFragmentClassIndices, analysis.probeFragmentLines,
				analysis.staticMappingSupported);
		final ClassProbeMap map = new ClassProbeMap(key, standardMapping,
				analysis.tailProbeToMethod);
		return BuildOutcome.success(map);
	}

	private static LayoutAnalysis analyzeLayout(final ClassReader reader,
			final long classId, final FilterPolicy filterPolicy,
			final EntryProbePolicy entryProbePolicy,
			final boolean computeMethodMap) {
		final org.jacoco.core.internal.flow.EntryProbePolicy corePolicy = entryProbePolicy
				.toCorePolicy();
		final String className = reader.getClassName();
		final boolean skippedByAnalyzer = (reader.getAccess()
				& Opcodes.ACC_MODULE) != 0
				|| className.endsWith("/package-info");

		final ProbeCounter counter = skippedByAnalyzer ? null
				: ProbeCounter.count(reader, corePolicy);
		final int standardProbeCount = counter == null ? 0
				: counter.getStandardCount();
		final int entryProbeCount = counter == null ? 0
				: counter.getEntryCount();

		final StaticClassVisitor visitor = new StaticClassVisitor(className,
				standardProbeCount, entryProbeCount, skippedByAnalyzer,
				filterPolicy, computeMethodMap);
		if (skippedByAnalyzer) {
			reader.accept(visitor, ClassReader.SKIP_CODE);
		} else {
			final int entryProbeStart = entryProbeCount > 0 ? standardProbeCount
					: -1;
			final ClassProbesAdapter adapter = new ClassProbesAdapter(visitor,
					false, corePolicy, entryProbeStart);
			reader.accept(adapter, 0);
		}

		final ProbeLayoutFingerprint fingerprint = computeDigest(
				entryProbePolicy, classId, className, visitor.classVersion,
				standardProbeCount, entryProbeCount, visitor.standardMeanings,
				visitor.tailMeanings);
		final byte[] standardPrefixSha256 = computeStandardPrefixDigest(classId,
				className, visitor.classVersion, standardProbeCount,
				visitor.standardDescriptors);

		final int methodCount = visitor.methods.size();
		final MethodId[] methods = visitor.methods
				.toArray(new MethodId[methodCount]);
		final int[] offsets = new int[methodCount + 1];
		for (int i = 0; i < methodCount; i++) {
			offsets[i] = visitor.methodStarts.get(i).intValue();
		}
		offsets[methodCount] = standardProbeCount;

		final boolean[] filtered = new boolean[methodCount];
		for (int i = 0; i < methodCount; i++) {
			filtered[i] = visitor.filteredMethods.get(i).booleanValue();
		}

		final int[] standardProbeToMethod;
		final int[] probeLineOffsets;
		final int[] probeLines;
		final String[] fragmentClassNames;
		final int[] probeFragmentOffsets;
		final int[] probeFragmentClassIndices;
		final int[] probeFragmentLines;
		if (computeMethodMap && visitor.staticMappingSupported) {
			standardProbeToMethod = visitor.standardProbeToMethod;
			probeLineOffsets = new int[standardProbeCount + 1];
			final int[][] sortedLines = new int[standardProbeCount][];
			int totalLineEntries = 0;
			for (int p = 0; p < standardProbeCount; p++) {
				final IntList bucket = visitor.linesByProbe[p];
				final int[] unique = bucket == null ? ClassProbeMap.EMPTY_INTS
						: bucket.toSortedUniqueArray();
				sortedLines[p] = unique;
				totalLineEntries += unique.length;
				probeLineOffsets[p + 1] = totalLineEntries;
			}
			probeLines = new int[totalLineEntries];
			for (int p = 0; p < standardProbeCount; p++) {
				final int[] unique = sortedLines[p];
				if (unique.length > 0) {
					System.arraycopy(unique, 0, probeLines, probeLineOffsets[p],
							unique.length);
				}
			}
			if (visitor.fragmentClassNamesList != null
					&& !visitor.fragmentClassNamesList.isEmpty()) {
				final int classCount = visitor.fragmentClassNamesList.size();
				fragmentClassNames = visitor.fragmentClassNamesList
						.toArray(new String[classCount]);
				Arrays.sort(fragmentClassNames);
				final int[] oldToNewClassIdx = new int[classCount];
				for (int oldIdx = 0; oldIdx < classCount; oldIdx++) {
					oldToNewClassIdx[oldIdx] = Arrays.binarySearch(
							fragmentClassNames,
							visitor.fragmentClassNamesList.get(oldIdx));
				}
				probeFragmentOffsets = new int[standardProbeCount + 1];
				final long[][] sortedFragments = new long[standardProbeCount][];
				int totalFragmentEntries = 0;
				for (int p = 0; p < standardProbeCount; p++) {
					final LongList bucket = visitor.fragmentsByProbe[p];
					final long[] unique = bucket == null ? new long[0]
							: bucket.toRemappedSortedUniqueArray(
									oldToNewClassIdx);
					sortedFragments[p] = unique;
					totalFragmentEntries += unique.length;
					probeFragmentOffsets[p + 1] = totalFragmentEntries;
				}
				probeFragmentClassIndices = new int[totalFragmentEntries];
				probeFragmentLines = new int[totalFragmentEntries];
				int cursor = 0;
				for (int p = 0; p < standardProbeCount; p++) {
					for (final long packed : sortedFragments[p]) {
						probeFragmentClassIndices[cursor] = unpackClassIdx(
								packed);
						probeFragmentLines[cursor] = unpackLine(packed);
						cursor++;
					}
				}
			} else {
				fragmentClassNames = ClassProbeMap.EMPTY_STRINGS;
				probeFragmentOffsets = ClassProbeMap.EMPTY_INTS;
				probeFragmentClassIndices = ClassProbeMap.EMPTY_INTS;
				probeFragmentLines = ClassProbeMap.EMPTY_INTS;
			}
		} else {
			standardProbeToMethod = ClassProbeMap.EMPTY_INTS;
			probeLineOffsets = ClassProbeMap.EMPTY_INTS;
			probeLines = ClassProbeMap.EMPTY_INTS;
			fragmentClassNames = ClassProbeMap.EMPTY_STRINGS;
			probeFragmentOffsets = ClassProbeMap.EMPTY_INTS;
			probeFragmentClassIndices = ClassProbeMap.EMPTY_INTS;
			probeFragmentLines = ClassProbeMap.EMPTY_INTS;
		}

		return new LayoutAnalysis(classId, className, visitor.classVersion,
				skippedByAnalyzer, standardProbeCount,
				standardProbeCount + entryProbeCount, fingerprint,
				standardPrefixSha256, visitor.standardDescriptors, methods,
				offsets, filtered, standardProbeToMethod, probeLineOffsets,
				probeLines, fragmentClassNames, probeFragmentOffsets,
				probeFragmentClassIndices, probeFragmentLines,
				visitor.tailProbeToMethod, visitor.staticMappingSupported);
	}

	private static ProbeLayoutFingerprint computeDigest(
			final EntryProbePolicy entryProbePolicy, final long classId,
			final String className, final int classVersion,
			final int standardProbeCount, final int entryProbeCount,
			final ProbeMeaning[] standardMeanings,
			final ProbeMeaning[] tailMeanings) {
		final String digest = ProbeLayoutFingerprintBuilder.computeDigest(
				entryProbePolicy.toCorePolicy(), classId, className,
				classVersion, standardProbeCount, entryProbeCount,
				standardMeanings, tailMeanings);
		return new ProbeLayoutFingerprint(
				ProbeLayoutFingerprint.CURRENT_VERSION, digest);
	}

	private static byte[] computeStandardPrefixDigest(final long classId,
			final String className, final int classVersion,
			final int standardProbeCount,
			final StandardProbeDescriptor[] standardDescriptors) {
		final MessageDigest md = newSha256();
		updateBytes(md, STANDARD_PREFIX_TAG);
		updateInt(md, ProbeLayoutFingerprint.CURRENT_VERSION);
		updateLong(md, classId);
		updateString(md, className);
		updateInt(md, classVersion);
		updateInt(md, standardProbeCount);
		for (int probeId = 0; probeId < standardProbeCount; probeId++) {
			final StandardProbeDescriptor d = standardDescriptors[probeId];
			if (d == null) {
				throw new IllegalStateException(
						"Missing standard probe descriptor for probe ID "
								+ probeId + " in " + className);
			}
			updateInt(md, probeId);
			updateInt(md, d.kind);
			updateString(md, d.methodName);
			updateString(md, d.methodDesc);
			updateInt(md, d.insnIndex);
			updateInt(md, d.opcode);
			updateInt(md, d.branch);
			updateInt(md, d.line);
		}
		return md.digest();
	}

	private static void updateInt(final MessageDigest md, final int value) {
		md.update((byte) (value >>> 24));
		md.update((byte) (value >>> 16));
		md.update((byte) (value >>> 8));
		md.update((byte) value);
	}

	private static void updateLong(final MessageDigest md, final long value) {
		md.update((byte) (value >>> 56));
		md.update((byte) (value >>> 48));
		md.update((byte) (value >>> 40));
		md.update((byte) (value >>> 32));
		md.update((byte) (value >>> 24));
		md.update((byte) (value >>> 16));
		md.update((byte) (value >>> 8));
		md.update((byte) value);
	}

	private static void updateBytes(final MessageDigest md,
			final byte[] bytes) {
		updateInt(md, bytes.length);
		md.update(bytes);
	}

	private static void updateString(final MessageDigest md,
			final String value) {
		updateBytes(md, value.getBytes(StandardCharsets.UTF_8));
	}

	private static ClassReader safeClassReaderFor(final byte[] bytes) {
		final int majorVersion = InstrSupport.getMajorVersion(bytes);
		if (majorVersion == Opcodes.V27 + 1
				|| majorVersion == Opcodes.V27 + 2) {
			return InstrSupport.classReaderFor(bytes.clone());
		}
		return InstrSupport.classReaderFor(bytes);
	}

	private static MessageDigest newSha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new AssertionError("SHA-256 must be available", e);
		}
	}

	record BuildOutcome(ClassProbeMap map, UnavailableReason errorReason,
			String errorDetail) {

		static BuildOutcome success(final ClassProbeMap map) {
			return new BuildOutcome(map, null, null);
		}

		static BuildOutcome failure(final UnavailableReason reason,
				final String detail) {
			return new BuildOutcome(null, reason, detail);
		}

		boolean isSuccess() {
			return map != null;
		}
	}

	record MetadataOutcome(LayoutMetadata metadata,
			UnavailableReason errorReason, String errorDetail) {

		static MetadataOutcome success(final LayoutMetadata metadata) {
			return new MetadataOutcome(metadata, null, null);
		}

		static MetadataOutcome failure(final UnavailableReason reason,
				final String detail) {
			return new MetadataOutcome(null, reason, detail);
		}

		boolean isSuccess() {
			return metadata != null;
		}
	}

	record LayoutMetadata(String className, int standardProbeCount,
			int totalProbeCount, ProbeLayoutFingerprint fingerprint,
			byte[] standardPrefixSha256, MethodId[] methods,
			int[] methodProbeOffsets, int[] tailProbeToMethod) {
	}

	private record StandardProbeDescriptor(int kind, String methodName,
			String methodDesc, int insnIndex, int opcode, int branch,
			int line) {

		ProbeMeaning toCoreMeaning() {
			return ProbeMeaning.standard(kind, methodName, methodDesc,
					insnIndex, opcode, branch, line);
		}
	}

	private record LayoutAnalysis(long classId, String className,
			int classVersion, boolean skippedByAnalyzer, int standardProbeCount,
			int totalProbeCount, ProbeLayoutFingerprint fingerprint,
			byte[] standardPrefixSha256,
			StandardProbeDescriptor[] standardDescriptors, MethodId[] methods,
			int[] methodProbeOffsets, boolean[] filteredMethods,
			int[] standardProbeToMethod, int[] probeLineOffsets,
			int[] probeLines, String[] fragmentClassNames,
			int[] probeFragmentOffsets, int[] probeFragmentClassIndices,
			int[] probeFragmentLines, int[] tailProbeToMethod,
			boolean staticMappingSupported) {
	}

	private static long packFragmentEntry(final int classIdx, final int line) {
		return (((long) classIdx) << 32) | (line & 0xffffffffL);
	}

	private static int unpackClassIdx(final long packed) {
		return (int) (packed >>> 32);
	}

	private static int unpackLine(final long packed) {
		return (int) packed;
	}

	private static final class LongList {

		private long[] elements = new long[4];
		private int size = 0;

		void add(final long value) {
			if (size == elements.length) {
				elements = Arrays.copyOf(elements, elements.length * 2);
			}
			elements[size++] = value;
		}

		long[] toRemappedSortedUniqueArray(final int[] oldToNewClassIdx) {
			if (size == 0) {
				return new long[0];
			}
			final long[] copy = new long[size];
			for (int i = 0; i < size; i++) {
				final long packed = elements[i];
				final int newClassIdx = oldToNewClassIdx[unpackClassIdx(
						packed)];
				copy[i] = packFragmentEntry(newClassIdx, unpackLine(packed));
			}
			Arrays.sort(copy);
			int unique = 1;
			for (int i = 1; i < copy.length; i++) {
				if (copy[i] != copy[unique - 1]) {
					copy[unique++] = copy[i];
				}
			}
			return unique == copy.length ? copy : Arrays.copyOf(copy, unique);
		}
	}

	private static final class IntList {

		private int[] elements = new int[4];
		private int size = 0;

		void add(final int value) {
			if (size == elements.length) {
				elements = Arrays.copyOf(elements, elements.length * 2);
			}
			elements[size++] = value;
		}

		int[] toSortedUniqueArray() {
			if (size == 0) {
				return new int[0];
			}
			final int[] copy = Arrays.copyOf(elements, size);
			Arrays.sort(copy);
			int unique = 1;
			for (int i = 1; i < copy.length; i++) {
				if (copy[i] != copy[unique - 1]) {
					copy[unique++] = copy[i];
				}
			}
			return unique == copy.length ? copy : Arrays.copyOf(copy, unique);
		}
	}

	private static final class InstrumentedClassException
			extends RuntimeException {
		private static final long serialVersionUID = 1L;

		InstrumentedClassException(final String message) {
			super(message);
		}
	}

	private static final class StaticClassVisitor extends ClassProbesVisitor
			implements IFilterContext {

		private final String className;
		private final int standardProbeCount;
		private final boolean skippedByAnalyzer;
		private final boolean computeMethodMap;

		private final Set<String> classAnnotations = new HashSet<>();
		private final Set<String> classAttributes = new HashSet<>();
		private final IFilter filter;

		private int classVersion;
		private int classAccess;
		private String superName;
		private String sourceFileName;
		private String sourceDebugExtension;
		private KotlinSMAP smap;

		private final StandardProbeDescriptor[] standardDescriptors;
		private final ProbeMeaning[] standardMeanings;
		private final ProbeMeaning[] tailMeanings;
		private final int[] standardProbeToMethod;
		private final IntList[] linesByProbe;
		private Map<String, Integer> fragmentClassIndexByName;
		private List<String> fragmentClassNamesList;
		private LongList[] fragmentsByProbe;
		private final int[] tailProbeToMethod;

		private final List<MethodId> methods = new ArrayList<>();
		private final List<Integer> methodStarts = new ArrayList<>();
		private final List<Boolean> filteredMethods = new ArrayList<>();
		private int nextExpectedStandardProbe = 0;
		private boolean staticMappingSupported = true;

		StaticClassVisitor(final String className, final int standardProbeCount,
				final int entryProbeCount, final boolean skippedByAnalyzer,
				final FilterPolicy filterPolicy,
				final boolean computeMethodMap) {
			this.className = className;
			this.standardProbeCount = standardProbeCount;
			this.skippedByAnalyzer = skippedByAnalyzer;
			this.computeMethodMap = computeMethodMap;
			this.filter = computeMethodMap ? createFilter(filterPolicy)
					: Filters.NONE;
			this.standardDescriptors = new StandardProbeDescriptor[standardProbeCount];
			this.standardMeanings = new ProbeMeaning[standardProbeCount];
			this.tailMeanings = new ProbeMeaning[entryProbeCount];
			this.standardProbeToMethod = new int[standardProbeCount];
			Arrays.fill(this.standardProbeToMethod, -1);
			this.linesByProbe = computeMethodMap
					? new IntList[standardProbeCount]
					: null;
			this.tailProbeToMethod = new int[entryProbeCount];
			Arrays.fill(this.tailProbeToMethod, -1);
		}

		private static IFilter createFilter(final FilterPolicy filterPolicy) {
			return switch (filterPolicy) {
			case STANDARD -> Filters.all();
			case TIA_SAFE -> new TiaSafeFilter(Filters.all());
			};
		}

		@Override
		public void visit(final int version, final int access,
				final String name, final String signature,
				final String superName, final String[] interfaces) {
			this.classVersion = version;
			this.classAccess = access;
			this.superName = superName;
		}

		@Override
		public AnnotationVisitor visitAnnotation(final String desc,
				final boolean visible) {
			if (computeMethodMap && !skippedByAnalyzer
					&& sourceDebugExtension != null
					&& Filters.KOTLIN_METADATA_DESC.equals(desc)) {
				smap = new KotlinSMAP(getSourceFileName(),
						sourceDebugExtension);
				sourceDebugExtension = null;
				validateSmapMappings(smap);
				if (hasSameClassNonIdentityMapping(smap, className)) {
					staticMappingSupported = false;
				}
			}
			classAnnotations.add(desc);
			return super.visitAnnotation(desc, visible);
		}

		private static void validateSmapMappings(final KotlinSMAP smap) {
			for (final KotlinSMAP.Mapping mapping : smap.mappings()) {
				final String inputClassName = mapping.inputClassName();
				if (inputClassName == null || inputClassName.isEmpty()) {
					throw new IllegalStateException(
							"Kotlin SMAP mapping has missing input class name");
				}
			}
		}

		private static boolean hasSameClassNonIdentityMapping(
				final KotlinSMAP smap, final String className) {
			for (final KotlinSMAP.Mapping mapping : smap.mappings()) {
				if (className.equals(mapping.inputClassName()) && mapping
						.inputStartLine() != mapping.outputStartLine()) {
					return true;
				}
			}
			return false;
		}

		private void addProbeLine(final int probeId, final int line) {
			IntList bucket = linesByProbe[probeId];
			if (bucket == null) {
				bucket = new IntList();
				linesByProbe[probeId] = bucket;
			}
			bucket.add(line);
		}

		private int internFragmentClass(final String declaringClassName) {
			if (fragmentClassIndexByName == null) {
				fragmentClassIndexByName = new HashMap<>();
				fragmentClassNamesList = new ArrayList<>();
				fragmentsByProbe = new LongList[standardProbeCount];
			}
			final Integer existing = fragmentClassIndexByName
					.get(declaringClassName);
			if (existing != null) {
				return existing.intValue();
			}
			final int index = fragmentClassNamesList.size();
			fragmentClassNamesList.add(declaringClassName);
			fragmentClassIndexByName.put(declaringClassName,
					Integer.valueOf(index));
			return index;
		}

		private void addProbeFragment(final int probeId, final long packed) {
			LongList bucket = fragmentsByProbe[probeId];
			if (bucket == null) {
				bucket = new LongList();
				fragmentsByProbe[probeId] = bucket;
			}
			bucket.add(packed);
		}

		private void recordFragments(
				final Map<AbstractInsnNode, StaticInstruction> instructions) {
			if (smap == null || instructions.isEmpty()) {
				return;
			}
			for (final KotlinSMAP.Mapping mapping : smap.mappings()) {
				final String inputClassName = mapping.inputClassName();
				if (className.equals(inputClassName) && mapping
						.inputStartLine() == mapping.outputStartLine()) {
					continue;
				}
				if (mapping.repeatCount() <= 0) {
					continue;
				}
				final int outputStart = mapping.outputStartLine();
				final long outputEnd = (long) outputStart
						+ mapping.repeatCount() - 1L;
				final int inputStart = mapping.inputStartLine();
				int classIdx = -1;
				for (final StaticInstruction insn : instructions.values()) {
					final int line = insn.line;
					if (line >= outputStart && line <= outputEnd) {
						final BitSet insnProbes = insn.allProbes();
						if (!insnProbes.isEmpty()) {
							final long originalLineLong = (long) inputStart
									+ (line - outputStart);
							if (originalLineLong < 0
									|| originalLineLong > Integer.MAX_VALUE) {
								throw new IllegalStateException(
										"Kotlin SMAP mapped line out of range: "
												+ originalLineLong);
							}
							if (classIdx < 0) {
								classIdx = internFragmentClass(inputClassName);
							}
							final long packed = packFragmentEntry(classIdx,
									(int) originalLineLong);
							for (int p = insnProbes
									.nextSetBit(0); p >= 0; p = insnProbes
											.nextSetBit(p + 1)) {
								addProbeFragment(p, packed);
							}
						}
					}
				}
			}
		}

		@Override
		public void visitAttribute(final Attribute attribute) {
			classAttributes.add(attribute.type);
		}

		@Override
		public void visitSource(final String source, final String debug) {
			this.sourceFileName = source;
			this.sourceDebugExtension = debug;
		}

		@Override
		public FieldVisitor visitField(final int access, final String name,
				final String desc, final String signature, final Object value) {
			assertNotInstrumented(name);
			return super.visitField(access, name, desc, signature, value);
		}

		@Override
		public MethodProbesVisitor visitMethod(final int access,
				final String name, final String desc, final String signature,
				final String[] exceptions) {
			assertNotInstrumented(name);
			if (skippedByAnalyzer) {
				return null;
			}
			final int methodIndex = methods.size();
			methods.add(new MethodId(name, desc));
			methodStarts.add(Integer.valueOf(nextExpectedStandardProbe));
			filteredMethods.add(Boolean.TRUE);

			final StaticInstructionsBuilder builder = new StaticInstructionsBuilder(
					computeMethodMap && staticMappingSupported);
			return new StaticMethodVisitor(name, desc, methodIndex, builder);
		}

		@Override
		public void visitTotalProbeCount(final int count) {
			// verified by ClassProbesAdapter
		}

		private void assertNotInstrumented(final String memberName) {
			try {
				InstrSupport.assertNotInstrumented(memberName, className);
			} catch (final IllegalStateException e) {
				throw new InstrumentedClassException(e.getMessage());
			}
		}

		// IFilterContext implementation

		@Override
		public String getClassName() {
			return className;
		}

		@Override
		public String getSuperClassName() {
			return superName;
		}

		@Override
		public Set<String> getClassAnnotations() {
			return classAnnotations;
		}

		@Override
		public Set<String> getClassAttributes() {
			return classAttributes;
		}

		@Override
		public int getClassAccess() {
			return classAccess;
		}

		@Override
		public String getSourceFileName() {
			return sourceFileName;
		}

		@Override
		public KotlinSMAP getKotlinSMAP() {
			return smap;
		}

		private final class StaticMethodVisitor extends MethodProbesVisitor {

			private final String methodName;
			private final String methodDesc;
			private final int methodIndex;
			private final StaticInstructionsBuilder builder;
			private AbstractInsnNode currentNode;
			private int maxStandardProbeSeen = -1;
			private int entryProbeId = MethodProbesAdapter.NO_ENTRY_PROBE;

			StaticMethodVisitor(final String methodName,
					final String methodDesc, final int methodIndex,
					final StaticInstructionsBuilder builder) {
				this.methodName = methodName;
				this.methodDesc = methodDesc;
				this.methodIndex = methodIndex;
				this.builder = builder;
			}

			@Override
			public void accept(final MethodNode methodNode,
					final MethodVisitor methodVisitor) {
				methodVisitor.visitCode();
				for (final TryCatchBlockNode n : methodNode.tryCatchBlocks) {
					n.accept(methodVisitor);
				}
				for (final AbstractInsnNode i : methodNode.instructions) {
					currentNode = i;
					i.accept(methodVisitor);
				}
				methodVisitor.visitEnd();
				finishMethod(methodNode);
			}

			private void finishMethod(final MethodNode methodNode) {
				if (maxStandardProbeSeen >= nextExpectedStandardProbe) {
					nextExpectedStandardProbe = maxStandardProbeSeen + 1;
				}
				if (entryProbeId != MethodProbesAdapter.NO_ENTRY_PROBE) {
					final int tailSlot = entryProbeId - standardProbeCount;
					if (tailSlot < 0 || tailSlot >= tailProbeToMethod.length) {
						throw new IllegalStateException("Entry probe ID "
								+ entryProbeId + " out of tail bounds ["
								+ standardProbeCount + ", "
								+ (standardProbeCount
										+ tailProbeToMethod.length)
								+ ") in " + className);
					}
					if (tailProbeToMethod[tailSlot] != -1) {
						throw new IllegalStateException(
								"Duplicate entry probe ID " + entryProbeId
										+ " in " + className);
					}
					tailProbeToMethod[tailSlot] = methodIndex;
					tailMeanings[tailSlot] = ProbeMeaning.entry(methodName,
							methodDesc);
				}
				if (!computeMethodMap || !staticMappingSupported) {
					return;
				}

				final Map<AbstractInsnNode, StaticInstruction> instructions = builder
						.getInstructions();
				recordFragments(instructions);

				final StaticMethodCoverageCalculator calculator = new StaticMethodCoverageCalculator(
						instructions);
				filter.filter(methodNode, StaticClassVisitor.this, calculator);

				if (!calculator.isSupported()) {
					staticMappingSupported = false;
					return;
				}

				final StaticMethodCoverageCalculator.MethodResult result = calculator
						.calculate();
				filteredMethods.set(methodIndex,
						Boolean.valueOf(!result.containsCode));
				if (result.containsCode) {
					for (int p = result.hitProbes
							.nextSetBit(0); p >= 0; p = result.hitProbes
									.nextSetBit(p + 1)) {
						standardProbeToMethod[p] = methodIndex;
					}
					for (final Map.Entry<Integer, BitSet> lineEntry : result.lineToProbes
							.entrySet()) {
						final int line = lineEntry.getKey().intValue();
						final BitSet lineProbes = lineEntry.getValue();
						for (int p = lineProbes.nextSetBit(
								0); p >= 0; p = lineProbes.nextSetBit(p + 1)) {
							addProbeLine(p, line);
						}
					}
				}
			}

			@Override
			public void visitEntryProbe(final int probeId) {
				this.entryProbeId = probeId;
			}

			@Override
			public void visitLabel(final Label label) {
				builder.addLabel(label);
			}

			@Override
			public void visitLineNumber(final int line, final Label start) {
				builder.setCurrentLine(line);
			}

			@Override
			public void visitInsn(final int opcode) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitIntInsn(final int opcode, final int operand) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitVarInsn(final int opcode, final int var) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitTypeInsn(final int opcode, final String type) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitFieldInsn(final int opcode, final String owner,
					final String name, final String desc) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitMethodInsn(final int opcode, final String owner,
					final String name, final String desc, final boolean itf) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitInvokeDynamicInsn(final String name,
					final String desc, final Handle bsm,
					final Object... bsmArgs) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitJumpInsn(final int opcode, final Label label) {
				builder.addInstruction(currentNode);
				builder.addJump(label, 1);
			}

			@Override
			public void visitLdcInsn(final Object cst) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitIincInsn(final int var, final int increment) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitTableSwitchInsn(final int min, final int max,
					final Label dflt, final Label... labels) {
				visitSwitchInsn(dflt, labels);
			}

			@Override
			public void visitLookupSwitchInsn(final Label dflt,
					final int[] keys, final Label[] labels) {
				visitSwitchInsn(dflt, labels);
			}

			private void visitSwitchInsn(final Label dflt,
					final Label[] labels) {
				builder.addInstruction(currentNode);
				LabelInfo.resetDone(labels);
				int branch = 0;
				builder.addJump(dflt, branch);
				LabelInfo.setDone(dflt);
				for (final Label l : labels) {
					if (!LabelInfo.isDone(l)) {
						branch++;
						builder.addJump(l, branch);
						LabelInfo.setDone(l);
					}
				}
			}

			@Override
			public void visitMultiANewArrayInsn(final String desc,
					final int dims) {
				builder.addInstruction(currentNode);
			}

			@Override
			public void visitProbe(final int probeId) {
				recordStandardProbe(probeId,
						ProbeLayoutFingerprintBuilder.KIND_UNCONDITIONAL,
						builder.currentOpcode(), 0);
				builder.addProbe(probeId, 0);
				builder.noSuccessor();
			}

			@Override
			public void visitJumpInsnWithProbe(final int opcode,
					final Label label, final int probeId, final IFrame frame) {
				builder.addInstruction(currentNode);
				recordStandardProbe(probeId,
						ProbeLayoutFingerprintBuilder.KIND_JUMP, opcode, 1);
				builder.addProbe(probeId, 1);
			}

			@Override
			public void visitInsnWithProbe(final int opcode,
					final int probeId) {
				builder.addInstruction(currentNode);
				recordStandardProbe(probeId,
						ProbeLayoutFingerprintBuilder.KIND_INSN, opcode, 0);
				builder.addProbe(probeId, 0);
			}

			@Override
			public void visitTableSwitchInsnWithProbes(final int min,
					final int max, final Label dflt, final Label[] labels,
					final IFrame frame) {
				visitSwitchInsnWithProbes(dflt, labels);
			}

			@Override
			public void visitLookupSwitchInsnWithProbes(final Label dflt,
					final int[] keys, final Label[] labels,
					final IFrame frame) {
				visitSwitchInsnWithProbes(dflt, labels);
			}

			private void visitSwitchInsnWithProbes(final Label dflt,
					final Label[] labels) {
				builder.addInstruction(currentNode);
				LabelInfo.resetDone(dflt);
				LabelInfo.resetDone(labels);
				int branch = 0;
				visitSwitchTarget(dflt, branch);
				for (final Label l : labels) {
					branch++;
					visitSwitchTarget(l, branch);
				}
			}

			private void visitSwitchTarget(final Label label,
					final int branch) {
				final int id = LabelInfo.getProbeId(label);
				if (!LabelInfo.isDone(label)) {
					if (id == LabelInfo.NO_PROBE) {
						builder.addJump(label, branch);
					} else {
						recordStandardProbe(id,
								ProbeLayoutFingerprintBuilder.KIND_SWITCH,
								currentNode.getOpcode(), branch);
						builder.addProbe(id, branch);
					}
					LabelInfo.setDone(label);
				}
			}

			private void recordStandardProbe(final int probeId, final int kind,
					final int opcode, final int branch) {
				if (probeId < 0 || probeId >= standardProbeCount) {
					throw new IllegalStateException("Standard probe ID "
							+ probeId + " out of bounds [0, "
							+ standardProbeCount + ") in " + className);
				}
				if (standardDescriptors[probeId] != null) {
					throw new IllegalStateException(
							"Duplicate standard probe ID " + probeId + " in "
									+ className);
				}
				if (probeId > maxStandardProbeSeen) {
					maxStandardProbeSeen = probeId;
				}
				final StandardProbeDescriptor descriptor = new StandardProbeDescriptor(
						kind, methodName, methodDesc,
						builder.currentInsnIndex(), opcode, branch,
						builder.currentLine());
				standardDescriptors[probeId] = descriptor;
				standardMeanings[probeId] = descriptor.toCoreMeaning();
			}
		}
	}

	private static final class StaticInstructionsBuilder {

		private final boolean trackCfg;
		private int currentLine = ISourceNode.UNKNOWN_LINE;
		private int currentInsnIndex = -1;
		private int currentOpcode = -1;
		private StaticInstruction currentInsn;
		private final Map<AbstractInsnNode, StaticInstruction> instructions;
		private final Map<Label, StaticInstruction> labelInstructions;
		private final List<Label> currentLabels;
		private final List<Jump> jumps;

		StaticInstructionsBuilder(final boolean trackCfg) {
			this.trackCfg = trackCfg;
			if (trackCfg) {
				this.instructions = new HashMap<>();
				this.labelInstructions = new IdentityHashMap<>();
				this.currentLabels = new ArrayList<>(2);
				this.jumps = new ArrayList<>();
			} else {
				this.instructions = null;
				this.labelInstructions = null;
				this.currentLabels = null;
				this.jumps = null;
			}
		}

		void setCurrentLine(final int line) {
			currentLine = line;
		}

		int currentLine() {
			return currentLine;
		}

		int currentInsnIndex() {
			return currentInsnIndex;
		}

		int currentOpcode() {
			return currentOpcode;
		}

		void addLabel(final Label label) {
			if (!trackCfg) {
				return;
			}
			currentLabels.add(label);
			if (!LabelInfo.isSuccessor(label)) {
				noSuccessor();
			}
		}

		void addInstruction(final AbstractInsnNode node) {
			currentInsnIndex++;
			currentOpcode = node.getOpcode();
			if (!trackCfg) {
				return;
			}
			final StaticInstruction insn = new StaticInstruction(currentLine);
			final int labelCount = currentLabels.size();
			if (labelCount > 0) {
				for (int i = labelCount; --i >= 0;) {
					labelInstructions.put(currentLabels.get(i), insn);
				}
				currentLabels.clear();
			}
			if (currentInsn != null) {
				currentInsn.addInstructionBranch(insn, 0);
			}
			currentInsn = insn;
			instructions.put(node, insn);
		}

		void noSuccessor() {
			if (trackCfg) {
				currentInsn = null;
			}
		}

		void addJump(final Label target, final int branch) {
			if (trackCfg) {
				jumps.add(new Jump(currentInsn, target, branch));
			}
		}

		void addProbe(final int probeId, final int branch) {
			if (trackCfg) {
				currentInsn.addProbeBranch(probeId, branch);
			}
		}

		Map<AbstractInsnNode, StaticInstruction> getInstructions() {
			for (final Jump j : jumps) {
				final StaticInstruction target = labelInstructions
						.get(j.target);
				j.source.addInstructionBranch(target, j.branch);
			}
			return instructions;
		}

		private record Jump(StaticInstruction source, Label target,
				int branch) {
		}
	}

	private static final class StaticInstruction {

		private final int line;
		private final List<BitSet> branchProbes = new ArrayList<>(2);
		private StaticInstruction predecessor;
		private int predecessorBranch;

		StaticInstruction(final int line) {
			this.line = line;
		}

		void addInstructionBranch(final StaticInstruction target,
				final int branch) {
			target.predecessor = this;
			target.predecessorBranch = branch;
			final BitSet targetAll = target.allProbes();
			if (!targetAll.isEmpty()) {
				propagateProbes(this, branch, targetAll);
			}
		}

		void addProbeBranch(final int probeId, final int branch) {
			propagateProbe(this, branch, probeId);
		}

		private static void propagateProbe(StaticInstruction insn, int branch,
				final int probeId) {
			while (insn != null) {
				final BitSet probes = insn.getOrCreateBranchProbes(branch);
				if (probes.get(probeId)) {
					break;
				}
				probes.set(probeId);
				branch = insn.predecessorBranch;
				insn = insn.predecessor;
			}
		}

		private static void propagateProbes(StaticInstruction insn, int branch,
				final BitSet incoming) {
			while (insn != null) {
				final BitSet probes = insn.getOrCreateBranchProbes(branch);
				final int before = probes.cardinality();
				probes.or(incoming);
				if (probes.cardinality() == before) {
					break;
				}
				branch = insn.predecessorBranch;
				insn = insn.predecessor;
			}
		}

		private BitSet getOrCreateBranchProbes(final int branch) {
			while (branchProbes.size() <= branch) {
				branchProbes.add(null);
			}
			BitSet probes = branchProbes.get(branch);
			if (probes == null) {
				probes = new BitSet();
				branchProbes.set(branch, probes);
			}
			return probes;
		}

		BitSet probesForBranch(final int branch) {
			if (branch < 0 || branch >= branchProbes.size()) {
				return null;
			}
			return branchProbes.get(branch);
		}

		BitSet allProbes() {
			final BitSet union = new BitSet();
			for (final BitSet branch : branchProbes) {
				if (branch != null) {
					union.or(branch);
				}
			}
			return union;
		}

		StaticInstruction merge(final StaticInstruction other) {
			final StaticInstruction result = new StaticInstruction(this.line);
			final int count = Math.max(this.branchProbes.size(),
					other.branchProbes.size());
			for (int b = 0; b < count; b++) {
				final BitSet a = this.probesForBranch(b);
				final BitSet c = other.probesForBranch(b);
				if (a != null || c != null) {
					final BitSet combined = result.getOrCreateBranchProbes(b);
					if (a != null) {
						combined.or(a);
					}
					if (c != null) {
						combined.or(c);
					}
				}
			}
			return result;
		}

		StaticInstruction replaceBranches(final Replacements replacements,
				final Map<AbstractInsnNode, StaticInstruction> postMerge) {
			final StaticInstruction result = new StaticInstruction(this.line);
			int branchIndex = 0;
			for (final Collection<Replacements.InstructionBranch> newBranch : replacements
					.values()) {
				BitSet combined = null;
				for (final Replacements.InstructionBranch from : newBranch) {
					final BitSet sourceProbes = postMerge.get(from.instruction)
							.probesForBranch(from.branch);
					if (sourceProbes != null && !sourceProbes.isEmpty()) {
						if (combined == null) {
							combined = result
									.getOrCreateBranchProbes(branchIndex);
						}
						combined.or(sourceProbes);
					}
				}
				branchIndex++;
			}
			return result;
		}
	}

	private static final class StaticMethodCoverageCalculator
			implements IFilterOutput {

		private final Map<AbstractInsnNode, StaticInstruction> instructions;
		private final Set<AbstractInsnNode> ignored = new HashSet<>();
		private final Map<AbstractInsnNode, AbstractInsnNode> merged = new HashMap<>();
		private final Map<AbstractInsnNode, Replacements> replacements = new HashMap<>();

		StaticMethodCoverageCalculator(
				final Map<AbstractInsnNode, StaticInstruction> instructions) {
			this.instructions = instructions;
		}

		boolean isSupported() {
			for (final Map.Entry<AbstractInsnNode, AbstractInsnNode> entry : merged
					.entrySet()) {
				final AbstractInsnNode node = entry.getKey();
				if (node == null || !instructions.containsKey(node)) {
					return false;
				}
				final AbstractInsnNode rep = findRepresentative(node);
				if (rep == null || !instructions.containsKey(rep)) {
					return false;
				}
			}
			for (final Map.Entry<AbstractInsnNode, Replacements> entry : replacements
					.entrySet()) {
				final AbstractInsnNode target = entry.getKey();
				final Replacements replacement = entry.getValue();
				if (target == null || replacement == null
						|| !instructions.containsKey(target)) {
					return false;
				}
				for (final Collection<Replacements.InstructionBranch> branch : replacement
						.values()) {
					for (final Replacements.InstructionBranch from : branch) {
						if (from == null || from.instruction == null
								|| from.branch < 0 || !instructions
										.containsKey(from.instruction)) {
							return false;
						}
						if (from.instruction != target
								&& replacements.containsKey(from.instruction)) {
							return false;
						}
					}
				}
			}
			return true;
		}

		MethodResult calculate() {
			applyMerges();
			applyReplacements();

			boolean containsCode = false;
			final BitSet hitProbes = new BitSet();
			final Map<Integer, BitSet> lineToProbes = new HashMap<>();
			for (final Map.Entry<AbstractInsnNode, StaticInstruction> entry : instructions
					.entrySet()) {
				if (!ignored.contains(entry.getKey())) {
					containsCode = true;
					final StaticInstruction insn = entry.getValue();
					final BitSet insnProbes = insn.allProbes();
					if (!insnProbes.isEmpty()) {
						hitProbes.or(insnProbes);
						if (insn.line != ISourceNode.UNKNOWN_LINE) {
							lineToProbes
									.computeIfAbsent(Integer.valueOf(insn.line),
											k -> new BitSet())
									.or(insnProbes);
						}
					}
				}
			}
			return new MethodResult(containsCode, hitProbes, lineToProbes);
		}

		private void applyMerges() {
			for (final Map.Entry<AbstractInsnNode, AbstractInsnNode> entry : merged
					.entrySet()) {
				final AbstractInsnNode node = entry.getKey();
				final StaticInstruction insn = instructions.get(node);
				final AbstractInsnNode rep = findRepresentative(node);
				ignored.add(node);
				instructions.put(rep, instructions.get(rep).merge(insn));
				entry.setValue(rep);
			}
			for (final Map.Entry<AbstractInsnNode, AbstractInsnNode> entry : merged
					.entrySet()) {
				instructions.put(entry.getKey(),
						instructions.get(entry.getValue()));
			}
		}

		private void applyReplacements() {
			if (replacements.isEmpty()) {
				return;
			}
			final Map<AbstractInsnNode, StaticInstruction> postMergeSnapshot = new HashMap<>(
					instructions);
			for (final Map.Entry<AbstractInsnNode, Replacements> entry : replacements
					.entrySet()) {
				final AbstractInsnNode node = entry.getKey();
				instructions.put(node, postMergeSnapshot.get(node)
						.replaceBranches(entry.getValue(), postMergeSnapshot));
			}
		}

		private AbstractInsnNode findRepresentative(AbstractInsnNode i) {
			AbstractInsnNode r;
			while ((r = merged.get(i)) != null) {
				i = r;
			}
			return i;
		}

		@Override
		public void ignore(final AbstractInsnNode fromInclusive,
				final AbstractInsnNode toInclusive) {
			for (AbstractInsnNode i = fromInclusive; i != toInclusive; i = i
					.getNext()) {
				ignored.add(i);
			}
			ignored.add(toInclusive);
		}

		@Override
		public void merge(AbstractInsnNode i1, AbstractInsnNode i2) {
			i1 = findRepresentative(i1);
			i2 = findRepresentative(i2);
			if (i1 != i2) {
				merged.put(i2, i1);
			}
		}

		@Override
		public void replaceBranches(final AbstractInsnNode source,
				final Replacements replacements) {
			this.replacements.put(source, replacements);
		}

		private record MethodResult(boolean containsCode, BitSet hitProbes,
				Map<Integer, BitSet> lineToProbes) {
		}
	}

}
