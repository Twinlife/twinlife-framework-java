/*
 *  Copyright (c) 2025 twinlife SA.
 *
 *  All Rights Reserved.
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.modules;

import androidx.annotation.Nullable;

import org.twinlife.twinlife.ConversationService.Conversation;
import org.twinlife.twinlife.conversation.ConversationConnection;

/**
 * A conversation endpoint contains specific methods used for modules for the management of
 * specific new or dedicated operations.
 */
public interface ConversationEndpoint extends Conversation {

    /**
     * Get the current connection instance if we are connected.
     *
     * @return null or the current connection for this conversation endpoint.
     */
    @Nullable
    ConversationConnection getConnection();

    /**
     * Touch the conversation endpoint to maintain the connection opened (if opened).
     */
    void touch();

    /**
     * Indicate that the conversation is now active.
     *
     * @param isActive true.
     */
    void setIsActive(boolean isActive);
}
