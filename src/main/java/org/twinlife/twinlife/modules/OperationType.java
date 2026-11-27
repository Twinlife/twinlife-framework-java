/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.modules;

import androidx.annotation.NonNull;

public interface OperationType extends CodedType {

    enum Rank {
        INVOKE,
        SYNCHRONIZE,
        MESSAGES,
        FILES
    }

    @NonNull
    default Rank getRank() {
        return Rank.MESSAGES;
    }
}
