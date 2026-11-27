/*
 *  Copyright (c) 2024-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.backup;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.twinlife.twinlife.BackupInfo;
import org.twinlife.twinlife.BackupService;
import org.twinlife.twinlife.BackupService.RestoreState;
import org.twinlife.twinlife.ConfigurationService;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.RepositoryObject;
import org.twinlife.twinlife.TwincodeInfo;
import org.twinlife.twinlife.TwincodeOutbound;
import org.twinlife.twinlife.TwinlifeContext;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.account.DerivedServerKeyInfo;
import org.twinlife.twinlife.backup.handlers.AccountSecuredConfigurationHandler;
import org.twinlife.twinlife.backup.handlers.BackupHeaderHandler;
import org.twinlife.twinlife.backup.handlers.ImageHandler;
import org.twinlife.twinlife.backup.handlers.RepositoryObjectHandler;
import org.twinlife.twinlife.backup.handlers.TwincodeInboundHandler;
import org.twinlife.twinlife.backup.handlers.TwincodeOutboundHandler;
import org.twinlife.twinlife.twincode.outbound.TwincodeOutboundServiceImpl;
import org.twinlife.twinlife.util.BinaryDecoder;
import org.twinlife.twinlife.util.Utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

class RestoreExecutor {
    private static final String LOG_TAG = "RestoreExecutor";
    private static final boolean DEBUG = false;

    private static final UUID NIL_UUID = new UUID(0, 0);

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "restoreThread"));
    private final Map<UUID, BackupHandler<?>> mHandlers = new HashMap<>();

    @NonNull
    private final BackupServiceImpl mBackupService;
    @NonNull
    private final TwinlifeImpl mTwinlifeImpl;
    @NonNull
    private final TwinlifeContext mTwinlifeContext;
    @NonNull
    private final byte[] mUserPassword;
    @NonNull
    private final String mBackupPath;
    @NonNull
    private final List<UUID> mSupportedSchemaIds;
    @Nullable
    private final Boolean mInPlaceRequested;

    @Nullable
    private BackupHeaderInfo mBackupHeaderInfo;

    @Nullable
    private InputStream mInputStream = null;
    @Nullable
    private BinaryDecoder mDecoder = null;

    @Nullable
    private ConfigurationService.SecuredConfiguration mAccountConfiguration = null;

    private boolean mInPlaceRestore;

    @NonNull
    private RestoreState mRestoreState;

    @NonNull
    private final Map<UUID, Integer> mStats = new HashMap<>();
    @Nullable
    private RestoreContent mRestoreContent = null;

    @NonNull
    private final List<TwincodeInfo> mAddedTwincodes = new ArrayList<>();
    @NonNull
    private final List<RepositoryObject> mDeletedObjects = new ArrayList<>();
    @NonNull
    private final List<RepositoryObject> mActiveObjects = new ArrayList<>();

    @NonNull
    private final List<UUID> mServerTwincodeSyncErrors = new ArrayList<>();
    @NonNull
    private final List<RepositoryObject> mLocalObjectSyncErrors = new ArrayList<>();
    @NonNull
    private final List<RepositoryObject> mLocalObjectDeleteErrors = new ArrayList<>();


    private int mRetryReconnect = 3;

    RestoreExecutor(@NonNull BackupServiceImpl backupService, @NonNull byte[] password, @NonNull String backupPath, @NonNull List<UUID> supportedSchemaIds, @Nullable Boolean inPlace, @NonNull TwinlifeContext twinlifeContext) {
        mBackupService = backupService;
        mTwinlifeImpl = backupService.getTwinlifeImpl();
        mTwinlifeContext = twinlifeContext;
        mUserPassword = password;
        mBackupPath = backupPath;
        mSupportedSchemaIds = supportedSchemaIds;
        mInPlaceRequested = inPlace;
        initHandlers();

        setRestoreState(RestoreState.STARTING);
    }

    void startRestore() {
        if (DEBUG) {
            Log.d(LOG_TAG, "startRestore");
        }

        executeIfNotCancelled(this::internalStartRestore);
    }

    private void executeIfNotCancelled(@NonNull Runnable runnable) {
        RestoreState restoreState = getRestoreState();

        if (restoreState == RestoreState.TERMINATED) {
            if (DEBUG) {
                Log.d(LOG_TAG, "Restore terminated: exit");
            }
            return;
        }

        if (restoreState == RestoreState.CANCEL) {
            if (DEBUG) {
                Log.d(LOG_TAG, "Restore cancelled: rollback and exit");
            }
            if (!mExecutor.isShutdown()) {
                try {
                    mExecutor.execute(() -> cancel(BackupService.TerminateReason.CANCEL));
                } catch (RejectedExecutionException e) {
                    Log.e(LOG_TAG, "Executor shut down, could not execute cancel", e);
                }
            }
            return;
        }

        if (!mExecutor.isShutdown()) {
            try {
                mExecutor.execute(runnable);
            } catch (RejectedExecutionException e) {
                Log.e(LOG_TAG, "Executor shut down, could not execute task", e);
            }
        }
    }

    private void internalStartRestore() {
        if (DEBUG) {
            Log.d(LOG_TAG, "internalStartRestore");
        }

        // Let Uri sanitize the path
        Uri uri = Uri.parse(mBackupPath);
        if (uri.getPath() == null) {
            Log.e(LOG_TAG, "Backup file path " + mBackupPath + " is invalid");
            handleErrorAndTerminate(BackupService.ErrorCode.INVALID_FILE, ErrorCode.FILE_NOT_FOUND);
            return;
        }

        try {
            mInputStream = new FileInputStream(uri.getPath());
        } catch (FileNotFoundException e) {
            Log.e(LOG_TAG, "Backup file path " + mBackupPath + " is invalid");
            handleErrorAndTerminate(BackupService.ErrorCode.INVALID_FILE, ErrorCode.FILE_NOT_FOUND);
            return;
        }
        mDecoder = new BinaryDecoder(mInputStream);

        // Read backup header: UUID, date, salt
        try {
            mBackupHeaderInfo = new BackupHeaderHandler(BackupConfig.FILE_SIGNATURE).restore(mDecoder, false);
        } catch (Throwable t) {
            Log.e(LOG_TAG, "Couldn't decode BackupHeaderInfo", t);
            handleErrorAndTerminate(BackupService.ErrorCode.INVALID_FILE, ErrorCode.FILE_NOT_SUPPORTED);
            return;
        }

        if (mBackupHeaderInfo == null) {
            Log.e(LOG_TAG, "Couldn't restore BackupHeaderInfo");
            handleErrorAndTerminate(BackupService.ErrorCode.INVALID_FILE, ErrorCode.FILE_NOT_SUPPORTED);
            return;
        }

        mTwinlifeImpl.getAccountServiceImpl().generateBackupKey(mBackupHeaderInfo.backupId, mUserPassword, mBackupHeaderInfo.salt, true, (errorCode, derivedServerKeyInfo) ->
                executeIfNotCancelled(() -> onGenerateBackupKey(errorCode, derivedServerKeyInfo)));
    }

    private void onGenerateBackupKey(@NonNull ErrorCode errorCode, @Nullable DerivedServerKeyInfo derivedServerKeyInfo) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGenerateBackupPassword: errorCode=" + errorCode + " derivedServerKeyInfo=" + derivedServerKeyInfo);
        }

        if (errorCode != ErrorCode.SUCCESS || derivedServerKeyInfo == null) {
            handleErrorAndTerminate(BackupService.ErrorCode.KEY_GEN_FAILED, errorCode);
            return;
        }

        if (mBackupHeaderInfo == null) {
            handleErrorAndTerminate(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
            return;
        }

        // Ignore last backup info: they belong to the currently authenticated account,
        // so if we're restoring a backup made on another device they can't be used to check whether
        // we're restoring the latest backup.
        // We'll get the info from the server once we're authenticated with the account extracted
        // from the backup.
        mBackupService.onBackupHeader(mBackupHeaderInfo, null, -1);

        setRestoreState(RestoreState.RESTORE_ACCOUNT);

        if (mInputStream == null) {
            handleErrorAndTerminate(BackupService.ErrorCode.IO_ERROR, ErrorCode.LIBRARY_ERROR);
            return;
        }

        // After the plaintext header, the payload is encrypted
        mInputStream = mTwinlifeImpl.getCryptoService().wrapCryptoInputStream(mInputStream, derivedServerKeyInfo.derivedServerKey);

        if (mInputStream == null) {
            handleErrorAndTerminate(BackupService.ErrorCode.KEY_GEN_FAILED, ErrorCode.DECRYPT_ERROR);
            return;
        }

        mDecoder = new BinaryDecoder(mInputStream);

        BackupHeaderInfo backupHeaderInfo = mBackupHeaderInfo;

        if (backupHeaderInfo == null) {
            Log.e(LOG_TAG, "No BackupHeaderInfo");
            handleErrorAndTerminate(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
            return;
        }

        ConfigurationService.SecuredConfiguration accountConfiguration;
        try {
            // Read Account secured configuration, needed to log in with the backed-up account.
            UUID accountConfId = mDecoder.readUUID();
            if (!accountConfId.equals(AccountSecuredConfigurationHandler.SCHEMA_ID)) {
                Log.e(LOG_TAG, "Expected AccountSecuredConfiguration schema ID but got: " + accountConfId);
                handleErrorAndTerminate(BackupService.ErrorCode.INVALID_KEY, ErrorCode.DECRYPT_ERROR);
                return;
            }
        } catch (Throwable t) {
            Log.e(LOG_TAG, "Error occurred while restoring account configuration", t);
            handleErrorAndTerminate(BackupService.ErrorCode.INVALID_KEY, ErrorCode.DECRYPT_ERROR);
            return;
        }

        try {
            accountConfiguration = new AccountSecuredConfigurationHandler(mTwinlifeImpl.getConfigurationService()).restore(mDecoder, false);
            if (accountConfiguration == null) {
                Log.e(LOG_TAG, "Couldn't restore AccountSecuredConfiguration");
                handleErrorAndTerminate(BackupService.ErrorCode.INVALID_FILE, ErrorCode.DECRYPT_ERROR);
                return;
            }
            mAccountConfiguration = accountConfiguration;
        } catch (Throwable t) {
            Log.e(LOG_TAG, "Error occurred while restoring account configuration", t);
            handleErrorAndTerminate(BackupService.ErrorCode.INVALID_FILE, ErrorCode.DECRYPT_ERROR);
            return;
        }

        mInPlaceRestore = mInPlaceRequested != null ?
                mInPlaceRequested :
                mTwinlifeImpl.getAccountServiceImpl().isCurrentAccount(mAccountConfiguration);

        mTwinlifeImpl.getAccountServiceImpl().restoreChallenge(accountConfiguration, backupHeaderInfo.backupId, (authErrorCode, nothing) ->
                executeIfNotCancelled(() -> {
                    if (authErrorCode != ErrorCode.SUCCESS) {
                        Log.e(LOG_TAG, "Restore auth failed: " + authErrorCode);
                        handleErrorAndTerminate(BackupService.ErrorCode.REVOKED, authErrorCode);

                        // No answer from the server: we don't know whether it has replaced the session,
                        // disconnect to get a clean one.
                        if (authErrorCode == ErrorCode.TWINLIFE_OFFLINE) {
                            mTwinlifeImpl.disconnect();
                        }
                        return;
                    }

                    onRestoreAuthSuccess();
                }));
    }

    private void onRestoreAuthSuccess() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onRestoreAuthSuccess");
        }

        setRestoreState(RestoreState.PREPARE_DATABASE);

        if (mAccountConfiguration == null) {
            Log.e(LOG_TAG, "No mAccountConfiguration");
            handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
            return;
        }

        ErrorCode errorCode = mTwinlifeImpl.prepareDatabaseForRestore(mInPlaceRestore);

        if (errorCode != ErrorCode.SUCCESS) {
            Log.e(LOG_TAG, "Error while preparing database for restore: " + errorCode);
            handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, errorCode);
            return;
        }

        mTwinlifeImpl.getAccountServiceImpl().getAllBackups((status, backupInfos) ->
                executeIfNotCancelled(() -> onGetAllBackups(status, backupInfos)));
    }

    private void onGetAllBackups(@NonNull ErrorCode status, @Nullable List<BackupInfo> backupInfos) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGetAllBackups: status=" + status);
        }

        if (status != ErrorCode.SUCCESS || backupInfos == null) {
            Log.e(LOG_TAG, "Error while getting backups: " + status);
            handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, status);
            return;
        }

        if (!backupInfos.isEmpty() && mBackupHeaderInfo != null) {
            BackupInfo lastBackupInfo = null;

            for (BackupInfo backupInfo : backupInfos) {
                if (lastBackupInfo == null || lastBackupInfo.creationDate < backupInfo.creationDate) {
                    lastBackupInfo = backupInfo;
                }
            }

            mBackupService.onBackupHeader(mBackupHeaderInfo, lastBackupInfo.id, lastBackupInfo.creationDate);
        }

        restoreData();
    }

    private void restoreData() {
        if (DEBUG) {
            Log.d(LOG_TAG, "restoreData");
        }

        executeIfNotCancelled(() -> {
            setRestoreState(RestoreState.RESTORE_DATA);

            if (mDecoder == null) {
                handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
                return;
            }

            while (!mDecoder.isEof()) {
                if (getRestoreState() != RestoreState.CANCEL) {
                    try {
                        UUID schemaId = mDecoder.readUUID();
                        BackupHandler<?> handler = mHandlers.get(schemaId);

                        if (handler == null) {
                            Log.e(LOG_TAG, "No handler found for schemaId " + schemaId);
                            handleErrorAndCancel(BackupService.ErrorCode.INVALID_FILE, ErrorCode.DECRYPT_ERROR);
                            return;
                        } else {
                            handler.restore(mDecoder, mInPlaceRestore);
                        }
                    } catch (Throwable t) {
                        Log.e(LOG_TAG, "Error occurred while restoring data", t);

                        BackupService.ErrorCode errorCode = (t.getCause() instanceof IOException) ? BackupService.ErrorCode.IO_ERROR : BackupService.ErrorCode.INVALID_FILE;
                        handleErrorAndCancel(errorCode, ErrorCode.DECRYPT_ERROR);
                        return;
                    }
                } else {
                    cancel(BackupService.TerminateReason.CANCEL);
                    return;
                }
            }

            if (mInputStream == null) {
                Log.w(LOG_TAG, "mInputStream is null");
            } else {
                try {
                    mInputStream.close();
                    mInputStream = null;
                } catch (IOException e) {
                    Log.w(LOG_TAG, "Could not close mInputStream", e);
                }
            }

            for (BackupHandler<?> handler : mHandlers.values()) {
                Map<UUID, Integer> stats = handler.getStats();
                if (stats != null) {
                    // TODO BKP: necessary? At the moment we pass the results of checkTwincodeConsistency()
                    // to the UI, ignoring the contents of mStats.
                    mStats.putAll(stats);
                }
            }

            checkTwincodeConsistency();
        });
    }

    private void checkTwincodeConsistency() {
        if (DEBUG) {
            Log.d(LOG_TAG, "checkTwincodeConsistency");
        }

        setRestoreState(RestoreState.GET_ALL_TWINCODES);

        final TwincodeOutboundServiceImpl twincodeService = mTwinlifeImpl.getTwincodeOutboundServiceImpl();

        twincodeService.getAllTwincodes((status, serverTwincodes) ->
                executeIfNotCancelled(() -> {
                    if (status == ErrorCode.TWINLIFE_OFFLINE) {
                        if (DEBUG) {
                            Log.d(LOG_TAG, "Device is offline, waiting for server connection to try again.");
                        }
                        return;
                    }

                    setRestoreState(RestoreState.CHECK_CONSISTENCY);

                    if (status != ErrorCode.SUCCESS || serverTwincodes == null) {
                        Log.e(LOG_TAG, "Error occurred while getting twincodes: status=" + status);
                        handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, status);
                        return;
                    }

                    if (DEBUG) {
                        Log.d(LOG_TAG, "Got " + serverTwincodes.size() + " server twincodes");
                    }

                    final List<TwincodeOutbound> localTwincodes = twincodeService.getLocalTwincodes();

                    if (DEBUG) {
                        Log.d(LOG_TAG, "Got " + localTwincodes.size() + " local twincodes");
                    }

                    final Map<UUID, List<UUID>> activeTwincodeIds = new HashMap<>();

                    // Find active twincodes (exist both in the backup and on the server)
                    for (Map.Entry<UUID, List<TwincodeInfo>> serverTwincodeInfos : serverTwincodes.entrySet()) {
                        for (Iterator<TwincodeInfo> serverTwincodeIt = serverTwincodeInfos.getValue().iterator(); serverTwincodeIt.hasNext(); ) {
                            TwincodeInfo twincodeInfo = serverTwincodeIt.next();

                            for (Iterator<TwincodeOutbound> localTwincodesIt = localTwincodes.iterator(); localTwincodesIt.hasNext(); ) {
                                TwincodeOutbound localTwincode = localTwincodesIt.next();

                                if (twincodeInfo.twincodeOutboundId.equals(localTwincode.getId())) {
                                    serverTwincodeIt.remove();
                                    localTwincodesIt.remove();

                                    List<UUID> activeTwincodes = activeTwincodeIds.get(serverTwincodeInfos.getKey());
                                    if (activeTwincodes == null) {
                                        activeTwincodes = new ArrayList<>();
                                        activeTwincodeIds.put(serverTwincodeInfos.getKey(), activeTwincodes);
                                    }
                                    activeTwincodes.add(twincodeInfo.twincodeOutboundId);
                                    break;
                                }
                            }
                        }
                    }

                    List<RepositoryObject> localObjects = mTwinlifeImpl.getRepositoryServiceImpl().getLocalObjects(mSupportedSchemaIds);

                    // Profiles, contacts and groups all have a twincode: a restored database without any
                    // of them is empty or unusable.  Reject it now while the restore can still be rolled back,
                    // otherwise the commit would also delete every twincode of the account on the server.
                    boolean hasTwincodeObject = false;
                    for (RepositoryObject object : localObjects) {
                        if (object.getTwincodeOutbound() != null) {
                            hasTwincodeObject = true;
                            break;
                        }
                    }
                    if (!hasTwincodeObject) {
                        Log.e(LOG_TAG, "No object or twincode in the restored database, this should not happen.");
                        handleErrorAndCancel(BackupService.ErrorCode.EMPTY_DATABASE, ErrorCode.FILE_NOT_SUPPORTED);
                        return;
                    }

                    // Remove local twincodes that don't belong to us. We can't use isOwner() as twincodes created before 2025 don't have the OWNER flag.
                    for (Iterator<TwincodeOutbound> localTwincodesIt = localTwincodes.iterator(); localTwincodesIt.hasNext(); ) {
                        boolean found = false;
                        TwincodeOutbound localTwincode = localTwincodesIt.next();
                        for (RepositoryObject object : localObjects) {
                            TwincodeOutbound objectTwincode = object.getTwincodeOutbound();
                            if (objectTwincode != null && objectTwincode.getId().equals(localTwincode.getId())) {
                                found = true;
                                break;
                            }
                        }

                        if (!found) {
                            localTwincodesIt.remove();
                        }
                    }

                    List<TwincodeInfo> oldServerTwincodes = serverTwincodes.get(NIL_UUID);

                    if (oldServerTwincodes != null && !oldServerTwincodes.isEmpty()) {
                        Log.w(LOG_TAG, "Old twincodes without schema ID found on server but not in the backup: " + oldServerTwincodes);
                    }

                    // Find only-local twincodes schema ID by searching for their corresponding repository object's schema ID.
                    Map<UUID, List<UUID>> onlyLocal = new HashMap<>();
                    for (TwincodeOutbound localTwincode : localTwincodes) {
                        for (RepositoryObject object : localObjects) {
                            TwincodeOutbound objectTwincode = object.getTwincodeOutbound();
                            if (objectTwincode != null && objectTwincode.getId().equals(localTwincode.getId())) {
                                UUID schemaId = object.getDatabaseId().getSchemaId();
                                List<UUID> twincodeIds = onlyLocal.get(schemaId);
                                if (twincodeIds == null) {
                                    twincodeIds = new ArrayList<>();
                                    onlyLocal.put(schemaId, twincodeIds);
                                }
                                twincodeIds.add(localTwincode.getId());
                                break;
                            }
                        }
                    }

                    // Do the same for old active twincodes: the server doesn't know their schema ID.
                    List<UUID> oldActiveTwincodes = activeTwincodeIds.get(NIL_UUID);
                    if (oldActiveTwincodes != null) {
                        Iterator<UUID> oldTwincodesIt = oldActiveTwincodes.iterator();
                        while (oldTwincodesIt.hasNext()) {
                            UUID oldTwincodeId = oldTwincodesIt.next();
                            for (RepositoryObject object : localObjects) {
                                TwincodeOutbound objectTwincode = object.getTwincodeOutbound();
                                if (objectTwincode != null && objectTwincode.getId().equals(oldTwincodeId)) {
                                    UUID schemaId = object.getDatabaseId().getSchemaId();
                                    List<UUID> twincodeIds = activeTwincodeIds.get(schemaId);
                                    if (twincodeIds == null) {
                                        twincodeIds = new ArrayList<>();
                                        activeTwincodeIds.put(schemaId, twincodeIds);
                                    }
                                    twincodeIds.add(oldTwincodeId);
                                    break;
                                }
                            }
                            oldTwincodesIt.remove();
                        }

                        if (!oldActiveTwincodes.isEmpty()) {
                            Log.w(LOG_TAG, "Old active twincodes have no corresponding repository object: " + oldActiveTwincodes);
                        }
                    }

                    //TODO BKP: compute modified? Twincodes should be doable, not objects if not in-place
                    mRestoreContent = new RestoreContent(serverTwincodes, onlyLocal, Collections.emptyMap(), activeTwincodeIds);

                    if (DEBUG) {
                        Log.d(LOG_TAG, "Twincode consistency check results:"+mRestoreContent);
                    }

                    setRestoreState(RestoreState.WAIT_CONFIRM);
                }));
    }

    void commit() {
        if (DEBUG) {
            Log.d(LOG_TAG, "commit");
        }

        executeIfNotCancelled(() -> {
            synchronized (this) {
                if (getRestoreState() != RestoreState.WAIT_CONFIRM) {
                    Log.e(LOG_TAG, "Expected state WAIT_CONFIRM, got "+getRestoreState()+", aborting commit");
                    return;
                }
                setRestoreState(RestoreState.SERVER_COMMIT);
            }

            sendCommitRestore();
        });
    }

    private void sendCommitRestore() {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendCommitRestore");
        }

        mTwinlifeImpl.getAccountServiceImpl().commitRestore((errorCode, restoreCount) ->
                executeIfNotCancelled(() -> onCommitRestore(errorCode, restoreCount)));
    }

    private void onCommitRestore(@NonNull ErrorCode errorCode, @Nullable Integer restoreCount) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCommitRestore: errorCode=" + errorCode + " restoreCount=" + restoreCount);
        }

        if (errorCode != ErrorCode.SUCCESS || restoreCount == null) {
            Log.e(LOG_TAG, "Error while committing restore: " + errorCode);

            if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
                if (mAccountConfiguration == null || mBackupHeaderInfo == null) {
                    Log.e(LOG_TAG, "Missing data to retry auth: mAccountConfiguration=" + mAccountConfiguration + ", mBackupHeaderInfo=" + mBackupHeaderInfo);
                } else if (mRetryReconnect-- > 0) {
                    mTwinlifeImpl.getAccountServiceImpl().onDisconnect();
                    mTwinlifeImpl.getAccountServiceImpl().restoreChallenge(mAccountConfiguration, mBackupHeaderInfo.backupId, (authErrorCode, nothing) -> {
                        // Ignore the result, we'll try to reconnect again a couple of times if AccountServiceImpl.commitRestore() fails again.
                        executeIfNotCancelled(this::sendCommitRestore);
                    });
                    return;
                }
            }

            handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, errorCode);
            return;
        }

        // The server has accepted the commit: from there the restore cannot be rolled back on the server.
        synchronized (this) {
            if (getRestoreState() != RestoreState.SERVER_COMMIT) {
                Log.w(LOG_TAG, "Restore terminated while committing, ignoring commit result");
                return;
            }
            setRestoreState(RestoreState.LOCAL_COMMIT);
        }

        ConfigurationService.SecuredConfiguration accountConfiguration = mAccountConfiguration;
        if (accountConfiguration == null) {
            Log.e(LOG_TAG, "Error while committing restore: no SecuredAccountConfiguration");
            handleErrorAndCancel(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
            return;
        }

        ErrorCode imagesErrorCode = mTwinlifeImpl.getImageServiceImpl().commitRestoredImages();
        if (imagesErrorCode != ErrorCode.SUCCESS) {
            Log.e(LOG_TAG, "Error while committing restored images");
            handleErrorAndCancel(BackupService.ErrorCode.IO_ERROR, ErrorCode.NO_STORAGE_SPACE);
            return;
        }

        boolean dbMoveSuccess = mTwinlifeImpl.commitRestoredDatabase();
        if (!dbMoveSuccess) {
            Log.e(LOG_TAG, "Could not move restored DB to main DB");
            handleErrorAndCancel(BackupService.ErrorCode.IO_ERROR, ErrorCode.DATABASE_ERROR);
            return;
        }

        mTwinlifeImpl.getAccountServiceImpl().removeRestoreAccountSecuredConfiguration();
        mTwinlifeImpl.getAccountServiceImpl().restoreAccountSecuredConfiguration(accountConfiguration, restoreCount);

        prepareObjectsForUpdate();
        updateObjectsAfterRestore();
    }

    private void prepareObjectsForUpdate() {
        if (DEBUG) {
            Log.d(LOG_TAG, "prepareObjectsForUpdate");
        }

        setRestoreState(RestoreState.SYNCING_OBJECTS);

        if (mRestoreContent == null) {
            Log.e(LOG_TAG, "mRestoreContent is null");
            mBackupService.onRestoreError(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
            return;
        }

        mAddedTwincodes.clear();
        mDeletedObjects.clear();
        mActiveObjects.clear();

        mAddedTwincodes.addAll(mRestoreContent.getAddedTwincodeInfos());

        List<UUID> deletedTwincodeIds = mRestoreContent.getDeletedTwincodeIds();

        List<RepositoryObject> objects = mTwinlifeImpl.getRepositoryServiceImpl().getLocalObjects(mSupportedSchemaIds);
        for (RepositoryObject object : objects) {
            // Ignore objects without twincodeOutbounds (space, space settings)
            if (object.getTwincodeOutbound() != null) {
                if (deletedTwincodeIds.contains(object.getTwincodeOutbound().getId())) {
                    mDeletedObjects.add(object);
                } else {
                    mActiveObjects.add(object);
                }
            }
        }
    }

    private void updateObjectsAfterRestore() {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateObjectsAfterRestore");
        }

        List<TwincodeInfo> serverTwincodes = new ArrayList<>(mAddedTwincodes);
        List<RepositoryObject> deviceObjects = new ArrayList<>(mDeletedObjects);
        List<RepositoryObject> activeObjects = new ArrayList<>(mActiveObjects);

        if (serverTwincodes.isEmpty() && deviceObjects.isEmpty() && activeObjects.isEmpty()) {
            // Shouldn't happen, but if something went wrong we need to notify the UI.
            mBackupService.onRestoreError(BackupService.ErrorCode.INTERNAL_ERROR, ErrorCode.LIBRARY_ERROR);
            setRestoreState(RestoreState.TERMINATED);
            mBackupService.onTerminateRestore(BackupService.TerminateReason.ERROR);
            mExecutor.shutdown();
            return;
        }

        for (TwincodeInfo twincodeInfo : serverTwincodes) {
            mTwinlifeImpl.getTwincodeFactoryService().deleteTwincode(twincodeInfo.twincodeFactoryId,
                    (errorCode, deletedTwincodeId) -> executeIfNotCancelled(() -> {
                        if (errorCode != ErrorCode.SUCCESS) {
                            Log.e(LOG_TAG, "Error deleting twincodeFactory " + twincodeInfo.twincodeFactoryId + ": " + errorCode);
                        } else {
                            if (DEBUG) {
                                Log.d(LOG_TAG, "Deleted twincodeFactory: " + twincodeInfo.twincodeFactoryId);
                            }
                        }

                        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
                            //wait for reconnection
                            return;
                        }

                        if (errorCode != ErrorCode.SUCCESS) {
                            mServerTwincodeSyncErrors.add(twincodeInfo.twincodeOutboundId);
                        }

                        mAddedTwincodes.remove(twincodeInfo);
                        checkIfSyncingDone();
                    }));
        }

        for (RepositoryObject object : deviceObjects) {
            mTwinlifeImpl.getRepositoryServiceImpl().deleteObjectAfterRestore(mTwinlifeContext, object,
                    (errorCode, deletedObjectId) -> executeIfNotCancelled(() -> {
                        if (errorCode != ErrorCode.SUCCESS) {
                            Log.e(LOG_TAG, "Error deleting object " + object + ": " + errorCode);
                        } else {
                            if (DEBUG) {
                                Log.d(LOG_TAG, "Deleted object: " + deletedObjectId);
                            }
                        }

                        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
                            //wait for reconnection
                            return;
                        }

                        if (errorCode != ErrorCode.SUCCESS) {
                            mLocalObjectDeleteErrors.add(object);
                        }

                        mDeletedObjects.remove(object);
                        checkIfSyncingDone();
                    }));
        }

        for (RepositoryObject object : activeObjects) {
            mTwinlifeImpl.getRepositoryServiceImpl().syncObjectAfterRestore(mTwinlifeContext, object,
                    (errorCode, updatedObject) -> executeIfNotCancelled(() -> {
                        if (errorCode != ErrorCode.SUCCESS) {
                            Log.e(LOG_TAG, "Error syncing object " + object + ": " + errorCode);
                        } else {
                            if (DEBUG) {
                                Log.d(LOG_TAG, "Synced object: " + errorCode);
                            }
                        }

                        if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
                            //wait for reconnection
                            return;
                        }

                        if (errorCode != ErrorCode.SUCCESS) {
                            mLocalObjectSyncErrors.add(object);
                        }

                        mActiveObjects.remove(object);
                        checkIfSyncingDone();
                    }));
        }
    }

    private void checkIfSyncingDone() {
        if (DEBUG) {
            Log.d(LOG_TAG, "checkIfSyncingDone");
        }

        if (mActiveObjects.isEmpty() && mDeletedObjects.isEmpty() && mAddedTwincodes.isEmpty()) {
            if (!mLocalObjectSyncErrors.isEmpty() || !mLocalObjectDeleteErrors.isEmpty() || !mServerTwincodeSyncErrors.isEmpty()) {
                mBackupService.onSyncError(mServerTwincodeSyncErrors, mLocalObjectSyncErrors, mLocalObjectDeleteErrors);
            }

            setRestoreState(RestoreState.TERMINATED);
            mBackupService.onTerminateRestore(BackupService.TerminateReason.SUCCESS);
            mExecutor.shutdown();
        }
    }

    void requestCancel() {
        synchronized (this) {
            if (!getRestoreState().isCancelable()) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "Already commited, abort cancel");
                }
                return;
            }
            setRestoreState(RestoreState.CANCEL);
        }

        if (!mExecutor.isShutdown()) {
            try {
                mExecutor.execute(() -> cancel(BackupService.TerminateReason.CANCEL));
            } catch (RejectedExecutionException e) {
                Log.e(LOG_TAG, "Executor shut down, could not execute cancel", e);
            }
        }
    }

    private void cancel(@NonNull BackupService.TerminateReason terminateReason) {
        if (DEBUG) {
            Log.d(LOG_TAG, "cancel");
        }

        // SERVER_COMMIT and LOCAL_COMMIT are not checked here: the commit can still fail, either before
        // the server accepts it or while the images and the database are moved on the device.
        final RestoreState restoreState = getRestoreState();
        if (restoreState == RestoreState.TERMINATED || restoreState == RestoreState.SYNCING_OBJECTS) {
            if (DEBUG) {
                Log.d(LOG_TAG, "Already terminated or database commited, abort cancel");
            }
            return;
        }

        mTwinlifeImpl.getAccountServiceImpl().removeRestoreAccountSecuredConfiguration();

        if (mInputStream == null) {
            Log.w(LOG_TAG, "mInputStream is null");
        } else {
            try {
                mInputStream.close();
                mInputStream = null;
            } catch (IOException e) {
                Log.w(LOG_TAG, "Could not close mInputStream", e);
            }
        }

        // Once the server has commited the restore, only the device is cleaned up.
        if (restoreState != RestoreState.LOCAL_COMMIT) {
            mTwinlifeImpl.getAccountServiceImpl().rollbackRestore((errorCode, restoreCount) -> {
                // NOOP, the restore is canceled so we don't update the incarnation count.
            });
        }

        boolean dbDeleted = mTwinlifeImpl.deleteRestoredDatabase();

        if (!dbDeleted) {
            Log.e(LOG_TAG, "Could not delete restored DB");

            mBackupService.onRestoreError(BackupService.ErrorCode.IO_ERROR, ErrorCode.DATABASE_ERROR);
        }

        File restoredImages = new File(mTwinlifeImpl.getFilesDir(), ImageHandler.RESTORE_DIR);

        if (restoredImages.exists()) {
            boolean imagesDeleted = Utils.deleteDirectory(restoredImages);

            if (!imagesDeleted) {
                Log.e(LOG_TAG, "Could not delete restored image directory (" + restoredImages + ")");

                mBackupService.onRestoreError(BackupService.ErrorCode.IO_ERROR, ErrorCode.LIBRARY_ERROR);
            }
        }

        setRestoreState(RestoreState.TERMINATED);
        mBackupService.onTerminateRestore(terminateReason);

        mExecutor.shutdown();

        // Disconnect to reset the server-side session.
        mTwinlifeImpl.disconnect();
    }

    void onTwinlifeOnline() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTwinlifeOnline");
        }

        executeIfNotCancelled(() -> {
            if (getRestoreState() == RestoreState.GET_ALL_TWINCODES) {
                checkTwincodeConsistency();
            } else if (getRestoreState() == RestoreState.SYNCING_OBJECTS) {
                updateObjectsAfterRestore();
            }
        });
    }

    synchronized RestoreState getRestoreState() {
        return mRestoreState;
    }

    private void setRestoreState(@NonNull RestoreState restoreState) {
        synchronized (this) {
            mRestoreState = restoreState;
        }
        mBackupService.onRestoreStateChange(restoreState, mRestoreContent);
    }

    private void initHandlers() {
        File filesDir = mTwinlifeImpl.getFilesDir();

        mHandlers.put(TwincodeOutboundHandler.SCHEMA_ID, new TwincodeOutboundHandler(mTwinlifeImpl.getTwincodeOutboundServiceImpl(), mTwinlifeImpl.getCryptoService()));
        mHandlers.put(TwincodeInboundHandler.SCHEMA_ID, new TwincodeInboundHandler(mTwinlifeImpl.getTwincodeInboundServiceImpl(), mTwinlifeImpl.getTwincodeOutboundServiceImpl()));
        mHandlers.put(RepositoryObjectHandler.SCHEMA_ID, new RepositoryObjectHandler(mTwinlifeImpl.getRepositoryServiceImpl(), mSupportedSchemaIds));
        mHandlers.put(ImageHandler.SCHEMA_ID, new ImageHandler(mTwinlifeImpl.getImageServiceImpl(), filesDir));
    }

    /**
     * Terminate a restore which failed before anything was started on the server or in the database.
     */
    private void handleErrorAndTerminate(@NonNull BackupService.ErrorCode backupError, @NonNull ErrorCode baseError) {
        Log.e(LOG_TAG, "handleErrorAndTerminate: backupError=" + backupError + " baseError=" + baseError);

        mBackupService.onRestoreError(backupError, baseError);

        if (mInputStream != null) {
            try {
                mInputStream.close();
            } catch (IOException e) {
                Log.w(LOG_TAG, "Could not close mInputStream", e);
            }
            mInputStream = null;
        }

        setRestoreState(RestoreState.TERMINATED);
        mBackupService.onTerminateRestore(BackupService.TerminateReason.ERROR);
        mExecutor.shutdown();
    }

    private void handleErrorAndCancel(@NonNull BackupService.ErrorCode backupError, @NonNull ErrorCode baseError) {
        Log.e(LOG_TAG, "handleErrorAndCancel: backupError=" + backupError + " baseError=" + baseError);

        mBackupService.onRestoreError(backupError, baseError);
        cancel(BackupService.TerminateReason.ERROR);
    }
}
