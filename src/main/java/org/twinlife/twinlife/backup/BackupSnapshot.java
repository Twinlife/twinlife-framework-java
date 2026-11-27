/*
 *  Copyright (c) 2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.backup;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.AssertPoint;
import org.twinlife.twinlife.Database;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.ImageId;
import org.twinlife.twinlife.RepositoryObject;
import org.twinlife.twinlife.TwincodeInbound;
import org.twinlife.twinlife.TwincodeOutbound;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.crypto.CryptoServiceProvider;
import org.twinlife.twinlife.crypto.RawKeyInfo;
import org.twinlife.twinlife.database.DatabaseServiceImpl;
import org.twinlife.twinlife.image.ImageInfo;
import org.twinlife.twinlife.image.ImageServiceProvider;
import org.twinlife.twinlife.repository.RepositoryServiceProvider;
import org.twinlife.twinlife.twincode.inbound.TwincodeInboundServiceProvider;
import org.twinlife.twinlife.twincode.outbound.TwincodeOutboundServiceProvider;
import org.twinlife.twinlife.util.SerializerFactoryImpl;
import org.twinlife.twinlife.util.Utils;

import java.io.File;
import java.util.List;
import java.util.UUID;

/**
 * A snapshot of the database used to produce a backup.
 * <p>
 * The snapshot is a copy of the database which is opened with its own database service and its own
 * service providers: the backup reads a consistent state and it never uses the database nor the
 * objects of the running services.  A snapshot must be used from a single thread and it must be closed.
 */
public class BackupSnapshot {
    private static final String LOG_TAG = "BackupSnapshot";
    private static final boolean DEBUG = false;

    private static final String SNAPSHOT_NAME = "backup-snapshot-4.sqlcipher";

    /**
     * The observer used by snapshot service providers: handle errors, exceptions and assertions,
     * and provides SerializerFactoryImpl to RepositoryServiceProvider.
     */
    private final class SnapshotObserver implements RepositoryServiceProvider.Observer, ImageServiceProvider.Observer {

        @Override
        public ErrorCode onDatabaseException(@Nullable Exception exception) {
            Log.e(LOG_TAG, "Database snapshot exception:", exception);

            mError = true;
            return ErrorCode.DATABASE_ERROR;
        }

        @Override
        public void exception(@NonNull AssertPoint assertPoint, @Nullable Throwable exception,
                              @Nullable AssertPoint.Values values) {

            mTwinlifeImpl.exception(assertPoint, exception, values);
        }

        @Override
        public void assertion(@NonNull AssertPoint assertPoint, @Nullable AssertPoint.Values values) {

            mTwinlifeImpl.assertion(assertPoint, values);
        }

        @Override
        public void notifyInvalid(@NonNull RepositoryObject object) {
            if (DEBUG) {
                Log.d(LOG_TAG, "notifyInvalid: object=" + object);
            }

            // Ignore the invalid object: it is not saved in the backup and the service
            // will handle it when it loads the object from the main database.
        }

        @Override
        public void notifyDeleted(@NonNull ImageId imageId, @NonNull UUID publicImageId) {
            if (DEBUG) {
                Log.d(LOG_TAG, "notifyDeleted: imageId=" + imageId + " publicImageId=" + publicImageId);
            }
        }

        @Override
        @NonNull
        public SerializerFactoryImpl getSerializerFactoryImpl() {

            return mTwinlifeImpl.getSerializerFactoryImpl();
        }
    }

    @NonNull
    private final TwinlifeImpl mTwinlifeImpl;
    @NonNull
    private final Database mDatabase;
    @NonNull
    private final TwincodeOutboundServiceProvider mTwincodeOutboundServiceProvider;
    @NonNull
    private final TwincodeInboundServiceProvider mTwincodeInboundServiceProvider;
    @NonNull
    private final CryptoServiceProvider mCryptoServiceProvider;
    @NonNull
    private final ImageServiceProvider mImageServiceProvider;
    @NonNull
    private final RepositoryServiceProvider mRepositoryServiceProvider;
    private boolean mError = false;

    /**
     * Create a snapshot of the database and open it.
     *
     * @param twinlifeImpl the twinlife implementation.
     * @return the snapshot or null if the snapshot cannot be created or opened.
     */
    @Nullable
    static BackupSnapshot create(@NonNull TwinlifeImpl twinlifeImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "create");
        }

        deleteFiles(twinlifeImpl);
        try {
            final File snapshotFile = getSnapshotFile(twinlifeImpl);
            if (snapshotFile == null || !twinlifeImpl.snapshotDatabase(snapshotFile.getPath())) {
                Log.e(LOG_TAG, "Cannot create the database snapshot");
                return null;
            }

            final Database database = twinlifeImpl.openDatabaseSnapshot(snapshotFile.getPath());
            if (database == null) {
                Log.e(LOG_TAG, "Cannot open the database snapshot");
                deleteFiles(twinlifeImpl);
                return null;
            }

            return new BackupSnapshot(twinlifeImpl, database);

        } catch (Exception exception) {
            Log.e(LOG_TAG, "Cannot create the database snapshot", exception);
            deleteFiles(twinlifeImpl);
            return null;
        }
    }

    /**
     * Delete the snapshot files which could remain after an interrupted backup.
     *
     * @param twinlifeImpl the twinlife implementation.
     */
    static void deleteFiles(@NonNull TwinlifeImpl twinlifeImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteFiles");
        }

        final File snapshotFile = getSnapshotFile(twinlifeImpl);
        if (snapshotFile == null) {
            return;
        }

        final File incompleteSnapshotFile = new File(snapshotFile.getPath() + ".tmp");

        Utils.deleteFile(LOG_TAG, snapshotFile);
        Utils.deleteFile(LOG_TAG, incompleteSnapshotFile);
    }

    private BackupSnapshot(@NonNull TwinlifeImpl twinlifeImpl, @NonNull Database database) {
        if (DEBUG) {
            Log.d(LOG_TAG, "BackupSnapshot: database=" + database);
        }

        mTwinlifeImpl = twinlifeImpl;
        mDatabase = database;

        // The service providers register themselves in the snapshot database service.  The twincode
        // outbound provider must be the first: it is used to load the twincode inbound and the objects.
        final SnapshotObserver observer = new SnapshotObserver();
        final DatabaseServiceImpl databaseService = new DatabaseServiceImpl();
        mTwincodeOutboundServiceProvider = new TwincodeOutboundServiceProvider(observer, databaseService);
        mTwincodeInboundServiceProvider = new TwincodeInboundServiceProvider(observer, databaseService);
        mCryptoServiceProvider = new CryptoServiceProvider(observer, databaseService);
        mImageServiceProvider = new ImageServiceProvider(observer, databaseService);
        mRepositoryServiceProvider = new RepositoryServiceProvider(observer, databaseService,
                twinlifeImpl.getRepositoryServiceImpl().getObjectFactories());
        databaseService.onOpenSnapshot(database);
    }

    @NonNull
    public List<TwincodeOutbound> getTwincodeOutbounds() {

        return mTwincodeOutboundServiceProvider.loadTwincodes();
    }

    @NonNull
    public List<TwincodeInbound> getTwincodeInbounds() {

        return mTwincodeInboundServiceProvider.loadTwincodes();
    }

    @NonNull
    public List<RepositoryObject> getObjects(@NonNull List<UUID> supportedSchemaIds) {

        return mRepositoryServiceProvider.loadRepositoryObjects(supportedSchemaIds);
    }

    @Nullable
    public RawKeyInfo getRawKeyInfo(@NonNull TwincodeOutbound twincodeOutbound) {

        return mCryptoServiceProvider.loadRawTwincodeKey(twincodeOutbound);
    }

    @NonNull
    public List<ImageId> getImageIds() {

        return mImageServiceProvider.listLocalImages();
    }

    @Nullable
    public ImageInfo getImageInfo(@NonNull ImageId imageId) {

        return mImageServiceProvider.loadImage(imageId);
    }

    /**
     * Get the data of the image.  The image files are not part of the snapshot and the image
     * can be missing if it was removed after the snapshot.
     *
     * @param imageInfo the image information loaded from the snapshot.
     * @return the image data or null.
     */
    @Nullable
    public byte[] getImageData(@NonNull ImageInfo imageInfo) {

        return imageInfo.imageId == null ? null : mTwinlifeImpl.getImageServiceImpl().readLocalImageData(imageInfo.imageId);
    }

    /**
     * Check if a database error was raised while reading the snapshot.
     *
     * @return true if some content could not be read.
     */
    boolean hasError() {

        return mError;
    }

    /**
     * Close the snapshot database and delete its files.
     */
    void close() {
        if (DEBUG) {
            Log.d(LOG_TAG, "close");
        }

        try {
            mDatabase.close();
        } catch (Exception exception) {
            Log.e(LOG_TAG, "Cannot close the database snapshot", exception);
        }
        deleteFiles(mTwinlifeImpl);
    }

    @Nullable
    private static File getSnapshotFile(@NonNull TwinlifeImpl twinlifeImpl) {

        try {
            final File databaseDirectory = new File(twinlifeImpl.getDatabaseService().getDatabasePath()).getParentFile();

            return databaseDirectory == null ? null : new File(databaseDirectory, SNAPSHOT_NAME);

        } catch (Exception exception) {
            // The main database is not opened.
            return null;
        }
    }
}
