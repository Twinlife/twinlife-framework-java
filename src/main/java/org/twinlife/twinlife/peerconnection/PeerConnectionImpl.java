/*
 *  Copyright (c) 2013-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.peerconnection;

import android.os.SystemClock;
import android.util.Log;
import android.util.Pair;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.AssertPoint;
import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.Consumer;
import org.twinlife.twinlife.ManagementService;
import org.twinlife.twinlife.PeerConnectionService;
import org.twinlife.twinlife.PeerConnectionService.SdpEncryptionStatus;
import org.twinlife.twinlife.Offer;
import org.twinlife.twinlife.OfferToReceive;
import org.twinlife.twinlife.PeerConnectionService.StatType;
import org.twinlife.twinlife.SdpType;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.SessionKeyPair;
import org.twinlife.twinlife.TerminateReason;
import org.twinlife.twinlife.PushNotificationContent;
import org.twinlife.twinlife.PeerConnectionService.PeerConnectionObserver;
import org.twinlife.twinlife.PeerConnectionService.ConnectionState;
import org.twinlife.twinlife.Sdp;
import org.twinlife.twinlife.TransportCandidateList;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.calls.PeerCallServiceImpl;
import org.twinlife.twinlife.TransportCandidate;
import org.twinlife.twinlife.util.BinaryPacketIQ;
import org.twinlife.twinlife.util.EventMonitor;
import org.twinlife.twinlife.util.Utils;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.CandidatePairChangeEvent;
import org.webrtc.DataChannel;
import org.webrtc.DataChannel.Buffer;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnection.IceConnectionState;
import org.webrtc.PeerConnection.IceGatheringState;
import org.webrtc.PeerConnection.SignalingState;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStats;
import org.webrtc.RTCStatsReport;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.RtpTransceiver.RtpTransceiverDirection;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.VideoTrack;
import org.webrtc.MediaStreamTrack.MediaType;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class PeerConnectionImpl implements PeerConnection.Observer, DataChannel.Observer {

    private static final String LOG_TAG = "PeerConnectionImpl";
    private static final boolean DEBUG = false;

    // Debug builds only: periodic "MEDIA_STATS" log of audio/video calls, checked by the Maestro call test.
    private static final boolean MEDIA_STATS_LOG = BuildConfig.ENABLE_MEDIA_STATS_LOG;
    private static final long MEDIA_STATS_LOG_PERIOD_MS = 5000;

    private static final int CONNECT_REPORT_VERSION = 3;
    private static final int STATS_REPORT_VERSION = 2;
    private static final int IQ_REPORT_VERSION = 7;
    private static final int AUDIO_REPORT_VERSION = 2;
    private static final int VIDEO_REPORT_VERSION = 2;

    // Defines the content of the 'set_report' and order in which these counters are reported.
    private static final StatType[] SET_STAT_LIST = {
            StatType.IQ_SET_PUSH_OBJECT,
            StatType.IQ_SET_PUSH_TRANSIENT,
            StatType.IQ_SET_PUSH_FILE,
            StatType.IQ_SET_PUSH_FILE_CHUNK,
            StatType.IQ_SET_UPDATE_OBJECT,
            StatType.IQ_SET_RESET_CONVERSATION,
            StatType.IQ_SET_INVITE_GROUP,
            StatType.IQ_SET_JOIN_GROUP,
            StatType.IQ_SET_LEAVE_GROUP,
            StatType.IQ_SET_UPDATE_GROUP_MEMBER,
            StatType.IQ_SET_WITHDRAW_INVITE_GROUP,
            StatType.IQ_SET_PUSH_GEOLOCATION,
            StatType.IQ_SET_PUSH_TWINCODE,
            StatType.IQ_SET_SYNCHRONIZE,
            StatType.IQ_SET_SIGNATURE_INFO,
            StatType.IQ_SET_PUSH_POLL,
            StatType.IQ_SET_PUSH_CONTACT_SHARE,
            StatType.IQ_SET_ANSWER_CONTACT_SHARE,
            StatType.IQ_SET_SDP_TRANSPORT_INFO,
            StatType.IQ_SET_SDP_UPDATE,
            StatType.IQ_ERROR
    };

    // Defines the content of the 'result_report' and order in which these counters are reported.
    private static final StatType[] RESULT_STAT_LIST = {
            StatType.IQ_RESULT_PUSH_OBJECT,
            StatType.IQ_RESULT_PUSH_TRANSIENT,
            StatType.IQ_RESULT_PUSH_FILE,
            StatType.IQ_RESULT_PUSH_FILE_CHUNK,
            StatType.IQ_RESULT_UPDATE_OBJECT,
            StatType.IQ_RESULT_RESET_CONVERSATION,
            StatType.IQ_RESULT_INVITE_GROUP,
            StatType.IQ_RESULT_JOIN_GROUP,
            StatType.IQ_RESULT_LEAVE_GROUP,
            StatType.IQ_RESULT_UPDATE_GROUP_MEMBER,
            StatType.IQ_RESULT_WITHDRAW_INVITE_GROUP,
            StatType.IQ_RESULT_PUSH_GEOLOCATION,
            StatType.IQ_RESULT_PUSH_TWINCODE,
            StatType.IQ_RESULT_SYNCHRONIZE,
            StatType.IQ_RESULT_SIGNATURE_INFO,
            StatType.IQ_RESULT_PUSH_POLL,
            StatType.IQ_RESULT_PUSH_CONTACT_SHARE,
            StatType.IQ_RESULT_ANSWER_CONTACT_SHARE,
            StatType.IQ_RESULT_SDP_TRANSPORT_INFO,
            StatType.IQ_RESULT_SDP_UPDATE
    };

    // Defines the content of the 'recv_report' and order in which these counters are reported.
    private static final StatType[] RECEIVE_STAT_LIST = {
            StatType.IQ_RECEIVE_COUNT,
            StatType.IQ_RECEIVE_SET_COUNT,
            StatType.IQ_RECEIVE_RESULT_COUNT,
            StatType.IQ_RECEIVE_ERROR_COUNT,
    };

    // Defines the content of the 'sdp_report' and order in which these counters are reported.
    private static final StatType[] SDP_STAT_LIST = {
            StatType.SDP_RECEIVE_CLEAR,
            StatType.SDP_SEND_CLEAR,
            StatType.SDP_RECEIVE_ENCRYPTED,
            StatType.SDP_SEND_ENCRYPTED,
    };

    // Defines the content of the 'error_report' and order in which these counters are reported.
    private static final StatType[] ERROR_STAT_LIST = {
            StatType.SERIALIZE_ERROR,
            StatType.SEND_ERROR,
            StatType.AUDIO_TRACK_ERROR,
            StatType.VIDEO_TRACK_ERROR,
            StatType.FIRST_SEND_ERROR,
            StatType.FIRST_SEND_ERROR_TIME
    };

    /*
     * <pre>
     * Date: 2026/07/24
     *  changes: added IQ stat push-contact-share, answer-contact-share, sdp-transport-info, sdp-update
     *           added ms 'duration' in the connectReport
     *  iqReport: version 7
     *  ...
     *  connectReport: version 3
     *  connect_report = version::connect:connectmS::duration::durationmS::accept:acceptmS::iceRemote:value::iceLocal:value:
     *
     * Date: 2026/05/13
     *  changes: added IQ stat push-poll
     *  iqReport: version 6
     *  iq_report = version:set:set_report:result:result_report:recv:recv_report:sdp:sdp_report:padding_flag:error_report
     *  sdp_report = sdp-receive-clear:sdp-send-clear:sdp-receive-encrypted:sdp-send-encrypted
     *  padding_flag = ':P' if leading padding
     *  error_report = err:serialize-error-count:send-error-count:audio-track-error:video-track-error
     *
     * Date: 2024/12/16
     *  changes: added error report and padding flag
     *  iqReport: version 5
     *  iq_report = version:set:set_report:result:result_report:recv:recv_report:sdp:sdp_report:padding_flag:error_report
     *  sdp_report = sdp-receive-clear:sdp-send-clear:sdp-receive-encrypted:sdp-send-encrypted
     *  padding_flag = ':P' if leading padding
     *  error_report = err:serialize-error-count:send-error-count:audio-track-error:video-track-error
     *
     * Date: 2024/10/18
     *  changes: added IQ stats synchronize-iq, signature-info-iq, sdp_report
     *  iqReport: version 4
     *  iq_report = version:set:set_report:result:result_report:recv:recv_report:sdp:sdp_report
     *  sdp_report = sdp-receive-clear:sdp-send-clear:sdp-receive-encrypted:sdp-send-encrypted
     *
     * Date: 2019/05/23
     * changes: added IQ stats for push-twincode
     *
     * iq_report = version:set:set_report:result:result_report:recv:recv_report
     * set_report = push-count:transient-count:file-count:chunk-count:update-count:reset-count:invite-count:join-count:leave-count:update-group-count:push-geolocation-count:push-twincode:error-count
     * result_report = push-count:transient-count:file-count:chunk-count:update-count:reset-count:invite-count:join-count:leave-count:update-group-count:push-geolocation-count:push-twincode
     * recv_report = total-count:set-count:result-count:error-count
     *
     * Date: 2019/04/15
     * changes: added audioReport and videoReport
     *
     * audio_report = version:audio-send:jitterBufferDelay:totalAudioEnergy:totalSamplesDuration
     *      :audio-recv:totalAudioEnergy:totalSamplesDuration
     * video_report = version:video-send:width:height:framesSent
     *      :video-recv:width:height:framesReceived:framesDecoded:framesDropped
     *
     * Date: 2019/02/21
     *
     * version: 2
     * changes: added IQ stats for push-geolocation
     *
     * iq_report = version:set:set_report:result:result_report:recv:recv_report
     * set_report = push-count:transient-count:file-count:chunk-count:update-count:reset-count:invite-count:join-count:leave-count:update-group-count:push-geolocation-count:error-count
     * result_report = push-count:transient-count:file-count:chunk-count:update-count:reset-count:invite-count:join-count:leave-count:update-group-count:push-geolocation-count
     * recv_report = total-count:set-count:result-count:error-count
     *
     * Date: 2018/12/13
     *
     * version: 1
     *
     * iq_report = version:set:set_report:result:result_report:recv:recv_report
     * set_report = push-count:transient-count:file-count:chunk-count:update-count:reset-count:invite-count:join-count:leave-count:update-group-count:error-count
     * result_report = push-count:transient-count:file-count:chunk-count:update-count:reset-count:invite-count:join-count:leave-count:update-group-count
     * recv_report = total-count:set-count:result-count:error-count
     *
     * Date: 2018/05/23
     *
     * version: 1
     *
     * connect_report = version::connect:connectmS::accept:acceptmS::iceRemote:value::iceLocal:value:
     * acceptmS: time to receive the session-accept or time to send the session-accept (in milliseconds)
     * connectmS: time to establish the P2P connection when the session-accept is sent/received (in milliseconds)
     * iceRemove: the number of ICE that were received for the P2P connection
     * iceLocal: the number of ICE that were sent to the peer
     *
     * Date: 2017/12/07
     *
     * version: 2
     *
     * stats_report = version::duration:durationS:[transport_report|outbound_rtp_report|inbound_rtp_report|datachannel_report]*
     *
     * transport_report = :transport:bytesSent:bytesReceived:localNetworkType:localProtocol:localCandidateType:remoteProtocol:remoteCandidateType:
     * outbound_rtp_report = audio_outbound_rtp_report|video_outbound_rtp_report
     * audio_outbound_rtp_report = :outbound-rtp:mimeType:clockRate:bytesSent:packetsSent:
     * video_outbound_rtp_report = :outbound-rtp:mimeType:clockRate:bytesSent:packetsSent:framesEncoded:
     * inbound_rtp_report = audio_inbound_rtp_report|video_inbound_rtp_report
     * audio_inbound_rtp_report = :inbound-rtp:mimeType:clockRate:bytesReceived:packetsReceived:packetsLost:
     * video_inbound_rtp_report = :inbound-rtp:mimeType:clockRate:bytesReceived:packetsReceived:packetsLost:framesDecoded:
     *
     * version: 1
     *
     * stats_report = version::duration::conn_report::audio_send_report::audio_recv_report:
     *  :video_send_report::video_recv_report::datachannel_report
     *
     * conn_report = bytesSent:bytesReceived:googLocalCandidateType:googRemoteCandidateType
     * audio_send_report = audio_send:bytesSent:googCodecName
     * audio_recv_report = audio_recv:bytesReceived:googCodecName
     * video_send_report = video_send:bytesSent:googCodecName:googFrameWidthInput:googFrameHeightInput:
     *  googFrameRateInput:googFrameWidthSent:googFrameHeightSent:googFrameRateSent:googAvgEncodeMs:
     *  googEncodeUsagePercent
     * video_recv_report = video_recv:bytesReceived:googCodecName:googFrameWidthReceived:googFrameHeightReceived:
     *  googFrameRateReceived:googFrameRateDecoded:googFrameRateOutput:googMaxDecodeMs
     * datachannel_report = datachannel:count
     *
     * </pre>
     */

    private static final String DATA_CHANNEL_LABEL = "twinlife:data:conversation";

    // MAX_FRAME_SIZE was 16K until 2022-07-22 (twinme 14.1) and changed to 128K.
    // It is no longer used after 2024-10-01 (twinme 27.0) since framing and leading padding is not used.
    private static final int MAX_FRAME_SIZE = 128 * 1024;

    /*
     * <pre>
     *
     * Frame format : derived from WebSocket frame format
     *
     *    0                   1                   2                   3
     *    0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
     *   +-+-+-+-+-------+-----------------------------------------------+
     *   |F|R|R|R| opcode|                                               |
     *   |I|S|S|S|  (4)  |                                               |
     *   |N|V|V|V|       |                 Payload Data                  |
     *   | |1|2|3|       |                                               |
     *   +-+-+-+-+-------+----------------- - - - - - -- - - - - - - - - +
     *   :                     Payload Data continued ...                :
     *   + - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - +
     *   |                     Payload Data continued ...                |
     *   +---------------------------------------------------------------+
     *
     * </pre>
     */

    private static final byte OP_CONTINUATION = 0x00;
    private static final byte OP_BINARY = 0x02;
    private static final byte FLAG_FIN = 0x8;

    //
    // Event Ids
    //

    private static final String EVENT_ID_PEER_CONNECTION = PeerConnectionServiceImpl.EVENT_ID_PEER_CONNECTION_SERVICE + "::peerConnection";
    private static final String STATS_REPORT = "statsReport";
    private static final String PEER_CONNECTION_ID = "p2pSessionId";
    private static final String ORIGIN = "origin";
    private static final String CONNECT_REPORT = "connectReport";
    private static final String IQ_REPORT = "iqReport";
    private static final String AUDIO_REPORT = "audioReport";
    private static final String VIDEO_REPORT = "videoReport";

    private class CreateOfferObserver implements SdpObserver {

        @Override
        public void onCreateSuccess(@NonNull SessionDescription sessionDescription) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onCreateSuccess: id=" + mId + " sdp=" + sessionDescription.description);
            }

            PeerConnectionImpl.this.onCreateOfferSuccessInternal(sessionDescription);
        }

        @Override
        public void onSetSuccess() {
            // never called
        }

        @Override
        public void onCreateFailure(@NonNull String error) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onCreateFailure: id=" + mId + " error=" + error);
            }

            PeerConnectionImpl.this.onCreateOfferFailureInternal(error);
        }

        @Override
        public void onSetFailure(String error) {
            // never called
        }
    }

    private abstract class SetLocalDescriptionObserver implements SdpObserver {

        @Override
        public void onCreateSuccess(@NonNull SessionDescription sdp) {
            // never called
        }

        @Override
        public void onCreateFailure(String error) {
            // never called
        }

        @Override
        public void onSetFailure(@NonNull String error) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onSetFailure: id=" + mId + " error=" + error);
            }

            PeerConnectionImpl.this.onSetLocalDescriptionFailureInternal(error);
        }
    }

    private class SetRemoteDescriptionObserver implements SdpObserver {

        @Override
        public void onCreateSuccess(SessionDescription sdp) {
            // never called
        }

        @Override
        public void onSetSuccess() {
            if (DEBUG) {
                Log.d(LOG_TAG, "onSetSuccess id=" + mId);
            }

            PeerConnectionImpl.this.onSetRemoteDescriptionSuccessInternal();
        }

        @Override
        public void onCreateFailure(String error) {
            // never called
        }

        @Override
        public void onSetFailure(@NonNull String error) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onSetFailure: id=" + mId + " error=" + error);
            }

            PeerConnectionImpl.this.onSetRemoteDescriptionFailureInternal(error);
        }
    }

    private final ScheduledExecutorService mPeerConnectionExecutor;
    private final PeerConnectionServiceImpl mPeerConnectionServiceImpl;
    private final PeerCallServiceImpl mPeerCallServiceImpl;
    private final TwinlifeImpl mTwinlifeImpl;

    private final UUID mId;
    @NonNull
    private final String mPeerId;
    private final boolean mInitiator;

    private final CreateOfferObserver mCreateOfferObserver = new CreateOfferObserver();
    private final SetRemoteDescriptionObserver mSetRemoteDescriptionObserver = new SetRemoteDescriptionObserver();
    private final long[] mStatCounters = new long[StatType.values().length];
    private final Map<String, RTCStats> mStats = new HashMap<>();
    private final List<RTCStats> mTrackStats = new ArrayList<>();
    private final TransportCandidateList mPendingCandidates = new TransportCandidateList();
    private final List<byte[]> mOutDataFrames = new ArrayList<>();
    private final PushNotificationContent mNotificationContent;
    private RTCStats mSelectedCandidateStats;
    @Nullable
    private SessionKeyPair mKeyPair;

    private volatile Offer mOffer;
    private volatile OfferToReceive mOfferToReceive;
    private volatile Offer mPeerOffer;
    private volatile OfferToReceive mPeerOfferToReceive;
    private volatile SessionDescription mSessionDescription;
    @Nullable
    private List<Sdp> mPendingSdp;
    @Nullable
    private volatile PeerConnectionObserver mObserver;

    // Fields accessed/updated in PeerConnectionExecutor single thread or from the WebRTC signaling
    // thread (observer callbacks) and the twinlife thread (signaling server completion callbacks).
    @Nullable
    private volatile PeerConnection mPeerConnection;
    @Nullable
    private PeerConnectionFactory mPeerConnectionFactory = null;
    // Set when the first offer or answer is being created (before mInitialized which is set when it was sent).
    private boolean mNegotiationStarted = false;
    private boolean mInitialized = false;
    private boolean mTerminated = false;
    private boolean mServerNotified = false;
    // Counts the renegotiation requests: the value 1 is a block token held until the first SDP is sent
    // and while initSourcesInternal() updates the tracks; onRenegotiationNeeded() adds 1 for each request.
    private final AtomicInteger mRenegotiationNeeded = new AtomicInteger(1);
    private final AtomicInteger mRenegotiationPending = new AtomicInteger(0);
    @Nullable
    private List<TransportCandidate[]> mIceRemoteCandidates = new ArrayList<>();
    private boolean mAudioSourceOn = false;
    private boolean mVideoSourceOn = false;
    private boolean mDataSourceOn = false;
    private boolean mIgnoreOffer = false;
    private boolean mWithMedia = false;
    private volatile boolean mIsSettingRemoteAnswerPending = false;
    @Nullable
    private AudioSource mAudioSource;
    @Nullable
    private AudioTrack mAudioTrack;
    @Nullable
    private VideoTrack mVideoTrack;
    @Nullable
    private DataChannel mInDataChannel;
    @Nullable
    private PeerConnectionService.DataChannelObserver mDataChannelObserver;
    private boolean mLeadingPadding;
    @Nullable
    private String mInDataChannelExtension;
    @Nullable
    private DataChannel mOutDataChannel;
    // Read by isSignalingSupported() from the twinlife thread.
    private volatile DataChannel.State mDataChannelState = DataChannel.State.CLOSED;

    private long mStartTimestamp = 0;
    private long mStopTimestamp = 0;
    private long mAcceptTimestamp = 0;
    private long mConnectedTimestamp = 0;
    private long mRestartIceTimestamp = 0;
    private int mRemoteIceCandidatesCount = 0;
    private int mLocalIceCandidatesCount = 0;
    // Read by isSignalingSupported() from the twinlife thread.
    @Nullable
    private volatile IceConnectionState mState = null;
    @Nullable
    private ScheduledFuture<?> mFlushCandidates = null;
    @Nullable
    private ScheduledFuture<?> mRestartIce = null;
    @Nullable
    private ScheduledFuture<?> mFailedIce = null;
    @Nullable
    private ScheduledFuture<?> mMediaStatsLog = null;
    private long mLastSequenceId = 0;
    private int mSequenceId = 0;

    //
    // Package specific Methods
    //

    PeerConnectionImpl(@NonNull ScheduledExecutorService peerConnectionExecutor,
                       @NonNull PeerConnectionServiceImpl peerConnectionServiceImpl,
                       @NonNull UUID sessionId, @Nullable SessionKeyPair keyPair,
                       @NonNull String peerId, @NonNull Offer offer, @NonNull OfferToReceive offerToReceive,
                       @NonNull PushNotificationContent notificationContent,
                       @NonNull PeerConnectionObserver observer) {

        mPeerConnectionExecutor = peerConnectionExecutor;
        mPeerConnectionServiceImpl = peerConnectionServiceImpl;
        mTwinlifeImpl = mPeerConnectionServiceImpl.getTwinlifeImpl();
        mPeerCallServiceImpl = mTwinlifeImpl.getPeerCallServiceImpl();
        mObserver = observer;

        mId = sessionId;
        mPeerId = peerId;
        mInitiator = true;
        mKeyPair = keyPair;
        mLeadingPadding = false;

        mOffer = offer;
        mOfferToReceive = offerToReceive;
        mNotificationContent = notificationContent;
    }

    PeerConnectionImpl(@NonNull ScheduledExecutorService peerConnectionExecutor,
                       @NonNull PeerConnectionServiceImpl peerConnectionServiceImpl,
                       @NonNull UUID sessionId, @NonNull String peerId,
                       @NonNull Offer offer, @NonNull OfferToReceive offerToReceive,
                       @NonNull Sdp sdp) {

        mPeerConnectionExecutor = peerConnectionExecutor;
        mPeerConnectionServiceImpl = peerConnectionServiceImpl;
        mTwinlifeImpl = mPeerConnectionServiceImpl.getTwinlifeImpl();
        mPeerCallServiceImpl = mTwinlifeImpl.getPeerCallServiceImpl();

        mId = sessionId;
        mPeerId = peerId;
        mInitiator = false;
        mLeadingPadding = false;

        mPeerOfferToReceive = offerToReceive;
        mNotificationContent = null;
        mPeerOffer = offer;

        if (sdp.isEncrypted()) {
            mPendingSdp = new ArrayList<>();
            mPendingSdp.add(sdp);
            mSessionDescription = null;
        } else {
            mSessionDescription = new SessionDescription(SessionDescription.Type.OFFER, sdp.getSdp());
        }
    }

    @NonNull
    UUID getId() {

        return mId;
    }

    @Nullable
    SessionKeyPair getKeyPair() {

        return mKeyPair;
    }

    /**
     * Configure the peer connection to decrypt the received SDP.
     *
     * @param keyPair the keypair for the session encryption.
     * @return the list of SDP which were received and are encrypted.
     */
    @Nullable
    synchronized List<Sdp> setKeyPair(@NonNull SessionKeyPair keyPair) {

        final List<Sdp> result = mPendingSdp;
        mKeyPair = keyPair;
        mPendingSdp = null;
        return result;
    }

    /**
     * Queue the sdp which is encrypted if we have not yet the encryption keys.
     *
     * @param sdp the encrypted SDP to queue.
     * @return true if the SDP was queued and false if we can decrypt it immediately.
     */
    synchronized boolean queue(@NonNull Sdp sdp) {

        if (mKeyPair == null) {
            if (mPendingSdp == null) {
                mPendingSdp = new ArrayList<>();
            }
            mPendingSdp.add(sdp);
            return true;
        } else {
            return false;
        }
    }

    /**
     * Check if this P2P connection is terminated.
     *
     * @return true when the P2P connection is terminated.
     */
    synchronized boolean isTerminated() {

        return mTerminated || mPeerConnection == null;
    }

    @Nullable
    Offer getPeerOffer() {

        return mPeerOffer;
    }

    @Nullable
    OfferToReceive getPeerOfferToReceive() {

        return mPeerOfferToReceive;
    }

    synchronized SdpEncryptionStatus getSdpEncryptionStatus() {

        // For an incoming P2P, we could have a null keypair but encrypted SDPs
        // which are queued until we know the decryption keys.
        if (mKeyPair != null) {
            return mKeyPair.needRenew() ? SdpEncryptionStatus.ENCRYPTED_NEED_RENEW : SdpEncryptionStatus.ENCRYPTED;
        } else {
            return mPendingSdp != null ? SdpEncryptionStatus.ENCRYPTED : SdpEncryptionStatus.NONE;
        }
    }

    /**
     * Check if the peer supports receiving SDP signaling (transport-info and session-update)
     * from the data-channel.  The preconditions:
     * - the peer version must be >= 2.3
     * - the data channel must be opened,
     * - the WebRTC connection must be connected.
     * @return true if we can send the SDP in the data-channel.
     */
    boolean isSignalingSupported() {

        final Offer peerOffer = mPeerOffer;
        return isConnected() && mDataChannelState == DataChannel.State.OPEN
                && peerOffer != null && peerOffer.version != null
                && (peerOffer.version.major >= 3 || (peerOffer.version.major == 2 && peerOffer.version.minor >= 3));
    }

    /**
     * Check if the WebRTC connection is established: the legacy ICE connection state reported
     * by onIceConnectionChange() goes to COMPLETED after CONNECTED once every candidate pair was checked.
     * @return true if the ICE connection state is CONNECTED or COMPLETED.
     */
    private boolean isConnected() {

        final IceConnectionState state = mState;
        return state == IceConnectionState.CONNECTED || state == IceConnectionState.COMPLETED;
    }

    /**
     * Check if the session-update SDP was already received and handled.
     * @param sequenceId the session-update sequence ID.
     * @return true if the session-update was already received and false if this is a new session-update.
     */
    synchronized boolean wasReceived(long sequenceId) {

        if (mLastSequenceId >= sequenceId) {
            return true;
        }
        mLastSequenceId = sequenceId;
        return false;
    }

    /**
     * Allocate a new sequence ID for the session-update SDP that we send to the peer.
     * This is the low part (16-bits) of the real sequence id, the high part are created
     * from the Unix timestamp.  The sequence ID is allocated only for session-update.
     * @return the new sequence ID.
     */
    int allocateSequenceId() {

        return ++mSequenceId;
    }

    @NonNull
    String getPeerId() {

        return mPeerId;
    }

    void setAudioDirection(@NonNull RtpTransceiverDirection direction) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setAudioDirection: id=" + mId + " direction=" + direction);
        }

        mPeerConnectionExecutor.execute(() -> setAudioDirectionInternal(direction));
    }

    void setVideoDirection(@NonNull RtpTransceiverDirection direction) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setVideoDirection: id=" + mId + " direction=" + direction);
        }

        mPeerConnectionExecutor.execute(() -> setVideoDirectionInternal(direction));
    }

    void setObserver(@NonNull PeerConnectionObserver observer) {

        mObserver = observer;
    }

    void createIncomingPeerConnection(@Nullable SessionDescription sessionDescription,
                                      @NonNull Offer offer, @NonNull OfferToReceive offerToReceive,
                                      @Nullable PeerConnectionService.DataChannelObserver consumer,
                                      @NonNull PeerConnectionObserver observer,
                                      @NonNull Consumer<UUID> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createIncomingPeerConnection offer=" + offer);
        }

        mPeerConnectionExecutor.execute(() -> {
            mObserver = observer;
            mOffer = offer;
            mOfferToReceive = offerToReceive;
            if (sessionDescription != null) {
                mSessionDescription = sessionDescription;
            }
            complete.onGet(createPeerConnectionInternal(consumer), mId);
        });
    }

    void createOutgoingPeerConnection(@Nullable PeerConnectionService.DataChannelObserver observer,
                                      @NonNull Consumer<UUID> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createOutgoingPeerConnection");
        }

        mPeerConnectionExecutor.execute(() -> complete.onGet(createPeerConnectionInternal(observer), mId));
    }

    void initSources(boolean audioOn, boolean videoOn) {
        if (DEBUG) {
            Log.d(LOG_TAG, "initSources: audioOn=" + audioOn + " videoOn=" + videoOn);
        }

        mPeerConnectionExecutor.execute(() -> {
            if (!initSourcesInternal(audioOn, videoOn)) {

                terminatePeerConnectionInternal(TerminateReason.GENERAL_ERROR, true);
            }
        });
    }

    void acceptRemoteDescription(@NonNull Offer offer, @NonNull SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG,  "acceptConnection: offer=" + offer + " sessionDescription=" + sessionDescription.description);
        }

        mPeerConnectionExecutor.execute(() -> acceptRemoteDescriptionInternal(offer, sessionDescription));
    }

    void updateRemoteDescription(@NonNull SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateRemoteDescription: sessionDescription=" + sessionDescription.description);
        }

        mPeerConnectionExecutor.execute(() -> updateRemoteDescriptionInternal(sessionDescription));
    }

    void addIceCandidate(@NonNull TransportCandidate[] candidates) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addIceCandidate: candidates.length=" + candidates.length);
        }

        mPeerConnectionExecutor.execute(() -> addIceCandidateInternal(candidates));
    }

    void sendMessage(@NonNull StatType statType, @NonNull byte[] bytes) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendMessage: bytes=" + Arrays.toString(bytes));
        }

        mPeerConnectionExecutor.execute(() -> sendMessageInternal(statType, bytes, mLeadingPadding));
    }

    public void sendPacket(@NonNull StatType statType, @NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendPacket: statType=" + statType + " iq=" + iq);
        }

        mPeerConnectionExecutor.execute(() -> {
            try {
                final byte[] bytes = iq.serializeWithPadding(mTwinlifeImpl.getSerializerFactory(), mLeadingPadding);
                sendMessageInternal(statType, bytes, mLeadingPadding);

            } catch (SerializerException exception) {
                Log.e(LOG_TAG, "Serialize exception", exception);
                incrementStat(StatType.SERIALIZE_ERROR);
            }
        });
    }

    public void incrementStat(@NonNull StatType statType) {
        if (DEBUG) {
            Log.d(LOG_TAG, "incrementStat: statType=" + statType);
        }

        switch (statType) {
            case IQ_RECEIVE_SET_COUNT:
            case IQ_RECEIVE_ERROR_COUNT:
            case IQ_RECEIVE_RESULT_COUNT:
            case SERIALIZE_ERROR:
            case SEND_ERROR:
            case SDP_SEND_CLEAR:
            case SDP_SEND_ENCRYPTED:
            case SDP_RECEIVE_CLEAR:
            case SDP_RECEIVE_ENCRYPTED:
                mStatCounters[statType.ordinal()]++;
                break;

            default:
                // Other counters are incremented by sendMessageInternal().
                break;
        }
    }

    void terminatePeerConnection(TerminateReason terminateReason, boolean notifyPeer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "terminatePeerConnection: terminateReason=" + terminateReason + " notifyPeer=" + notifyPeer);
        }

        mPeerConnectionExecutor.execute(() -> terminatePeerConnectionInternal(terminateReason, notifyPeer));
    }

    void onTwinlifeSuspend() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTwinlifeSuspend " + mId);
        }

        mPeerConnectionExecutor.execute(() -> terminatePeerConnectionInternal(mConnectedTimestamp > 0 ? TerminateReason.DISCONNECTED : TerminateReason.CANCEL, true));
    }

    void sendDeviceRinging(){
        mPeerCallServiceImpl.deviceRinging(mId, mPeerId);
    }

    //
    // Override Object methods
    //

    @NonNull
    public String toString() {
        return "[id=" + mId + " peerId=" + mPeerId + "]";
    }

    //
    // Private Methods
    //

    private void setAudioDirectionInternal(@NonNull RtpTransceiverDirection direction) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setAudioDirectionInternal: id=" + mId + " direction=" + direction);
        }

        initSourcesInternal(direction == RtpTransceiverDirection.SEND_RECV, mVideoSourceOn);
    }

    private void setVideoDirectionInternal(@NonNull RtpTransceiverDirection direction) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setVideoDirectionInternal: id=" + mId + " direction=" + direction);
        }

        initSourcesInternal(mAudioSourceOn, direction == RtpTransceiverDirection.SEND_RECV);
    }

    @NonNull
    private ErrorCode createPeerConnectionInternal(@Nullable PeerConnectionService.DataChannelObserver observer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createPeerConnectionInternal id=" + mId);
        }

        // Use a data only peer connection factory if this is a data-channel only connection.
        // We avoid the creation and initialization of audio threads, audio devices, codecs and WebRTC media engine.
        // However, if the media aware peer connection factory is available, we are going to use it.
        mWithMedia = mOffer.audio || mOffer.video;
        final Pair<PeerConnectionFactory, PeerConnection.RTCConfiguration> peerConnectionFactory = mPeerConnectionServiceImpl.getPeerConnectionFactory(mWithMedia);
        mStartTimestamp = SystemClock.elapsedRealtime();
        mDataChannelObserver = observer;
        mPeerConnectionFactory = peerConnectionFactory.first;

        final PeerConnection peerConnection = mPeerConnectionFactory.createPeerConnection(peerConnectionFactory.second, this);
        if (peerConnection == null) {

            return ErrorCode.WEBRTC_ERROR;
        }
        mPeerConnection = peerConnection;
        mPeerConnectionFactory.incrementUseCounter();

        if (mSessionDescription != null) {
            SessionDescription updatedSessionDescription = updateCodecs(mSessionDescription);
            mSessionDescription = null;
            peerConnection.setRemoteDescription(mSetRemoteDescriptionObserver, updatedSessionDescription);
        }

        mFlushCandidates = mPeerConnectionExecutor.schedule(this::onFlushCandidates, 1000, TimeUnit.MILLISECONDS);
        mDataSourceOn = mOffer.data;

        if (mDataSourceOn && observer != null) {
            final PeerConnectionService.DataChannelConfiguration channelConfiguration = observer.getConfiguration(mId, getSdpEncryptionStatus());
            mLeadingPadding = channelConfiguration.leadingPadding;

            String label = DATA_CHANNEL_LABEL + '.' + channelConfiguration.version;
            mOutDataChannel = peerConnection.createDataChannel(label, new DataChannel.Init());
            if (mOutDataChannel == null) {
                mTwinlifeImpl.assertion(PeerConnectionAssertPoint.CREATE_DATA_CHANNEL, AssertPoint.createPeerConnectionId(mId));
                return ErrorCode.WEBRTC_ERROR;
            }
            mOutDataChannel.registerObserver(this);

            // If this is a data-channel only WebRTC connection, start the offer or answer immediately.
            // For the audio/video, this will be done at the first call to initSources().
            if (!mWithMedia) {
                if (mInitiator) {
                    createOfferInternal();
                } else {
                    createAnswerInternal();
                }
            }
        }
        return ErrorCode.SUCCESS;
    }

    private boolean initSourcesInternal(boolean audioOn, boolean videoOn) {
        if (DEBUG) {
            Log.d(LOG_TAG, "initSourcesInternal: audioOn=" + audioOn + " videoOn=" + videoOn);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (peerConnection == null || mPeerConnectionFactory == null) {
            if (!mTerminated) {
                mTwinlifeImpl.assertion(PeerConnectionAssertPoint.NOT_TERMINATED, AssertPoint.createPeerConnectionId(mId));
            }

            return false;
        }

        boolean updateAudio = mAudioSourceOn != audioOn || (audioOn && mAudioTrack == null);
        boolean updateVideo = mVideoSourceOn != videoOn || (videoOn && mVideoTrack == null);

        mAudioSourceOn = audioOn;
        mVideoSourceOn = videoOn;

        List<String> labels = new ArrayList<>();
        labels.add("media");

        // Block and track WebRTC observer calls to peerConnectionShouldNegotiate() while we update
        // the audio/video tracks: add a block token on the counter (keeping a possible pending request),
        // it is released by checkRenegotiation(1) at the end and we handle the renegotiation if necessary.
        mRenegotiationNeeded.incrementAndGet();

        if (updateAudio) {
            if (mAudioSourceOn) {
                // Release a previous audio source and track (they are replaced by new ones).
                releaseAudioTrack();

                MediaConstraints mediaConstraints = new MediaConstraints();
                final AudioSource audioSource = mPeerConnectionFactory.createAudioSource(mediaConstraints);
                mAudioSource = audioSource;
                if (audioSource == null) {
                    mStatCounters[StatType.AUDIO_TRACK_ERROR.ordinal()]++;
                    mTwinlifeImpl.assertion(PeerConnectionAssertPoint.CREATE_AUDIO_SOURCE, AssertPoint.createPeerConnectionId(mId));

                    return false;
                }

                final AudioTrack audioTrack = mPeerConnectionFactory.createAudioTrack(UUID.randomUUID().toString(), audioSource);
                mAudioTrack = audioTrack;
                if (audioTrack == null) {
                    mStatCounters[StatType.AUDIO_TRACK_ERROR.ordinal()]++;
                    mTwinlifeImpl.assertion(PeerConnectionAssertPoint.CREATE_AUDIO_TRACK, AssertPoint.createPeerConnectionId(mId));

                    return false;
                }

                // Enable the audio track only when we are connected.
                if (isConnected()) {
                    audioTrack.setEnabled(true);
                }

                RtpSender audioTrackSender = null;

                // Find an existing RtpTransceiver that is not used and which can send video.
                for (RtpTransceiver tr : peerConnection.getTransceivers()) {
                    if (!tr.isStopped() && tr.getMediaType() == MediaType.MEDIA_TYPE_AUDIO && (tr.getDirection() != RtpTransceiverDirection.SEND_RECV)) {
                        audioTrackSender = tr.getSender();
                        audioTrackSender.setTrack(mAudioTrack, false);
                        tr.setDirection(RtpTransceiverDirection.SEND_RECV);
                        break;
                    }
                }

                if (audioTrackSender == null) {
                    audioTrackSender = peerConnection.addTrack(mAudioTrack, labels);
                }

                final PeerConnectionObserver peerConnectionObserver = mObserver;
                if (peerConnectionObserver != null) {
                    // Keep the mAudioTrack locally because when onAddLocalVideoTrack() is called, the P2P connection
                    // could have been released.
                    final RtpSender lAudioTrackSender = audioTrackSender;
                    mPeerConnectionExecutor.execute(() -> peerConnectionObserver.onAddLocalAudioTrack(mId, lAudioTrackSender, audioTrack));
                }
            } else {
                final AudioTrack audioTrack = mAudioTrack;
                if (audioTrack != null) {
                    audioTrack.setEnabled(false);
                }

                // The audio is turned OFF and we have an audio track: clear the tracks with audio
                // and set the transceiver to the inactive state (but keep it).
                for (RtpTransceiver tr : peerConnection.getTransceivers()) {
                    if (!tr.isStopped() && tr.getMediaType() == MediaType.MEDIA_TYPE_AUDIO && tr.getDirection() == RtpTransceiverDirection.SEND_RECV) {
                        RtpSender sender = tr.getSender();
                        sender.setTrack(null, false);
                        tr.setDirection(RtpTransceiverDirection.RECV_ONLY);
                    }
                }

                // The track is detached from the sender: release the native track and audio source.
                releaseAudioTrack();
            }
        } else if (mInitiator && !mNegotiationStarted && mOffer.audio) {
            // If we add a participant while muted, we need to make sure to create an audio transceiver otherwise
            // we won't receive the peer's audio.  This is only needed for the initiator before the first offer:
            // the answerer gets the audio transceiver from the remote offer.
            RtpTransceiver transceiver = peerConnection.addTransceiver(MediaType.MEDIA_TYPE_AUDIO);
            if (transceiver != null) {
                transceiver.setDirection(RtpTransceiverDirection.RECV_ONLY);
            }
        }

        if (updateVideo) {
            if (mVideoSourceOn) {
                mVideoTrack = mPeerConnectionServiceImpl.createVideoTrack();
                if (mVideoTrack == null) {
                    mStatCounters[StatType.VIDEO_TRACK_ERROR.ordinal()]++;

                    return false;
                }

                RtpSender videoTrackSender = null;

                // Find an existing RtpTransceiver that is not used and which can send video.
                for (RtpTransceiver tr : peerConnection.getTransceivers()) {
                    if (!tr.isStopped() && tr.getMediaType() == MediaType.MEDIA_TYPE_VIDEO && tr.getDirection() != RtpTransceiverDirection.SEND_RECV) {
                        videoTrackSender = tr.getSender();
                        videoTrackSender.setTrack(mVideoTrack, false);
                        tr.setDirection(RtpTransceiverDirection.SEND_RECV);
                        break;
                    }
                }

                // When no RtpTransceiver was found, use addTrack to add the new track.
                if (videoTrackSender == null) {
                    peerConnection.addTrack(mVideoTrack, labels);
                }

            } else {

                // The video is turned OFF and we have a video track: clear the tracks with video
                // and set the transceiver to the inactive state (but keep it).
                for (RtpTransceiver tr : peerConnection.getTransceivers()) {
                    if (!tr.isStopped() && tr.getMediaType() == MediaType.MEDIA_TYPE_VIDEO && tr.getDirection() == RtpTransceiverDirection.SEND_RECV) {
                        RtpSender sender = tr.getSender();
                        sender.setTrack(null, false);
                        tr.setDirection(RtpTransceiverDirection.RECV_ONLY);
                    }
                }

                // If the camera is opened, release it.
                if (mVideoTrack != null) {
                    mPeerConnectionServiceImpl.releaseVideoTrack(mVideoTrack);
                    mVideoTrack = null;
                }
            }
        }

        // Create the first offer/answer only once: initSourcesInternal() can be called several times
        // before the first SDP is sent (ex: setAudioDirection() followed by initSources()) and a second
        // createAnswer() would fail when its setLocalDescription() runs in the stable state.
        if (!mNegotiationStarted) {
            if (mInitiator) {
                createOfferInternal();
            } else {
                createAnswerInternal();
            }
        } else {
            checkRenegotiation(1);
        }

        return true;
    }

    /**
     * Release the local audio track and audio source (the native objects must be disposed explicitly).
     */
    private void releaseAudioTrack() {
        if (DEBUG) {
            Log.d(LOG_TAG, "releaseAudioTrack id=" + mId);
        }

        final AudioTrack audioTrack = mAudioTrack;
        if (audioTrack != null) {
            mAudioTrack = null;
            audioTrack.dispose();
        }
        final AudioSource audioSource = mAudioSource;
        if (audioSource != null) {
            mAudioSource = null;
            audioSource.dispose();
        }
    }

    private void checkRenegotiation(int counter) {
        if (DEBUG) {
            Log.d(LOG_TAG, "checkRenegotiation: counter=" + counter);
        }

        // Handle renegotiation only when:
        // - we have sent the session-initiate or session-accept,
        // - the WebRTC observer peerConnectionShouldNegotiate() was called.
        // - the signaling state is stable.
        final PeerConnection peerConnection = mPeerConnection;
        int updatedCounter = mRenegotiationNeeded.addAndGet(-counter);
        if (updatedCounter > 0 && mInitialized && peerConnection != null && peerConnection.signalingState() == SignalingState.STABLE) {
            // We can handle the renegotiation only if there is nothing in progress.
            // Check and update the pending counter as it will be used to decrement
            // the renegotationNeeded when we have sent our session-update.
            if (mRenegotiationPending.compareAndSet(0, updatedCounter)) {
                doRenegotiationInternal();
            }
        }
    }

    private void acceptRemoteDescriptionInternal(@NonNull Offer offer, @NonNull SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "acceptRemoteDescriptionInternal: sessionDescription=" + sessionDescription.description);
        }

        if (mTerminated) {
            return;
        }

        final PeerConnection peerConnection = mPeerConnection;
        mPeerOffer = offer;

        if (mAcceptTimestamp == 0) {
            mAcceptTimestamp = SystemClock.elapsedRealtime();
        }
        if (peerConnection == null) {
            mSessionDescription = sessionDescription;
        } else if (peerConnection.signalingState() != SignalingState.STABLE) {
            SessionDescription updatedSessionDescription = updateCodecs(sessionDescription);
            peerConnection.setRemoteDescription(mSetRemoteDescriptionObserver, updatedSessionDescription);
        }

        if (!mPendingCandidates.isFlushed()) {
            onFlushCandidates();
        }

        final PeerConnectionObserver observer = mObserver;
        if (observer != null) {
            mPeerConnectionExecutor.execute(() -> observer.onAcceptPeerConnection(mId, offer));
        }
    }

    private void updateRemoteDescriptionInternal(@NonNull SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateRemoteDescriptionInternal: sessionDescription=" + sessionDescription.description);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (isTerminated() || peerConnection == null) {

            return;
        }

        // See https://w3c.github.io/webrtc-pc/#perfect-negotiation-example
        // An offer may come in while we are busy processing SRD(answer).
        // In this case, we will be in "stable" by the time the offer is processed
        // so it is safe to chain it on our Operations Chain now.
        SignalingState state = peerConnection.signalingState();
        boolean isOffer = sessionDescription.type == SessionDescription.Type.OFFER;
        boolean readyForOffer = mRenegotiationPending.get() == 0 && (state == SignalingState.STABLE
                || state == SignalingState.HAVE_LOCAL_OFFER || mIsSettingRemoteAnswerPending);
        boolean offerCollision = isOffer && !readyForOffer;

        mIgnoreOffer = !mInitiator && offerCollision;
        if (mIgnoreOffer) {

            return;
        }

        mIsSettingRemoteAnswerPending = sessionDescription.type == SessionDescription.Type.ANSWER;
        SessionDescription updatedSessionDescription = updateCodecs(sessionDescription);
        peerConnection.setRemoteDescription(new SetRemoteDescriptionObserver() {

            @Override
            public void onSetSuccess() {

                mIsSettingRemoteAnswerPending = false;
                onSetRemoteSessionUpdate(isOffer);
            }

            @Override
            public void onSetFailure(@NonNull String error) {

                // Create the answer even if this failed.
                mIsSettingRemoteAnswerPending = false;
                onSetRemoteSessionUpdate(isOffer);
            }
        }, updatedSessionDescription);
    }

    /**
     * The remote session-update SDP was applied: create our answer if this was an offer, or,
     * since the signaling state is back to stable, handle a renegotiation which was deferred
     * while our offer was in flight.
     *
     * @param isOffer true if the remote SDP was an offer.
     */
    private void onSetRemoteSessionUpdate(boolean isOffer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSetRemoteSessionUpdate: id=" + mId + " isOffer=" + isOffer);
        }

        if (isOffer) {
            createAnswerInternal();
        } else {
            checkRenegotiation(0);
        }
    }

    private void addIceCandidateInternal(@NonNull TransportCandidate[] candidates) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addIceCandidateInternal: candidates.length=" + candidates.length);
        }

        final PeerConnection peerConnection;
        synchronized (this) {
            if (mTerminated) {

                return;
            }

            // If the P2P connection is not yet created, record the ICE candidates.
            peerConnection = mPeerConnection;
            if (peerConnection == null || mIceRemoteCandidates != null) {
                if (mIceRemoteCandidates == null) {
                    mIceRemoteCandidates = new ArrayList<>();
                }

                mIceRemoteCandidates.add(candidates);
                return;
            }
        }

        // We have some new ICE to check and we can clear the failed ICE timer if it is set.
        if (mFailedIce != null) {
            mFailedIce.cancel(false);
            mFailedIce = null;
        }
        long dt = SystemClock.elapsedRealtime() - mStartTimestamp;

        List<IceCandidate> removeList = null;
        for (TransportCandidate candidate : candidates) {
            IceCandidate iceCandidate = new IceCandidate(candidate.label, candidate.id, candidate.sdp);
            if (!candidate.removed) {
                mRemoteIceCandidatesCount++;
                EventMonitor.info(LOG_TAG, " PEER-ICE ", dt, " ms ", mId, " ", candidate.label, ": ", candidate.sdp);
                if (!peerConnection.addIceCandidate(iceCandidate) && !mIgnoreOffer) {
                    if (!isTerminated()) {
                        terminatePeerConnectionInternal(TerminateReason.GENERAL_ERROR, true);
                    }
                    return;
                }
            } else {
                mRemoteIceCandidatesCount--;
                EventMonitor.info(LOG_TAG, " DEL PEER-ICE", dt, " ms ", mId, " ", candidate.label, ": ", candidate.sdp);
                if (removeList == null) {
                    removeList = new ArrayList<>();
                }
                removeList.add(iceCandidate);
            }
        }

        // There are some ICE that are no longer valid, remove them.
        if (removeList != null) {
            EventMonitor.info(LOG_TAG, "Removed ", removeList.size(), " candidates");
            peerConnection.removeIceCandidates(removeList.toArray(new IceCandidate[0]));
        }
    }

    private void sendMessageInternal(@NonNull StatType statType, @NonNull byte[] bytes, boolean leadingPadding) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendMessageInternal: bytes=" + Arrays.toString(bytes) + " leadingPadding=" + leadingPadding);
        }

        if (mOutDataChannel != null) {
            if (leadingPadding) {
                if (bytes.length <= MAX_FRAME_SIZE) {
                    bytes[0] = OP_BINARY | (byte) (FLAG_FIN << 4);
                    boolean result = mOutDataChannel.send(bytes, true);
                    if (!result) {
                        mStatCounters[StatType.SEND_ERROR.ordinal()]++;
                        if (mStatCounters[StatType.FIRST_SEND_ERROR.ordinal()] == 0) {
                            mStatCounters[StatType.FIRST_SEND_ERROR.ordinal()] = statType.ordinal() + 1;
                            mStatCounters[StatType.FIRST_SEND_ERROR_TIME.ordinal()] = mConnectedTimestamp > 0 ? SystemClock.elapsedRealtime() - mConnectedTimestamp : 0;
                        }
                    } else {
                        mStatCounters[statType.ordinal()]++;
                    }
                } else {
                    byte[] frame = new byte[MAX_FRAME_SIZE];
                    System.arraycopy(bytes, 0, frame, 0, MAX_FRAME_SIZE);
                    frame[0] = OP_BINARY;
                    boolean result = mOutDataChannel.send(frame, true);
                    if (!result) {
                        mStatCounters[StatType.SEND_ERROR.ordinal()]++;
                    } else {
                        mStatCounters[statType.ordinal()]++;
                    }
                    int start = MAX_FRAME_SIZE;
                    while (start < bytes.length) {
                        int length = Math.min(MAX_FRAME_SIZE - 1, bytes.length - start);
                        if (length < MAX_FRAME_SIZE - 1) {
                            frame = new byte[length + 1];
                        }

                        if (start + length < bytes.length) {
                            frame[0] = OP_CONTINUATION;
                        } else {
                            frame[0] = OP_CONTINUATION | (byte) (FLAG_FIN << 4);
                        }
                        System.arraycopy(bytes, start, frame, 1, length);
                        result = mOutDataChannel.send(frame, true);
                        if (!result) {
                            mStatCounters[StatType.SEND_ERROR.ordinal()]++;
                        }
                        start += length;
                    }
                }
            } else {
                boolean result = mOutDataChannel.send(bytes, true);
                if (!result) {
                    mStatCounters[StatType.SEND_ERROR.ordinal()]++;
                    if (mStatCounters[StatType.FIRST_SEND_ERROR.ordinal()] == 0) {
                        mStatCounters[StatType.FIRST_SEND_ERROR.ordinal()] = statType.ordinal() + 1;
                        mStatCounters[StatType.FIRST_SEND_ERROR_TIME.ordinal()] = mConnectedTimestamp > 0 ? SystemClock.elapsedRealtime() - mConnectedTimestamp : 0;
                    }
                } else {
                    mStatCounters[statType.ordinal()]++;
                }
            }
        } else {
            mStatCounters[StatType.SEND_ERROR.ordinal()]++;
            Log.e(LOG_TAG, "There is no data channel");
        }
    }

    private void terminatePeerConnectionInternal(TerminateReason terminateReason, boolean notifyPeer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "terminatePeerConnectionInternal: terminateReason=" + terminateReason + " notifyPeer=" + notifyPeer);
        }

        synchronized (this) {
            if (mTerminated) {

                return;
            }
            mTerminated = true;
        }

        final String reason = terminateReason.toString();
        if (notifyPeer) {
            mPeerCallServiceImpl.sessionTerminate(mId, mPeerId, terminateReason, null);
        }

        if (mDataSourceOn) {
            EventMonitor.event("Close data " + Utils.toLog(mId) + ": ", reason, mStartTimestamp);
        } else if (mVideoSourceOn) {
            EventMonitor.event("Close video " + Utils.toLog(mId) + ": ", reason, mStartTimestamp);
        } else if (mAudioSourceOn) {
            EventMonitor.event("Close audio " + Utils.toLog(mId) + ": ", reason, mStartTimestamp);
        }
        getStatsAndDispose();

        mPeerConnectionServiceImpl.onTerminatePeerConnection(mId, terminateReason);

        final PeerConnectionObserver observer = mObserver;
        if (observer != null) {
            mPeerConnectionExecutor.execute(() -> observer.onTerminatePeerConnection(mId, terminateReason));
        }
    }

    private void restartIce() {
        if (DEBUG) {
            Log.d(LOG_TAG, "restartIce: id=" + mId + " state=" + mState);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (isTerminated() || peerConnection == null) {
            return;
        }

        mRestartIce = null;
        if (mState != IceConnectionState.DISCONNECTED && mState != IceConnectionState.FAILED) {
            return;
        }

        mRestartIceTimestamp = SystemClock.elapsedRealtime();

        // The ICE restart triggers onRenegotiationNeeded() which creates the offer with the new ICE credentials
        // (or defers it if the signaling state is not stable).
        peerConnection.restartIce();

        // Give 5s to recover or fail: the timer is kept in mRestartIce and cancelled when we are connected again.
        mRestartIce = mPeerConnectionExecutor.schedule(() -> {
            mRestartIce = null;
            if (isConnected()) {
                return;
            }
            terminatePeerConnectionInternal(TerminateReason.DISCONNECTED, true);
        }, 5000, TimeUnit.MILLISECONDS);
    }

    @Override
    public void onStandardizedIceConnectionChange(IceConnectionState iceConnectionChange) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onStandardizedIceConnectionChange: id=" + mId + " iceConnectionChange=" + iceConnectionChange);
        }
    }

    @Override
    public void onIceConnectionReceivingChange(boolean receiving) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onIceConnectionReceivingChange: id=" + mId + " receiving=" + receiving);
        }
    }

    @Override
    public void onIceGatheringChange(IceGatheringState iceGatheringState) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onIceGatheringChange: id=" + mId + " iceGatheringState=" + iceGatheringState);
        }
    }

    @Override
    public void onSignalingChange(SignalingState signalingState) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSignalingChange: id=" + mId + " signalingState=" + signalingState);
        }

        if (isTerminated()) {

            return;
        }

        if (signalingState == SignalingState.CLOSED) {
            terminatePeerConnectionInternal(TerminateReason.CONNECTIVITY_ERROR, true);
        }
    }

    @Override
    public void onIceConnectionChange(IceConnectionState iceConnectionState) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onIceConnectionChange: id=" + mId + " iceConnectionState=" + iceConnectionState);
        }

        if (isTerminated()) {
            return;
        }

        final PeerConnectionObserver observer = mObserver;
        mState = iceConnectionState;
        switch (iceConnectionState) {
            case NEW:
                if (observer != null) {
                    mPeerConnectionExecutor.execute(() -> observer.onChangeConnectionState(mId, ConnectionState.CONNECTING));
                }
                break;

            case CHECKING:
                if (observer != null) {
                    mPeerConnectionExecutor.execute(() -> observer.onChangeConnectionState(mId, ConnectionState.CHECKING));
                }
                break;

            case CONNECTED:
                if (mConnectedTimestamp == 0) {
                    mConnectedTimestamp = SystemClock.elapsedRealtime();
                }
                mPeerConnectionServiceImpl.onChangeConnectionState(mId, PeerConnectionService.ConnectionState.CONNECTED);
                if (observer != null) {
                    mPeerConnectionExecutor.execute(() -> observer.onChangeConnectionState(mId, ConnectionState.CONNECTED));
                }

                // Now that we are connected, enable the audio and video tracks unless they are muted.
                if (mAudioTrack != null) {
                    mAudioTrack.setEnabled(mAudioSourceOn);
                }
                if (mVideoTrack != null) {
                    mVideoTrack.setEnabled(mVideoSourceOn);
                }
                if (mRestartIce != null) {
                    mRestartIce.cancel(false);
                    mRestartIce = null;
                }
                if (mFailedIce != null) {
                    mFailedIce.cancel(false);
                    mFailedIce = null;
                }
                if (MEDIA_STATS_LOG && mWithMedia && mMediaStatsLog == null) {
                    mMediaStatsLog = mPeerConnectionExecutor.scheduleWithFixedDelay(this::logMediaStats,
                            MEDIA_STATS_LOG_PERIOD_MS, MEDIA_STATS_LOG_PERIOD_MS, TimeUnit.MILLISECONDS);
                }
                break;

            case DISCONNECTED:
            case FAILED:
                if (mConnectedTimestamp > 0 && mPeerConnection != null) {
                    final long now = SystemClock.elapsedRealtime();
                    if (mRestartIceTimestamp + 15000 < now) {
                        // Trigger the ICE restart in 2.5 (audio/video) or 5.0 (data) seconds in case it was a transient disconnect.
                        // We must be careful that the P2P connection could have been terminated and released.
                        if (mRestartIce != null) {
                            mRestartIce.cancel(false);
                        }
                        if (mFailedIce != null) {
                            mFailedIce.cancel(false);
                            mFailedIce = null;
                        }
                        mRestartIce = mPeerConnectionExecutor.schedule(this::restartIce, mWithMedia ? 2500 : 5000, TimeUnit.MILLISECONDS);
                        return;
                    }
                }
                if (iceConnectionState == IceConnectionState.DISCONNECTED) {
                    terminatePeerConnectionInternal(TerminateReason.DISCONNECTED, true);
                    return;
                }
                if (mConnectedTimestamp > 0 || mPeerConnection == null) {
                    terminatePeerConnectionInternal(TerminateReason.CONNECTIVITY_ERROR, true);
                    return;
                }

                // Setup the failed ICE timer to give some time for the peer to give us more ICEs.
                if (mFailedIce != null) {
                    mFailedIce.cancel(false);
                }
                mFailedIce = mPeerConnectionExecutor.schedule(() -> terminatePeerConnectionInternal(TerminateReason.CONNECTIVITY_ERROR, true), 15000, TimeUnit.MILLISECONDS);
                break;

            case CLOSED:
                // The ICE agent for this RTCPeerConnection has shut down and is no longer handling requests.
                // Not really an error but some proper shut down.
                terminatePeerConnectionInternal(TerminateReason.DISCONNECTED, true);
                break;

            default:
                break;
        }
    }

    @Override
    public void onIceCandidate(@NonNull IceCandidate candidate) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onIceCandidate: id=" + mId + " candidate=" + candidate);
        }

        if (isTerminated()) {

            return;
        }

        mLocalIceCandidatesCount++;

        long dt = SystemClock.elapsedRealtime() - mStartTimestamp;
        EventMonitor.info(LOG_TAG, " ICE ", dt, " ms ", mId, " ", candidate.sdpMid, ": ", candidate.sdp);

        mPendingCandidates.addCandidate(candidate.sdpMLineIndex, candidate.sdpMid, candidate.sdp);

        if (mFlushCandidates == null) {
            onFlushCandidates();
        }
    }

    @Override
    public void onIceCandidatesRemoved(@NonNull IceCandidate[] candidates) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onIceCandidatesRemoved: id=" + mId + " candidates=" + Arrays.toString(candidates));
        }

        if (isTerminated()) {

            return;
        }

        for (IceCandidate candidate : candidates) {
            mLocalIceCandidatesCount--;
            mPendingCandidates.removeCandidate(candidate.sdpMLineIndex, candidate.sdpMid, candidate.sdp);
        }

        if (mFlushCandidates == null) {
            onFlushCandidates();
        }
    }

    @Override
    public void onSelectedCandidatePairChanged(CandidatePairChangeEvent event) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSelectedCandidatePairChanged: id=" + mId + " event=" + event);
        }
    }

    void sessionPing() {
        if (DEBUG) {
            Log.d(LOG_TAG, "sessionPing id=" + mId);
        }

        if (isTerminated()) {

            return;
        }

        if (canPing()) {
            mPeerCallServiceImpl.sessionPing(mId, mPeerId, (ErrorCode errorCode, Long requestId) -> {
                if (errorCode != ErrorCode.SUCCESS && errorCode != ErrorCode.TWINLIFE_OFFLINE) {
                    terminatePeerConnectionInternal(TerminateReason.TIMEOUT, false);
                }
            });
        }
        if (mFlushCandidates == null) {
            onFlushCandidates();
        }
    }

    /**
     * Check if we can send a session-ping to the server.
     *
     * @return true if the session is an Audio/Video session, we are the initiator or we have a resource id in our PeerId.
     */
    private boolean canPing() {
        if (DEBUG) {
            Log.d(LOG_TAG, "canPing");
        }

        if (!mOffer.audio && !mOffer.video) {

            return false;
        }

        if (mInitiator) {

            return mServerNotified;
        }

        return mPeerId.indexOf('/') > 0;
    }

    private void onFlushCandidates() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onFlushCandidates id=" + mId);
        }

        mFlushCandidates = null;

        if (!isTerminated() && !mPendingCandidates.isFlushed()) {

            mPeerConnectionServiceImpl.transportInfo(this, mPendingCandidates, (ErrorCode errorCode, Long requestId) -> {

                if (requestId != null) {
                    if (errorCode == ErrorCode.TWINLIFE_OFFLINE || errorCode == ErrorCode.TIMEOUT_ERROR) {
                        mPendingCandidates.cancel(requestId);
                        mPeerConnectionServiceImpl.onTimeout(this);
                        return;
                    } else {
                        mPendingCandidates.remove(requestId);
                    }
                }

                onSendServer(errorCode, null);
            });
        }
    }

    void ackTransportInfo(long requestId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "ackTransportInfo: id=" + mId + " requestId=" + requestId);
        }

        mPendingCandidates.remove(requestId);
    }

    @Override
    public void onTrack(@NonNull RtpTransceiver transceiver) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTrack: id=" + mId + " transceiver=" + transceiver);
        }

        if (isTerminated()) {

            return;
        }

        final RtpReceiver receiver = transceiver.getReceiver();
        final MediaStreamTrack mediaStreamTrack = receiver.track();
        final PeerConnectionObserver observer = mObserver;
        if (mediaStreamTrack != null && observer != null) {
            mPeerConnectionExecutor.execute(() -> observer.onAddRemoteMediaStreamTrack(mId, mediaStreamTrack));
        }
    }

    @Override
    public void onRemoveTrack(@NonNull RtpReceiver receiver) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onRemoveTrack: id=" + mId + " receiver=" + receiver);
        }

        if (isTerminated()) {

            return;
        }

        final MediaStreamTrack mediaStreamTrack = receiver.track();
        final PeerConnectionObserver observer = mObserver;
        if (mediaStreamTrack != null && observer != null) {
            final String trackId = mediaStreamTrack.id();
            mPeerConnectionExecutor.execute(() -> observer.onRemoveRemoteTrack(mId, trackId));
        }
    }

    @Override
    public void onDataChannel(@NonNull DataChannel dataChannel) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDataChannel: dataChannel=" + dataChannel);
        }

        final DataChannel.State state;
        synchronized (this) {
            if (mTerminated) {

                return;
            }

            String label = dataChannel.label();
            int index = label.indexOf('.');
            if (index == -1) {
                mInDataChannelExtension = null;
            } else {
                mInDataChannelExtension = label.substring(index + 1);
            }
            mInDataChannel = dataChannel;
            dataChannel.registerObserver(this);

            // An in-band data channel created by the peer is already OPEN when it is reported to us
            // and onStateChange() will not be called for it: use the data channel state.
            state = dataChannel.state();
            if (state == mDataChannelState) {

                return;
            }
            mDataChannelState = state;
        }

        final PeerConnectionService.DataChannelObserver dataChannelObserver = mDataChannelObserver;
        if (state == DataChannel.State.OPEN && dataChannelObserver != null) {
            dataChannelObserver.onDataChannelOpen(mId, mInDataChannelExtension, mLeadingPadding);
        }
    }

    private void createAnswerInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "createAnswerInternal id=" + mId);
        }

        final PeerConnection peerConnection = mPeerConnection;
        synchronized (this) {
            if (peerConnection == null || mTerminated) {

                return;
            }

            if (mAcceptTimestamp == 0) {
                mAcceptTimestamp = SystemClock.elapsedRealtime();
            }
        }

        mNegotiationStarted = true;
        peerConnection.createAnswer(mCreateOfferObserver, new MediaConstraints());
    }

    private void createOfferInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "createOfferInternal id=" + mId);
        }

        final PeerConnection peerConnection = mPeerConnection;
        synchronized (this) {
            if (peerConnection == null || mTerminated) {

                return;
            }
        }

        if (mOfferToReceive.video && mVideoTrack != null) {
            EventMonitor.info(LOG_TAG, "Start video peer ", mId);
        }
        if (mOfferToReceive.audio && mAudioTrack != null) {
            if (!mOfferToReceive.video) {
                EventMonitor.info(LOG_TAG, "Start audio peer ", mId);
            }
        }
        if (mDataSourceOn) {
            EventMonitor.info(LOG_TAG, "Start data peer ", mId);
        }

        mNegotiationStarted = true;
        peerConnection.createOffer(mCreateOfferObserver, new MediaConstraints());
    }

    private void onCreateOfferSuccessInternal(@NonNull SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreateOfferSuccessInternal: id=" + mId + " sdp=" + sessionDescription.description);
        }

        final PeerConnection peerConnection = mPeerConnection;
        synchronized (this) {
            if (peerConnection == null || mTerminated) {

                return;
            }
        }

        // Offer collision: a remote offer was applied while our offer was being created (the signaling
        // state is no longer stable).  Setting our offer would fail and terminate the connection:
        // drop it and keep the renegotiation request, it is retried when the state is back to stable.
        if (sessionDescription.type == SessionDescription.Type.OFFER && mInitialized
                && peerConnection.signalingState() != SignalingState.STABLE) {
            EventMonitor.info(LOG_TAG, "Offer collision, drop local offer ", mId);
            mRenegotiationPending.set(0);
            return;
        }

        // Filter the codecs before sending the SDP to the peer.
        final SessionDescription updatedSessionDescription = updateCodecs(sessionDescription);

        peerConnection.setLocalDescription(new SetLocalDescriptionObserver() {

            @Override
            public void onSetSuccess() {

                onSetLocalDescription(updatedSessionDescription);
            }

        }, updatedSessionDescription);
    }

    private void onCreateOfferFailureInternal(@NonNull String error) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreateOfferFailureInternal: id=" + mId + " error=" + error);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (isTerminated() || peerConnection == null) {
            return;
        }

        // Ignore the error if we are in stable state.
        final SignalingState state = peerConnection.signalingState();
        if (state != SignalingState.STABLE) {
            mTwinlifeImpl.assertion(PeerConnectionAssertPoint.OFFER_FAILURE, AssertPoint.createPeerConnectionId(mId).put(state));

            terminatePeerConnectionInternal(TerminateReason.GENERAL_ERROR, true);
        }
    }

    private void onSetLocalDescriptionFailureInternal(@NonNull String error) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSetLocalDescriptionFailureInternal: id=" + mId + " error=" + error);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (isTerminated() || peerConnection == null) {
            return;
        }

        // Ignore the error if we are in stable state.
        final SignalingState state = peerConnection.signalingState();
        if (state != SignalingState.STABLE) {
            mTwinlifeImpl.assertion(PeerConnectionAssertPoint.SET_LOCAL_FAILURE, AssertPoint.createPeerConnectionId(mId).put(state));

            terminatePeerConnectionInternal(TerminateReason.GENERAL_ERROR, true);
        }
    }

    private void onSetLocalDescription(@Nullable SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSetLocalDescription id=" + mId + " sessionDescription=" + sessionDescription);
        }

        final PeerConnection peerConnection = mPeerConnection;
        synchronized (this) {
            if (mTerminated || peerConnection == null) {

                return;
            }
        }

        if (sessionDescription == null) {
            sessionDescription = peerConnection.getLocalDescription();
            sessionDescription = updateCodecs(sessionDescription);
        }

        final Sdp sdp = new Sdp(sessionDescription.description);
        if (mInitialized) {
            final SdpType sdpType = sessionDescription.type == SessionDescription.Type.ANSWER ? SdpType.ANSWER : SdpType.OFFER;
            mPeerConnectionServiceImpl.sessionUpdate(this, sdp, sdpType, this::onSendServer);

            // Now we can decrement the renegotiation counter and handle a possible deferred renegotiation.
            int counter;
            do {
                counter = mRenegotiationPending.get();
            } while (!mRenegotiationPending.compareAndSet(counter, 0));
            checkRenegotiation(counter);

        } else if (sessionDescription.type == SessionDescription.Type.ANSWER) {
            mInitialized = true;
            mPeerConnectionServiceImpl.sessionAccept(this, sdp, mOffer, mOfferToReceive, this::onSendServer);

            final List<TransportCandidate[]> iceCandidates;
            synchronized (this) {
                iceCandidates = mIceRemoteCandidates;
                mIceRemoteCandidates = null;
            }

            // If we have some peer ICE candidates, give them to the WebRTC connection now it is ready.
            if (iceCandidates != null) {
                for (TransportCandidate[] candidates : iceCandidates) {
                    addIceCandidateInternal(candidates);
                }
            }

            // Release the initial block token and clear the requests made while the tracks were added:
            // they are covered by this answer and WebRTC fires onRenegotiationNeeded() again when
            // the signaling state is stable and a negotiation is still needed.
            mRenegotiationNeeded.set(0);

        } else {
            mInitialized = true;
            mPeerConnectionServiceImpl.sessionInitiate(this, sdp,
                    mOffer, mOfferToReceive, mNotificationContent, (ErrorCode status, Long requestId) -> {

                // An ITEM_NOT_FOUND on the session-initiate means the peer was revoked.
                if (status == ErrorCode.ITEM_NOT_FOUND) {
                    terminatePeerConnectionInternal(TerminateReason.REVOKED, false);
                    return;
                }

                mServerNotified = true;
                onSendServer(status, requestId);
            });

            // Release the initial block token and clear the requests made while the tracks were added:
            // they are covered by this offer and WebRTC fires onRenegotiationNeeded() again when
            // the signaling state is back to stable and a negotiation is still needed.
            mRenegotiationNeeded.set(0);
        }
    }

    private void onSendServer(@NonNull ErrorCode errorCode, @Nullable Long requestId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSendServer: id=" + mId + " errorCode=" + errorCode + " requestId=" + requestId);
        }

        switch (errorCode) {
            case QUEUED:
            case SUCCESS:
                if (mFlushCandidates != null ) {
                    mFlushCandidates.cancel(false);

                    long flushDelay;
                    if (errorCode == ErrorCode.SUCCESS) {
                        flushDelay = 300;
                    } else {
                        flushDelay = mAudioSourceOn || mVideoSourceOn ? 2000 : 700;
                    }
                    mFlushCandidates = mPeerConnectionExecutor.schedule(this::onFlushCandidates, flushDelay, TimeUnit.MILLISECONDS);
                }
                break;

            case QUEUED_NO_WAKEUP:
                // If this is a data only P2P session and we have no wait to wakeup the peer, cancel this P2P session
                if (!mAudioSourceOn && !mVideoSourceOn && mDataSourceOn) {
                    terminatePeerConnectionInternal(TerminateReason.NO_WAKEUP, true);
                }
                break;

            case NO_PERMISSION:
            case NOT_AUTHORIZED_OPERATION:
            case FEATURE_NOT_SUPPORTED_BY_PEER:
                terminatePeerConnectionInternal(TerminateReason.NOT_AUTHORIZED, false);
                break;

            case ITEM_NOT_FOUND:
                terminatePeerConnectionInternal(TerminateReason.CANCEL, false);
                break;

            case EXPIRED:
                terminatePeerConnectionInternal(TerminateReason.TIMEOUT, false);
                break;

            case TIMEOUT_ERROR:
            case TWINLIFE_OFFLINE:
                terminatePeerConnectionInternal(TerminateReason.CONNECTIVITY_ERROR, false);
                break;

            case BAD_REQUEST:
            case SERVER_ERROR:
            default:
                terminatePeerConnectionInternal(TerminateReason.GENERAL_ERROR, false);
                break;
        }
    }

    private void onSetRemoteDescriptionSuccessInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSetRemoteDescriptionSuccessInternal id=" + mId);
        }

        final List<TransportCandidate[]> iceCandidates;
        synchronized (this) {
            // WebRTC accepts ICE candidates only when it has both the local description
            // and the remote description.  If we call addIceCandidates too early, they are dropped.
            if (mPeerConnection == null || mTerminated || !mInitialized) {

                return;
            }

            mIsSettingRemoteAnswerPending = false;

            iceCandidates = mIceRemoteCandidates;
            mIceRemoteCandidates = null;
        }

        // Setup to use the ICE candidates that we have received and put on hold.
        if (iceCandidates != null) {
            for (TransportCandidate[] iceCandidate : iceCandidates) {
                addIceCandidateInternal(iceCandidate);
            }
        }

        // The peer answer is applied and the signaling state is back to stable: handle a renegotiation
        // which was requested while our offer was in flight.
        checkRenegotiation(0);
    }

    private void onSetRemoteDescriptionFailureInternal(@NonNull String error) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSetRemoteDescriptionFailureInternal: id=" + mId + " error=" + error);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (isTerminated() || peerConnection == null) {
            return;
        }
        // Ignore the error if we are in stable state.
        final SignalingState state = peerConnection.signalingState();
        if (state != SignalingState.STABLE) {
            mTwinlifeImpl.assertion(PeerConnectionAssertPoint.SET_REMOTE_FAILURE, AssertPoint.createPeerConnectionId(mId).put(state));
            mIsSettingRemoteAnswerPending = false;

            terminatePeerConnectionInternal(TerminateReason.GENERAL_ERROR, true);
        }
    }

    @Override
    public void onRenegotiationNeeded() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onRenegotiationNeededInternal id=" + mId);
        }

        // Record the request: it is handled now if we are allowed to (block token released, signaling
        // state stable, no renegotiation in progress) or it is deferred and handled when the token
        // is released or when the signaling state is back to stable.
        mRenegotiationNeeded.incrementAndGet();
        checkRenegotiation(0);
    }

    private void doRenegotiationInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "doRenegotiationInternal id=" + mId);
        }

        final PeerConnection peerConnection = mPeerConnection;
        synchronized (this) {
            if (mTerminated || peerConnection == null) {

                return;
            }
        }
        SignalingState state = peerConnection.signalingState();
        if (state != SignalingState.STABLE) {
            // Release the pending marker (the request is kept in mRenegotiationNeeded) otherwise
            // no renegotiation could be started anymore.
            mRenegotiationPending.set(0);
            return;
        }

        peerConnection.createOffer(mCreateOfferObserver, new MediaConstraints());
    }

    @Override
    public void onStateChange() {
        if (DEBUG) {
            Log.d(LOG_TAG, this + "onStateChange id=" + mId);
        }

        final DataChannel.State state;
        final PeerConnectionService.DataChannelObserver dataChannelObserver;
        synchronized (this) {
            if (mTerminated || mInDataChannel == null) {

                return;
            }

            state = mInDataChannel.state();
            if (state == mDataChannelState) {

                return;
            }

            mDataChannelState = state;
            dataChannelObserver = mDataChannelObserver;
            if (dataChannelObserver == null) {

                return;
            }
        }

        if (state == DataChannel.State.OPEN) {
            dataChannelObserver.onDataChannelOpen(mId, mInDataChannelExtension, mLeadingPadding);

        } else if (state == DataChannel.State.CLOSED) {
            dataChannelObserver.onDataChannelClosed(mId);
        }
    }

    @Override
    public void onBufferedAmountChange(long previousAmount) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onBufferedAmountChange:id=" + mId + " previousAmount=" + previousAmount);
        }
    }

    @Override
    public void onMessage(@NonNull Buffer buffer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onMessage: id=" + mId + " buffer=" + buffer);
        }

        // Note: this is called from the WebRTC signaling thread and the buffer data is only valid
        // during the callback: the data channel observer must copy it before the return.
        if (!mLeadingPadding) {

            mStatCounters[StatType.IQ_RECEIVE_COUNT.ordinal()]++;
            if (mDataChannelObserver != null) {
                mDataChannelObserver.onDataChannelMessage(mId, buffer.data, false);
            }
            return;
        }

        if (buffer.data.capacity() < 1) {
            return;
        }

        byte leadingByte = buffer.data.get();
        byte opcode = (byte) (leadingByte & 0xf);
        byte flags = (byte) ((leadingByte >> 4) & 0xf);
        if (opcode == OP_BINARY) {
            if (flags == FLAG_FIN) {
                mStatCounters[StatType.IQ_RECEIVE_COUNT.ordinal()]++;
                if (mDataChannelObserver != null) {
                    mDataChannelObserver.onDataChannelMessage(mId, buffer.data, true);
                }
            } else {
                mOutDataFrames.clear();
                byte[] frame = new byte[buffer.data.capacity() - 1];
                buffer.data.get(frame, 0, frame.length);
                mOutDataFrames.add(frame);
            }
        } else if (opcode == OP_CONTINUATION) {
            // Protect against mal-formed packets:
            // - we must have received a OP_BINARY (=> mOutDataFrames must contain at least one frame),
            // - we must not exceed 4Mb of data
            // Note: this is a very very old legacy which should not occur.
            // Don't close, don't report the error... black hole.
            if (mOutDataFrames.isEmpty() || mOutDataFrames.size() > Decoder.MAX_DATA_LENGTH / MAX_FRAME_SIZE) {
                mStatCounters[StatType.IQ_RECEIVE_ERROR_COUNT.ordinal()]++;
                return;
            }
            byte[] frame = new byte[buffer.data.capacity() - 1];
            buffer.data.get(frame, 0, frame.length);
            mOutDataFrames.add(frame);

            if (flags == FLAG_FIN) {
                int length = 0;
                for (byte[] lFrame : mOutDataFrames) {
                    length += lFrame.length;
                }
                byte[] bytes = new byte[length];
                int start = 0;
                for (byte[] lFrame : mOutDataFrames) {
                    System.arraycopy(lFrame, 0, bytes, start, lFrame.length);
                    start += lFrame.length;
                }
                mOutDataFrames.clear();
                mStatCounters[StatType.IQ_RECEIVE_COUNT.ordinal()]++;
                if (mDataChannelObserver != null) {
                    mDataChannelObserver.onDataChannelMessage(mId, ByteBuffer.wrap(bytes), true);
                }
            }
        }
    }

    private void disposeInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "disposeInternal id=" + mId);
        }

        mStopTimestamp = SystemClock.elapsedRealtime();
        if (mStartTimestamp == 0) {
            mStartTimestamp = mStopTimestamp;
        }
        if (mRestartIce != null) {
            mRestartIce.cancel(false);
            mRestartIce = null;
        }
        if (mFailedIce != null) {
            mFailedIce.cancel(false);
            mFailedIce = null;
        }
        if (mFlushCandidates != null) {
            mFlushCandidates.cancel(false);
            mFlushCandidates = null;
        }
        if (mMediaStatsLog != null) {
            mMediaStatsLog.cancel(false);
            mMediaStatsLog = null;
        }

        releaseAudioTrack();

        if (mInDataChannel != null) {
            mInDataChannel.unregisterObserver();
            mInDataChannel.dispose();
            mInDataChannel = null;
        }
        if (mOutDataChannel != null) {
            mOutDataChannel.unregisterObserver();
            mOutDataChannel.dispose();
            mOutDataChannel = null;
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (peerConnection != null) {
            mPeerConnection = null;
            peerConnection.dispose();
            if (mPeerConnectionFactory != null) {
                mPeerConnectionFactory.decrementUseCounter();
            }
        }

        if (mKeyPair != null) {
            mKeyPair.dispose();
            mKeyPair = null;
        }

        if (mVideoTrack != null) {
            mPeerConnectionServiceImpl.releaseVideoTrack(mVideoTrack);
            mVideoTrack = null;
        }

        final ManagementService managementService = mTwinlifeImpl.getManagementService();
        if (managementService != null) {
            final Map<String, String> attributes = new HashMap<>();
            attributes.put(PEER_CONNECTION_ID, mId.toString());
            attributes.put(STATS_REPORT, statsReport());
            attributes.put(ORIGIN, mInitiator ? "outbound" : "inbound");
            attributes.put(CONNECT_REPORT, connectReport());
            if (mAudioSourceOn) {
                attributes.put(AUDIO_REPORT, audioReport());
            }
            if (mVideoSourceOn) {
                attributes.put(VIDEO_REPORT, videoReport());
            }

            // Report iq statistics if we were connected and it was a data channel.
            if (mConnectedTimestamp > 0 && mOffer.data) {
                attributes.put(IQ_REPORT, iqReport());
            }
            managementService.logEvent(EVENT_ID_PEER_CONNECTION, attributes, true);
        }

        mPeerConnectionServiceImpl.dispose(mId);
    }

    @NonNull
    private static SessionDescription updateCodecs(@NonNull SessionDescription sessionDescription) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateCodecs: sessionDescription=" + sessionDescription);
        }

        final String sdp = Sdp.filterCodecs(sessionDescription.description);
        if (sdp.equals(sessionDescription.description)) {
            return sessionDescription;
        } else {
            return new SessionDescription(sessionDescription.type, sdp);
        }
    }

    private void getStatsAndDispose() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getStatsAndDispose");
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (peerConnection == null) {
            // Now we can schedule sending the P2P stats and connection dispose.
            mPeerConnectionExecutor.execute(this::disposeInternal);
            return;
        }

        peerConnection.getStats(PeerConnectionImpl.this::onStatsDelivered);
    }

    private void onStatsDelivered(RTCStatsReport statsReport) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onStatsDelivered statsReport=" + statsReport);
        }

        for (RTCStats stat : statsReport.getStatsMap().values()) {
            mStats.put(stat.getId(), stat);
        }

        // Now we can schedule sending the P2P stats and connection dispose.
        mPeerConnectionExecutor.execute(this::disposeInternal);
    }

    private String connectReport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "connectReport");
        }

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(CONNECT_REPORT_VERSION);

        // Time to establish connection.
        stringBuilder.append("::connect:");
        if (mConnectedTimestamp != 0 && mAcceptTimestamp != 0) {
            stringBuilder.append(mConnectedTimestamp - mAcceptTimestamp);
            stringBuilder.append("::duration:");
            stringBuilder.append(mStopTimestamp - mConnectedTimestamp);
        } else if (mConnectedTimestamp != 0) {
            stringBuilder.append(mConnectedTimestamp - mStartTimestamp);
            stringBuilder.append("::duration:");
            stringBuilder.append(mStopTimestamp - mConnectedTimestamp);
        } else {
            stringBuilder.append(mStopTimestamp - mStartTimestamp);
        }

        stringBuilder.append("::accept:");
        if (mAcceptTimestamp != 0) {
            stringBuilder.append(mAcceptTimestamp - mStartTimestamp);
        } else {
            stringBuilder.append("0");
        }
        stringBuilder.append("::iceRemote:");
        stringBuilder.append(mRemoteIceCandidatesCount);
        stringBuilder.append("::iceLocal:");
        stringBuilder.append(mLocalIceCandidatesCount);
        stringBuilder.append(":");
        if (mSelectedCandidateStats != null) {
            Map<String, Object> members = mSelectedCandidateStats.getMembers();
            stringBuilder.append(":rtt:");
            stringBuilder.append(members.get("totalRoundTripTime"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("currentRoundTripTime"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("requestsReceived"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("requestsSent"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("responsesReceived"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("responsesSent"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("consentRequestsSent"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("packetsDiscardedOnSend"));
            stringBuilder.append(":");
            stringBuilder.append(members.get("bytesDiscardedOnSend"));
            Object localCandidateId = members.get("localCandidateId");
            if (localCandidateId instanceof String) {
                RTCStats localCandiateStats = mStats.get((String)localCandidateId);
                if (localCandiateStats != null) {
                    String usedTurnConfig = (String) localCandiateStats.getMembers().get("url");
                    // Note: URL is not available if this is a host <-> host connection and we are on the same network.
                    if (usedTurnConfig != null) {
                        stringBuilder.append(":");
                        stringBuilder.append(usedTurnConfig);
                        // Append the IPv4 address of the used TURN server.
                        // (useful if the server gives different IPv4 addresses
                        // for a same TURN server name).
                        List<PeerConnection.ServerAddr> hostnames = mPeerConnectionServiceImpl.getHostnames();
                        if (hostnames != null) {
                            String[] items = usedTurnConfig.split(":");
                            if (items.length >= 2) {
                                for (PeerConnection.ServerAddr host : hostnames) {
                                    if (host.hostname.equals(items[1])) {
                                        stringBuilder.append(":");
                                        stringBuilder.append(host.ipv4);
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return stringBuilder.toString();
    }

    private String audioReport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "audioReport");
        }

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(AUDIO_REPORT_VERSION);
        stringBuilder.append(mPeerConnectionServiceImpl.getAudioConfiguration());
        StringBuilder audioLocal = null;
        StringBuilder audioRemote = null;
        for (RTCStats stats : mTrackStats) {
            Map<String, Object> members = stats.getMembers();
            Object object = members.get("kind");
            if ("audio".equals(object)) {

                Object totalSamplesReceived = members.get("totalSamplesReceived");
                if (totalSamplesReceived != null) {
                    // See https://www.w3.org/TR/webrtc-stats/#inboundrtpstats-dict*
                    Object totalSamplesDuration = members.get("totalSamplesDuration");
                    Object totalAudioEnergy = members.get("totalAudioEnergy");
                    Object jitterBufferDelay = members.get("jitterBufferDelay");
                    Object audioLevel = members.get("audioLevel");
                    Object concealedSamples = members.get("concealedSamples");
                    Object concealmentEvents = members.get("concealmentEvents");
                    Object silentConcealedSamples = members.get("silentConcealedSamples");
                    audioRemote = new StringBuilder();
                    if (jitterBufferDelay instanceof Double && totalSamplesReceived instanceof BigInteger) {
                        BigInteger n = (BigInteger) totalSamplesReceived;

                        // jitterBufferDelay = sum(jitter for each sample)
                        // Audio jitter in seconds = jitterBufferDelay / totalSamplesReceived
                        double audioJitter = (double) jitterBufferDelay / n.doubleValue();
                        audioRemote.append(String.format(Locale.US, "%.3f", audioJitter));
                    } else {
                        audioRemote.append("0.0");
                    }
                    audioRemote.append(":");
                    if (totalAudioEnergy instanceof Double) {
                        audioRemote.append(String.format(Locale.US, "%.3f", totalAudioEnergy));
                    } else {
                        audioRemote.append("0");
                    }
                    audioRemote.append(":");
                    if (totalSamplesDuration instanceof Double) {
                        audioRemote.append(String.format(Locale.US, "%.3f", totalSamplesDuration));
                    } else {
                        audioRemote.append("0");
                    }
                    audioRemote.append(":");
                    if (audioLevel instanceof Double) {
                        audioRemote.append(String.format(Locale.US, "%.3f", audioLevel));
                    } else {
                        audioRemote.append("0");
                    }
                    audioRemote.append(":");
                    if (concealmentEvents instanceof Long) {
                        audioRemote.append(concealmentEvents);
                    } else {
                        audioRemote.append("0");
                    }
                    audioRemote.append(":");
                    if (concealedSamples instanceof Long) {
                        audioRemote.append(concealedSamples);
                    } else {
                        audioRemote.append("0");
                    }
                    audioRemote.append(":");
                    if (silentConcealedSamples instanceof Long) {
                        audioRemote.append(silentConcealedSamples);
                    } else {
                        audioRemote.append("0");
                    }

                } else {
                    // WebRTC 79 introduced the mediaSourceId and we have to look at that object to retrieve the local info.
                    // See https://www.w3.org/TR/webrtc-stats/#outboundrtpstats-dict*
                    Object mediaSource = members.get("mediaSourceId");
                    if (mediaSource instanceof String) {
                        RTCStats mediaStats = mStats.get(mediaSource);
                        if (mediaStats != null) {
                            members = mediaStats.getMembers();
                            Object totalSamplesDuration = members.get("totalSamplesDuration");
                            Object totalAudioEnergy = members.get("totalAudioEnergy");

                            audioLocal = new StringBuilder();
                            if (totalAudioEnergy instanceof Double) {
                                audioLocal.append(String.format(Locale.US, "%.3f", totalAudioEnergy));
                            } else {
                                audioLocal.append("0");
                            }
                            audioLocal.append(":");
                            if (totalSamplesDuration instanceof Double) {
                                audioLocal.append(String.format(Locale.US, "%.3f", totalSamplesDuration));
                            } else {
                                audioLocal.append("0");
                            }
                        }
                    }
                }
            }
        }
        if (audioLocal != null) {
            stringBuilder.append(":audio-send:");
            stringBuilder.append(audioLocal);
        }
        if (audioRemote != null) {
            stringBuilder.append(":audio-recv:");
            stringBuilder.append(audioRemote);
        }
        return stringBuilder.toString();
    }

    private String videoReport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "videoReport");
        }

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(VIDEO_REPORT_VERSION);

        StringBuilder videoLocal = null;
        StringBuilder videoRemote = null;
        for (RTCStats stats : mTrackStats) {
            Map<String, Object> members = stats.getMembers();
            Object object = members.get("kind");

            if ("video".equals(object)) {
                Object frameWidth = members.get("frameWidth");
                Object frameHeight = members.get("frameHeight");
                Object framesReceived = members.get("framesReceived");
                if (framesReceived != null) {
                    Object framesDecoded = members.get("framesDecoded");
                    Object framesDropped = members.get("framesDropped");
                    Object keyFramesDecoded = members.get("keyFramesDecoded");
                    Object freezeCount = members.get("freezeCount");
                    Object totalFreezesDuration = members.get("totalFreezesDuration");
                    videoRemote = new StringBuilder();
                    if (frameWidth instanceof Long) {
                        videoRemote.append(frameWidth);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (frameHeight instanceof Long) {
                        videoRemote.append(frameHeight);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (framesReceived instanceof Long) {
                        videoRemote.append(framesReceived);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (framesDecoded instanceof Long) {
                        videoRemote.append(framesDecoded);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (framesDropped instanceof Long) {
                        videoRemote.append(framesDropped);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (keyFramesDecoded instanceof Long) {
                        videoRemote.append(keyFramesDecoded);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (freezeCount instanceof Long) {
                        videoRemote.append(freezeCount);
                    } else {
                        videoRemote.append("0");
                    }
                    videoRemote.append(":");
                    if (totalFreezesDuration instanceof Double) {
                        videoRemote.append(totalFreezesDuration);
                    } else {
                        videoRemote.append("0");
                    }
                } else {
                    Object framesSent = members.get("framesSent");
                    videoLocal = new StringBuilder();
                    if (frameWidth instanceof Long) {
                        videoLocal.append(frameWidth);
                    } else {
                        videoLocal.append("0");
                    }
                    videoLocal.append(":");
                    if (frameHeight instanceof Long) {
                        videoLocal.append(frameHeight);
                    } else {
                        videoLocal.append("0");
                    }
                    videoLocal.append(":");
                    if (framesSent instanceof Long) {
                        videoLocal.append(framesSent);
                    } else {
                        videoLocal.append("0");
                    }
                }
            }
        }
        if (videoLocal != null) {
            stringBuilder.append(":video-send:");
            stringBuilder.append(videoLocal);
        }
        if (videoRemote != null) {
            stringBuilder.append(":video-recv:");
            stringBuilder.append(videoRemote);
        }
        return stringBuilder.toString();
    }

    private String iqReport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "iqReport");
        }

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(IQ_REPORT_VERSION);
        stringBuilder.append(":set");
        for (StatType set : SET_STAT_LIST) {
            stringBuilder.append(":");
            stringBuilder.append(mStatCounters[set.ordinal()]);
        }
        stringBuilder.append(":result");
        for (StatType result : RESULT_STAT_LIST) {
            stringBuilder.append(":");
            stringBuilder.append(mStatCounters[result.ordinal()]);
        }
        stringBuilder.append(":recv");
        for (StatType recv : RECEIVE_STAT_LIST) {
            stringBuilder.append(":");
            stringBuilder.append(mStatCounters[recv.ordinal()]);
        }
        stringBuilder.append(":sdp");
        for (StatType recv : SDP_STAT_LIST) {
            stringBuilder.append(":");
            stringBuilder.append(mStatCounters[recv.ordinal()]);
        }
        stringBuilder.append(mLeadingPadding ? ":P" : "");
        boolean hasErrors = false;
        for (StatType err : ERROR_STAT_LIST) {
            if (mStatCounters[err.ordinal()] > 0) {
                hasErrors = true;
                break;
            }
        }
        if (hasErrors) {
            stringBuilder.append(":err");
            for (StatType err : ERROR_STAT_LIST) {
                stringBuilder.append(":");
                stringBuilder.append(mStatCounters[err.ordinal()]);
            }
        }

        return stringBuilder.toString();
    }

    private String statsReport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "statsReport");
        }

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(STATS_REPORT_VERSION);

        // Duration of the call when we succeeded to connect (rounded up).
        stringBuilder.append("::duration:");
        if (mConnectedTimestamp != 0) {
            stringBuilder.append((mStopTimestamp - mConnectedTimestamp + 999) / 1000);
        } else {
            stringBuilder.append("0");
        }
        stringBuilder.append(":");

        for (RTCStats stats : mStats.values()) {
            Object object;
            // Log.e(LOG_TAG, "stat: " + stats.getType() + " " + stats.getMembers());
            switch (stats.getType()) {
                case "transport":
                    object = stats.getMembers().get("bytesSent");
                    String bytesSent = "0";
                    if (object instanceof BigInteger) {
                        bytesSent = object.toString();
                    }
                    object = stats.getMembers().get("bytesReceived");
                    String bytesReceived = "0";
                    if (object instanceof BigInteger) {
                        bytesReceived = object.toString();
                    }
                    if (!"0".equals(bytesReceived) || !"0".equals(bytesSent)) {
                        stringBuilder.append(":transport:");
                        stringBuilder.append(bytesSent);
                        stringBuilder.append(":");
                        stringBuilder.append(bytesReceived);
                        stringBuilder.append(":");
                        stringBuilder.append(getCandidates(stats.getMembers().get("selectedCandidatePairId")));
                        stringBuilder.append(":");
                    }
                    break;

                case "inbound-rtp":
                    object = stats.getMembers().get("kind");
                    if ("audio".equals(object)) {
                        String codec = getCodec(stats.getMembers().get("codecId"));
                        if (codec != null) {
                            stringBuilder.append(":inbound-rtp:");
                            stringBuilder.append(codec);
                            stringBuilder.append(":");
                            object = stats.getMembers().get("bytesReceived");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("packetsReceived");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("packetsLost");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            mTrackStats.add(stats);
                        }
                    } else if ("video".equals(object)) {
                        String codec = getCodec(stats.getMembers().get("codecId"));
                        if (codec != null) {
                            stringBuilder.append(":inbound-rtp:");
                            stringBuilder.append(codec);
                            stringBuilder.append(":");
                            object = stats.getMembers().get("bytesReceived");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("packetsReceived");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("packetsLost");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("framesDecoded");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            mTrackStats.add(stats);
                        }
                    }
                    break;

                case "outbound-rtp":
                    object = stats.getMembers().get("kind");
                    if ("audio".equals(object)) {
                        String codec = getCodec(stats.getMembers().get("codecId"));
                        if (codec != null) {
                            stringBuilder.append(":outbound-rtp:");
                            stringBuilder.append(codec);
                            stringBuilder.append(":");
                            object = stats.getMembers().get("bytesSent");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("packetsSent");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            mTrackStats.add(stats);
                        }
                    } else if ("video".equals(object)) {
                        String codec = getCodec(stats.getMembers().get("codecId"));
                        if (codec != null) {
                            stringBuilder.append(":outbound-rtp:");
                            stringBuilder.append(codec);
                            stringBuilder.append(":");
                            object = stats.getMembers().get("bytesSent");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("packetsSent");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            object = stats.getMembers().get("framesEncoded");
                            stringBuilder.append(object != null ? object.toString() : "0");
                            stringBuilder.append(":");
                            mTrackStats.add(stats);
                        }
                    }
                    break;

                case "data-channel":
                    stringBuilder.append(":data-channel:");
                    object = stats.getMembers().get("bytesSent");
                    stringBuilder.append(object != null ? object.toString() : "0");
                    stringBuilder.append(":");
                    object = stats.getMembers().get("bytesReceived");
                    stringBuilder.append(object != null ? object.toString() : "0");
                    stringBuilder.append(":");
                    object = stats.getMembers().get("messagesSent");
                    stringBuilder.append(object != null ? object.toString() : "0");
                    stringBuilder.append(":");
                    object = stats.getMembers().get("messagesReceived");
                    stringBuilder.append(object != null ? object.toString() : "0");
                    stringBuilder.append(":");
                    break;

                default:
                    break;
            }
        }

        return stringBuilder.toString();
    }

    @Nullable
    private String getCodec(@Nullable Object codecId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getCodec: codecId=" + codecId);
        }

        if (codecId instanceof String) {
            RTCStats codecStats = mStats.get(codecId);
            if (codecStats != null) {
                Object mimeType = codecStats.getMembers().get("mimeType");
                Object clockRate = codecStats.getMembers().get("clockRate");

                return (mimeType != null ? mimeType.toString() : "") + ":" + (clockRate != null ? clockRate.toString() : "");
            }
        }

        return null;
    }

    @NonNull
    private String getCandidates(@Nullable Object candidatePairId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getCandidates: candidatePairId=" + candidatePairId);
        }

        if (candidatePairId instanceof String) {
            String localNetworkType = null;
            String localProtocol = null;
            String localCandidateType = null;
            String remoteProtocol = null;
            String remoteCandidateType = null;
            mSelectedCandidateStats = mStats.get(candidatePairId);
            if (mSelectedCandidateStats != null) {
                Object localCandidateId = mSelectedCandidateStats.getMembers().get("localCandidateId");
                if (localCandidateId instanceof String) {
                    RTCStats localCandidateStats = mStats.get(localCandidateId);
                    if (localCandidateStats != null) {
                        Object object = localCandidateStats.getMembers().get("networkType");
                        if (object instanceof String) {
                            localNetworkType = (String) object;
                        }
                        object = localCandidateStats.getMembers().get("protocol");
                        if (object instanceof String) {
                            localProtocol = (String) object;
                        }
                        object = localCandidateStats.getMembers().get("candidateType");
                        if (object instanceof String) {
                            localCandidateType = (String) object;
                            if ("relay".equals(localCandidateType)) {
                                object = localCandidateStats.getMembers().get("relayProtocol");
                                if (object instanceof String) {
                                    localProtocol = (String) object;
                                }
                            }
                        }
                    }
                }
                Object remoteCandidateId = mSelectedCandidateStats.getMembers().get("remoteCandidateId");
                if (remoteCandidateId instanceof String) {
                    RTCStats remoteCandidateStats = mStats.get(remoteCandidateId);
                    if (remoteCandidateStats != null) {
                        Object object = remoteCandidateStats.getMembers().get("protocol");
                        if (object instanceof String) {
                            remoteProtocol = (String) object;
                        }
                        object = remoteCandidateStats.getMembers().get("candidateType");
                        if (object instanceof String) {
                            remoteCandidateType = (String) object;
                        }
                    }
                }

                return (localNetworkType != null ? localNetworkType : "-") + ":" + (localProtocol != null ? localProtocol : "-") + ":" +
                        (localCandidateType != null ? localCandidateType : "-") + ":" + (remoteProtocol != null ? remoteProtocol : "-") + ":" +
                        (remoteCandidateType != null ? remoteCandidateType : "-");
            }
        }

        return "-:-:-:-:-";
    }

    private void logMediaStats() {
        if (DEBUG) {
            Log.d(LOG_TAG, "logMediaStats id=" + mId);
        }

        final PeerConnection peerConnection = mPeerConnection;
        if (peerConnection == null || isTerminated()) {
            return;
        }

        peerConnection.getStats(this::onMediaStatsDelivered);
    }

    private void onMediaStatsDelivered(@NonNull RTCStatsReport statsReport) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onMediaStatsDelivered id=" + mId);
        }

        // Cumulative counters since the start of the call: they must keep increasing while media flows.
        long audioInBytes = 0;
        long videoInBytes = 0;
        long videoInFrames = 0;
        long videoOutFrames = 0;
        for (RTCStats stat : statsReport.getStatsMap().values()) {
            final String type = stat.getType();
            final Map<String, Object> members = stat.getMembers();
            final Object kind = members.get("kind");
            if ("inbound-rtp".equals(type)) {
                if ("audio".equals(kind)) {
                    audioInBytes += longMember(members, "bytesReceived");
                } else if ("video".equals(kind)) {
                    videoInBytes += longMember(members, "bytesReceived");
                    videoInFrames += longMember(members, "framesDecoded");
                }
            } else if ("outbound-rtp".equals(type) && "video".equals(kind)) {
                videoOutFrames += longMember(members, "framesEncoded");
            }
        }

        if (MEDIA_STATS_LOG) {
            Log.i(LOG_TAG, "MEDIA_STATS id=" + mId + " audioInBytes=" + audioInBytes + " videoInBytes=" + videoInBytes
                    + " videoInFrames=" + videoInFrames + " videoOutFrames=" + videoOutFrames);
        }
    }

    private static long longMember(@NonNull Map<String, Object> members, @NonNull String name) {

        final Object value = members.get(name);
        return value instanceof Number ? ((Number) value).longValue() : 0;
    }
}
