/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.calls;

import androidx.annotation.NonNull;

import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.Encoder;
import org.twinlife.twinlife.PeerCallService.SessionPriority;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SerializerFactory;
import org.twinlife.twinlife.util.BinaryPacketIQ;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Session Prepare response IQ.
 *
 * For each peer twincode outbound of the request, the server gives a priority:
 * - a negative value indicates that the peer twincode is not valid,
 * - zero indicates that the peer device is not connected and that it cannot be awakened,
 * - a positive value indicates that a WebRTC connection can be opened: the device must
 *   start with the peer twincode that has the highest priority.
 *
 * Schema version 1
 * <pre>
 * {
 *  "schemaId":"9b13c5cb-077f-4d99-a402-fac8751d78c9",
 *  "schemaVersion":"1",
 *
 *  "type":"record",
 *  "name":"OnSessionPrepareIQ",
 *  "namespace":"org.twinlife.schemas.calls",
 *  "super":"org.twinlife.schemas.BinaryPacketIQ"
 *  "fields": [
 *     {"name":"count", "type":"int"},
 *     [{"name":"priority", "type":"int"},
 *      {"name":"peerTwincodeOutboundId", "type":"uuid"}
 *     ]
 *  ]
 * }
 *
 * </pre>
 */
class OnSessionPrepareIQ extends BinaryPacketIQ {

    private static class OnSessionPrepareIQSerializer extends BinaryPacketIQSerializer {

        OnSessionPrepareIQSerializer(UUID schemaId, int schemaVersion) {

            super(schemaId, schemaVersion, OnSessionPrepareIQ.class);
        }

        @Override
        public void serialize(@NonNull SerializerFactory serializerFactory, @NonNull Encoder encoder,
                              @NonNull Object object) throws SerializerException {

            super.serialize(serializerFactory, encoder, object);

            final OnSessionPrepareIQ onSessionPrepareIQ = (OnSessionPrepareIQ) object;
            encoder.writeInt(onSessionPrepareIQ.priorities.size());
            for (SessionPriority priority : onSessionPrepareIQ.priorities) {
                encoder.writeInt(priority.priority);
                encoder.writeUUID(priority.peerTwincodeOutboundId);
            }
        }

        @Override
        @NonNull
        public Object deserialize(@NonNull SerializerFactory serializerFactory,
                                  @NonNull Decoder decoder) throws SerializerException {

            BinaryPacketIQ serviceRequestIQ = (BinaryPacketIQ) super.deserialize(serializerFactory, decoder);

            final List<SessionPriority> priorities = new ArrayList<>();
            final int count = decoder.readInt();
            for (int i = 0; i < count; i++) {
                final int priority = decoder.readInt();
                final UUID peerTwincodeOutboundId = decoder.readUUID();
                priorities.add(new SessionPriority(peerTwincodeOutboundId, priority));
            }

            return new OnSessionPrepareIQ(this, serviceRequestIQ, priorities);
        }
    }

    @NonNull
    public static BinaryPacketIQSerializer createSerializer(@NonNull UUID schemaId, int schemaVersion) {

        return new OnSessionPrepareIQSerializer(schemaId, schemaVersion);
    }

    /**
     * The priority of each peer twincode outbound.
     */
    @NonNull
    final List<SessionPriority> priorities = new ArrayList<>();

    //
    // Override Object methods
    //

    @Override
    protected void appendTo(@NonNull StringBuilder stringBuilder) {

        super.appendTo(stringBuilder);

        stringBuilder.append(" priorities=[");
        for (SessionPriority priority : priorities) {
            stringBuilder.append(priority.priority);
            stringBuilder.append(":");
            stringBuilder.append(priority.peerTwincodeOutboundId);
            stringBuilder.append(" ");
        }
        stringBuilder.append("]");
    }

    @NonNull
    public String toString() {

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append("OnSessionPrepareIQ[");
        appendTo(stringBuilder);
        stringBuilder.append("]");

        return stringBuilder.toString();
    }

    OnSessionPrepareIQ(@NonNull BinaryPacketIQSerializer serializer, @NonNull BinaryPacketIQ serviceRequestIQ,
                       @NonNull List<SessionPriority> priorities) {

        super(serializer, serviceRequestIQ);

        this.priorities.addAll(priorities);
    }
}
