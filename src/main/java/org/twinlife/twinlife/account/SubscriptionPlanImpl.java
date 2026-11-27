/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.account;

import androidx.annotation.NonNull;

import org.twinlife.twinlife.AccountService;

/**
 * Description of a subscription plan proposed by the server.
 */
class SubscriptionPlanImpl implements AccountService.SubscriptionPlan {

    @NonNull
    private final String mId;
    @NonNull
    private final String mName;
    private final long mAmount;
    private final long mAmountUnit;
    private final long mNoteClass;
    private final long mDuration;

    SubscriptionPlanImpl(@NonNull String id, @NonNull String name, long amount, long amountUnit,
                         long noteClass, long duration) {

        mId = id;
        mName = name;
        mAmount = amount;
        mAmountUnit = amountUnit;
        mNoteClass = noteClass;
        mDuration = duration;
    }

    @Override
    @NonNull
    public String getId() {

        return mId;
    }

    @Override
    @NonNull
    public String getName() {

        return mName;
    }

    @Override
    public long getAmount() {

        return mAmount;
    }

    @Override
    public long getAmountUnit() {

        return mAmountUnit;
    }

    @Override
    public long getNoteClass() {

        return mNoteClass;
    }

    @Override
    public long getDuration() {

        return mDuration;
    }

    @SuppressWarnings("StringBufferReplaceableByString")
    @NonNull
    @Override
    public String toString() {
        StringBuilder stringBuilder = new StringBuilder();

        stringBuilder.append("SubscriptionPlan[");
        stringBuilder.append(" id=");
        stringBuilder.append(mId);
        stringBuilder.append(" name=");
        stringBuilder.append(mName);
        stringBuilder.append(" amount=");
        stringBuilder.append(mAmount);
        stringBuilder.append(" amountUnit=");
        stringBuilder.append(mAmountUnit);
        stringBuilder.append(" noteClass=");
        stringBuilder.append(mNoteClass);
        stringBuilder.append(" duration=");
        stringBuilder.append(mDuration);
        stringBuilder.append("]");
        return stringBuilder.toString();
    }
}
