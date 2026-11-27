/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.modules;

public interface CodedType {
    /**
     * Get the stable code to save the object in the database.
     * @return the stable code.
     */
    int getCode();
}
