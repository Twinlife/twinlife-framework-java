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

import java.util.List;

/**
 * A content that can be associated with a repository object:
 * - the content type is used to differentiate different contents associated to the same object,
 * - the content may have an expiration date and after the deadline it is removed,
 * - the content itself may be represented as a list of name/value pairs, or, as a binary
 *   raw content whose interpretation is specific to the content type.
 * - the content is always local to the application and stored in the SQLCipher database.
 */
public interface RepositoryContent {

    long getId();

    @NonNull
    RepositoryObject getSubject();

    int getType();

    long getCreationDate();

    long getModificationDate();

    long getExpirationDate();

    @Nullable
    List<BaseService.AttributeNameValue> getAttributes();

    @Nullable
    byte[] getContent();

    @Nullable
    ConversationService.DescriptorId getDescriptorId();
}
