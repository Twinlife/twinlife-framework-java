/*
 *  Copyright (c) 2026 twinlife SA.
 *
 *  All Rights Reserved.
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.ErrorCode;

/**
 * Class to return an error code associated with a result object.
 * @param <T>
 */
public class Result<T> {

    @NonNull
    public final ErrorCode errorCode;
    @Nullable
    public final T value;

    public Result(@NonNull ErrorCode errorCode) {
        this.errorCode = errorCode;
        this.value = null;
    }

    public Result(@NonNull T value) {
        this.value = value;
        this.errorCode = ErrorCode.SUCCESS;
    }

    public Result(@NonNull ErrorCode errorCode, @Nullable T value) {
        this.errorCode = errorCode;
        this.value = value;
    }

    public boolean isSuccess() {

        return this.errorCode == ErrorCode.SUCCESS && this.value != null;
    }
}
