/*
 *  Copyright (c) 2022-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife;

import android.util.Pair;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface PeerCallService extends BaseService<PeerCallService.ServiceObserver> {

    String VERSION = "1.7.1";

    // Hard limit of the maximum number of members in a call room.
    int MAX_MEMBER_COUNT = 16;

    enum MemberStatus {
        NEW_MEMBER,
        NEW_MEMBER_NEED_SESSION,
        DEL_MEMBER
    }

    class MemberInfo {
        public final MemberStatus status;
        public final String memberId;
        public final UUID p2pSessionId;

        public MemberInfo(@NonNull String memberId) {
            this.memberId = memberId;
            this.p2pSessionId = null;
            this.status = MemberStatus.NEW_MEMBER_NEED_SESSION;
        }

        public MemberInfo(@NonNull String memberId, @NonNull UUID p2pSessionId) {
            this.memberId = memberId;
            this.p2pSessionId = p2pSessionId;
            this.status = MemberStatus.NEW_MEMBER;
        }
    }

    /**
     * A P2P session target to check with sessionPrepare(): the identity twincode and the peer twincode.
     */
    class SessionTarget {
        @NonNull
        public final UUID twincodeOutboundId;
        @NonNull
        public final UUID peerTwincodeOutboundId;

        public SessionTarget(@NonNull UUID twincodeOutboundId, @NonNull UUID peerTwincodeOutboundId) {

            this.twincodeOutboundId = twincodeOutboundId;
            this.peerTwincodeOutboundId = peerTwincodeOutboundId;
        }
    }

    /**
     * The priority returned by sessionPrepare() for a peer twincode.
     */
    class SessionPriority {
        @NonNull
        public final UUID peerTwincodeOutboundId;
        public final int priority;

        public SessionPriority(@NonNull UUID peerTwincodeOutboundId, int priority) {

            this.peerTwincodeOutboundId = peerTwincodeOutboundId;
            this.priority = priority;
        }
    }

    interface ServiceObserver extends BaseService.ServiceObserver {

        default void onCreateCallRoom(long requestId, @NonNull UUID callRoomId, @NonNull String memberId, int maxMemberCount){}

        default void onJoinCallRoom(long requestId, @NonNull UUID callRoomId, @NonNull String memberId,
                                    @NonNull List<MemberInfo> members){}

        default void onLeaveCallRoom(long requestId, @NonNull UUID callRoomId){}

        default void onDestroyCallRoom(long requestId, @NonNull UUID callRoomId){}

        default void onInviteCallRoom(@NonNull UUID callRoomId, @NonNull UUID twincodeId, @Nullable UUID p2pSession, int maxCount) {}

        default void onMemberJoinCallRoom(@NonNull UUID callRoomId, @NonNull String memberId, @Nullable UUID p2pSession,
                                          @NonNull MemberStatus status) {}

        default void onTransferDone(){}
    }

    class PeerCallServiceConfiguration extends BaseServiceConfiguration {


        public PeerCallServiceConfiguration() {

            super(BaseServiceId.PEER_CALL_SERVICE_ID, VERSION, true);
        }
    }

    /**
     * Create a call room with the given twincode identification.  The user must be owner of that twincode.
     * A list of member twincode with their optional P2P session id can be passed and those members are invited
     * to join the room.  Members that are invited will receive a call to their `onInviteCallRoom` callback.
     *
     * @param requestId the request identifier.
     * @param twincodeOut the owner twincode.
     * @param members the list of members to invite.
     */
    void createCallRoom(long requestId, @NonNull UUID twincodeOut, @NonNull Map<String, UUID> members);

    /**
     * Invite a new member in the call room.  Similar to `createCallRoom` to invite another member in the call room.
     *
     * @param requestId the request identifier.
     * @param callRoomId the call room.
     * @param twincodeOutboundId the member to invite.
     * @param p2pSessionId the optional P2P session with that member.
     */
    void inviteCallRoom(long requestId, @NonNull UUID callRoomId, @NonNull UUID twincodeOutboundId, @Nullable UUID p2pSessionId);

    /**
     * Join the call room after having received an invitation through `onInviteCallRoom`.
     * The `twincodeOut` must be owned by the current user and represents the current user in the call room.
     * Each existing p2p session id must be associated with a peer id this is used in the case the p2p
     * session id is not already known by the server.
     *
     * @param requestId the request identifier.
     * @param callRoomId the call room to join.
     * @param twincodeOut the member twincode.
     * @param p2pSessions the optional P2P sessions that we have with the call room members.
     */
    void joinCallRoom(long requestId, @NonNull UUID callRoomId, @NonNull UUID twincodeOut,
                      @NonNull List<Pair<UUID, String>> p2pSessions);

    /**
     * Leave the call room.
     *
     * @param requestId the request identifier.
     * @param callRoomId the call room to leave.
     * @param memberId the member id to remove.
     */
    void leaveCallRoom(long requestId, @NonNull UUID callRoomId, @NonNull String memberId);

    /**
     * Join the meeting represented by a meeting twincode.
     * The `twincodeOut` must be owned by the current user and represents the current user in the meeting.
     * A call room is created when a first user joins the meeting and a list of existing members will be returned.
     * The response is received by the onJoinCallRoom() observer.
     *
     * @param requestId the request identifier.
     * @param meetingTwincodeId the meeting twincode to join.
     * @param twincodeOut the member twincode.
     * @param waitTime the delay to wait.
     */
    void joinMeeting(long requestId, @NonNull UUID meetingTwincodeId, @NonNull UUID twincodeOut, int waitTime);

    /**
     * Destroy the call room.  Only the creator of the call room is allowed to destroy the call room.
     *
     * @param requestId the request identifier.
     * @param callRoomId the call room to destroy.
     */
    void destroyGroup(long requestId, @NonNull UUID callRoomId);

    void transferDone();

    /**
     * Set a new signaling listener to handle incoming signaling IQs.
     *
     * The signaling listener should be installed during application setup.  If a signaling listener is not
     * able to handle the received IQ, it should forward it to the next signaling listener.  Only one signaling
     * listener can be installed.
     *
     * @param listener the listener.
     * @return the current listener.
     */
    @Nullable
    PeerSignalingListener setSignalingListener(@NonNull PeerSignalingListener listener);

    /**
     * Ask the server whether a P2P connection can be made for each session target.  The server checks
     * each twincode and returns the list of peer twincodes with a priority:
     * - a negative value indicates that the peer twincode is not valid,
     * - zero indicates that the peer device is not connected and that it cannot be awakened,
     * - a positive value indicates that a P2P connection can be opened, the peer twincode with
     *   the highest priority must be served first.
     *
     * @param targets the list of session targets composed of the identity twincode and the peer twincode.
     * @param onComplete the completion handler executed when the server sends us its response, it receives
     *                   the list of peer twincodes with their priority.
     */
    void sessionPrepare(@NonNull List<SessionTarget> targets,
                        @NonNull Consumer<List<SessionPriority>> onComplete);

    /**
     * Send the session-initiate to start a P2P connection with the peer.
     *
     * @param sessionId the P2P session id.
     * @param from the sender identification string.
     * @param to the peer identification string.
     * @param sdp the SDP to send.
     * @param offer the offer.
     * @param offerToReceive the offer to receive.
     * @param maxReceivedFrameSize the max receive frame size that we accept.
     * @param maxReceivedFrameRate the max receive frame rate that we accept.
     * @param notificationContent information for the push notification.
     * @param onComplete the completion handler executed when the server sends us its response.
     */
    void sessionInitiate(@NonNull UUID sessionId, @Nullable String from, @NonNull String to, @NonNull Sdp sdp,
                         @NonNull Offer offer, @NonNull OfferToReceive offerToReceive,
                         int maxReceivedFrameSize, int maxReceivedFrameRate,
                         @NonNull PushNotificationContent notificationContent,
                         @NonNull Consumer<Long> onComplete);

    /**
     * Send the session-accept to accept an incoming P2P connection with the peer.
     *
     * @param sessionId the P2P session id.
     * @param from the sender identification string.
     * @param to the peer identification string.
     * @param sdpAnswer the SDP to send.
     * @param offer the offer.
     * @param offerToReceive the offer to receive.
     * @param maxReceivedFrameSize the max receive frame size that we accept.
     * @param maxReceivedFrameRate the max receive frame rate that we accept.
     * @param onComplete the completion handler executed when the server sends us its response.
     */
    void sessionAccept(@NonNull UUID sessionId, String from, @NonNull String to, @NonNull Sdp sdpAnswer,
                       @NonNull Offer offer, @NonNull OfferToReceive offerToReceive,
                       int maxReceivedFrameSize, int maxReceivedFrameRate,
                       @NonNull Consumer<Long> onComplete);

    /**
     * Send the transport info for the P2P session to the peer.
     *
     * @param requestId the request id.
     * @param sessionId the P2P session id.
     * @param to the peer identification string.
     * @param sdp the SDP with the list of candidates.
     * @param onComplete the completion handler executed when the server sends us its response.
     */
    void transportInfo(long requestId, @NonNull UUID sessionId, @NonNull String to, @NonNull Sdp sdp,
                       @NonNull Consumer<Long> onComplete);

    /**
     * Send the session-update to ask for a renegotiation with the peer.
     *
     * @param sessionId the P2P session id.
     * @param to the peer identification string.
     * @param sdp the sdp to send.
     * @param type the update type to indicate whether this is an offer or answer.
     * @param sequenceId the sequence ID for the session-update SDP.
     * @param onComplete the completion handler executed when the server sends us its response.
     */
    void sessionUpdate(@NonNull UUID sessionId, @NonNull String to, @NonNull Sdp sdp, @NonNull SdpType type,
                       int sequenceId, @NonNull Consumer<Long> onComplete);

    /**
     * Send a session-ping with the session id and peer identification string.  The server will check the
     * validity of our session and return SUCCESS or EXPIRED.
     *
     * @param sessionId the P2P session id.
     * @param to the peer identification string.
     * @param onComplete the completion handler executed when the server sends us its response.
     */
    void sessionPing(@NonNull UUID sessionId, @NonNull String to,
                     @NonNull Consumer<Long> onComplete);

    /**
     * Send the session-terminate to the peer to close the P2P connection.
     *
     * @param sessionId the P2P session id.
     * @param to the peer identification string.
     * @param reason the reason for the termination.
     * @param onComplete optional completion handler executed when the server sends us its response.
     */
    void sessionTerminate(@NonNull UUID sessionId, @NonNull String to, @NonNull TerminateReason reason,
                          @Nullable Consumer<Long> onComplete);

    void deviceRinging(@NonNull UUID sessionId, @NonNull String to);
}
