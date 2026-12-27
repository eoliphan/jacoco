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
package org.jacoco.tia.benchmark.forked.app;

import java.util.HashMap;
import java.util.Map;

/**
 * Representative application domain services exercised by the forked-JVM JUnit
 * 5 suites under {@code includes=org.jacoco.tia.benchmark.forked.app.*}.
 */
public final class DomainWorkloadApp {

	private DomainWorkloadApp() {
	}

	/**
	 * Pricing engine with tiered discounts, regional tax brackets, and promo
	 * code adjustments.
	 */
	public static final class OrderPricer {

		public long priceOrder(final int itemCount, final long unitCents,
				final int tier, final boolean expressShipping) {
			if (itemCount <= 0 || unitCents < 0L) {
				return 0L;
			}
			long subtotal = unitCents * itemCount;
			final int discountPct = resolveDiscountPercent(itemCount, tier);
			subtotal -= (subtotal * discountPct) / 100L;
			final long tax = computeTaxCents(subtotal, tier);
			final long shipping = expressShipping ? computeExpressFee(itemCount)
					: computeStandardFee(subtotal);
			return subtotal + tax + shipping;
		}

		public int resolveDiscountPercent(final int itemCount, final int tier) {
			int discount = 0;
			switch (tier & 3) {
			case 0:
				discount = itemCount >= 20 ? 5 : 0;
				break;
			case 1:
				discount = itemCount >= 10 ? 10 : 4;
				break;
			case 2:
				discount = itemCount >= 5 ? 15 : 8;
				break;
			default:
				discount = itemCount >= 3 ? 20 : 12;
				break;
			}
			if (itemCount > 100) {
				discount += 3;
			}
			return Math.min(discount, 35);
		}

		public long computeTaxCents(final long subtotal, final int tier) {
			if (subtotal <= 0L) {
				return 0L;
			}
			final int rateBps = (tier % 2 == 0) ? 725 : 850;
			return (subtotal * rateBps + 5000L) / 10000L;
		}

		private long computeExpressFee(final int itemCount) {
			return itemCount > 10 ? 1995L : 1295L;
		}

		private long computeStandardFee(final long subtotal) {
			return subtotal >= 10000L ? 0L : 595L;
		}

	}

	/**
	 * Inventory ledger tracking reservations, restocks, and batch
	 * reconciliations.
	 */
	public static final class InventoryLedger {

		private final int[] buckets;

		public InventoryLedger(final int bucketCount) {
			this.buckets = new int[Math.max(8, bucketCount)];
			for (int i = 0; i < this.buckets.length; i++) {
				this.buckets[i] = 100 + ((i * 17) & 63);
			}
		}

		public int reserve(final int skuIndex, final int quantity) {
			final int slot = (skuIndex & Integer.MAX_VALUE) % buckets.length;
			if (quantity <= 0) {
				return 0;
			}
			final int available = buckets[slot];
			if (available >= quantity) {
				buckets[slot] = available - quantity;
				return quantity;
			}
			buckets[slot] = 0;
			return available;
		}

		public int restock(final int skuIndex, final int quantity) {
			final int slot = (skuIndex & Integer.MAX_VALUE) % buckets.length;
			if (quantity <= 0) {
				return buckets[slot];
			}
			final int updated = Math.min(10000, buckets[slot] + quantity);
			buckets[slot] = updated;
			return updated;
		}

		public long auditChecksum(final int stride) {
			final int step = Math.max(1, stride);
			long sum = 0L;
			for (int i = 0; i < buckets.length; i += step) {
				final int value = buckets[i];
				if ((value & 1) == 0) {
					sum += value * 3L;
				} else {
					sum += value * 5L + 1L;
				}
			}
			return sum;
		}

	}

	/**
	 * Request routing and fallback selection engine.
	 */
	public static final class RoutingEngine {

		public int selectShard(final int tenantId, final int priority,
				final int shardCount) {
			if (shardCount <= 1) {
				return 0;
			}
			int hash = tenantId * 0x45d9f3b;
			hash = ((hash >>> 16) ^ hash) * 0x45d9f3b;
			hash = (hash >>> 16) ^ hash;
			final int primary = (hash & Integer.MAX_VALUE) % shardCount;
			if (priority >= 8 && (primary & 1) == 1) {
				return (primary + 1) % shardCount;
			}
			if (priority <= 1) {
				return (primary + shardCount - 1) % shardCount;
			}
			return primary;
		}

		public int scoreRoute(final int latencyMs, final int errorRateBps,
				final boolean healthy) {
			if (!healthy) {
				return -1000;
			}
			int score = 1000 - latencyMs * 2;
			if (errorRateBps > 500) {
				score -= 400;
			} else if (errorRateBps > 100) {
				score -= 120;
			}
			return Math.max(0, score);
		}

	}

	/**
	 * Payload and checksum validation pipeline.
	 */
	public static final class ValidationPipeline {

		public boolean validateToken(final String token, final int minLength) {
			if (token == null || token.length() < minLength) {
				return false;
			}
			int letters = 0;
			int digits = 0;
			for (int i = 0; i < token.length(); i++) {
				final char ch = token.charAt(i);
				if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) {
					letters++;
				} else if (ch >= '0' && ch <= '9') {
					digits++;
				} else if (ch != '-' && ch != '_') {
					return false;
				}
			}
			return letters > 0 && digits > 0;
		}

		public int rollingChecksum(final int seed, final int rounds) {
			int acc = seed ^ 0x5A5A5A5A;
			for (int i = 0; i < rounds; i++) {
				acc = Integer.rotateLeft(acc, 5) ^ (i * 31 + seed);
				if ((acc & 7) == 0) {
					acc += 13;
				} else if ((acc & 3) == 1) {
					acc -= 7;
				} else {
					acc ^= 0x1F;
				}
			}
			return acc;
		}

	}

	/**
	 * Schema and query-cost metadata registry used both during shared startup
	 * and test queries.
	 */
	public static final class SchemaRegistry {

		private final Map<String, Integer> tableCardinality = new HashMap<String, Integer>();

		public void registerTable(final String name, final int rows) {
			if (name == null || name.isEmpty()) {
				return;
			}
			tableCardinality.put(name, Integer.valueOf(Math.max(0, rows)));
		}

		public int estimateJoinCost(final String leftTable,
				final String rightTable, final boolean indexed) {
			final Integer left = tableCardinality.get(leftTable);
			final Integer right = tableCardinality.get(rightTable);
			final int lRows = left == null ? 10 : left.intValue();
			final int rRows = right == null ? 10 : right.intValue();
			if (indexed) {
				return lRows
						+ (int) Math.max(1L, Math.round(Math.log(rRows + 2)));
			}
			return Math.min(1000000, lRows * Math.max(1, rRows / 10));
		}

		public int tableCount() {
			return tableCardinality.size();
		}

	}

	/**
	 * Windowed metrics aggregation and anomaly detection.
	 */
	public static final class AnalyticsAggregator {

		public int summarizeWindow(final int baseValue, final int samples) {
			if (samples <= 0) {
				return 0;
			}
			int min = Integer.MAX_VALUE;
			int max = Integer.MIN_VALUE;
			long total = 0L;
			int anomalies = 0;
			for (int i = 0; i < samples; i++) {
				final int sample = ((baseValue + i * 37) * 17) & 0x3FF;
				if (sample < min) {
					min = sample;
				}
				if (sample > max) {
					max = sample;
				}
				if (sample > 900) {
					anomalies++;
				}
				total += sample;
			}
			final int mean = (int) (total / samples);
			return mean + (max - min) + anomalies * 11;
		}

	}

}
