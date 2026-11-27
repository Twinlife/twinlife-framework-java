/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.account;

import androidx.annotation.NonNull;

import org.twinlife.twinlife.AccountService.SubscriptionPlan;
import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.Encoder;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SerializerFactory;
import org.twinlife.twinlife.util.BinaryPacketIQ;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * List Subscription Plans Response IQ.
 *
 * Schema version 1
 *  Date: 2026/09/08
 *
 * <pre>
 * {
 *  "schemaId":"cb01f871-5aa0-4639-92f6-8bb3995492d6",
 *  "schemaVersion":"1",
 *
 *  "type":"record",
 *  "name":"OnListSubscriptionsIQ",
 *  "namespace":"org.twinlife.schemas.account",
 *  "super":"org.twinlife.schemas.BinaryPacketIQ"
 *  "fields": [
 *     {"name":"subscriptionPlans", "type":"array",
 *      "items": {
 *          "type":"record",
 *          "name":"SubscriptionPlan",
 *          "fields": [
 *             {"name":"id", "type":"string"},
 *             {"name":"name", "type":"string"},
 *             {"name":"amount", "type":"long"},
 *             {"name":"amountUnit", "type":"long"},
 *             {"name":"noteClass", "type":"long"},
 *             {"name":"duration", "type":"long"}
 *          ]
 *      }}
 *  ]
 * }
 *
 * </pre>
 */
class OnListSubscriptionPlansIQ extends BinaryPacketIQ {

    private static class OnListSubscriptionsIQSerializer extends BinaryPacketIQSerializer {

        OnListSubscriptionsIQSerializer(UUID schemaId, int schemaVersion) {

            super(schemaId, schemaVersion, OnListSubscriptionPlansIQ.class);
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

            int count = decoder.readLength(32);
            List<SubscriptionPlan> subscriptionPlans = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String id = decoder.readString();
                String name = decoder.readString();
                long amount = decoder.readLong();
                long amountUnit = decoder.readLong();
                long noteClass = decoder.readLong();
                long duration = decoder.readLong();

                subscriptionPlans.add(new SubscriptionPlanImpl(id, name, amount, amountUnit, noteClass, duration));
            }

            return new OnListSubscriptionPlansIQ(this, serviceRequestIQ, subscriptionPlans);
        }
    }

    @NonNull
    public static BinaryPacketIQSerializer createSerializer(@NonNull UUID schemaId, int schemaVersion) {

        return new OnListSubscriptionsIQSerializer(schemaId, schemaVersion);
    }

    @NonNull
    final List<SubscriptionPlan> subscriptionPlans;

    OnListSubscriptionPlansIQ(@NonNull BinaryPacketIQSerializer serializer, @NonNull BinaryPacketIQ iq,
                              @NonNull List<SubscriptionPlan> subscriptionPlans) {

        super(serializer, iq);

        this.subscriptionPlans = subscriptionPlans;
    }

    //
    // Override Object methods
    //

    protected void appendTo(@NonNull StringBuilder stringBuilder) {

        if (BuildConfig.ENABLE_DUMP) {
            super.appendTo(stringBuilder);
            stringBuilder.append(" subscriptionPlans=[");
            for (SubscriptionPlan subscriptionPlan : subscriptionPlans) {
                stringBuilder.append(" ");
                stringBuilder.append(subscriptionPlan);
            }
            stringBuilder.append("]");
        }
    }

    @NonNull
    public String toString() {

        if (BuildConfig.ENABLE_DUMP) {
            StringBuilder stringBuilder = new StringBuilder();
            stringBuilder.append("OnListSubscriptionsIQ[");
            appendTo(stringBuilder);
            stringBuilder.append("]");

            return stringBuilder.toString();
        } else {
            return "";
        }
    }
}
