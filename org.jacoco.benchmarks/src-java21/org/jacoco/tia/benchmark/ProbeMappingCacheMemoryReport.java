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
package org.jacoco.tia.benchmark;

import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jacoco.tia.CacheStats;
import org.jacoco.tia.EntryProbePolicy;
import org.jacoco.tia.FilterPolicy;
import org.jacoco.tia.ProbeMappingCache;
import org.jacoco.tia.ProbeMappingResult;
import org.openjdk.jol.datamodel.Model64;
import org.openjdk.jol.info.ClassData;
import org.openjdk.jol.layouters.HotSpotLayouter;
import org.openjdk.jol.layouters.Layouter;

/**
 * Measures retained heap memory of {@link ProbeMappingCache} entries using
 * OpenJDK JOL {@link HotSpotLayouter} (64-bit HotSpot model with compressed
 * references and compressed class pointers, 8-byte aligned).
 */
public final class ProbeMappingCacheMemoryReport {

	private static final Layouter HOTSPOT_64_COMPRESSED = new HotSpotLayouter(
			new Model64(true, true), 21);

	private static final int CONCURRENT_HASH_MAP_NODE_BYTES = 32;

	private static final int MAX_CONCURRENT_HASH_MAP_CAPACITY = 1 << 30;

	private ProbeMappingCacheMemoryReport() {
	}

	static MemorySnapshot measure(final String corpusPath,
			final EntryProbePolicy policy) throws IOException {
		final List<RepeatedAnalysisWorkload.ClassEntry> corpus = RepeatedAnalysisWorkload
				.loadCorpus(corpusPath, policy);
		if (corpus.isEmpty()) {
			throw new IllegalStateException(
					"No coverable classes found for path: " + corpusPath);
		}

		final ProbeMappingCache emptyCache = new ProbeMappingCache();
		final long emptyCacheBytes = retainedBytes(emptyCache,
				HOTSPOT_64_COMPRESSED);

		final ProbeMappingCache populatedCache = new ProbeMappingCache();
		final long[] singleEntryBytes = new long[corpus.size()];
		long corpusTotalBytes = 0L;
		int totalStandardProbes = 0;
		int totalProbes = 0;

		for (int i = 0; i < corpus.size(); i++) {
			final RepeatedAnalysisWorkload.ClassEntry entry = corpus.get(i);
			corpusTotalBytes += entry.classBytes.bytes.length;
			totalStandardProbes += entry.standardProbeCount;
			totalProbes += entry.totalProbeCount;

			final ProbeMappingResult result = populatedCache.resolve(
					entry.classBytes.bytes, FilterPolicy.STANDARD,
					entry.zeroHitEvidence);
			if (!result.isAvailable()) {
				throw new IllegalStateException("Failed to build mapping for "
						+ entry.className + ": " + result);
			}

			final ProbeMappingCache singleCache = new ProbeMappingCache();
			final ProbeMappingResult singleResult = singleCache.resolve(
					entry.classBytes.bytes, FilterPolicy.STANDARD,
					entry.zeroHitEvidence);
			if (!singleResult.isAvailable()) {
				throw new IllegalStateException(
						"Failed to build single-entry mapping for "
								+ entry.className + ": " + singleResult);
			}
			singleEntryBytes[i] = Math.max(0L,
					retainedBytes(singleCache, HOTSPOT_64_COMPRESSED)
							- emptyCacheBytes);
		}

		final long populatedCacheBytes = retainedBytes(populatedCache,
				HOTSPOT_64_COMPRESSED);
		final long netEntriesBytes = Math.max(0L,
				populatedCacheBytes - emptyCacheBytes);
		Arrays.sort(singleEntryBytes);

		return new MemorySnapshot(corpusPath, policy,
				HOTSPOT_64_COMPRESSED.toString(), corpus.size(),
				corpusTotalBytes, totalStandardProbes, totalProbes,
				emptyCacheBytes, populatedCacheBytes, netEntriesBytes,
				singleEntryBytes[0], percentile(singleEntryBytes, 50),
				percentile(singleEntryBytes, 95),
				singleEntryBytes[singleEntryBytes.length - 1],
				populatedCache.stats());
	}

	/**
	 * Computes retained heap size of an object graph rooted at {@code root}
	 * using JOL's {@link HotSpotLayouter} without requiring
	 * {@code Unsafe.objectFieldOffset} on Java {@code record} classes or
	 * {@code --add-opens} on {@code java.base}.
	 */
	static long retainedBytes(final Object root, final Layouter layouter) {
		final IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<Object, Boolean>();
		final Deque<Object> queue = new ArrayDeque<Object>();
		if (root != null) {
			visited.put(root, Boolean.TRUE);
			queue.add(root);
		}

		long total = 0L;
		while (!queue.isEmpty()) {
			final Object current = queue.poll();
			final Class<?> type = current.getClass();

			if (type == String.class) {
				final String text = (String) current;
				total += layouter.layout(ClassData.parseClass(String.class))
						.instanceSize();
				final int backingLen = isLatin1(text) ? text.length()
						: text.length() * 2;
				total += layouter
						.layout(ClassData.parseInstance(new byte[backingLen]))
						.instanceSize();
				continue;
			}

			if (type.isArray()) {
				total += layouter.layout(ClassData.parseInstance(current))
						.instanceSize();
				if (!type.getComponentType().isPrimitive()) {
					final int len = Array.getLength(current);
					for (int i = 0; i < len; i++) {
						enqueue(Array.get(current, i), visited, queue);
					}
				}
				continue;
			}

			if (current instanceof ConcurrentHashMap<?, ?>) {
				final Map<?, ?> map = (Map<?, ?>) current;
				total += layouter
						.layout(ClassData.parseClass(ConcurrentHashMap.class))
						.instanceSize();
				final int entryCount = map.size();
				if (entryCount > 0) {
					final int tableCapacity = concurrentHashMapTableCapacity(
							entryCount);
					total += layouter
							.layout(ClassData
									.parseInstance(new Object[tableCapacity]))
							.instanceSize();
					total += (long) entryCount * CONCURRENT_HASH_MAP_NODE_BYTES;
					for (final Map.Entry<?, ?> entry : map.entrySet()) {
						enqueue(entry.getKey(), visited, queue);
						enqueue(entry.getValue(), visited, queue);
					}
				}
				continue;
			}

			if (type.isEnum()) {
				continue;
			}

			total += layouter.layout(ClassData.parseInstance(current))
					.instanceSize();

			if (isJdkType(type)) {
				continue;
			}

			Class<?> cursor = type;
			while (cursor != null && cursor != Object.class
					&& !isJdkType(cursor)) {
				final Field[] fields = cursor.getDeclaredFields();
				for (int i = 0; i < fields.length; i++) {
					final Field field = fields[i];
					if (Modifier.isStatic(field.getModifiers())
							|| field.getType().isPrimitive()) {
						continue;
					}
					field.setAccessible(true);
					try {
						enqueue(field.get(current), visited, queue);
					} catch (final IllegalAccessException e) {
						throw new IllegalStateException(
								"Unable to read field " + field, e);
					}
				}
				cursor = cursor.getSuperclass();
			}
		}
		return total;
	}

	private static void enqueue(final Object value,
			final IdentityHashMap<Object, Boolean> visited,
			final Deque<Object> queue) {
		if (value != null && !visited.containsKey(value)) {
			visited.put(value, Boolean.TRUE);
			queue.add(value);
		}
	}

	private static boolean isJdkType(final Class<?> type) {
		final String name = type.getName();
		return name.startsWith("java.") || name.startsWith("javax.")
				|| name.startsWith("jdk.") || name.startsWith("sun.");
	}

	private static boolean isLatin1(final String text) {
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) > 0xFF) {
				return false;
			}
		}
		return true;
	}

	private static int concurrentHashMapTableCapacity(final int size) {
		int capacity = 16;
		while (capacity < MAX_CONCURRENT_HASH_MAP_CAPACITY
				&& size >= (capacity - (capacity >>> 2))) {
			capacity <<= 1;
		}
		return capacity;
	}

	private static long percentile(final long[] sorted, final int p) {
		final int index = Math.min(sorted.length - 1,
				(int) Math.ceil((p / 100.0) * sorted.length) - 1);
		return sorted[Math.max(0, index)];
	}

	public static void main(final String[] args) throws IOException {
		final String corpusPath = args.length > 0 ? args[0]
				: RepeatedAnalysisWorkload.CLASSPATH_CORE_CORPUS;
		final EntryProbePolicy[] policies = new EntryProbePolicy[] {
				EntryProbePolicy.NONE, EntryProbePolicy.SELECTIVE };
		for (int i = 0; i < policies.length; i++) {
			final MemorySnapshot snapshot = measure(corpusPath, policies[i]);
			System.out.println(snapshot.formatReport());
		}
	}

	static final class MemorySnapshot {

		final String corpusPath;
		final EntryProbePolicy entryProbePolicy;
		final String layoutModel;
		final int classCount;
		final long corpusTotalBytes;
		final int totalStandardProbes;
		final int totalProbes;
		final long emptyCacheBytes;
		final long populatedCacheBytes;
		final long netEntriesBytes;
		final long minSingleEntryBytes;
		final long p50SingleEntryBytes;
		final long p95SingleEntryBytes;
		final long maxSingleEntryBytes;
		final CacheStats stats;

		MemorySnapshot(final String corpusPath,
				final EntryProbePolicy entryProbePolicy,
				final String layoutModel, final int classCount,
				final long corpusTotalBytes, final int totalStandardProbes,
				final int totalProbes, final long emptyCacheBytes,
				final long populatedCacheBytes, final long netEntriesBytes,
				final long minSingleEntryBytes, final long p50SingleEntryBytes,
				final long p95SingleEntryBytes, final long maxSingleEntryBytes,
				final CacheStats stats) {
			this.corpusPath = corpusPath;
			this.entryProbePolicy = entryProbePolicy;
			this.layoutModel = layoutModel;
			this.classCount = classCount;
			this.corpusTotalBytes = corpusTotalBytes;
			this.totalStandardProbes = totalStandardProbes;
			this.totalProbes = totalProbes;
			this.emptyCacheBytes = emptyCacheBytes;
			this.populatedCacheBytes = populatedCacheBytes;
			this.netEntriesBytes = netEntriesBytes;
			this.minSingleEntryBytes = minSingleEntryBytes;
			this.p50SingleEntryBytes = p50SingleEntryBytes;
			this.p95SingleEntryBytes = p95SingleEntryBytes;
			this.maxSingleEntryBytes = maxSingleEntryBytes;
			this.stats = stats;
		}

		double bytesPerClass() {
			return (double) netEntriesBytes / classCount;
		}

		double bytesPerProbe() {
			return (double) netEntriesBytes / totalProbes;
		}

		double cacheToBytecodeRatio() {
			return (double) netEntriesBytes / corpusTotalBytes;
		}

		String formatReport() {
			return String.format(Locale.ROOT,
					"ProbeMappingCache Memory Report (%s, policy=%s)%n"
							+ "  Layout model:           %s%n"
							+ "  Corpus classes:         %,d%n"
							+ "  Corpus bytecode:        %,d B (%.1f B/class)%n"
							+ "  Total probes:           %,d (standard=%,d, entry=%,d)%n"
							+ "  Empty cache retained:   %,d B%n"
							+ "  Populated cache total:  %,d B%n"
							+ "  Net entries retained:   %,d B%n"
							+ "  Mean memory per class:  %,.1f B/class (%.2f KiB/class)%n"
							+ "  Memory per probe:       %,.1f B/probe%n"
							+ "  Cache/bytecode ratio:   %.2fx%n"
							+ "  Single-entry marginal:  min=%,d B, p50=%,d B, p95=%,d B, max=%,d B%n"
							+ "  Cache stats:            builds=%d, hits=%d, misses=%d, stockFallbacks=%d",
					corpusPath, entryProbePolicy, layoutModel,
					Integer.valueOf(classCount), Long.valueOf(corpusTotalBytes),
					Double.valueOf((double) corpusTotalBytes / classCount),
					Integer.valueOf(totalProbes),
					Integer.valueOf(totalStandardProbes),
					Integer.valueOf(totalProbes - totalStandardProbes),
					Long.valueOf(emptyCacheBytes),
					Long.valueOf(populatedCacheBytes),
					Long.valueOf(netEntriesBytes),
					Double.valueOf(bytesPerClass()),
					Double.valueOf(bytesPerClass() / 1024.0),
					Double.valueOf(bytesPerProbe()),
					Double.valueOf(cacheToBytecodeRatio()),
					Long.valueOf(minSingleEntryBytes),
					Long.valueOf(p50SingleEntryBytes),
					Long.valueOf(p95SingleEntryBytes),
					Long.valueOf(maxSingleEntryBytes),
					Long.valueOf(stats.builds()), Long.valueOf(stats.hits()),
					Long.valueOf(stats.misses()),
					Long.valueOf(stats.stockFallbacks()));
		}

	}

}
