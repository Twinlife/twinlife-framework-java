/*
 *  Copyright (c) 2015-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Configuration {

    public static final int MAX_FRAME_SIZE = 921600; // HD: 1280x720
    public static final int MAX_FRAME_RATE = 60;

    public final int maxSentFrameSize;
    public final int maxSentFrameRate;
    public final int maxReceivedFrameSize;
    public final int maxReceivedFrameRate;
    @NonNull
    public final TurnServer[] turnServers;
    @NonNull
    public final Hostname[] hostnames;
    @NonNull
    public final List<BaseService.AttributeNameValue> attributes;
    @Nullable
    public String features;
    @Nullable
    public UUID environmentId;

    @SuppressWarnings("WeakerAccess")
    public Configuration(@NonNull TurnServer[] turnServers, @NonNull Hostname[] hostnames,
                         @Nullable List<BaseService.AttributeNameValue> attributes) {

        maxSentFrameSize = MAX_FRAME_SIZE;
        maxSentFrameRate = MAX_FRAME_RATE;
        maxReceivedFrameSize = MAX_FRAME_SIZE;
        maxReceivedFrameRate = MAX_FRAME_RATE;
        this.turnServers = turnServers;
        this.hostnames = hostnames;
        this.attributes = attributes == null ? new ArrayList<>() : attributes;
    }

    @NonNull
    public String toString() {

        return "Configuration:\n";
    }
}
