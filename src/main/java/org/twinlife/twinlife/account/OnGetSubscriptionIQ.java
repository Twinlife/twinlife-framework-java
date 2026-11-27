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

import org.twinlife.twinlife.AccountService.MerchantIdentification;
import org.twinlife.twinlife.AccountService.Subscription;
import org.twinlife.twinlife.AccountService.SubscriptionStatus;
import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.Encoder;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SerializerFactory;
import org.twinlife.twinlife.util.BinaryPacketIQ;

import java.util.UUID;

/**
 * Get Subscription Response IQ.
 *
 * The merchant, the plan and the dates are only sent by the server when the account has
 * a subscription: the subscription is null when the status is NONE.
 *
 * Schema version 1
 *  Date: 2026/09/08
 *
 * <pre>
 * {
 *  "schemaId":"6c2a0b6a-ba7e-4afc-a257-44025deef5fd",
 *  "schemaVersion":"1",
 *
 *  "type":"record",
 *  "name":"OnGetSubscriptionIQ",
 *  "namespace":"org.twinlife.schemas.account",
 *  "super":"org.twinlife.schemas.BinaryPacketIQ"
 *  "fields": [
 *     {"name":"status", "type":"enum"},
 *     {"name":"features", "type":"string"},
 *     {"name":"merchantId", "type":"enum"},
 *     {"name":"planId", "type":"string"},
 *     {"name":"planName", "type":"string"},
 *     {"name":"amount", "type":"long"},
 *     {"name":"amountUnit", "type":"long"},
 *     {"name":"noteClass", "type":"long"},
 *     {"name":"duration", "type":"long"},
 *     {"name":"validationDate", "type":"long"},
 *     {"name":"expirationDate", "type":"long"},
 *     {"name":"terminationDate", "type":"long"}
 *  ]
 * }
 *
 * </pre>
 */
class OnGetSubscriptionIQ extends BinaryPacketIQ {

    private static class OnGetSubscriptionIQSerializer extends BinaryPacketIQSerializer {

        OnGetSubscriptionIQSerializer(UUID schemaId, int schemaVersion) {

            super(schemaId, schemaVersion, OnGetSubscriptionIQ.class);
        }

        @Override
        public void serialize(@NonNull SerializerFactory serializerFactory, @NonNull Encoder encoder,
                              @NonNull Object object) throws SerializerException {

            throw new SerializerException();
        }

        @Override
        @NonNull
        public Object deserialize(@NonNull SerializerFactory serializerFactory,
                                  @NonNull Decoder decoder) throws SerializerException {

            BinaryPacketIQ serviceRequestIQ = (BinaryPacketIQ) super.deserialize(serializerFactory, decoder);

            SubscriptionStatus status;
            final int intStatus = decoder.readEnum();
            switch (intStatus) {
                case 0:
                    status = SubscriptionStatus.NONE;
                    break;

                case 1:
                    status = SubscriptionStatus.PENDING;
                    break;

                case 2:
                    status = SubscriptionStatus.ACTIVE;
                    break;

                case 3:
                    status = SubscriptionStatus.ACTIVE_AUTO_RENEW;
                    break;

                case 4:
                    status = SubscriptionStatus.CANCELED;
                    break;

                case 5:
                    status = SubscriptionStatus.EXPIRED;
                    break;

                default:
                    throw new SerializerException();
            }

            if (status == SubscriptionStatus.NONE) {

                return new OnGetSubscriptionIQ(this, serviceRequestIQ, null);
            }

            String features = decoder.readString();
            MerchantIdentification merchantId = MerchantIdentification.fromInt(decoder.readEnum());

            String planId = decoder.readString();
            String planName = decoder.readString();
            long amount = decoder.readLong();
            long amountUnit = decoder.readLong();
            long noteClass = decoder.readLong();
            String purchaseToken = decoder.readString();
            long duration = decoder.readLong();
            long validationDate = decoder.readLong();
            long expirationDate = decoder.readLong();
            long terminationDate = decoder.readLong();

            SubscriptionPlanImpl subscriptionPlan = new SubscriptionPlanImpl(planId, planName, amount, amountUnit,
                    noteClass, duration);
            SubscriptionImpl subscription = new SubscriptionImpl(status, merchantId, subscriptionPlan, features,
                    purchaseToken, validationDate, expirationDate, terminationDate);

            return new OnGetSubscriptionIQ(this, serviceRequestIQ, subscription);
        }
    }

    @NonNull
    public static BinaryPacketIQSerializer createSerializer(@NonNull UUID schemaId, int schemaVersion) {

        return new OnGetSubscriptionIQSerializer(schemaId, schemaVersion);
    }

    @Nullable
    final Subscription subscription;

    OnGetSubscriptionIQ(@NonNull BinaryPacketIQSerializer serializer, @NonNull BinaryPacketIQ iq,
                        @Nullable Subscription subscription) {

        super(serializer, iq);

        this.subscription = subscription;
    }

    //
    // Override Object methods
    //

    protected void appendTo(@NonNull StringBuilder stringBuilder) {

        if (BuildConfig.ENABLE_DUMP) {
            super.appendTo(stringBuilder);
            stringBuilder.append(" subscription=");
            stringBuilder.append(subscription);
        }
    }

    @NonNull
    public String toString() {

        if (BuildConfig.ENABLE_DUMP) {
            StringBuilder stringBuilder = new StringBuilder();
            stringBuilder.append("OnGetSubscriptionIQ[");
            appendTo(stringBuilder);
            stringBuilder.append("]");

            return stringBuilder.toString();
        } else {
            return "";
        }
    }
}
