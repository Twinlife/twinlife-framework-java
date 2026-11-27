/*
 *  Copyright (c) 2014-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.util.Result;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface RepositoryService extends BaseService<RepositoryService.ServiceObserver> {

    String VERSION = "3.3.1";
    String XML_SERIALIZER = "XML";

    class RepositoryServiceConfiguration extends BaseServiceConfiguration {

        public RepositoryServiceConfiguration() {

            super(BaseServiceId.REPOSITORY_SERVICE_ID, VERSION, false);
        }
    }

    enum AccessRights {
        PRIVATE, PUBLIC, EXCLUSIVE
    }

    /**
     * Statistics collected for a contact or group.
     */
    enum StatType {
        NB_MESSAGE_SENT,
        NB_FILE_SENT,
        NB_IMAGE_SENT,
        NB_VIDEO_SENT,
        NB_AUDIO_SENT,
        NB_GEOLOCATION_SENT,
        NB_TWINCODE_SENT,
        NB_POLL_SENT,
        NB_CONTACT_SHARE_SENT,
        NB_MESSAGE_RECEIVED,
        NB_FILE_RECEIVED,
        NB_IMAGE_RECEIVED,
        NB_VIDEO_RECEIVED,
        NB_AUDIO_RECEIVED,
        NB_GEOLOCATION_RECEIVED,
        NB_TWINCODE_RECEIVED,
        NB_POLL_RECEIVED,
        NB_CONTACT_SHARE_RECEIVED,
        NB_AUDIO_CALL_SENT,
        NB_VIDEO_CALL_SENT,
        NB_AUDIO_CALL_RECEIVED,
        NB_VIDEO_CALL_RECEIVED,
        NB_AUDIO_CALL_MISSED,
        NB_VIDEO_CALL_MISSED,
        AUDIO_CALL_SENT_DURATION,
        AUDIO_CALL_RECEIVED_DURATION,
        VIDEO_CALL_SENT_DURATION,
        VIDEO_CALL_RECEIVED_DURATION;

        private static final Set<StatType> INCOMING_EVENTS =
                Set.of(NB_GEOLOCATION_RECEIVED, NB_TWINCODE_RECEIVED, NB_MESSAGE_RECEIVED, NB_FILE_RECEIVED,
                        NB_IMAGE_RECEIVED, NB_VIDEO_RECEIVED, NB_AUDIO_RECEIVED, NB_AUDIO_CALL_RECEIVED,
                        NB_AUDIO_CALL_MISSED, NB_VIDEO_CALL_RECEIVED, NB_VIDEO_CALL_MISSED);

        public boolean isIncoming() {
            return INCOMING_EVENTS.contains(this);
        }
    }

    /**
     * Weight information to compute the contact/group usage score.
     */
    class Weight {
        public final double points;
        public final double scale;

        public Weight(double points, double scale) {
            this.points = points;
            this.scale = scale;
        }
    }

    /**
     * Statistics collected for a given contact/group.
     */
    class ObjectStatReport {
        @NonNull
        public final DatabaseIdentifier objectId;
        @NonNull
        public final long[] counters;

        public ObjectStatReport(@NonNull DatabaseIdentifier objectId, @NonNull long[] counters) {
            this.counters = counters;
            this.objectId = objectId;
        }
    }
    class StatReport {
        @NonNull
        public final List<ObjectStatReport> stats;
        public final long objectCount;
        public final long certifiedCount;
        public final long invitationCodeCount;

        public StatReport(@NonNull List<ObjectStatReport> stats, long objectCount, long certifiedCount, long invitationCodeCount) {
            this.stats = stats;
            this.objectCount = objectCount;
            this.certifiedCount = certifiedCount;
            this.invitationCodeCount = invitationCodeCount;
        }
    }

    interface ServiceObserver extends BaseService.ServiceObserver {

        default void onUpdateObject(@NonNull RepositoryObject object) {}

        default void onDeleteObject(@NonNull UUID objectId) {}

        /**
         * Called by the repository service when it detects that an object is now invalid (isValid() returns false).
         *
         * Note: in most cases, an object becomes invalid when the inbound twincode (private identity) was not found.
         * This could occur when the deletion of Profile/Contact/Group object is stopped in the middle.
         *
         * @param object object that should be deleted.
         */
        default void onInvalidObject(@NonNull RepositoryObject object) {}
    }

    class FindResult {
        @NonNull
        public final ErrorCode errorCode;
        @Nullable
        public final RepositoryObject object;

        @NonNull
        public static FindResult error(@NonNull ErrorCode errorCode) {
            return new FindResult(errorCode, null);
        }

        @NonNull
        public static FindResult ok(@NonNull RepositoryObject object) {
            return new FindResult(ErrorCode.SUCCESS, object);
        }

        private FindResult(@NonNull ErrorCode errorCode, @Nullable RepositoryObject object) {
            this.errorCode = errorCode;
            this.object = object;
        }
    }

    interface Initializer {
        void initialize(@NonNull RepositoryObject object);
    }

    void createObject(@NonNull RepositoryObjectFactory<?> factory, AccessRights accessRights,
                      @NonNull Initializer initializer, @NonNull Consumer<RepositoryObject> complete);

    void getObject(@NonNull UUID objectId, @NonNull RepositoryObjectFactory<?> factory,
                   @NonNull Consumer<RepositoryObject> complete);

    void listObjects(@NonNull RepositoryObjectFactory<?> factory,
                     @Nullable Filter<RepositoryObject> filter,
                     @NonNull Consumer<List<RepositoryObject>> complete);

    @NonNull
    FindResult findObject(boolean withTwincodeInbound, @NonNull UUID key,
                          @NonNull RepositoryObjectFactory<?>[] factories);
    @Nullable
    RepositoryObject findObject(@NonNull UUID key);

    /**
     * Given the authenticate signature, find the subject that matches and verifies that signature.
     * If the signature is invalid, an error code is returned.  If the signature is valid but no public
     * key is found, an ITEM_NOT_FOUND error is returned.
     *
     * @param signature the signature to verify.
     * @param factories the list of factories for the creation of objects.
     * @return result of the search.
     */
    @NonNull
    FindResult findWithSignature(@NonNull String signature, @NonNull RepositoryObjectFactory<?>[] factories);

    void updateObject(@NonNull RepositoryObject object, @NonNull Consumer<RepositoryObject> complete);

    @NonNull
    ErrorCode saveAttributes(@NonNull RepositoryObject object);

    /**
     * Create a content represented by a list of attributes or an array of bytes for a given repository object.
     * The repository object may have several contents identified by a type.  The optional expiration
     * date allows to delete these contents when the deadline is passed.  When the repository object is
     * deleted, the associated contents are also deleted.
     * @param object the repository object.
     * @param type the content type (free integer whose meaning is specific to the repository object).
     * @param attributes the list of attributes to save in the content.
     * @param descriptorId the optional descriptor id.
     * @param expirationDate when > 0, the expiration date.
     * @return the content object or an error code.
     */
    @NonNull
    Result<RepositoryContent> createContent(@NonNull RepositoryObject object, int type, @NonNull List<AttributeNameValue> attributes,
                                            @Nullable ConversationService.DescriptorId descriptorId, long expirationDate);
    @NonNull
    Result<RepositoryContent> createContent(@NonNull RepositoryObject object, int type, @NonNull byte[] contentBytes,
                                            @Nullable ConversationService.DescriptorId descriptorId, long expirationDate);

    /**
     * Update the repository content with a new list of attributes or a new raw content.
     * @param content the content to update.
     * @param attributes the new list of attributes.
     * @return SUCCESS if the operation succeeded or an error code.
     */
    @NonNull
    ErrorCode updateContent(@NonNull RepositoryContent content, @NonNull List<AttributeNameValue> attributes);
    @NonNull
    ErrorCode updateContent(@NonNull RepositoryContent content, @NonNull byte[] contentBytes);

    /**
     * Delete the repository content.
     * @param content the content to delete.
     * @return SUCCESS if the operation succeeded or an error code.
     */
    @NonNull
    ErrorCode deleteContent(@NonNull RepositoryContent content);

    /**
     * Get the content from its database identifier.
     * @param subject the repository subject for which to retrieve the content.
     * @param contentId the content identifier.
     * @return the content or an error code.
     */
    @NonNull
    Result<RepositoryContent> getContent(@NonNull RepositoryObject subject, long contentId);

    /**
     * Get the list of contents for a repository subject and before the given
     * creation date.
     * @param subject the repository subject for which to retrieve the content.
     * @param beforeTimestamp when > 0, filter to return contents created before the given timestamp.
     * @param maxCount the max number of contents to return.
     * @return the list of contents.
     */
    @NonNull
    List<RepositoryContent> listContents(@NonNull RepositoryObject subject, long beforeTimestamp, int maxCount);

    /**
     * Set the owner for every object of the factory.
     *
     * @param factory the factory that identifies objects.
     * @param newOwner the new owner.
     */
    void setOwner(@NonNull RepositoryObjectFactory<?> factory, @NonNull RepositoryObject newOwner);

    void deleteObject(@NonNull RepositoryObject object, @NonNull Consumer<UUID> complete);

    boolean hasObjects(@NonNull UUID schemaId);

    void incrementStat(@NonNull RepositoryObject object, StatType kind);

    void updateStat(@NonNull RepositoryObject object, StatType kind, long value);

    void updateStats(@NonNull RepositoryObjectFactory<?> factory, boolean updateScore,
                     @NonNull Consumer<List<RepositoryObject>> consumer);

    @Nullable
    StatReport reportStats(@NonNull UUID schemaId);

    void checkpointStats();

    void setWeightTable(@NonNull UUID schemaId, @NonNull Weight[] weights);
}
