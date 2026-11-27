/*
 *  Copyright (c) 2023-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.database.QueryBuilder;
import org.twinlife.twinlife.database.Transaction;

import java.util.List;
import java.util.UUID;

/**
 * The database service that gives access to the database to other services.  There is only one instance
 * which is shared by every service (RepositoryService, TwincodeXXXService, ...).
 * - it maintains a cache of database objects to make sure we have single instance of RepositoryObject,
 *   TwincodeInbound and TwincodeOutbound,
 * - it provides helper operations to load twincodes from the database (used by several services),
 * - it provides raw query (SELECT only) methods,
 * - updating the database must be made by the Transaction class by calling `newTransaction()`,
 * - it provides the `Allocator` used by the Transaction class to allocate database identifiers.
 */
public interface DatabaseService {

    /**
     * The observer used by a database service provider to report to the object that owns it (in most cases
     * the service).  The provider must not access the service through another path.
     */
    interface Observer {
        ErrorCode onDatabaseException(@Nullable Exception exception);

        void exception(@NonNull AssertPoint assertPoint, @Nullable Throwable exception, @Nullable AssertPoint.Values values);

        void assertion(@NonNull AssertPoint assertPoint, @Nullable AssertPoint.Values values);
    }

    /**
     * Sync the database by running the WAL checkpoint and switch to DELETE journal mode.
     */
    void syncDatabase();

    @NonNull
    Transaction newTransaction();

    DatabaseCursor rawQuery(@NonNull String sql, String[] args) throws DatabaseException;

    DatabaseCursor execQuery(@NonNull QueryBuilder query) throws DatabaseException;

    @Nullable
    Long longQuery(@NonNull String sql, @Nullable Object[] args) throws DatabaseException;

    void loadIds(@NonNull String sql, @Nullable String[] args, @NonNull List<Long> ids) throws DatabaseException;

    String getDatabasePath();

    @Nullable
    TwincodeInbound loadTwincodeInbound(@NonNull UUID twincodeInboundId) throws DatabaseException;

    @Nullable
    TwincodeOutbound loadTwincodeOutbound(long twincodeOutboundId) throws DatabaseException;

    @Nullable
    TwincodeOutbound loadTwincodeOutbound(@NonNull DatabaseCursor cursor, int offset) throws DatabaseException;

    /**
     * Load the repository object with the given database id and using the given schema Id.
     * The schemaId is used to find the good repository object factory if the repository object
     * is not found in the cache and must be loaded.
     *
     * @param dbId the repository object id
     * @param schemaId the repository object schema
     * @return the repository object or null if it was not found.
     */
    @Nullable
    RepositoryObject loadRepositoryObject(long dbId, @NonNull UUID schemaId);

    /**
     * Get from the cache the object with the given database identifier.
     *
     * @param identifier the database identifier.
     * @return the cached object instance or null.
     */
    @Nullable
    DatabaseObject getCache(@NonNull DatabaseIdentifier identifier);

    /**
     * Put in the cache the database object instance.
     *
     * @param object the database object to add in the cache.
     */
    void putCache(@NonNull DatabaseObject object);

    /**
     * Remove from the cache the database object with the given database identifier.
     *
     * @param identifier the database identifier.
     */
    void evictCache(@NonNull DatabaseIdentifier identifier);

    void evictCacheWithSchemaId(@NonNull UUID schemaId);

    @Nullable
    ExportedImageId getPublicImageId(@NonNull ImageId imageId) throws DatabaseException;

    @NonNull
    String checkConsistency();
}
