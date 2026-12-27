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
package org.jacoco.agent.rt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable detached execution data snapshot captured by the TIA agent SPI.
 * Subsequent live probe writes and resets cannot alter its contents.
 */
public final class TiaEvidenceSnapshot {

	private final TiaEvidenceMetadata metadata;

	private final List<TiaClassHits> classHits;

	/**
	 * Creates an immutable snapshot from the given metadata and class hit
	 * records.
	 *
	 * @param metadata
	 *            collection identity, scope, and layout provenance metadata
	 * @param classHits
	 *            hit-bearing class records captured in this snapshot
	 */
	public TiaEvidenceSnapshot(final TiaEvidenceMetadata metadata,
			final List<TiaClassHits> classHits) {
		if (metadata == null) {
			throw new NullPointerException("metadata");
		}
		if (classHits == null) {
			throw new NullPointerException("classHits");
		}
		if (classHits.isEmpty()) {
			this.classHits = Collections.emptyList();
		} else {
			final List<TiaClassHits> copy = new ArrayList<TiaClassHits>(
					classHits.size());
			for (final TiaClassHits entry : classHits) {
				if (entry == null) {
					throw new NullPointerException("classHits element");
				}
				copy.add(entry);
			}
			this.classHits = Collections.unmodifiableList(copy);
		}
		this.metadata = metadata;
	}

	/**
	 * Returns the monotonic snapshot identifier assigned by the runtime.
	 *
	 * @return snapshot identifier
	 */
	public long getSnapshotId() {
		return metadata.getSnapshotId();
	}

	/**
	 * Returns the collection metadata for this snapshot.
	 *
	 * @return evidence metadata
	 */
	public TiaEvidenceMetadata getMetadata() {
		return metadata;
	}

	/**
	 * Returns an unmodifiable list of hit-bearing class records in this
	 * snapshot.
	 *
	 * @return unmodifiable list of class hits
	 */
	public List<TiaClassHits> getClassHits() {
		return classHits;
	}

	/**
	 * Returns the number of hit-bearing classes in this snapshot.
	 *
	 * @return hit class count
	 */
	public int getHitClassCount() {
		return classHits.size();
	}

	/**
	 * Returns whether any class in this snapshot recorded probe hits.
	 *
	 * @return <code>true</code> if at least one class had hits
	 */
	public boolean hasHits() {
		return !classHits.isEmpty();
	}

	/**
	 * Delivers this snapshot's metadata and owned detached class hit arrays to
	 * the given listener without {@code .exec} serialization.
	 *
	 * @param listener
	 *            listener to receive collection metadata and class hits
	 */
	public void accept(final ITiaEvidenceListener listener) {
		if (listener == null) {
			throw new NullPointerException("listener");
		}
		listener.onCollectionStart(metadata);
		for (final TiaClassHits entry : classHits) {
			listener.onClassHits(entry.getClassId(), entry.getClassName(),
					entry.getProbes(), entry.getLayoutProvenance());
		}
		listener.onCollectionEnd(metadata);
	}

	@Override
	public String toString() {
		return String.format(
				"TiaEvidenceSnapshot[snapshotId=%d, hitClasses=%d, metadata=%s]",
				Long.valueOf(getSnapshotId()),
				Integer.valueOf(classHits.size()), metadata);
	}

}
