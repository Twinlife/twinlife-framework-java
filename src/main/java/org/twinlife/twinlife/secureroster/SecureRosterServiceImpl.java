/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 */

package org.twinlife.twinlife.secureroster;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import android.util.Log;

import org.twinlife.twinlife.BaseService;
import org.twinlife.twinlife.BaseServiceImpl;
import org.twinlife.twinlife.Connection;
import org.twinlife.twinlife.Consumer;
import org.twinlife.twinlife.ConversationService;
import org.twinlife.twinlife.CryptoService;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.RosterId;
import org.twinlife.twinlife.RosterMember;
import org.twinlife.twinlife.Permission;
import org.twinlife.twinlife.SecureRoster;
import org.twinlife.twinlife.SecureRosterService;
import org.twinlife.twinlife.SignedRosterGroup;
import org.twinlife.twinlife.TwincodeOutbound;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.conversation.GroupProtocol;
import org.twinlife.twinlife.util.BinaryCompactEncoder;
import org.twinlife.twinlife.util.BinaryEncoder;
import org.twinlife.twinlife.util.BinaryErrorPacketIQ;
import org.twinlife.twinlife.util.BinaryPacketIQ;
import org.twinlife.twinlife.util.Logger;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class SecureRosterServiceImpl extends BaseServiceImpl<BaseService.ServiceObserver> implements SecureRosterService {
    private static final String LOG_TAG = "SecureRosterServi...";
    private static final boolean DEBUG = false;

    private static final UUID CREATE_ROSTER_SCHEMA_ID = UUID.fromString("74a4430b-9910-4fad-bba3-85c92dc99c9e");
    private static final UUID ON_CREATE_ROSTER_SCHEMA_ID = UUID.fromString("796995be-2ec5-44c4-b016-7a277e3e9bd3");
    private static final UUID LIST_ROSTER_SCHEMA_ID = UUID.fromString("8da99a60-25e5-49f6-acc9-93c28c1d3314");
    private static final UUID ON_LIST_ROSTER_SCHEMA_ID = UUID.fromString("299b036c-2589-4367-8df3-3f61ef5b2268");
    private static final UUID ADD_ROSTER_MEMBER_SCHEMA_ID = UUID.fromString("abf52b69-e9d4-47c1-864c-9f94cbfa5096");
    private static final UUID ON_ADD_ROSTER_MEMBER_SCHEMA_ID = UUID.fromString("4ceec7bb-0ae9-462d-bd9f-cc84f33232b7");
    private static final UUID UPDATE_ROSTER_MEMBER_SCHEMA_ID = UUID.fromString("9d8dc720-be8e-4fb7-a5f1-4b1ecd0f539f");
    private static final UUID ON_UPDATE_ROSTER_MEMBER_SCHEMA_ID = UUID.fromString("6ec3a99c-6a5e-4554-812d-ed2791768383");
    private static final UUID DELETE_ROSTER_MEMBER_SCHEMA_ID = UUID.fromString("e10bbf8e-cab3-4817-9e22-2a8664135ab8");
    private static final UUID ON_DELETE_ROSTER_MEMBER_SCHEMA_ID = UUID.fromString("721ab261-9259-437e-bd2c-efe11b7eec8b");
    private static final UUID ADD_ROSTER_PUBLIC_KEY_SCHEMA_ID = UUID.fromString("a0c5183a-062e-412d-b31b-1a6c79b4c6f6");
    private static final UUID ON_ADD_ROSTER_PUBLIC_KEY_SCHEMA_ID = UUID.fromString("6e72fc01-d779-4872-b59e-0d387d3a2a88");
    private static final UUID DELETE_ROSTER_SCHEMA_ID = UUID.fromString("1ddcdf5c-c810-4b04-bbdb-4b9f14d41483");
    private static final UUID ON_DELETE_ROSTER_SCHEMA_ID = UUID.fromString("d400c87a-05c3-4354-9849-75160a107041");

    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_CREATE_ROSTER_SERIALIZER = CreateRosterIQ.createSerializer(CREATE_ROSTER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_CREATE_ROSTER_SERIALIZER = OnCreateRosterIQ.createSerializer(ON_CREATE_ROSTER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_LIST_ROSTER_SERIALIZER = ListRosterIQ.createSerializer(LIST_ROSTER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_LIST_ROSTER_SERIALIZER = OnListRosterIQ.createSerializer(ON_LIST_ROSTER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ADD_ROSTER_MEMBER_SERIALIZER = AddRosterMemberIQ.createSerializer(ADD_ROSTER_MEMBER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_UPDATE_ROSTER_MEMBER_SERIALIZER = UpdateRosterMemberIQ.createSerializer(UPDATE_ROSTER_MEMBER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_DELETE_ROSTER_MEMBER_SERIALIZER = DeleteRosterMemberIQ.createSerializer(DELETE_ROSTER_MEMBER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ADD_ROSTER_PUBLIC_KEY_SERIALIZER = AddRosterPublicKeyIQ.createSerializer(ADD_ROSTER_PUBLIC_KEY_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_ADD_ROSTER_MEMBER_SERIALIZER = BinaryErrorPacketIQ.createSerializer(ON_ADD_ROSTER_MEMBER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_DELETE_ROSTER_MEMBER_SERIALIZER = BinaryErrorPacketIQ.createSerializer(ON_DELETE_ROSTER_MEMBER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_ADD_ROSTER_PUBLIC_KEY_SERIALIZER = BinaryErrorPacketIQ.createSerializer(ON_ADD_ROSTER_PUBLIC_KEY_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_UPDATE_ROSTER_MEMBER_SERIALIZER = BinaryErrorPacketIQ.createSerializer(ON_UPDATE_ROSTER_MEMBER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_DELETE_ROSTER_SERIALIZER = SecureRosterIQ.createSerializer(DELETE_ROSTER_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_DELETE_ROSTER_SERIALIZER = BinaryErrorPacketIQ.createSerializer(ON_DELETE_ROSTER_SCHEMA_ID, 1);

    private static class PendingRequest {
    }

    private static final class CreateRosterPendingRequest extends PendingRequest {
        @NonNull
        final UUID schemaId;
        @NonNull
        final Consumer<RosterId> complete;

        CreateRosterPendingRequest(@NonNull UUID schemaId, @NonNull Consumer<RosterId> complete) {
            this.schemaId = schemaId;
            this.complete = complete;
        }
    }

    private static final class ListRosterPendingRequest extends PendingRequest {
        @NonNull
        final RosterId rosterId;
        @NonNull
        final TwincodeOutbound signingGroup;
        @NonNull
        final Consumer<SecureRoster> complete;

        ListRosterPendingRequest(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingGroup, @NonNull Consumer<SecureRoster> complete) {
            this.rosterId = rosterId;
            this.signingGroup = signingGroup;
            this.complete = complete;
        }
    }

    private static final class RosterPendingRequest extends PendingRequest {
        @NonNull
        final Consumer<Void> complete;

        RosterPendingRequest(@NonNull Consumer<Void> complete) {
            this.complete = complete;
        }
    }

    private final HashMap<Long, PendingRequest> mPendingRequests = new HashMap<>();

    public SecureRosterServiceImpl(@NonNull TwinlifeImpl twinlifeImpl, @NonNull Connection connection) {

        super(twinlifeImpl, connection);

        setServiceConfiguration(new SecureRosterServiceConfiguration());

        // Register the binary IQ handlers.
        connection.addPacketListener(IQ_ON_CREATE_ROSTER_SERIALIZER, this::onCreateRoster);
        connection.addPacketListener(IQ_ON_LIST_ROSTER_SERIALIZER, this::onListRoster);
        connection.addPacketListener(IQ_ON_ADD_ROSTER_MEMBER_SERIALIZER, this::onAddMemberRoster);
        connection.addPacketListener(IQ_ON_DELETE_ROSTER_MEMBER_SERIALIZER, this::onDeleteMemberRoster);
        connection.addPacketListener(IQ_ON_ADD_ROSTER_PUBLIC_KEY_SERIALIZER, this::onAddRosterPublicKey);
        connection.addPacketListener(IQ_ON_UPDATE_ROSTER_MEMBER_SERIALIZER, this::onUpdateMemberRoster);
        connection.addPacketListener(IQ_ON_DELETE_ROSTER_SERIALIZER, this::onDeleteRoster);
    }

    //
    // Override BaseServiceImpl methods
    //

    @Override
    public void configure(@NonNull BaseServiceConfiguration baseServiceConfiguration) {
        if (DEBUG) {
            Log.d(LOG_TAG, "configure: baseServiceConfiguration=" + baseServiceConfiguration);
        }

        if (!(baseServiceConfiguration instanceof SecureRosterServiceConfiguration)) {
            setConfigured(false);

            return;
        }

        SecureRosterServiceConfiguration secureRosterServiceConfiguration = new SecureRosterServiceConfiguration();

        setServiceConfiguration(secureRosterServiceConfiguration);
        setServiceOn(baseServiceConfiguration.serviceOn);
        setConfigured(true);
    }

    @Override
    public void onSignOut() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSignOut");
        }

        super.onSignOut();

        synchronized (mPendingRequests) {
            mPendingRequests.clear();
        }
    }

    //
    // Implement SecureRosterService interface
    //

    @Override
    public void createRoster(int createOptions, @NonNull UUID rosterSchemaId, @NonNull UUID publicKeyId, @NonNull byte[] publicKey,
                             @NonNull Consumer<RosterId> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createRoster: rosterSchemaId=" + rosterSchemaId);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new CreateRosterPendingRequest(rosterSchemaId, complete));
        }

        final CreateRosterIQ createRosterIQ = new CreateRosterIQ(IQ_CREATE_ROSTER_SERIALIZER, requestId,
                createOptions, rosterSchemaId, publicKeyId, publicKey);
        sendDataPacket(createRosterIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void createRoster(int createOptions, @NonNull UUID rosterSchemaId, @NonNull TwincodeOutbound signingTwincode, @NonNull Consumer<RosterId> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createRoster: rosterSchemaId=" + rosterSchemaId + " twincodeOutbound=" + signingTwincode);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        byte[] publicKey = mTwinlifeImpl.getCryptoService().getRawPublicKey(signingTwincode);
        if (publicKey == null) {
            complete.onGet(ErrorCode.NO_PUBLIC_KEY, null);
            return;
        }

        createRoster(createOptions, rosterSchemaId, signingTwincode.getId(), publicKey, complete);
    }

    @Override
    public void listRoster(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingTwincode, long afterCreationTime, @NonNull Consumer<SecureRoster> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "listRoster: rosterId=" + rosterId + " signingTwincode=" + signingTwincode + " afterCreationTime=" + afterCreationTime);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new ListRosterPendingRequest(rosterId, signingTwincode, complete));
        }

        final ListRosterIQ listRosterIQ = new ListRosterIQ(IQ_LIST_ROSTER_SERIALIZER, requestId, rosterId.id, afterCreationTime);
        sendDataPacket(listRosterIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void addMember(@NonNull RosterId rosterId, @NonNull TwincodeOutbound currentMember,
                          @NonNull UUID newMemberTwincodeId, @NonNull List<Permission> newMemberPermission,
                          @NonNull CryptoService.PublicKeyData newMemberPublicKey, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addMember: rosterId=" + rosterId + " newMemberTwincodeId=" + newMemberTwincodeId);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        long permissions = 0;
        for (Permission p : newMemberPermission) {
            permissions |= p.value;
        }
        final MemberIdentity member = new MemberIdentity(newMemberTwincodeId, new Permission(permissions), newMemberPublicKey);
        addMembers(rosterId, currentMember, Collections.singletonList(member), complete);
    }

    @Override
    public void addMembers(@NonNull RosterId rosterId, @NonNull TwincodeOutbound currentMember,
                           @NonNull List<MemberIdentity> members, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addMembers: rosterId=" + rosterId + " members=" + members);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final List<AddRosterMemberIQ.MemberInfo> addMembers = new ArrayList<>(members.size());
        final CryptoService cryptoService = mTwinlifeImpl.getCryptoService();
        for (MemberIdentity member : members) {
            final long permissions = member.memberPermission.value & Permission.ALL_PERMISSIONS.value;
            final byte[] rawPublicKey = member.memberPublicKey.asBytes();
            final byte[] content;
            try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                final BinaryEncoder encoder = new BinaryCompactEncoder(outputStream);
                encoder.writeUUID(rosterId.id);
                encoder.writeUUID(rosterId.schemaId);
                encoder.writeUUID(member.memberTwincodeId);
                encoder.writeLong(permissions);
                encoder.writeBytes(rawPublicKey, 0, rawPublicKey.length);
                content = outputStream.toByteArray();
            } catch (Exception exception) {
                if (Logger.ERROR) {
                    Log.e(LOG_TAG, "addMember content serialization failed", exception);
                }
                complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                return;
            }

            final byte[] signature = cryptoService.signContentRaw(currentMember, content);
            if (signature == null) {
                complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                return;
            }

            // If this member can invite other members, we also have to provide a valid signature
            // to verify that member's public key to sign other members.
            final byte[] rosterKeySignature;
            if (member.memberPermission.hasPermission(Permission.INVITE_MEMBER)) {
                final byte[] keyFingerprint = createKeyFingerprint(rosterId, member.memberTwincodeId, rawPublicKey);
                if (keyFingerprint == null) {
                    complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                    return;
                }
                rosterKeySignature = cryptoService.signContentRaw(currentMember, keyFingerprint);
                if (rosterKeySignature == null) {
                    complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                    return;
                }
            } else {
                rosterKeySignature = null;
            }

            addMembers.add(new AddRosterMemberIQ.MemberInfo(member.memberTwincodeId, permissions, rawPublicKey, signature, rosterKeySignature));
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new RosterPendingRequest(complete));
        }

        final AddRosterMemberIQ addRosterMemberIQ = new AddRosterMemberIQ(IQ_ADD_ROSTER_MEMBER_SERIALIZER, requestId,
                rosterId.id, currentMember.getId(), addMembers);
        sendDataPacket(addRosterMemberIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void addMembers(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingMember,
                           @NonNull ConversationService.GroupConversation groupConversation, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addMembers: rosterId=" + rosterId + " groupConversation=" + groupConversation);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final List<ConversationService.GroupMemberConversation> members = groupConversation.getGroupMembers(ConversationService.MemberFilter.JOINED_MEMBERS);
        final List<MemberIdentity> addMembers = new ArrayList<>(members.size() + 1);
        final CryptoService cryptoService = mTwinlifeImpl.getCryptoService();

        final boolean allowEmptyKey = rosterId.schemaId.equals(GroupProtocol.LEGACY_SCHEMA_ID);

        // Add the group owner (ie, ourselves).
        final TwincodeOutbound ownerTwincode = groupConversation.getTwincodeOutbound();
        if (ownerTwincode != null) {
            final MemberIdentity owner = createMemberIdentity(cryptoService, ownerTwincode, groupConversation.getPermission(), allowEmptyKey);
            if (owner != null) {
                addMembers.add(owner);
            }
        }

        // Add each group member we know.
        for (ConversationService.GroupMemberConversation member : members) {
            final TwincodeOutbound memberTwincode = member.getPeerTwincodeOutbound();
            if (memberTwincode != null) {
                final MemberIdentity identity = createMemberIdentity(cryptoService, memberTwincode, member.getPermission(), allowEmptyKey);
                if (identity != null) {
                    addMembers.add(identity);
                }
            }
        }

        if (addMembers.isEmpty()) {
            complete.onGet(ErrorCode.SUCCESS, null);
            return;
        }

        addMembers(rosterId, signingMember, addMembers, complete);
    }

    @Override
    public void addMember(@NonNull RosterId rosterId,  @NonNull TwincodeOutbound currentMember,
                          @NonNull TwincodeOutbound newMemberTwincode, @NonNull List<Permission> newMemberPermission,
                          @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addMember: rosterId=" + rosterId + " newMemberTwincode=" + newMemberTwincode);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final byte[] publicKey = mTwinlifeImpl.getCryptoService().getRawPublicKey(newMemberTwincode);
        if (publicKey == null) {
            complete.onGet(ErrorCode.NO_PUBLIC_KEY, null);
            return;
        }

        addMember(rosterId, currentMember, newMemberTwincode.getId(), newMemberPermission, CryptoService.PublicKeyData.create(publicKey), complete);
    }

    @Override
    public void updateMembers(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingMember,
                              @NonNull List<MemberIdentity> members, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateMembers: rosterId=" + rosterId + " members=" + members);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final List<UpdateRosterMemberIQ.MemberPermission> updateMembers = new ArrayList<>(members.size());
        final CryptoService cryptoService = mTwinlifeImpl.getCryptoService();
        for (MemberIdentity member : members) {
            final long permissions = member.memberPermission.value & Permission.ALL_PERMISSIONS.value;
            final byte[] rawPublicKey = member.memberPublicKey.asBytes();
            final byte[] content;
            try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                final BinaryEncoder encoder = new BinaryCompactEncoder(outputStream);
                encoder.writeUUID(rosterId.id);
                encoder.writeUUID(rosterId.schemaId);
                encoder.writeUUID(member.memberTwincodeId);
                encoder.writeLong(permissions);
                encoder.writeBytes(rawPublicKey, 0, rawPublicKey.length);
                content = outputStream.toByteArray();
            } catch (Exception exception) {
                if (Logger.ERROR) {
                    Log.e(LOG_TAG, "updateMember content serialization failed", exception);
                }
                complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                return;
            }

            final byte[] signature = cryptoService.signContentRaw(signingMember, content);
            if (signature == null) {
                complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                return;
            }

            // If this member can invite other members, we also have to provide a valid signature
            // to verify that member's public key to sign other members.
            final byte[] rosterKeySignature;
            if (member.memberPermission.hasPermission(Permission.INVITE_MEMBER)) {
                final byte[] keyFingerprint = createKeyFingerprint(rosterId, member.memberTwincodeId, rawPublicKey);
                if (keyFingerprint == null) {
                    complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                    return;
                }
                rosterKeySignature = cryptoService.signContentRaw(signingMember, keyFingerprint);
                if (rosterKeySignature == null) {
                    complete.onGet(ErrorCode.LIBRARY_ERROR, null);
                    return;
                }
            } else {
                rosterKeySignature = null;
            }

            updateMembers.add(new UpdateRosterMemberIQ.MemberPermission(member.memberTwincodeId, permissions, signature, rosterKeySignature));
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new RosterPendingRequest(complete));
        }

        final UpdateRosterMemberIQ updateRosterMemberIQ = new UpdateRosterMemberIQ(IQ_UPDATE_ROSTER_MEMBER_SERIALIZER, requestId,
                rosterId.id, signingMember.getId(), updateMembers);
        sendDataPacket(updateRosterMemberIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void deleteMember(@NonNull UUID rosterId, @NonNull UUID memberId, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteMember: rosterId=" + rosterId + " memberId=" + memberId);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new RosterPendingRequest(complete));
        }

        final DeleteRosterMemberIQ deleteRosterMemberIQ = new DeleteRosterMemberIQ(IQ_DELETE_ROSTER_MEMBER_SERIALIZER, requestId,
                rosterId, memberId);
        sendDataPacket(deleteRosterMemberIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void setRosterPublicKey(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingMember,
                                   @NonNull UUID newKeyId, @NonNull byte[] newPublicKey, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setRosterPublicKey: rosterId=" + rosterId + " newKeyId=" + newKeyId);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final byte[] content = createKeyFingerprint(rosterId, newKeyId, newPublicKey);
        if (content == null) {
            complete.onGet(ErrorCode.LIBRARY_ERROR, null);
            return;
        }

        final CryptoService cryptoService = mTwinlifeImpl.getCryptoService();
        final byte[] signature = cryptoService.signContentRaw(signingMember, content);
        if (signature == null) {
            complete.onGet(ErrorCode.LIBRARY_ERROR, null);
            return;
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new RosterPendingRequest(complete));
        }

        final AddRosterPublicKeyIQ addRosterPublicKeyIQ = new AddRosterPublicKeyIQ(IQ_ADD_ROSTER_PUBLIC_KEY_SERIALIZER, requestId,
                rosterId.id, signingMember.getId(), newKeyId, newPublicKey, signature);
        sendDataPacket(addRosterPublicKeyIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void setRosterPublicKey(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingMember,
                                   @NonNull TwincodeOutbound newSigningTwincode, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setRosterPublicKey: rosterId=" + rosterId + " newSigningTwincode=" + newSigningTwincode);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final byte[] publicKey = mTwinlifeImpl.getCryptoService().getRawPublicKey(newSigningTwincode);
        if (publicKey == null) {
            complete.onGet(ErrorCode.NO_PUBLIC_KEY, null);
            return;
        }
        setRosterPublicKey(rosterId, signingMember, newSigningTwincode.getId(), publicKey, complete);
    }

    /**
     * Delete the secure roster if the user is member and owner of the secure roster.
     *
     * @param rosterId the secure roster ID.
     * @param complete the completion handler executed when the operation completes.
     */
    @Override
    public void deleteRoster(@NonNull RosterId rosterId, @NonNull Consumer<Void> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteRoster: rosterId=" + rosterId);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final long requestId = newRequestId();
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, new RosterPendingRequest(complete));
        }

        final SecureRosterIQ deleteRosterIQ = new SecureRosterIQ(IQ_DELETE_ROSTER_SERIALIZER, requestId, rosterId.id);
        sendDataPacket(deleteRosterIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    //
    // Private Methods
    //

    @Nullable
    private static byte[] createKeyFingerprint(@NonNull RosterId rosterId, @NonNull UUID newKeyId, @NonNull byte[] newPublicKey) {

        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            final BinaryEncoder encoder = new BinaryCompactEncoder(outputStream);
            encoder.writeUUID(rosterId.id);
            encoder.writeUUID(rosterId.schemaId);
            encoder.writeUUID(newKeyId);
            encoder.writeBytes(newPublicKey, 0, newPublicKey.length);
            return outputStream.toByteArray();

        } catch (Exception exception) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "createKeyFingerprint content serialization failed", exception);
            }
            return null;
        }
    }

    /**
     * Build the roster member identity for a group member from its twincode and group permissions.
     * A member without public key is accepted only in a legacy secure roster: it is registered with
     * an empty public key and without the INVITE_MEMBER permission because it cannot sign other
     * members.  The caller is responsible for applying the same restriction to the group conversation.
     *
     * @param cryptoService the crypto service.
     * @param twincode the member twincode.
     * @param permission the member permissions in the group.
     * @param allowEmptyKey true if the secure roster accepts members without public key.
     * @return the member identity or null if the member cannot be registered.
     */
    @Nullable
    private static MemberIdentity createMemberIdentity(@NonNull CryptoService cryptoService, @NonNull TwincodeOutbound twincode,
                                                       @NonNull Permission permission, boolean allowEmptyKey) {

        permission = permission.restrictPermission(Permission.ALL_PERMISSIONS);
        final byte[] publicKey = cryptoService.getRawPublicKey(twincode);
        if (publicKey != null) {
            return new MemberIdentity(twincode.getId(), permission, CryptoService.PublicKeyData.create(publicKey));
        }
        if (!allowEmptyKey) {
            return null;
        }
        return new MemberIdentity(twincode.getId(), permission.removePermission(Permission.INVITE_MEMBER),
                CryptoService.PublicKeyData.create(new byte[]{}));
    }

    /**
     * Verify the signatures of the roster signature keys and the roster members.
     *
     * @param rosterId the roster UUID.
     * @param signingGroup the group twincode that holds the first public key.
     * @param keys the list of signature keys and members to verify.
     * @return SUCCESS if the verification was possible and NO_PUBLIC_KEY, INVALID_PUBLIC_KEY
     * or BAD_SIGNATURE if the first public key cannot be verified (members are not verified in that case).
     */
    @NonNull
    private ErrorCode verifyRosterSignatures(@NonNull RosterId rosterId, @NonNull TwincodeOutbound signingGroup, @NonNull List<SignedRosterGroup> keys) {
        if (DEBUG) {
            Log.d(LOG_TAG, "verifyRosterSignatures rosterId=" + rosterId + " signingGroup=" + signingGroup);
        }

        if (keys.isEmpty()) {
            return ErrorCode.INVALID_PUBLIC_KEY;
        }
        final CryptoService cryptoService = mTwinlifeImpl.getCryptoService();
        final byte[] expectedRootKey = cryptoService.getRawPublicKey(signingGroup);
        final Map<UUID, CryptoService.PublicKeyData> validatedKeys = new HashMap<>();
        for (SignedRosterGroup key : keys) {
            final CryptoService.PublicKeyData publicKey;
            if (validatedKeys.isEmpty()) {
                // The root public key must match the public key used by the signing group twincode.
                if (expectedRootKey == null) {
                    return ErrorCode.NO_PUBLIC_KEY;
                }
                if (!key.keyId.equals(signingGroup.getId()) || !key.signingKeyId.equals(key.keyId) || !Arrays.equals(expectedRootKey, key.publicKey.asBytes())) {
                    return ErrorCode.INVALID_PUBLIC_KEY;
                }
                publicKey = key.publicKey;
            } else {
                publicKey = validatedKeys.get(key.signingKeyId);
            }

            // Step 1: Verify the signature of the roster signature key itself.
            if (publicKey != null) {
                try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                    final BinaryEncoder encoder = new BinaryCompactEncoder(outputStream);
                    encoder.writeUUID(rosterId.id);
                    encoder.writeUUID(rosterId.schemaId);
                    encoder.writeUUID(key.keyId);
                    encoder.writeBytes(key.publicKey.asBytes(), 0, key.publicKey.asBytes().length);

                    final byte[] content = outputStream.toByteArray();
                    key.verified = cryptoService.verifyContent(key.signingKeyId, publicKey, content, key.signature) == ErrorCode.SUCCESS;
                    if (key.verified) {
                        validatedKeys.put(key.keyId, key.publicKey);
                    }

                } catch (Exception exception) {
                    if (Logger.ERROR) {
                        Log.e(LOG_TAG, "verifyRosterSignatures (key) failed", exception);
                    }
                    key.verified = false;
                }
                // The root public key has a wrong signature.
                if (validatedKeys.isEmpty()) {
                    return ErrorCode.BAD_SIGNATURE;
                }
            } else {
                key.verified = false;
            }

            // Step 2: Verify the signature of each member signed by this key.
            for (RosterMember member : key.members) {
                try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
                    final BinaryEncoder encoder = new BinaryCompactEncoder(outputStream);
                    encoder.writeUUID(rosterId.id);
                    encoder.writeUUID(rosterId.schemaId);
                    encoder.writeUUID(member.memberTwincodeId);
                    encoder.writeLong(member.permissions);
                    encoder.writeBytes(member.publicKey.asBytes(), 0, member.publicKey.asBytes().length);

                    final byte[] content = outputStream.toByteArray();
                    member.verified = key.verified && cryptoService.verifyContent(key.keyId, key.publicKey, content, member.signature) == ErrorCode.SUCCESS;

                } catch (Exception exception) {
                    if (Logger.ERROR) {
                        Log.e(LOG_TAG, "verifyRosterSignatures (member) failed", exception);
                    }
                    member.verified = false;
                }
            }
        }
        return ErrorCode.SUCCESS;
    }

    private void onCreateRoster(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreateRoster iq=" + iq);
        }

        if (!(iq instanceof OnCreateRosterIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof CreateRosterPendingRequest)) {
            return;
        }

        final CreateRosterPendingRequest request = (CreateRosterPendingRequest) pendingRequest;
        final OnCreateRosterIQ onCreateRosterIQ = (OnCreateRosterIQ) iq;
        request.complete.onGet(ErrorCode.SUCCESS, new RosterId(onCreateRosterIQ.getRosterId(), request.schemaId));
    }

    private void onListRoster(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onListRoster iq=" + iq);
        }

        if (!(iq instanceof OnListRosterIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof ListRosterPendingRequest)) {
            return;
        }

        final ListRosterPendingRequest request = (ListRosterPendingRequest) pendingRequest;
        final OnListRosterIQ onListRosterIQ = (OnListRosterIQ) iq;
        final ErrorCode errorCode = verifyRosterSignatures(request.rosterId, request.signingGroup, onListRosterIQ.getKeys());
        if (errorCode != ErrorCode.SUCCESS) {
            request.complete.onGet(errorCode, null);
        } else {
            request.complete.onGet(ErrorCode.SUCCESS, new SecureRoster(request.rosterId, onListRosterIQ.getMaxMemberCount(), onListRosterIQ.getKeys()));
        }
    }

    private void onAddMemberRoster(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onAddMemberRoster iq=" + iq);
        }

        if (!(iq instanceof BinaryErrorPacketIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof RosterPendingRequest)) {
            return;
        }

        final RosterPendingRequest request = (RosterPendingRequest) pendingRequest;
        final BinaryErrorPacketIQ response = (BinaryErrorPacketIQ) iq;
        request.complete.onGet(response.getErrorCode(), null);
    }

    private void onUpdateMemberRoster(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onUpdateMemberRoster iq=" + iq);
        }

        if (!(iq instanceof BinaryErrorPacketIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof RosterPendingRequest)) {
            return;
        }

        final RosterPendingRequest request = (RosterPendingRequest) pendingRequest;
        final BinaryErrorPacketIQ response = (BinaryErrorPacketIQ) iq;
        request.complete.onGet(response.getErrorCode(), null);
    }

    private void onDeleteMemberRoster(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDeleteMemberRoster iq=" + iq);
        }

        if (!(iq instanceof BinaryErrorPacketIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof RosterPendingRequest)) {
            return;
        }

        final RosterPendingRequest request = (RosterPendingRequest) pendingRequest;
        final BinaryErrorPacketIQ response = (BinaryErrorPacketIQ) iq;
        request.complete.onGet(response.getErrorCode(), null);
    }

    private void onAddRosterPublicKey(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onAddRosterPublicKey iq=" + iq);
        }

        if (!(iq instanceof BinaryErrorPacketIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof RosterPendingRequest)) {
            return;
        }

        final RosterPendingRequest request = (RosterPendingRequest) pendingRequest;
        final BinaryErrorPacketIQ response = (BinaryErrorPacketIQ) iq;
        request.complete.onGet(response.getErrorCode(), null);
    }

    private void onDeleteRoster(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDeleteRoster iq=" + iq);
        }

        if (!(iq instanceof BinaryErrorPacketIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof RosterPendingRequest)) {
            return;
        }

        final RosterPendingRequest request = (RosterPendingRequest) pendingRequest;
        final BinaryErrorPacketIQ response = (BinaryErrorPacketIQ) iq;
        request.complete.onGet(response.getErrorCode(), null);
    }

    @Override
    protected void onErrorPacket(@NonNull BinaryErrorPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onErrorPacket: iq=" + iq);
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest request;
        synchronized (mPendingRequests) {
            request = mPendingRequests.remove(requestId);
        }
        if (request == null) {
            return;
        }

        if (request instanceof CreateRosterPendingRequest) {
            final CreateRosterPendingRequest createRequest = (CreateRosterPendingRequest) request;
            createRequest.complete.onGet(iq.getErrorCode(), null);
        } else if (request instanceof ListRosterPendingRequest) {
            final ListRosterPendingRequest listRequest = (ListRosterPendingRequest) request;
            listRequest.complete.onGet(iq.getErrorCode(), null);
        } else if (request instanceof RosterPendingRequest) {
            final RosterPendingRequest rosterRequest = (RosterPendingRequest) request;
            rosterRequest.complete.onGet(iq.getErrorCode(), null);
        }
    }
}
