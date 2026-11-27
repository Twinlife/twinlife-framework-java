/*
 *  Copyright (c) 2015-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;

public interface Decoder {

    // P2P data blocks don't exceed 256k and websocket messages should follow that limit too.
    // The backup may save image content as a single data block, allow the maximum image size (4Mb).
    int MAX_STRING_LENGTH = 256 * 1024;
    int MAX_DATA_LENGTH = 4 * 1024 * 1024; // 4Mb PNG/JPG file max;
    int MAX_ATTRIBUTE_COUNT = 128;

    boolean readBoolean() throws SerializerException;

    int readInt() throws SerializerException;

    /**
     * Read an integer and verify it is in the range [0..max]
     * @param max the maximum length allowed.
     * @return the length
     * @throws SerializerException if the length is out of bounds.
     */
    default int readLength(int max) throws SerializerException {
        int length = readInt();
        if (length < 0 || length > max) {
            throw new SerializerException("Invalid data size");
        }
        return length;
    }

    long readLong() throws SerializerException;

    @NonNull
    UUID readUUID() throws SerializerException;

    @Nullable
    UUID readOptionalUUID() throws SerializerException;

    double readDouble() throws SerializerException;

    int readEnum() throws SerializerException;

    @NonNull
    String readString() throws SerializerException;

    @Nullable
    String readOptionalString() throws SerializerException;

    @SuppressWarnings("SameParameterValue")
    @NonNull
    ByteBuffer readBytes(@Nullable ByteBuffer old) throws SerializerException;

    @Nullable
    byte[] readOptionalBytes(@Nullable ByteBuffer old) throws SerializerException;

    @SuppressWarnings("SameParameterValue")
    void readFixed(@NonNull byte[] bytes, int start, int length) throws SerializerException;

    @Nullable
    List<BaseService.AttributeNameValue> readAttributes() throws SerializerException;

    boolean isEof();
}
