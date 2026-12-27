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

/**
 * In-JVM listener invoked outside the runtime store lock with detached probe
 * hit arrays and evidence metadata without {@code .exec} serialization.
 */
public interface ITiaEvidenceListener {

	/**
	 * Called once before delivering any class hits for a collection.
	 *
	 * @param metadata
	 *            collection identity, scope, and layout provenance metadata
	 */
	void onCollectionStart(TiaEvidenceMetadata metadata);

	/**
	 * Called once for each class that recorded at least one probe hit during
	 * the collection interval.
	 *
	 * @param classId
	 *            CRC64 class identifier
	 * @param className
	 *            VM name of the class
	 * @param probes
	 *            owned detached copy of the class probe hit array
	 * @param layoutProvenance
	 *            per-class probe layout provenance including versioned layout
	 *            fingerprint when available
	 */
	void onClassHits(long classId, String className, boolean[] probes,
			TiaClassLayoutProvenance layoutProvenance);

	/**
	 * Called once after all hit-bearing classes for a collection have been
	 * delivered.
	 *
	 * @param metadata
	 *            collection identity, scope, and layout provenance metadata
	 */
	void onCollectionEnd(TiaEvidenceMetadata metadata);

}
