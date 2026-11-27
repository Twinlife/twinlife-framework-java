/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.account;

import androidx.annotation.NonNull;

import org.twinlife.twinlife.AccountService.MerchantIdentification;
import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.Encoder;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SerializerFactory;
import org.twinlife.twinlife.util.BinaryPacketIQ;

import java.util.UUID;

/**
 * List Subscription Plans Request IQ.
 *
 * Schema version 1
 *  Date: 2026/09/08
 *
 * <pre>
 * {
 *  "schemaId":"acef0821-541e-4bd1-b0a9-4b4a2d3415c0",
 *  "schemaVersion":"1",
 *
 *  "type":"record",
 *  "name":"ListSubscriptionsIQ",
 *  "namespace":"org.twinlife.schemas.account",
 *  "super":"org.twinlife.schemas.BinaryPacketIQ"
 *  "fields": [
 *     {"name":"merchantId", "type":"enum"},
 *     {"name":"noteClass", "type":"long"}
 *  ]
 * }
 * </pre>
 */
class ListSubscriptionPlansIQ extends BinaryPacketIQ {

    private static class ListSubscriptionsIQSerializer extends BinaryPacketIQSerializer {

        ListSubscriptionsIQSerializer(UUID schemaId, int schemaVersion) {

            super(schemaId, schemaVersion, ListSubscriptionPlansIQ.class);
        }

        @Override
        public void serialize(@NonNull SerializerFactory serializerFactory, @NonNull Encoder encoder,
                              @NonNull Object object) throws SerializerException {

            super.serialize(serializerFactory, encoder, object);

            ListSubscriptionPlansIQ listSubscriptionPlansIQ = (ListSubscriptionPlansIQ) object;

            encoder.writeEnum(listSubscriptionPlansIQ.merchantId.toInt());
            encoder.writeLong(listSubscriptionPlansIQ.noteClass);
        }

        @Override
        @NonNull
        public Object deserialize(@NonNull SerializerFactory serializerFactory,
                                  @NonNull Decoder decoder) throws SerializerException {

            throw new SerializerException();
        }
    }

    @NonNull
    public static BinaryPacketIQSerializer createSerializer(@NonNull UUID schemaId, int schemaVersion) {

        return new ListSubscriptionsIQSerializer(schemaId, schemaVersion);
    }

    @NonNull
    final MerchantIdentification merchantId;
    final long noteClass;

    ListSubscriptionPlansIQ(@NonNull BinaryPacketIQSerializer serializer, long requestId,
                            @NonNull MerchantIdentification merchantId, long noteClass) {

        super(serializer, requestId);

        this.merchantId = merchantId;
        this.noteClass = noteClass;
    }

    //
    // Override Object methods
    //

    protected void appendTo(@NonNull StringBuilder stringBuilder) {

        if (BuildConfig.ENABLE_DUMP) {
            super.appendTo(stringBuilder);
            stringBuilder.append(" merchantId=");
            stringBuilder.append(merchantId);
            stringBuilder.append(" noteClass=");
            stringBuilder.append(noteClass);
        }
    }

    @NonNull
    public String toString() {

        if (BuildConfig.ENABLE_DUMP) {
            StringBuilder stringBuilder = new StringBuilder();
            stringBuilder.append("ListSubscriptionsIQ[");
            appendTo(stringBuilder);
            stringBuilder.append("]");

            return stringBuilder.toString();
        } else {
            return "";
        }
    }
}
