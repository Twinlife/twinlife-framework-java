/*
 *  Copyright (c) 2012-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

@SuppressWarnings("unused")
public interface AccountService extends BaseService<AccountService.ServiceObserver> {

    String VERSION = "2.4.0";

    enum AuthenticationAuthority {
        // Account is not registered yet.
        UNREGISTERED,

        // Using the device account model.
        DEVICE,

        // Using the user+password model (not used anymore/legacy).
        TWINLIFE,

        // Account is disabled.
        DISABLED
    }

    enum MerchantIdentification {
        // Purchase is made using Google platform.
        MERCHANT_GOOGLE,

        MERCHANT_APPLE,

        MERCHANT_HUAWEI,

        // Purchase is made using an external platform.
        MERCHANT_EXTERNAL,

        // Purchase is made by using some Kreds.
        MERCHANT_KREDS;

        public int toInt() {
            switch (this) {
                case MERCHANT_EXTERNAL:
                    return 2;

                case MERCHANT_GOOGLE:
                    return 3;

                case MERCHANT_APPLE:
                    return 4;

                case MERCHANT_HUAWEI:
                    return 5;

                case MERCHANT_KREDS:
                    return 6;

                default:
                    throw new IllegalArgumentException();
            }
        }

        public static MerchantIdentification fromInt(int value) {
            switch (value) {
                case 1:
                case 3:
                    return MERCHANT_GOOGLE;
                case 2:
                    return MERCHANT_EXTERNAL;
                case 4:
                    return MERCHANT_APPLE;
                case 5:
                    return MERCHANT_HUAWEI;
                case 6:
                    return MERCHANT_KREDS;
                default:
                    throw new IllegalArgumentException();
            }
        }
    }

    enum SubscriptionStatus {
        NONE,
        PENDING,
        ACTIVE,
        ACTIVE_AUTO_RENEW,
        CANCELED,
        EXPIRED
    }

    class AccountServiceConfiguration extends BaseServiceConfiguration {

        public AuthenticationAuthority defaultAuthenticationAuthority;

        public AccountServiceConfiguration() {

            super(BaseServiceId.ACCOUNT_SERVICE_ID, VERSION, true);
        }
    }

    interface ServiceObserver extends BaseService.ServiceObserver {

        void onSignIn();

        void onSignInError(@NonNull ErrorCode errorCode);

        void onSignOut();

        void onCreateAccount(long requestId);

        void onDeleteAccount(long requestId);
    }

    class DefaultServiceObserver extends BaseService.DefaultServiceObserver implements ServiceObserver {

        @Override
        public void onSignIn() {
        }

        @Override
        public void onSignInError(@NonNull ErrorCode errorCode) {
        }

        @Override
        public void onSignOut() {
        }

        @Override
        public void onCreateAccount(long requestId) {
        }

        @Override
        public void onDeleteAccount(long requestId) {
        }
    }

    interface SubscriptionPlan {
        @NonNull
        String getId();
        @NonNull
        String getName();
        long getAmount();
        long getAmountUnit();
        long getNoteClass();
        long getDuration();
    }

    interface Subscription {
        @NonNull
        SubscriptionStatus getStatus();
        @NonNull
        MerchantIdentification getMerchant();
        @Nullable
        SubscriptionPlan getPlan();
        @NonNull
        String getFeatures();
        @NonNull
        String getPurchaseToken();
        long getValidationDate();
        long getExpirationDate();
        long getTerminationDate();
    }

    AuthenticationAuthority getAuthenticationAuthority();

    boolean isReconnectable();

    boolean isFeatureSubscribed(@NonNull String feature);

    void createAccount(long requestId, @NonNull String etoken);

    void signOut();

    void deleteAccount(long requestId);

    /**
     * Get the list of subscription plans available from the given merchant.
     * @param merchant the merchant identification.
     * @param noteClass the optional note class specific to the merchant (Kreds note class).
     * @param complete the completion handler executed when the response is received.
     */
    void listSubscriptions(@NonNull MerchantIdentification merchant, long noteClass, @NonNull Consumer<List<SubscriptionPlan>> complete);

    /**
     * Get the current subscription plan.
     * @param complete the completion handler executed when the response is received.
     */
    void getCurrentSubscription(@NonNull Consumer<Subscription> complete);


    void subscribeFeature(@NonNull MerchantIdentification merchantId,
                          @NonNull String purchaseProductId, @NonNull String purchaseToken, @NonNull String purchaseOrderId,
                          @NonNull Consumer<Subscription> complete);

    void cancelFeature(@NonNull MerchantIdentification merchantId,
                       @NonNull String purchaseToken, @NonNull String purchaseOrderId,
                       @NonNull Consumer<Subscription> complete);
}
