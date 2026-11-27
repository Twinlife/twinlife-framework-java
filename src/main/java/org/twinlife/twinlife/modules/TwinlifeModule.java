/*
 *  Copyright (c) 2025-2026 twinlife SA.
 *
 *  All Rights Reserved.
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.modules;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.BinaryPacketListener;
import org.twinlife.twinlife.Connection;
import org.twinlife.twinlife.DatabaseService;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.JobService;
import org.twinlife.twinlife.Serializer;
import org.twinlife.twinlife.Twinlife;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.util.BinaryErrorPacketIQ;
import org.twinlife.twinlife.util.BinaryPacketIQ;
import org.twinlife.twinlife.util.Logger;

import java.util.HashSet;
import java.util.Set;

/**
 * Module that allows to extend the twinlife framework.  Design principles:
 * - minimize the exposition of internal data structures and operations,
 * - allow the module to access the database so that it can create its own
 *   database tables and when we migrate from one device to another the module
 *   specific tables are also migrated,
 * - allow to receive and send specific IQs to the signaling server, only the inherited
 *   class are allowed to make such interaction.
 * Several methods are protected to reduce the exposition.
 */
public abstract class TwinlifeModule {
    private static final String LOG_TAG = "TwinlifeModule";
    private static final boolean DEBUG = false;
    private static final long TIMEOUT_CHECK_DELAY = 2000;

    protected TwinlifeImpl mTwinlife;
    @Nullable
    protected Connection mConnection;
    @Nullable
    protected JobService mJobService;
    private Set<Long> mPendingRequestList;
    private long mNextDeadline;
    @Nullable
    private JobService.Job mScheduleJobId;
    private volatile boolean mSignIn = false;

    public void initialize(@NonNull Twinlife twinlife, @NonNull DatabaseService databaseService, @NonNull Connection connection) {

        mTwinlife = (TwinlifeImpl) twinlife;
        mJobService = mTwinlife.getJobService();
        mConnection = connection;
    }

    /**
     * Executed on start up when the twinlife framework is ready.
     */
    public abstract void onTwinlifeReady();

    /**
     * Executed each time we are connected to the signaling server.
     */
    public void onTwinlifeOnline() {

        mSignIn = true;
    }

    /**
     * Executed each time we are disconnected from the signaling server.
     */
    public void onTwinlifeOffline() {

        mSignIn = false;
    }

    /**
     * Get the module name (reported to the signaling server).
     * @return the module name.
     */
    @NonNull
    public abstract String getName();

    /**
     * Get the module version (reported to the signaling server).
     * @return the module version.
     */
    @NonNull
    public abstract String getVersion();

    @NonNull
    public ConversationProcessor getConversationProcessor() {

        return mTwinlife.getConversationServiceImpl();
    }

    /**
     * Registers a packet listener with this connection. A packet filter
     * determines which packets will be delivered to the listener. If the same
     * packet listener is added again with a different filter, only the new
     * filter will be used.
     *
     * @param packetListener the packet listener to notify of new received packets.
     */
    protected void addPacketListener(@NonNull Serializer serializer, @NonNull BinaryPacketListener packetListener) {

        if (mConnection != null) {
            mConnection.addPacketListener(serializer, packetListener);
        }
    }

    protected ErrorCode sendDataPacket(@NonNull BinaryPacketIQ iq, long timeout) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendDataPacket iq=" + iq + " timeout=" + timeout);
        }

        long requestId = iq.getRequestId();
        try {
            if (mSignIn && mConnection != null && mTwinlife.isConfigured()) {
                byte[] packet = iq.serializeCompact(mTwinlife.getSerializerFactory());
                packetTimeout(requestId, timeout);
                if (mConnection.sendDataPacket(packet)) {
                    //mSendCount.incrementAndGet();
                    return ErrorCode.SUCCESS;
                }
            }
            //mSendDisconnectedCount.incrementAndGet();
            onErrorPacket(new BinaryErrorPacketIQ(requestId, ErrorCode.TWINLIFE_OFFLINE));
            return ErrorCode.TWINLIFE_OFFLINE;
        } catch (Exception ex) {
            onErrorPacket(new BinaryErrorPacketIQ(requestId, ErrorCode.LIBRARY_ERROR));
            return ErrorCode.TWINLIFE_OFFLINE;
        }
    }

    protected void sendResponse(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendResponse iq=" + iq);
        }

        try {
            if (mSignIn && mConnection != null) {
                byte[] packet = iq.serializeCompact(mTwinlife.getSerializerFactory());
                if (mConnection.sendDataPacket(packet)) {
                    // mSendCount.incrementAndGet();
                    return;
                }
            }
            // mSendDisconnectedCount.incrementAndGet();
        } catch (Exception ex) {
            if (Logger.INFO) {
                Logger.info(LOG_TAG, "sendResponse", ex, " iq=", iq);
            }
        }
    }

    protected void packetTimeout(long requestId, long timeout) {
        if (DEBUG) {
            Log.d(LOG_TAG, "packetTimeout requestId=" + requestId + " timeout=" + timeout);
        }

        long nextDeadline = System.currentTimeMillis() + timeout + TIMEOUT_CHECK_DELAY;
        synchronized (this) {
            mNextDeadline = nextDeadline;
            if (mPendingRequestList == null) {
                mPendingRequestList = new HashSet<>();
            }
            mPendingRequestList.add(requestId);
            if (mJobService != null && mScheduleJobId == null) {
                mScheduleJobId = mJobService.scheduleAfter("server timeout", this::onPacketTimeout, mNextDeadline, JobService.Priority.CONNECT);
            }
        }
    }

    protected boolean receivedIQ(long requestId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "receivedIQ requestId=" + requestId);
        }

        Boolean result = null;
        synchronized (this) {
            if (mPendingRequestList != null) {
                result = mPendingRequestList.remove(requestId);
                if (mPendingRequestList.isEmpty() && mScheduleJobId != null) {
                    mScheduleJobId.cancel();
                    mScheduleJobId = null;
                }
            }
        }
        return result != null && result;
    }

    protected void onErrorPacket(@NonNull BinaryErrorPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onErrorPacket iq=" + iq);
        }

        receivedIQ(iq.getRequestId());
    }

    private void onPacketTimeout() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onPacketTimeout");
        }

        long now = System.currentTimeMillis();
        Set<Long> pendingRequests = null;
        synchronized (this) {
            mScheduleJobId = null;
            if (mNextDeadline < now) {
                pendingRequests = mPendingRequestList;
                mPendingRequestList = null;
            } else if (mJobService != null) {
                mScheduleJobId = mJobService.scheduleAfter("server timeout", this::onPacketTimeout, mNextDeadline, JobService.Priority.CONNECT);
            }
        }
        if (pendingRequests != null) {
            onTimeout(pendingRequests);
        }
    }

    private void onTimeout(Set<Long> requestIds) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTimeout requestIds=" + requestIds);
        }

        for (Long requestId : requestIds) {
            onErrorPacket(new BinaryErrorPacketIQ(requestId, ErrorCode.TWINLIFE_OFFLINE));
        }
    }
}
