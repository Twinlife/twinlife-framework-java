/*
 *  Copyright (c) 2025-2026 twinlife SA.
 *
 *  All Rights Reserved.
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.modules;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.ConversationService.Conversation;
import org.twinlife.twinlife.ConversationService.Descriptor;
import org.twinlife.twinlife.DatabaseIdentifier;
import org.twinlife.twinlife.Serializer;
import org.twinlife.twinlife.conversation.ConversationConnection;
import org.twinlife.twinlife.conversation.ConversationImpl;
import org.twinlife.twinlife.conversation.DescriptorImpl;
import org.twinlife.twinlife.conversation.Operation;
import org.twinlife.twinlife.conversation.PeerConnectionBinaryPacketListener;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Conversation module that allows to extends the conversation framework.
 * The `ConversationProcessor` gives access to specific methods to extend the conversation service by
 * adding specific dedicated descriptors and operations.
 */
public interface ConversationProcessor {

    /**
     * Registers a packet listener with this connection. A packet filter
     * determines which packets will be delivered to the listener. If the same
     * packet listener is added again with a different filter, only the new
     * filter will be used.
     *
     * @param packetListener the packet listener to notify of new received packets.
     */
    void addPacketListener(@NonNull Serializer serializer, @NonNull PeerConnectionBinaryPacketListener packetListener);

    /**
     * Proceed with adding a list of operations associated with different conversations.
     * The operations are saved in a single SQL transaction for a serious performance improvement.
     * The operations are then given to the conversation scheduler.
     *
     * @param pendingOperations the list of conversations, operation that were added.
     */
    void addOperations(@NonNull Map<ConversationImpl, Object> pendingOperations);

    /**
     * Remove the operation and schedule the next execution if necessary for the associated conversation.
     *
     * @param operation operation to remove.
     * @param connection the conversation object.
     */
    void finishOperation(@Nullable Operation operation, @NonNull ConversationConnection connection);

    /**
     * Get the operation with the given request ID.
     *
     * @param conversationId the conversation id.
     * @param requestId the request id.
     * @return the operation or null if the operation was not found.
     */
    @Nullable
    Operation getOperation(@NonNull DatabaseIdentifier conversationId, long requestId);

    @NonNull
    List<ConversationImpl> getConversations(@NonNull Conversation conversation,
                                            @Nullable UUID sendTo);

    interface DescriptorFactory<D extends DescriptorImpl> {
        D create(long id, long sequenceId, long cid);
    }

    /**
     * Create a new descriptor for the conversation.  The factory create() method is called with the
     * assigned descriptor id, new sequence id and the conversation id.  It must create the final
     * descriptor instance and populate it with values.  The method is called within a database
     * transaction.
     *
     * @param conversation the conversation to which the descriptor is assigned.
     * @param factory the factory to create the descriptor.
     * @return the descriptor instance or null.
     */
    @Nullable
    <D extends DescriptorImpl> D createDescriptor(@NonNull Conversation conversation, @NonNull DescriptorFactory<D> factory);

    void updateDescriptor(@NonNull DescriptorImpl descriptor, @NonNull ConversationImpl conversationImpl);

    void notifyPushDescriptor(long requestId, @NonNull Conversation conversation, @NonNull Descriptor descriptor);

    void popDescriptor(@NonNull DescriptorImpl descriptor, @NonNull ConversationConnection connection);

}
