/*
 *  Copyright (c) 2016-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.conversation;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.ConversationService;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.ConversationService.DescriptorId;
import org.twinlife.twinlife.DatabaseIdentifier;
import org.twinlife.twinlife.PushNotificationOperation;
import org.twinlife.twinlife.SerializerException;
import org.twinlife.twinlife.database.DatabaseObjectImpl;
import org.twinlife.twinlife.modules.OperationType;

public class Operation implements Comparable<Operation> {
    private static final String LOG_TAG = "Operation";
    private static final boolean DEBUG = false;

    static final long NO_REQUEST_ID = -1L;
    public static final long ESTIMATED_SIZE = 256; // 16 + 4 + 4 + 4 + 16 + 8;

    public enum Type implements OperationType {
        RESET_CONVERSATION,
        SYNCHRONIZE_CONVERSATION,
        PUSH_OBJECT,
        PUSH_TRANSIENT_OBJECT,
        PUSH_FILE,
        UPDATE_DESCRIPTOR_TIMESTAMP,
        INVITE_GROUP,
        WITHDRAW_INVITE_GROUP,
        JOIN_GROUP,
        LEAVE_GROUP,
        UPDATE_GROUP_MEMBER,
        PUSH_GEOLOCATION,
        PUSH_TWINCODE,
        PUSH_COMMAND,
        PUSH_POLL,
        PUSH_CONTACT_SHARE,
        ANSWER_CONTACT_SHARE,
        UPDATE_ANNOTATIONS,
        UPDATE_OBJECT,

        // Operations that don't need the P2P connection to be opened.
        INVOKE_JOIN_GROUP,
        INVOKE_LEAVE_GROUP,
        INVOKE_ADD_MEMBER,
        INVOKE_ROSTER_REMOVE;

        /**
         * Get the operation stable code to save the operation in the database.
         * @return the stable code.
         */
        @Override
        public int getCode() {

            // Use a fix mapping to make sure we don't rely on the Enum order.
            switch (this) {
                case RESET_CONVERSATION:
                    return 0;

                case SYNCHRONIZE_CONVERSATION:
                    return 1;

                case PUSH_OBJECT:
                    return 2;

                case PUSH_TRANSIENT_OBJECT:
                    return 3;

                case PUSH_FILE:
                    return 4;

                case UPDATE_DESCRIPTOR_TIMESTAMP:
                    return 5;

                case INVITE_GROUP:
                    return 6;

                case WITHDRAW_INVITE_GROUP:
                    return 7;

                case JOIN_GROUP:
                    return 8;

                case LEAVE_GROUP:
                    return 9;

                case UPDATE_GROUP_MEMBER:
                    return 10;

                case PUSH_GEOLOCATION:
                    return 11;

                case PUSH_TWINCODE:
                    return 12;

                case PUSH_COMMAND:
                    return 13;

                case UPDATE_ANNOTATIONS:
                    return 14;

                case INVOKE_JOIN_GROUP: // Added 2024-09-09
                    return 15;

                case INVOKE_LEAVE_GROUP:
                    return 16;

                case INVOKE_ADD_MEMBER:
                    return 17;

                case UPDATE_OBJECT: // Added 2025-05-21
                    return 18;

                case PUSH_POLL: // Added 2026-03-20
                    return 19;

                case INVOKE_ROSTER_REMOVE: // Added 2026-04-09
                    return 20;

                case PUSH_CONTACT_SHARE: // Added 2026-07-07
                    return 21;

                case ANSWER_CONTACT_SHARE: // Added 2026-07-08
                    return 22;
            }
            return 0;
        }

        @NonNull
        public Rank getRank() {
            switch (this) {
                case INVOKE_JOIN_GROUP:
                case INVOKE_LEAVE_GROUP:
                case INVOKE_ADD_MEMBER:
                case INVOKE_ROSTER_REMOVE:
                    return Rank.INVOKE;

                case SYNCHRONIZE_CONVERSATION:
                    return Rank.SYNCHRONIZE;

                case PUSH_FILE:
                    return Rank.FILES;

                default:
                    return Rank.MESSAGES;
            }
        }
    }

    private long mId;
    @NonNull
    protected final OperationType mType;
    @NonNull
    protected final DatabaseIdentifier mConversationId;
    protected final long mTimestamp;
    protected final long mDescriptor;
    protected volatile long mRequestId;

    protected Operation(@NonNull OperationType type, @NonNull ConversationImpl conversationImpl, @Nullable DescriptorImpl descriptorImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "Operation: type=" + type + " conversationImpl=" + conversationImpl);
        }

        mId = 0;
        mType = type;
        mConversationId = conversationImpl.getDatabaseId();
        if (descriptorImpl != null) {
            mDescriptor = descriptorImpl.getDatabaseId();
        } else {
            mDescriptor = 0;
        }

        mTimestamp = System.currentTimeMillis();
        mRequestId = NO_REQUEST_ID;
    }

    protected Operation(@NonNull Type type, @NonNull DatabaseObjectImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "Operation: type=" + type + " conversationImpl=" + conversationImpl);
        }

        mId = 0;
        mType = type;
        mConversationId = conversationImpl.getDatabaseId();
        mDescriptor = 0;
        mTimestamp = System.currentTimeMillis();
        mRequestId = NO_REQUEST_ID;
    }

    protected Operation(@NonNull Type type, @NonNull ConversationImpl conversationImpl, @NonNull DescriptorId descriptorId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "Operation: type=" + type + " conversationImpl=" + conversationImpl);
        }

        mId = 0;
        mType = type;
        mConversationId = conversationImpl.getDatabaseId();
        mDescriptor = descriptorId.id;
        mTimestamp = System.currentTimeMillis();
        mRequestId = NO_REQUEST_ID;
    }

    protected Operation(long id, @NonNull OperationType type, @NonNull DatabaseIdentifier conversationId,
                        long creationDate, long descriptor) {
        if (DEBUG) {
            Log.d(LOG_TAG, "Operation: id=" + id + " type=" + type + " conversationId=" + conversationId
                + " creationDate=" + creationDate + " descriptor=" + descriptor);
        }

        mId = id;
        mType = type;
        mConversationId = conversationId;
        mTimestamp = creationDate;
        mDescriptor = descriptor;
        mRequestId = NO_REQUEST_ID;
    }

    long getId() {

        return mId;
    }

    void setId(long id) {

        mId = id;
    }

    @NonNull
    OperationType getType() {

        return mType;
    }

    /**
     * Get the operation code that identifies the type of operation within the database.
     * @return the operation code.
     */
    int getOperationCode() {

        return mType.getCode();
    }

    @NonNull
    DatabaseIdentifier getConversationId() {

        return mConversationId;
    }

    long getTimestamp() {

        return mTimestamp;
    }

    long getRequestId() {

        return mRequestId;
    }

    public void updateRequestId(long requestId) {

        mRequestId = requestId;
    }

    long getEstimatedSize() {

        return ESTIMATED_SIZE;
    }

    /**
     * Check if this operation is implemented by using a twincode invocation.
     * In that case, there is no need to setup a WebRTC data-channel.
     *
     * @return true if the operation is a twincode invocation.
     */
    boolean isInvoke() {

        return mType == Type.INVOKE_JOIN_GROUP || mType == Type.INVOKE_LEAVE_GROUP
                || mType == Type.INVOKE_ADD_MEMBER || mType == Type.INVOKE_ROSTER_REMOVE;
    }

    /**
     * Check if we can execute the operation immediately:
     * INVOKE_LEAVE_GROUP, INVOKE_JOIN_GROUP, INVOKE_ADD_MEMBER don't need a P2P connection.
     *
     * @param conversation the conversation onto which we must execute the operation.
     * @return true if we can execute the operation.
     */
    boolean canExecute(@NonNull ConversationImpl conversation) {

        return (mRequestId == Operation.NO_REQUEST_ID)
                && (mType == Type.INVOKE_JOIN_GROUP || mType == Type.INVOKE_LEAVE_GROUP || mType == Type.INVOKE_ADD_MEMBER
                || mType == Type.INVOKE_ROSTER_REMOVE
                || conversation.getState() == ConversationConnection.State.OPEN);
    }

    @NonNull
    PushNotificationOperation getNotification() {

        if (getType().equals(Type.PUSH_FILE)) {
            return PushNotificationOperation.PUSH_FILE;
        } else if (getType().equals(Type.PUSH_OBJECT)) {
            return PushNotificationOperation.PUSH_MESSAGE;
        }
        return PushNotificationOperation.NOT_DEFINED;
    }

    @Nullable
    byte[] serialize() {

        return null;
    }

    public ErrorCode executeInvoke(@NonNull ConversationServiceImpl conversationService, @NonNull ConversationImpl conversationImpl) {

        return ErrorCode.SUCCESS;
    }

    public ErrorCode execute(@NonNull ConversationConnection connection) throws SerializerException {

        return ErrorCode.SUCCESS;
    }

    /**
     * The operation expired, check if the descriptor must be updated.
     * @param descriptor the descriptor associated with the operation.
     * @return true if the descriptor must have its sent date marked with a failure.
     */
    public boolean expire(@NonNull ConversationService.Descriptor descriptor) {
        if (DEBUG) {
            Log.d(LOG_TAG, "expire: descriptor=" + descriptor);
        }

        return false;
    }

    protected boolean isExpiredDescriptor(@NonNull DescriptorImpl descriptorImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "isExpiredDescriptor: descriptorImpl=" + descriptorImpl);
        }

        return descriptorImpl.getDeletedTimestamp() > 0 || descriptorImpl.isExpired();
    }

    public void appendTo(@NonNull StringBuilder stringBuilder) {

        if (BuildConfig.ENABLE_DUMP) {
            stringBuilder.append(" id=");
            stringBuilder.append(mId);
            stringBuilder.append(" type=");
            stringBuilder.append(mType);
            stringBuilder.append(" conversationId=");
            stringBuilder.append(mConversationId);
            stringBuilder.append(" timestamp=");
            stringBuilder.append(mTimestamp);
            stringBuilder.append(" requestId=");
            stringBuilder.append(mRequestId);
            stringBuilder.append(" descriptor=");
            stringBuilder.append(mDescriptor);
        }
    }

    public long getDescriptorId() {

        return mDescriptor;
    }

    @Override
    public int compareTo(@NonNull Operation operation2) {

        // Order by operation id when ranks are identical.
        final int result = mType.getRank().compareTo(operation2.getType().getRank());
        if (result == 0) {
            return Long.compare(getId(), operation2.getId());
        }

        // Order the operation according to the rank.
        return result;
    }

    //
    // Override Object methods
    //

    @Override
    @NonNull
    public String toString() {

        if (BuildConfig.ENABLE_DUMP) {
            StringBuilder stringBuilder = new StringBuilder();
            stringBuilder.append("Operation:");
            appendTo(stringBuilder);

            return stringBuilder.toString();
        } else {
            return "Op";
        }
    }
}
