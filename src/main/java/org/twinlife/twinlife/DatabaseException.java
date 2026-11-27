/*
 *  Copyright (c) 2022-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;

import java.io.IOException;

/**
 * A database exception that can be raised while executing some database operation.
 */
public class DatabaseException extends IOException {

    private final ErrorCode mErrorCode;

    public DatabaseException() {
        super();
        mErrorCode = ErrorCode.DATABASE_ERROR;
    }

    public DatabaseException(Exception exception, @NonNull ErrorCode errorCode) {
        super(exception);
        mErrorCode = errorCode;
    }

    public DatabaseException(String message, @NonNull ErrorCode errorCode) {
        super(message);
        mErrorCode = errorCode;
    }

    /**
     * Get the error code of this exception.
     * @return the error code.
     */
    @NonNull
    public ErrorCode getErrorCode() {

        return mErrorCode;
    }
}
