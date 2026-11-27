/*
 *  Copyright (c) 2014-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import android.util.Log;
import android.util.Pair;

import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.Connection;
import org.twinlife.twinlife.BaseServiceImpl;
import org.twinlife.twinlife.Consumer;
import org.twinlife.twinlife.ConversationService;
import org.twinlife.twinlife.DatabaseIdentifier;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.Filter;
import org.twinlife.twinlife.RepositoryContent;
import org.twinlife.twinlife.RepositoryObject;
import org.twinlife.twinlife.RepositoryObjectFactory;
import org.twinlife.twinlife.RepositoryService;
import org.twinlife.twinlife.TrustMethod;
import org.twinlife.twinlife.TwinlifeContext;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.crypto.CryptoServiceImpl;
import org.twinlife.twinlife.twincode.outbound.TwincodeOutboundImpl;
import org.twinlife.twinlife.util.Result;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Implementation of the RepositoryService which creates and manages RepositoryObject only stored locally
 * in the database.
 */
public class RepositoryServiceImpl extends BaseServiceImpl<RepositoryService.ServiceObserver> implements RepositoryService, RepositoryServiceProvider.Observer {
    private static final String LOG_TAG = "LocalRepositoryServ...";
    private static final boolean DEBUG = false;

    protected final RepositoryServiceProvider mServiceProvider;
    @NonNull
    private final RepositoryObjectFactory<?>[] mObjectFactories;
    private final HashMap<UUID, Weight[]> mWeights = new HashMap<>();
    private final Map<DatabaseIdentifier, ObjectStatImpl> mObjectStats = new HashMap<>();
    @Nullable
    private List<StatQueued> mStatQueue;

    private static final class StatQueued {
        final RepositoryObject object;
        final StatType kind;
        final long value;

        StatQueued(RepositoryObject object, StatType kind) {
            this.object = object;
            this.kind = kind;
            this.value = -1;
        }

        StatQueued(RepositoryObject object, StatType kind, long value) {
            this.object = object;
            this.kind = kind;
            this.value = value;
        }
    }

    public RepositoryServiceImpl(@NonNull TwinlifeImpl twinlifeImpl, @NonNull Connection connection,
                                 @NonNull RepositoryObjectFactory<?>[] factories) {

        super(twinlifeImpl, connection);

        setServiceConfiguration(new RepositoryServiceConfiguration());
        mObjectFactories = factories;
        mServiceProvider = new RepositoryServiceProvider(this, twinlifeImpl.getDatabaseService(), factories);
    }

    /**
     * Get the repository object factories, to create another repository service provider
     * on a snapshot of the database.
     *
     * @return the repository object factories given to the service.
     */
    @NonNull
    public RepositoryObjectFactory<?>[] getObjectFactories() {

        return mObjectFactories;
    }

    //
    // Override BaseServiceImpl methods
    //

    @Override
    public void configure(@NonNull BaseServiceConfiguration baseServiceConfiguration) {
        if (DEBUG) {
            Log.d(LOG_TAG, "configure: baseServiceConfiguration=" + baseServiceConfiguration);
        }

        if (!(baseServiceConfiguration instanceof RepositoryServiceConfiguration)) {
            setConfigured(false);

            return;
        }
        RepositoryServiceConfiguration repositoryServiceConfiguration = new RepositoryServiceConfiguration();

        setServiceConfiguration(repositoryServiceConfiguration);
        setServiceOn(baseServiceConfiguration.serviceOn);
        setConfigured(true);
    }

    //
    // Implement RepositoryService interface
    //
    @Override
    public void getObject(@NonNull UUID objectId, @NonNull RepositoryObjectFactory<?> factory,
                          @NonNull Consumer<RepositoryObject> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getObject: objectId=" + objectId + " factory=" + factory);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final UUID schemaId = factory.getSchemaId();
        final RepositoryObjectFactoryImpl<RepositoryObject> dbFactory = mServiceProvider.getFactory(schemaId);
        if (dbFactory == null) {
            complete.onGet(ErrorCode.BAD_REQUEST, null);
            return;
        }

        final RepositoryObject object = mServiceProvider.loadObject(0, objectId, dbFactory);
        if (object != null) {
            complete.onGet(ErrorCode.SUCCESS, object);
            return;
        }

        if (factory.isLocal()) {
            complete.onGet(ErrorCode.ITEM_NOT_FOUND, null);
            return;
        }
        complete.onGet(ErrorCode.FEATURE_NOT_IMPLEMENTED, null);
    }

    @Override
    public void listObjects(@NonNull RepositoryObjectFactory<?> factory,
                            @Nullable Filter<RepositoryObject> filter,
                            @NonNull Consumer<List<RepositoryObject>> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "listObjects: factory=" + factory + " filter=" + filter);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final UUID schemaId = factory.getSchemaId();
        final RepositoryObjectFactoryImpl<RepositoryObject> dbFactory = mServiceProvider.getFactory(schemaId);
        if (dbFactory == null) {
            complete.onGet(ErrorCode.BAD_REQUEST, null);
            return;
        }

        List<RepositoryObject> objects = mServiceProvider.listObjects(dbFactory, filter);
        complete.onGet(ErrorCode.SUCCESS, objects);
    }

    @Override
    @NonNull
    public RepositoryService.FindResult findObject(boolean withTwincodeInbound, @NonNull UUID key,
                                                   @NonNull RepositoryObjectFactory<?>[] factories) {
        if (DEBUG) {
            Log.d(LOG_TAG, "findObject: withTwincodeInbound=" + withTwincodeInbound + " key=" + key);
        }

        if (!isServiceOn()) {
            return FindResult.error(ErrorCode.SERVICE_UNAVAILABLE);
        }

        final RepositoryObjectFactoryImpl<?>[] dbFactories = new RepositoryObjectFactoryImpl[factories.length];
        for (int i = 0; i < factories.length; i++) {
            dbFactories[i] = mServiceProvider.getFactory(factories[i].getSchemaId());
            if (dbFactories[i] == null) {
                return FindResult.error(ErrorCode.BAD_REQUEST);
            }
        }

        final RepositoryObject object = mServiceProvider.findObject(withTwincodeInbound, key, dbFactories);
        if (object == null) {
            return FindResult.error(ErrorCode.ITEM_NOT_FOUND);
        } else {
            return FindResult.ok(object);
        }
    }

    @Override
    @NonNull
    public RepositoryService.FindResult findWithSignature(@NonNull String signature, @NonNull RepositoryObjectFactory<?>[] factories) {
        if (DEBUG) {
            Log.d(LOG_TAG, "findWithSignature: signature=" + signature);
        }

        if (!isServiceOn()) {
            return FindResult.error(ErrorCode.SERVICE_UNAVAILABLE);
        }

        final RepositoryObjectFactoryImpl<?>[] dbFactories = new RepositoryObjectFactoryImpl[factories.length];
        for (int i = 0; i < factories.length; i++) {
            dbFactories[i] = mServiceProvider.getFactory(factories[i].getSchemaId());
            if (dbFactories[i] == null) {
                return FindResult.error(ErrorCode.BAD_REQUEST);
            }
        }

        final CryptoServiceImpl cryptoService = mTwinlifeImpl.getCryptoService();
        final Pair<ErrorCode, UUID> verifyResult = cryptoService.verifyAuthenticate(signature);
        if (verifyResult.first != ErrorCode.SUCCESS) {
            return FindResult.error(verifyResult.first);
        }

        final RepositoryObject object = mServiceProvider.findObject(false, verifyResult.second, dbFactories);
        if (object == null) {
            return FindResult.error(ErrorCode.ITEM_NOT_FOUND);
        } else {
            return FindResult.ok(object);
        }
    }

    @Nullable
    public RepositoryObject findObject(@NonNull UUID key) {
        if (DEBUG) {
            Log.d(LOG_TAG, "findObject key=" + key);
        }

        if (!isServiceOn()) {
            return null;
        }

        return mServiceProvider.findObject(true, key, mServiceProvider.getFactories());
    }

    @Nullable
    public RepositoryObject findObjectById(@NonNull UUID id) {
        if (DEBUG) {
            Log.d(LOG_TAG, "findObjectById: id=" + id);
        }

        if (!isServiceOn()) {
            return null;
        }

        return mServiceProvider.findObject(false, id, mServiceProvider.getFactories());
    }

    @Override
    public void updateObject(@NonNull RepositoryObject object,
                             @NonNull Consumer<RepositoryObject> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateObject: object=" + object);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        // When the object is local only, update its instance now.
        final DatabaseIdentifier id = object.getDatabaseId();
        if (id.isLocal()) {

            onUpdateObject(object, System.currentTimeMillis(), complete);
            return;
        }

        complete.onGet(ErrorCode.FEATURE_NOT_IMPLEMENTED, null);
    }

    @Override
    @NonNull
    public ErrorCode saveAttributes(@NonNull RepositoryObject object) {
        if (DEBUG) {
            Log.d(LOG_TAG, "saveAttributes: object=" + object);
        }

        if (!isServiceOn()) {
            return ErrorCode.SERVICE_UNAVAILABLE;
        }

        final ErrorCode result = mServiceProvider.saveAttributes(object);
        if (result == ErrorCode.SUCCESS) {
            for (RepositoryService.ServiceObserver serviceObserver : getServiceObservers()) {
                mTwinlifeExecutor.execute(() -> serviceObserver.onUpdateObject(object));
            }
        }
        return result;
    }

    @Override
    public boolean hasObjects(@NonNull UUID schemaId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "hasObjects schemaId=" + schemaId);
        }

        if (!isServiceOn()) {

            return false;
        }

        return mServiceProvider.hasObjects(schemaId);
    }

    @Override
    public void createObject(@NonNull RepositoryObjectFactory<?> factory, AccessRights accessRights,
                             @NonNull Initializer initializer, @NonNull Consumer<RepositoryObject> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createObject: accessRights=" + accessRights + " factory=" + factory);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final UUID schemaId = factory.getSchemaId();
        final RepositoryObjectFactoryImpl<?> dbFactory = mServiceProvider.getFactory(schemaId);
        if (dbFactory == null) {
            complete.onGet(ErrorCode.BAD_REQUEST, null);
            return;
        }

        if (factory.isLocal()) {
            final Pair<ErrorCode, RepositoryObject> result = mServiceProvider.createObject(UUID.randomUUID(), dbFactory, initializer);
            complete.onGet(result.first, result.second);
            return;
        }
        complete.onGet(ErrorCode.FEATURE_NOT_IMPLEMENTED, null);
    }

    @NonNull
    public List<RepositoryObject> getLocalObjects(@NonNull List<UUID> supportedSchemaIds) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getLocalObjects: supportedSchemaIds=" + supportedSchemaIds);
        }


        if (!isServiceOn()) {
            return Collections.emptyList();
        }

        return mServiceProvider.loadRepositoryObjects(supportedSchemaIds);
    }

    @Nullable
    public RepositoryObject restoreObject(@NonNull UUID schemaId, long databaseId, @NonNull UUID objectId, long creationDate,
                                          @NonNull List<AttributeNameValue> attributes) {
        if (DEBUG) {
            Log.d(LOG_TAG, "restoreObject: schemaId=" + schemaId + " databaseId=" + databaseId + " objectId=" + objectId + " creationDate=" + creationDate + " attributes=" + attributes);
        }

        RepositoryObjectFactoryImpl<?> factory = mServiceProvider.getFactory(schemaId);

        if (factory == null) {
            Log.w(LOG_TAG, "No factory found for schemaId: " + schemaId);
            return null;
        }

        return mServiceProvider.importObject(databaseId, objectId, creationDate, factory, attributes, null);
    }

    public void syncObjectAfterRestore(@NonNull TwinlifeContext twinlifeContext, @NonNull RepositoryObject object, @NonNull Consumer<RepositoryObject> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "syncObjectAfterRestore: object=" + object);
        }

        RepositoryObjectFactoryImpl<?> factory = mServiceProvider.getFactory(object.getDatabaseId().getSchemaId());

        if (factory == null) {
            Log.w(LOG_TAG, "No factory found for schemaId: " + object.getDatabaseId().getSchemaId());
            consumer.onGet(ErrorCode.BAD_REQUEST, object);
            return;
        }

        factory.syncObject(twinlifeContext, object, consumer);
    }

    public void deleteObjectAfterRestore(@NonNull TwinlifeContext twinlifeContext, @NonNull RepositoryObject object, @NonNull Consumer<RepositoryObject> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteObjectAfterRestore: object=" + object + " consumer=" + consumer);
        }

        RepositoryObjectFactoryImpl<?> factory = mServiceProvider.getFactory(object.getDatabaseId().getSchemaId());

        if (factory == null) {
            Log.w(LOG_TAG, "No factory found for schemaId: " + object.getDatabaseId().getSchemaId());
            consumer.onGet(ErrorCode.BAD_REQUEST, object);
            return;
        }

        factory.deleteObject(twinlifeContext, object, consumer);
    }

    /**
     * Restore in place an object that already exists in the database: its name, description and
     * attributes are replaced by the backup content and the backup modification date is used.
     *
     * @param schemaId the object schema.
     * @param databaseId the local database identifier.
     * @param objectId the object uuid.
     * @param creationDate the creation date from the backup (informational, the local one is kept).
     * @param modificationDate the modification date from the backup.
     * @param attributes the attributes from the backup.
     * @return the updated object or null if it was not found.
     */
    @Nullable
    public RepositoryObject restoreExistingObject(@NonNull UUID schemaId, long databaseId, @NonNull UUID objectId, long creationDate,
                                                  long modificationDate, @NonNull List<AttributeNameValue> attributes) {
        if (DEBUG) {
            Log.d(LOG_TAG, "restoreExistingObject: schemaId=" + schemaId + " databaseId=" + databaseId + " objectId=" + objectId + " creationDate=" + creationDate + " modificationDate=" + modificationDate + " attributes=" + attributes);
        }

        RepositoryObjectFactoryImpl<RepositoryObject> factory = mServiceProvider.getFactory(schemaId);
        if (factory == null) {
            Log.w(LOG_TAG, "No factory found for schemaId: " + schemaId);
            return null;
        }

        RepositoryObject repositoryObject = mServiceProvider.loadObject(databaseId, objectId, factory);

        if (repositoryObject == null) {
            Log.w(LOG_TAG, "Object not found for ID: " + databaseId);
            return null;
        }

        String name = AttributeNameValue.getStringAttribute(attributes, "name");
        String description = AttributeNameValue.getStringAttribute(attributes, "description");

        factory.loadObject(repositoryObject, name, description, attributes, modificationDate);

        final ErrorCode errorCode = mServiceProvider.updateObject(repositoryObject, modificationDate);
        if (errorCode != ErrorCode.SUCCESS) {
            Log.w(LOG_TAG, "Cannot save restored object " + objectId + ": " + errorCode);
            return null;
        }

        return repositoryObject;
    }

    @Override
    public void deleteObject(@NonNull RepositoryObject object, @NonNull Consumer<UUID> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteObject: object=" + object);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        final DatabaseIdentifier id = object.getDatabaseId();

        // When the object is local only, delete its instance now.
        if (id.isLocal()) {

            onDeleteObject(object, complete);
            return;
        }
        complete.onGet(ErrorCode.FEATURE_NOT_IMPLEMENTED, null);
    }

    @Override
    public void setOwner(@NonNull RepositoryObjectFactory<?> factory, @NonNull RepositoryObject newOwner) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setOwner: factory=" + factory);
        }

        if (!isServiceOn()) {

            return;
        }

        mServiceProvider.setOwner(factory, newOwner);
    }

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
    @Override
    @NonNull
    public Result<RepositoryContent> createContent(@NonNull RepositoryObject object, int type, @NonNull List<AttributeNameValue> attributes,
                                                  @Nullable ConversationService.DescriptorId descriptorId, long expirationDate) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createContent: object=" + object + " type=" + type + " attributes=" + attributes + " descriptorId=" + descriptorId + " expirationDate=" + expirationDate);
        }

        if (!isServiceOn()) {
            return new Result<>(ErrorCode.SERVICE_UNAVAILABLE);
        }

        return mServiceProvider.createContent(object, type, attributes, descriptorId, expirationDate);
    }

    @Override
    @NonNull
    public Result<RepositoryContent> createContent(@NonNull RepositoryObject object, int type, @NonNull byte[] contentBytes,
                                                  @Nullable ConversationService.DescriptorId descriptorId, long expirationDate) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createContent: object=" + object + " type=" + type + " contentBytes=" + contentBytes.length + " descriptorId=" + descriptorId + " expirationDate=" + expirationDate);
        }

        if (!isServiceOn()) {
            return new Result<>(ErrorCode.SERVICE_UNAVAILABLE);
        }

        return mServiceProvider.createContent(object, type, contentBytes, descriptorId, expirationDate);
    }

    /**
     * Update the repository content with a new list of attributes or a new raw content.
     * @param content the content to update.
     * @param attributes the new list of attributes.
     * @return SUCCESS if the operation succeeded or an error code.
     */
    @Override
    @NonNull
    public ErrorCode updateContent(@NonNull RepositoryContent content, @NonNull List<AttributeNameValue> attributes) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateContent: content=" + content + " attributes=" + attributes);
        }

        if (!isServiceOn()) {
            return ErrorCode.SERVICE_UNAVAILABLE;
        }
        if (!(content instanceof RepositoryContentImpl)) {
            return ErrorCode.BAD_REQUEST;
        }

        return mServiceProvider.updateContent((RepositoryContentImpl) content, attributes);
    }

    @Override
    @NonNull
    public ErrorCode updateContent(@NonNull RepositoryContent content, @NonNull byte[] contentBytes) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateContent: content=" + content + " contentBytes=" + contentBytes.length);
        }

        if (!isServiceOn()) {
            return ErrorCode.SERVICE_UNAVAILABLE;
        }
        if (!(content instanceof RepositoryContentImpl)) {
            return ErrorCode.BAD_REQUEST;
        }

        return mServiceProvider.updateContent((RepositoryContentImpl) content, contentBytes);
    }

    /**
     * Delete the repository content.
     * @param content the content to delete.
     * @return SUCCESS if the operation succeeded or an error code.
     */
    @Override
    @NonNull
    public ErrorCode deleteContent(@NonNull RepositoryContent content) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteContent: content=" + content);
        }

        if (!isServiceOn()) {
            return ErrorCode.SERVICE_UNAVAILABLE;
        }

        return mServiceProvider.deleteContent(content);
    }

    /**
     * Get the content from its database identifier.
     * @param contentId the content identifier.
     * @return the content or an error code.
     */
    @Override
    @NonNull
    public Result<RepositoryContent> getContent(@NonNull RepositoryObject subject, long contentId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getContent: subject=" + subject + " contentId=" + contentId);
        }

        if (!isServiceOn()) {
            return new Result<>(ErrorCode.SERVICE_UNAVAILABLE);
        }

        return mServiceProvider.getContent(subject, contentId);
    }

    /**
     * Get the list of contents for a repository subject and before the given
     * creation date.
     * @param subject the repository subject for which to retrieve the content.
     * @param beforeTimestamp when > 0, filter to return contents created before the given timestamp.
     * @param maxCount the max number of contents to return.
     * @return the list of contents.
     */
    @Override
    @NonNull
    public List<RepositoryContent> listContents(@NonNull RepositoryObject subject, long beforeTimestamp, int maxCount) {
        if (DEBUG) {
            Log.d(LOG_TAG, "listContents: subject=" + subject + " beforeTimestamp=" + beforeTimestamp + " maxCount=" + maxCount);
        }

        if (!isServiceOn()) {
            return new ArrayList<>();
        }

        return mServiceProvider.listContents(subject, beforeTimestamp, maxCount);
    }

    @Override
    public void incrementStat(@NonNull RepositoryObject object, StatType kind) {
        if (DEBUG) {
            Log.d(LOG_TAG, "incrementStat: object=" + object + " kind=" + kind);
        }

        if (!isServiceOn()) {

            return;
        }

        ObjectStatImpl stats;
        synchronized (this) {
            // Stats are frozen, remember the new item in the queue.
            if (mStatQueue != null) {
                mStatQueue.add(new StatQueued(object, kind));
                return;
            }
            stats = mObjectStats.get(object.getDatabaseId());
        }

        if (stats == null) {
            stats = mServiceProvider.loadStat(object);
            if (stats != null) {
                synchronized (this) {
                    ObjectStatImpl lObjectImpl = mObjectStats.put(object.getDatabaseId(), stats);
                    if (lObjectImpl != null) {
                        stats = lObjectImpl;
                    }
                }
            }
        }

        if (stats != null) {
            synchronized (this) {
                stats.increment(kind, mWeights.get(stats.getObjectSchemaId()));
            }
            mServiceProvider.updateObjectStats(stats);
        }
    }

    @Override
    public void updateStat(@NonNull RepositoryObject object, @NonNull StatType kind, long value) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateStat: objectId=" + object + " kind=" + kind + " value=" + value);
        }

        if (!isServiceOn()) {

            return;
        }

        ObjectStatImpl stats;
        synchronized (this) {
            // Stats are frozen, remember the new item in the queue.
            if (mStatQueue != null) {
                mStatQueue.add(new StatQueued(object, kind, value));
                return;
            }
            stats = mObjectStats.get(object.getDatabaseId());
        }

        if (stats == null) {
            stats = mServiceProvider.loadStat(object);
            if (stats != null) {
                synchronized (this) {
                    ObjectStatImpl lObjectImpl = mObjectStats.put(object.getDatabaseId(), stats);
                    if (lObjectImpl != null) {
                        stats = lObjectImpl;
                    }
                }
            }
        }

        if (stats != null) {
            synchronized (this) {
                stats.update(kind, mWeights.get(stats.getObjectSchemaId()), value);
            }
            mServiceProvider.updateObjectStats(stats);
        }
    }

    @Override
    public void updateStats(@NonNull RepositoryObjectFactory<?> factory, boolean updateScore,
                            @NonNull Consumer<List<RepositoryObject>> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateStats factory=" + factory + " updateScore=" + updateScore);
        }

        if (!isServiceOn()) {
            complete.onGet(ErrorCode.SERVICE_UNAVAILABLE, null);
            return;
        }

        // Step 1: freeze the stats and collect the objects of the given schema with their corresponding computed scale factor.
        synchronized (this) {
            // Freeze the stats and queue them.
            if (mStatQueue == null) {
                mStatQueue = new ArrayList<>();
            }
        }

        // Step 2: update the scores (not implemented: the score computation below is kept for reference,
        // the object stats must be loaded with mServiceProvider.loadStats(factory.getSchemaId()) when it is enabled).
        List<RepositoryObject> result = new ArrayList<>();
        /* Map<ObjectImpl, Double> objectScales = new HashMap<>();
        Set<ObjectImpl> objects = objectScales.keySet();
        for (Map.Entry<ObjectImpl, Double> objectScale : objectScales.entrySet()) {
            ObjectImpl object1 = objectScale.getKey();

            if (updateScore && mWeights.get(schemaId) != null) {
                // Step 2: compute the scale to apply to this object (product of all scales excluding the current object).
                double newScale = objectScale.getValue();
                for (ObjectImpl object2 : objects) {
                    if (object1 != object2) {
                        Double scale2 = objectScales.get(object2);
                        if (scale2 != null) {
                            newScale = newScale * scale2;
                        }
                    }
                }

                // Step 3: update the score with the scale for the object and save the results.
                ObjectStatImpl stat = object1.getStats();
                if (stat.updateScore(newScale)) {
                    mServiceProvider.updateObjectStats(object1.getId(), stat);
                }
            }

            // result.add(new ObjectImpl.ToObject(object1));
        }*/

        // Now take into account stats we have queued.
        flushQueuedStats();

        complete.onGet(ErrorCode.SUCCESS, result);
    }

    @Override
    @Nullable
    public StatReport reportStats(@NonNull UUID schemaId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "reportStats schemaId=" + schemaId);
        }

        if (!isServiceOn()) {

            return null;
        }

        // Step 1: get the object stats from the database.
        final Map<DatabaseIdentifier, Pair<ObjectStatImpl, Integer>> stats = mServiceProvider.loadStats(schemaId);

        // Step 2: freeze the stats and collect the objects that have stats since the last report.
        final List<ObjectStatReport> reports = new ArrayList<>();

        long certifiedCount = 0;
        long invitationCodeCount = 0;
        synchronized (this) {
            // Freeze the stats and queue them until checkpointStats() is called.
            if (mStatQueue == null) {
                mStatQueue = new ArrayList<>();
            }
            for (Map.Entry<DatabaseIdentifier, Pair<ObjectStatImpl, Integer>> item : stats.entrySet()) {
                final DatabaseIdentifier objectId = item.getKey();
                final ObjectStatImpl cachedStat = mObjectStats.get(objectId);
                final ObjectStatImpl stat = cachedStat == null ? item.getValue().first : cachedStat;
                final int peerTwincodeFlags = item.getValue().second;
                if (stat.needReport()) {
                    reports.add(new ObjectStatReport(objectId, stat.getDiff()));

                    // The stat is reported but it was not part of the cache,
                    // add it so that the checkpointStats() will clear the counters correctly.
                    if (cachedStat == null) {
                        mObjectStats.put(objectId, stat);
                    }
                }
                if ((peerTwincodeFlags & TwincodeOutboundImpl.FLAG_CERTIFIED) != 0) {
                    certifiedCount++;
                } else if (TwincodeOutboundImpl.toTrustMethod(peerTwincodeFlags) == TrustMethod.INVITATION_CODE) {
                    invitationCodeCount++;
                }
            }
        }

        return new StatReport(reports, stats.size() - certifiedCount - invitationCodeCount, certifiedCount, invitationCodeCount);
    }

    @Override
    public void checkpointStats() {
        if (DEBUG) {
            Log.d(LOG_TAG, "checkpointStats");
        }

        if (!isServiceOn()) {

            return;
        }

        // Step 1: make a new reference for every object and collect the objects that have new references.
        final List<ObjectStatImpl> updateStats = new ArrayList<>();
        synchronized (this) {
            for (Map.Entry<DatabaseIdentifier, ObjectStatImpl> item : mObjectStats.entrySet()) {
                final ObjectStatImpl stat = item.getValue();
                if (stat.checkpoint()) {
                    updateStats.add(stat);
                }
            }
        }

        // Step 2: update the objects that have new stat references.
        mServiceProvider.updateStats(updateStats);

        // Now take into account stats we have queued.
        flushQueuedStats();
    }

    @Override
    public void setWeightTable(@NonNull UUID schemaId, @NonNull Weight[] weights) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setWeightTable: schemaId=" + schemaId);
        }

        if (BuildConfig.ENABLE_CHECKS && StatType.values().length != weights.length) {
            throw new IllegalArgumentException("Invalid arguments to setWeightTable");
        }
        synchronized (this) {
            mWeights.put(schemaId, weights);
        }
    }

    //
    // Implement RepositoryServiceProvider.Observer interface
    //

    @Override
    public void notifyInvalid(@NonNull RepositoryObject object) {
        if (DEBUG) {
            Log.d(LOG_TAG, "notifyInvalid: object=" + object);
        }

        for (RepositoryService.ServiceObserver serviceObserver : getServiceObservers()) {
            mTwinlifeExecutor.execute(() -> serviceObserver.onInvalidObject(object));
        }
    }

    //
    // Private Methods
    //

    private void flushQueuedStats() {
        if (DEBUG) {
            Log.d(LOG_TAG, "flushQueuedStats");
        }

        List<StatQueued> queue;
        synchronized (this) {
            queue = mStatQueue;
            mStatQueue = null;
        }
        if (queue != null) {
            for (StatQueued item : queue) {
                if (item.value >= 0) {
                    updateStat(item.object, item.kind, item.value);
                } else {
                    incrementStat(item.object, item.kind);
                }
            }
        }
    }

    protected void onDeleteObject(@NonNull RepositoryObject object, @NonNull Consumer<UUID> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDeleteObject object=" + object);
        }

        final UUID id = object.getId();

        final ErrorCode errorCode = mServiceProvider.deleteObject(object);
        if (errorCode != ErrorCode.SUCCESS) {
            complete.onGet(errorCode, null);
            return;
        }

        complete.onGet(ErrorCode.SUCCESS, id);
        for (RepositoryService.ServiceObserver serviceObserver : getServiceObservers()) {
            mTwinlifeExecutor.execute(() -> serviceObserver.onDeleteObject(id));
        }
    }

    protected void onUpdateObject(@NonNull RepositoryObject object, long modificationDate,
                                @NonNull Consumer<RepositoryObject> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onUpdateObject object=" + object + " modificationDate=" + modificationDate);
        }

        final ErrorCode errorCode = mServiceProvider.updateObject(object, modificationDate);
        if (errorCode != ErrorCode.SUCCESS) {
            complete.onGet(errorCode, null);
            return;
        }

        complete.onGet(ErrorCode.SUCCESS, object);
        for (RepositoryService.ServiceObserver serviceObserver : getServiceObservers()) {
            mTwinlifeExecutor.execute(() -> serviceObserver.onUpdateObject(object));
        }
    }
}
