/*
 *  Copyright (c) 2014-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.database;

import androidx.annotation.NonNull;
import android.util.Log;

import org.twinlife.twinlife.DatabaseException;
import org.twinlife.twinlife.DatabaseObject;
import org.twinlife.twinlife.DatabaseService;
import org.twinlife.twinlife.DatabaseTable;

/**
 * Database service provider helper class.
 */
public class DatabaseServiceProvider {
    private static final String LOG_TAG = "DatabaseServiceProvider";
    private static final boolean DEBUG = false;

    @NonNull
    protected final DatabaseServiceImpl mDatabase;
    @NonNull
    protected final String mCreateTable;
    @NonNull
    protected final DatabaseTable mTable;
    @NonNull
    protected final DatabaseService.Observer mObserver;

    protected DatabaseServiceProvider(@NonNull DatabaseService.Observer observer,
                                      @NonNull DatabaseService database,
                                      @NonNull String sqlCreate,
                                      @NonNull DatabaseTable primaryTable) {
        if (DEBUG) {
            Log.d(LOG_TAG, "DatabaseServiceProvider: database=" + database);
        }

        if (!(database instanceof DatabaseServiceImpl)) {
            throw new IllegalArgumentException("database must be an instance of DatabaseServiceImpl");
        }

        mObserver = observer;
        mDatabase = (DatabaseServiceImpl) database;
        mCreateTable = sqlCreate;
        mTable = primaryTable;
        mDatabase.addServiceProvider(this);
    }

    protected void onCreate(@NonNull Transaction transaction) throws DatabaseException {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreate: SQL=" + mCreateTable);
        }

        transaction.createSchema(mCreateTable);
    }

    protected void onUpgrade(@NonNull Transaction transaction, int oldVersion, int newVersion) throws DatabaseException {
        if (DEBUG) {
            Log.d(LOG_TAG, "onUpgrade: oldVersion=" + oldVersion + " newVersion=" + newVersion);
        }

        /*
         * <pre>
         * Database Version 20
         *  Date: 2023/08/29
         *   New database model with several tables that change the primary key
         * </pre>
         */
        transaction.createSchema(mCreateTable);
    }

    protected void onOpen() throws DatabaseException {
        if (DEBUG) {
            Log.d(LOG_TAG, "onOpen");
        }
    }

    /**
     * Create a transaction to prepare for database insert/update/delete.
     *
     * @return the transaction.
     */
    @NonNull
    protected Transaction newTransaction() {

        return new Transaction(mDatabase);
    }

    @NonNull
    public DatabaseTable getKind() {

        return mTable;
    }

    /**
     * Delete the database object under a transaction.
     *
     * @param object the database object to delete.
     */
    public void deleteObject(@NonNull DatabaseObject object) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteObject: object=" + object);
        }

        try (Transaction transaction = newTransaction()) {
            transaction.deleteObject(object);
            transaction.commit();

        } catch (Exception exception) {
            mObserver.onDatabaseException(exception);
        }
    }
}
