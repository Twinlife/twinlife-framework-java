/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.modules;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.ConversationService;
import org.twinlife.twinlife.DatabaseIdentifier;
import org.twinlife.twinlife.conversation.DescriptorImpl;
import org.twinlife.twinlife.conversation.Operation;

import java.util.UUID;

/**
 * Factory called by the conversation service when it loads an operation or a descriptor.
 * If the factory recognizes the operation code, or the descriptor code, it must create
 * the `Operation` or `Descriptor` instance with the given parameters.  The `OperationFactory`
 * must be implemented by the `TwinlifeModule` if it provides its own operations and descriptors.
 */
public interface ConversationObjectFactory {
    @Nullable
    Operation createOperation(int code, long id, @NonNull DatabaseIdentifier conversationId,
                              long creationDate, long descriptorId, @Nullable byte[] content);

    @Nullable
    DescriptorImpl createDescriptor(int code, @NonNull ConversationService.DescriptorId descriptorId, long cid, @Nullable UUID sendTo,
                                    @Nullable ConversationService.DescriptorId replyTo, long creationDate, long sendDate, long receiveDate,
                                    long readDate, long updateDate, long peerDeleteDate, long deleteDate, long expireTimeout,
                                    int flags, String content, long length);
}
