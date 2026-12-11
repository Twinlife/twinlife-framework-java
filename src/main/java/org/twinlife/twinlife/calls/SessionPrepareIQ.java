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
import org.twinlife.twinlife.PeerCallService.SessionTarget;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SerializerFactory;
import org.twinlife.twinlife.util.BinaryPacketIQ;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Session Prepare request IQ.
 *
 * Before creating the WebRTC sessions, the device asks the server whether a WebRTC connection
 * can be made to the peer for each pair of twincodes (twincode outbound, peer twincode outbound).
 *
 * Schema version 1
 * <pre>
 * {
 *  "schemaId":"28bb4e40-598e-4e63-8857-1bf365df9f69",
 *  "schemaVersion":"1",
 *
 *  "type":"record",
 *  "name":"SessionPrepareIQ",
 *  "namespace":"org.twinlife.schemas.calls",
 *  "super":"org.twinlife.schemas.BinaryPacketIQ"
 *  "fields": [
 *     {"name":"count", "type":"int"},
 *     [{"name":"twincodeOutboundId", "type":"uuid"},
 *      {"name":"peerTwincodeOutboundId", "type":"uuid"}
 *     ]
 *  ]
 * }
 *
 * </pre>
 */
class SessionPrepareIQ extends BinaryPacketIQ {

    private static class SessionPrepareIQSerializer extends BinaryPacketIQSerializer {

        SessionPrepareIQSerializer(UUID schemaId, int schemaVersion) {

            super(schemaId, schemaVersion, SessionPrepareIQ.class);
        }

        @Override
        public void serialize(@NonNull SerializerFactory serializerFactory, @NonNull Encoder encoder,
                              @NonNull Object object) throws SerializerException {

            super.serialize(serializerFactory, encoder, object);

            final SessionPrepareIQ sessionPrepareIQ = (SessionPrepareIQ) object;
            encoder.writeInt(sessionPrepareIQ.targets.size());
            for (SessionTarget target : sessionPrepareIQ.targets) {
                encoder.writeUUID(target.twincodeOutboundId);
                encoder.writeUUID(target.peerTwincodeOutboundId);
            }
        }

        @Override
        @NonNull
        public Object deserialize(@NonNull SerializerFactory serializerFactory,
                                  @NonNull Decoder decoder) throws SerializerException {

            BinaryPacketIQ serviceRequestIQ = (BinaryPacketIQ) super.deserialize(serializerFactory, decoder);

            final List<SessionTarget> targets = new ArrayList<>();
            final int count = decoder.readInt();
            for (int i = 0; i < count; i++) {
                final UUID twincodeOutboundId = decoder.readUUID();
                final UUID peerTwincodeOutboundId = decoder.readUUID();
                targets.add(new SessionTarget(twincodeOutboundId, peerTwincodeOutboundId));
            }

            return new SessionPrepareIQ(this, serviceRequestIQ.getRequestId(), targets);
        }
    }

    @NonNull
    public static BinaryPacketIQSerializer createSerializer(@NonNull UUID schemaId, int schemaVersion) {

        return new SessionPrepareIQSerializer(schemaId, schemaVersion);
    }

    /**
     * The session targets to check: the twincode outbound of the device and the peer twincode outbound.
     */
    @NonNull
    final List<SessionTarget> targets = new ArrayList<>();

    //
    // Override Object methods
    //

    @Override
    protected void appendTo(@NonNull StringBuilder stringBuilder) {

        super.appendTo(stringBuilder);

        stringBuilder.append(" targets=[");
        for (SessionTarget target : targets) {
            stringBuilder.append(target.twincodeOutboundId);
            stringBuilder.append(":");
            stringBuilder.append(target.peerTwincodeOutboundId);
            stringBuilder.append(" ");
        }
        stringBuilder.append("]");
    }

    @NonNull
    public String toString() {

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append("SessionPrepareIQ[");
        appendTo(stringBuilder);
        stringBuilder.append("]");

        return stringBuilder.toString();
    }

    SessionPrepareIQ(@NonNull BinaryPacketIQSerializer serializer, long requestId,
                     @NonNull List<SessionTarget> targets) {

        super(serializer, requestId);

        this.targets.addAll(targets);
    }
}
