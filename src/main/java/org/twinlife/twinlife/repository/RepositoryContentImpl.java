/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

import org.twinlife.twinlife.BaseService.AttributeNameValue;
import org.twinlife.twinlife.ConversationService.DescriptorId;
import org.twinlife.twinlife.RepositoryContent;
import org.twinlife.twinlife.RepositoryObject;

/**
 * A content that can be associated with a repository object:
 * - the content type is used to differentiate different contents associated to the same object,
 * - the content may have an expiration date and after the deadline it is removed,
 * - the content itself may be represented as a list of name/value pairs, or, as a binary
 *   raw content whose interpretation is specific to the content type.
 * - the content is always local to the application and stored in the SQLCipher database.
 */
public class RepositoryContentImpl implements RepositoryContent {
    private final long mId;
    private final RepositoryObject mSubject;
    private final int mType;
    private final long mCreationDate;
    private final long mExpirationDate;
    @Nullable
    private final DescriptorId mDescriptorId;
    private long mModificationDate;
    @Nullable
    private List<AttributeNameValue> mAttributes;
    @Nullable
    private byte[] mRawContent;

    RepositoryContentImpl(@NonNull RepositoryObject subject, long id, int type, long creationDate, long expirationDate,
                          long modificationDate, @Nullable DescriptorId descriptorId,
                          @Nullable List<AttributeNameValue> attributes, @Nullable byte[] rawContent) {
        mId = id;
        mSubject = subject;
        mType = type;
        mCreationDate = creationDate;
        mExpirationDate = expirationDate;
        mModificationDate = modificationDate;
        mDescriptorId = descriptorId;
        mAttributes = attributes;
        mRawContent = rawContent;
    }

    synchronized void update(@NonNull List<AttributeNameValue> attributes, long modificationDate) {

        mAttributes = attributes;
        mModificationDate = modificationDate;
        mRawContent = null;
    }

    synchronized void update(@NonNull byte[] rawContent, long modificationDate) {

        mRawContent = rawContent;
        mModificationDate = modificationDate;
        mAttributes = null;
    }

    /**
     * Get the internal database identifier.  This is unique across all database objects.
     *
     * @return the internal database id.
     */
    @Override
    public long getId() {

        return mId;
    }

    @NonNull
    public RepositoryObject getSubject() {

        return mSubject;
    }

    @Override
    public int getType() {

        return mType;
    }

    @Override
    public long getCreationDate() {

        return mCreationDate;
    }

    @Override
    public long getModificationDate() {

        return mModificationDate;
    }

    @Override
    public long getExpirationDate() {

        return mExpirationDate;
    }

    @Override
    @Nullable
    public synchronized List<AttributeNameValue> getAttributes() {

        return mAttributes;
    }

    @Nullable
    public synchronized byte[] getContent() {

        return mRawContent;
    }

    @Override
    @Nullable
    public DescriptorId getDescriptorId() {

        return mDescriptorId;
    }
}
