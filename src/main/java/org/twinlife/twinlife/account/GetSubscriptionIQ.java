/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.account;

import androidx.annotation.NonNull;

import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.Encoder;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SerializerFactory;
import org.twinlife.twinlife.util.BinaryPacketIQ;

import java.util.UUID;

/**
 * Get Subscription Request IQ.
 *
 * The subscription which is returned by the server is the one associated with the
 * account which has been authenticated: the request has no parameter.
 *
 * Schema version 1
 *  Date: 2026/09/08
 *
 * <pre>
 * {
 *  "schemaId":"03ad9ae3-ae89-44c2-85c5-9b85242f7ad4",
 *  "schemaVersion":"1",
 *
 *  "type":"record",
 *  "name":"GetSubscriptionIQ",
 *  "namespace":"org.twinlife.schemas.account",
 *  "super":"org.twinlife.schemas.BinaryPacketIQ"
 *  "fields": [
 *  ]
 * }
 *
 * </pre>
 */
class GetSubscriptionIQ extends BinaryPacketIQ {

    private static class GetSubscriptionIQSerializer extends BinaryPacketIQSerializer {

        GetSubscriptionIQSerializer(UUID schemaId, int schemaVersion) {

            super(schemaId, schemaVersion, GetSubscriptionIQ.class);
        }

        @Override
        public void serialize(@NonNull SerializerFactory serializerFactory, @NonNull Encoder encoder,
                              @NonNull Object object) throws SerializerException {

            super.serialize(serializerFactory, encoder, object);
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

        return new GetSubscriptionIQSerializer(schemaId, schemaVersion);
    }

    GetSubscriptionIQ(@NonNull BinaryPacketIQSerializer serializer, long requestId) {

        super(serializer, requestId);
    }

    //
    // Override Object methods
    //

    @NonNull
    public String toString() {

        if (BuildConfig.ENABLE_DUMP) {
            StringBuilder stringBuilder = new StringBuilder();
            stringBuilder.append("GetSubscriptionIQ[");
            appendTo(stringBuilder);
            stringBuilder.append("]");

            return stringBuilder.toString();
        } else {
            return "";
        }
    }
}
