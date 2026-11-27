/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.util.Utils;

import java.util.UUID;

/**
 * A roster id with its schema id.
 */
public class RosterId {

    @NonNull
    public final UUID id;
    @NonNull
    public final UUID schemaId;

    @Nullable
    public static RosterId create(@Nullable String rosterId) {

        if (rosterId == null) {
            return null;
        }
        final String[] parts = rosterId.split(":");
        if (parts.length != 2) {
            return null;
        }
        final UUID id = Utils.toUUID(parts[0]);
        final UUID schemaId = Utils.toUUID(parts[1]);
        if (id == null || schemaId == null) {
            return null;
        }

        return new RosterId(id, schemaId);
    }

    public RosterId(@NonNull UUID id, @NonNull UUID schemaId) {

        this.id = id;
        this.schemaId = schemaId;
    }

    @Override
    @NonNull
    public String toString() {

        return id + ":" + schemaId;
    }
}
