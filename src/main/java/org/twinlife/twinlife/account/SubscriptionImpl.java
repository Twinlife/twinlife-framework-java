/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.account;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.AccountService;

/**
 * Description of the subscription owned by the account.
 */
class SubscriptionImpl implements AccountService.Subscription {

    @NonNull
    private final AccountService.SubscriptionStatus mStatus;
    @NonNull
    private final AccountService.MerchantIdentification mMerchant;
    @Nullable
    private final AccountService.SubscriptionPlan mPlan;
    @NonNull
    private final String mFeatures;
    @NonNull
    private final String mPurchaseToken;
    private final long mValidationDate;
    private final long mExpirationDate;
    private final long mTerminationDate;

    SubscriptionImpl(@NonNull AccountService.SubscriptionStatus status,
                     @NonNull AccountService.MerchantIdentification merchant,
                     @Nullable AccountService.SubscriptionPlan plan, @NonNull String features,
                     @NonNull String purchaseToken,
                     long validationDate, long expirationDate, long terminationDate) {

        mStatus = status;
        mMerchant = merchant;
        mPlan = plan;
        mFeatures = features;
        mPurchaseToken = purchaseToken;
        mValidationDate = validationDate;
        mExpirationDate = expirationDate;
        mTerminationDate = terminationDate;
    }

    @Override
    @NonNull
    public AccountService.SubscriptionStatus getStatus() {

        return mStatus;
    }

    @Override
    @NonNull
    public AccountService.MerchantIdentification getMerchant() {

        return mMerchant;
    }

    @Override
    @Nullable
    public AccountService.SubscriptionPlan getPlan() {

        return mPlan;
    }

    @Override
    @NonNull
    public String getFeatures() {

        return mFeatures;
    }

    @Override
    @NonNull
    public String getPurchaseToken() {

        return mPurchaseToken;
    }

    @Override
    public long getValidationDate() {

        return mValidationDate;
    }

    @Override
    public long getExpirationDate() {

        return mExpirationDate;
    }

    @Override
    public long getTerminationDate() {

        return mTerminationDate;
    }

    @SuppressWarnings("StringBufferReplaceableByString")
    @NonNull
    @Override
    public String toString() {
        StringBuilder stringBuilder = new StringBuilder();

        stringBuilder.append("Subscription\n");
        stringBuilder.append(" status=");
        stringBuilder.append(mStatus);
        stringBuilder.append(" merchant=");
        stringBuilder.append(mMerchant);
        stringBuilder.append(" plan=");
        stringBuilder.append(mPlan);
        stringBuilder.append(" features=");
        stringBuilder.append(mFeatures);
        stringBuilder.append(" validationDate=");
        stringBuilder.append(mValidationDate);
        stringBuilder.append(" expirationDate=");
        stringBuilder.append(mExpirationDate);
        stringBuilder.append(" terminationDate=");
        stringBuilder.append(mTerminationDate);
        return stringBuilder.toString();
    }
}
