/*
 *  Copyright (c) 2020-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.image;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;

import androidx.annotation.AnyThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.twinlife.twinlife.AssertPoint;
import org.twinlife.twinlife.Connection;
import org.twinlife.twinlife.BaseService;
import org.twinlife.twinlife.BaseServiceImpl;
import org.twinlife.twinlife.Consumer;
import org.twinlife.twinlife.Decoder;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.ExportedImageId;
import org.twinlife.twinlife.ImageId;
import org.twinlife.twinlife.ImageService;
import org.twinlife.twinlife.ImageTools;
import org.twinlife.twinlife.JobService;
import org.twinlife.twinlife.Twinlife;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.util.BinaryErrorPacketIQ;
import org.twinlife.twinlife.util.BinaryPacketIQ;
import org.twinlife.twinlife.util.BinaryPacketIQ.BinaryPacketIQSerializer;
import org.twinlife.twinlife.util.Logger;
import org.twinlife.twinlife.util.SerializerFactoryImpl;
import org.twinlife.twinlife.util.Utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Implementation of the ImageService.
 */
public class ImageServiceImpl extends BaseServiceImpl<BaseService.ServiceObserver> implements ImageService, ImageServiceProvider.Observer {
    private static final String LOG_TAG = "ImageServiceImpl";
    private static final boolean DEBUG = false;

    private static final UUID COPY_IMAGE_SCHEMA_ID = UUID.fromString("6c2a932e-3dc6-47f2-b253-6975818d3a3c");
    private static final UUID CREATE_IMAGE_SCHEMA_ID = UUID.fromString("ea6b4372-3c7d-4ce8-92d8-87a589906a01");
    private static final UUID DELETE_IMAGE_SCHEMA_ID = UUID.fromString("22a99e04-6485-4808-9f08-4e421e2e5241");
    private static final UUID GET_IMAGE_SCHEMA_ID = UUID.fromString("3a9ca7c4-6153-426d-b716-d81fd625293c");
    private static final UUID PUT_IMAGE_SCHEMA_ID = UUID.fromString("6e0db5e2-318a-4a78-8162-ad88c6ae4b07");

    private static final UUID ON_COPY_IMAGE_SCHEMA_ID = UUID.fromString("9fe6e706-2442-455b-8c7e-384d371560c1");
    private static final UUID ON_CREATE_IMAGE_SCHEMA_ID = UUID.fromString("dfb67bd7-2e6a-4fd0-b05d-b34b916ea6cf");
    private static final UUID ON_DELETE_IMAGE_SCHEMA_ID = UUID.fromString("9e2f9bb9-b614-4674-b3a6-0474aefa961f");
    private static final UUID ON_GET_IMAGE_SCHEMA_ID = UUID.fromString("9ec1280e-a298-4c8b-b0fd-35383f7b5424");
    private static final UUID ON_PUT_IMAGE_SCHEMA_ID = UUID.fromString("f48fa894-a200-4aa8-a7d4-22ea21cfd008");

    private static final BinaryPacketIQSerializer IQ_COPY_IMAGE_SERIALIZER = CopyImageIQ.createSerializer(COPY_IMAGE_SCHEMA_ID, 2);
    private static final BinaryPacketIQSerializer IQ_CREATE_IMAGE_SERIALIZER = CreateImageIQ.createSerializer(CREATE_IMAGE_SCHEMA_ID, 2);
    private static final BinaryPacketIQSerializer IQ_DELETE_IMAGE_SERIALIZER = DeleteImageIQ.createSerializer(DELETE_IMAGE_SCHEMA_ID, 1);
    private static final BinaryPacketIQSerializer IQ_GET_IMAGE_SERIALIZER = GetImageIQ.createSerializer(GET_IMAGE_SCHEMA_ID, 1);
    private static final BinaryPacketIQSerializer IQ_PUT_IMAGE_SERIALIZER = PutImageIQ.createSerializer(PUT_IMAGE_SCHEMA_ID, 1);

    private static final BinaryPacketIQSerializer IQ_ON_COPY_IMAGE_SERIALIZER = OnCopyImageIQ.createSerializer(ON_COPY_IMAGE_SCHEMA_ID, 1);
    private static final BinaryPacketIQSerializer IQ_ON_CREATE_IMAGE_SERIALIZER = OnCreateImageIQ.createSerializer(ON_CREATE_IMAGE_SCHEMA_ID, 1);
    private static final BinaryPacketIQSerializer IQ_ON_DELETE_IMAGE_SERIALIZER = OnDeleteImageIQ.createSerializer(ON_DELETE_IMAGE_SCHEMA_ID, 1);
    private static final BinaryPacketIQSerializer IQ_ON_GET_IMAGE_SERIALIZER = OnGetImageIQ.createSerializer(ON_GET_IMAGE_SCHEMA_ID, 1);
    private static final BinaryPacketIQSerializer IQ_ON_PUT_IMAGE_SERIALIZER = OnPutImageIQ.createSerializer(ON_PUT_IMAGE_SCHEMA_ID, 1);

    // Send 2 PutImageIQ and queue the others until we get a response and then proceed with sending more.
    // - if the value is too big, this delays the execution of other operations (creation and update of twincode),
    // - if the value is too small (min is 1), sending the image will take more time.
    // 2 seems to give a good balance between the two.
    private static final int MAX_SEND_IMAGE_IQ = 2;

    // Delay before retrying an upload after the server reported an error and maximum number of
    // consecutive errors before giving up until the next sign in.
    private static final long UPLOAD_RETRY_DELAY = 30 * 1000L;
    private static final int MAX_UPLOAD_ERRORS = 3;

    private static final long MAX_IMAGE_SIZE = 4 * 1024 * 1024; // 4Mb PNG/JPG file max

    static class PendingRequest {

    }

    static class GetImagePendingRequest extends PendingRequest {
        @NonNull
        final ImageId imageId;
        @NonNull
        final UUID imagePublicId;
        @NonNull
        final Kind kind;
        @NonNull
        final ImageInfo.Status status;
        @Nullable
        byte[] imageReceived;
        @NonNull
        final Consumer<Bitmap> consumer;
        GetImagePendingRequest nextRequest;

        GetImagePendingRequest(@NonNull ImageId imageId, @NonNull UUID imagePublicId,
                               @NonNull Kind kind, @NonNull Consumer<Bitmap> consumer) {

            this.imageId = imageId;
            this.imagePublicId = imagePublicId;
            this.kind = kind;
            this.status = ImageInfo.Status.REMOTE;
            this.consumer = consumer;
            this.nextRequest = null;
        }

        void dispatch(@NonNull ErrorCode errorCode, @Nullable Bitmap image) {
            GetImagePendingRequest request = this;
            do {
                request.consumer.onGet(errorCode, image);
                request = request.nextRequest;
            } while (request != null);
        }
    }

    static final class CreateImagePendingRequest extends PendingRequest {
        @NonNull
        final Consumer<ExportedImageId> consumer;
        @Nullable
        final File imagePath;
        @Nullable
        final File imageLargePath;
        @NonNull
        final byte[] thumbnailData;
        @NonNull
        final byte[] imageShas;
        final long total1Length;
        final long total2Length;

        CreateImagePendingRequest(@Nullable File imagePath, @Nullable File imageLargePath, @NonNull byte[] thumbnailData,
                                  @NonNull byte[] thumbnailSha, @Nullable byte[] imageSha, @Nullable byte[] largeImageSha,
                                  long total1Length, long total2Length, @NonNull Consumer<ExportedImageId> consumer) {
            this.imagePath = imagePath;
            this.imageLargePath = imageLargePath;
            this.thumbnailData = thumbnailData;
            this.total1Length = total1Length;
            this.total2Length = total2Length;
            this.consumer = consumer;

            int len = thumbnailSha.length + (imageSha == null ? 0 : imageSha.length) + (largeImageSha == null ? 0 : largeImageSha.length);
            this.imageShas = new byte[len];
            System.arraycopy(thumbnailSha, 0, this.imageShas, 0, thumbnailSha.length);
            if (imageSha != null) {
                System.arraycopy(imageSha, 0, this.imageShas, thumbnailSha.length, imageSha.length);
                if (largeImageSha != null) {
                    System.arraycopy(largeImageSha, 0, this.imageShas, thumbnailSha.length + imageSha.length, largeImageSha.length);
                }
            }
        }
    }

    static final class CopyImagePendingRequest extends PendingRequest {
        @NonNull
        final ImageId imageId;
        @NonNull
        final Consumer<ExportedImageId> consumer;

        CopyImagePendingRequest(@NonNull ImageId imageId, @NonNull Consumer<ExportedImageId> consumer) {

            this.imageId = imageId;
            this.consumer = consumer;
        }
    }

    static final class DeleteImagePendingRequest extends PendingRequest {
        @NonNull
        final ImageId imageId;
        @NonNull
        final UUID imagePublicId;
        @NonNull
        final Consumer<ImageId> consumer;

        DeleteImagePendingRequest(@NonNull ImageId imageId, @NonNull UUID imagePublicId, @NonNull Consumer<ImageId> consumer) {

            this.imageId = imageId;
            this.imagePublicId = imagePublicId;
            this.consumer = consumer;
        }
    }

    static final class UploadImagePendingRequest extends PendingRequest {
        @NonNull
        final ImageId imageId;
        @NonNull
        final Kind kind;
        final long length;
        final List<PutImageIQ> queue;
        long sendCount;

        UploadImagePendingRequest(@NonNull ImageId imageId, @NonNull Kind kind, long length) {

            this.imageId = imageId;
            this.kind = kind;
            this.length = length;
            this.queue = new ArrayList<>();
            this.sendCount = 0;
        }
    }

    private final ImageServiceProvider mServiceProvider;
    @SuppressLint("UseSparseArrays")
    private final HashMap<Long, PendingRequest> mPendingRequests = new HashMap<>();
    @NonNull
    private final File mCacheDir;
    @NonNull
    private final File mLocalImagesDir;
    @NonNull
    private final File mRestoredCacheDir;
    @NonNull
    private final File mRestoredImagesDir;

    private static final int MAX_ENTRIES = 1024;
    private static final int MAX_LARGE_ENTRIES = 4;
    private static final String CACHE_NAME = "images";

    @NonNull
    private final LruCache<ImageId, WeakReference<Bitmap>> mImageCache = new LruCache<>(MAX_LARGE_ENTRIES);
    @NonNull
    private final LruCache<ImageId, WeakReference<Bitmap>> mThumbnailCache = new LruCache<>(MAX_ENTRIES);
    @NonNull
    private final ImageTools mImageTools;
    // Upload scheduling state protected by `this`.
    @Nullable
    private JobService.Job mUploadJob;
    private int mUploadChunkSize;
    private boolean mCheckUpload;
    private int mUploadErrorCount;
    // Current upload protected by mPendingRequests.
    @Nullable
    private UploadImagePendingRequest mUploadRequest;

    public ImageServiceImpl(@NonNull TwinlifeImpl twinlifeImpl, @NonNull Connection connection,
                            @NonNull ImageTools imageTools) {

        super(twinlifeImpl, connection);

        if (Decoder.MAX_DATA_LENGTH < MAX_IMAGE_SIZE || Decoder.MAX_DATA_LENGTH < DEFAULT_CHUNK_SIZE) {
            throw new IllegalArgumentException("");
        }
        setServiceConfiguration(new ImageServiceConfiguration());
        mServiceProvider = new ImageServiceProvider(this, twinlifeImpl.getDatabaseService());
        mCacheDir = new File(twinlifeImpl.getCacheDir(), CACHE_NAME);
        mLocalImagesDir = new File(twinlifeImpl.getFilesDir(), Twinlife.LOCAL_IMAGES_DIR);
        mRestoredImagesDir = new File(twinlifeImpl.getFilesDir(), Twinlife.RESTORED_IMAGES_DIR);
        mRestoredCacheDir = new File(twinlifeImpl.getCacheDir(), Twinlife.RESTORED_CACHE_DIR);
        mImageTools = imageTools;
        mUploadChunkSize = DEFAULT_CHUNK_SIZE;
        mCheckUpload = true;

        SerializerFactoryImpl serializerFactory = mTwinlifeImpl.getSerializerFactoryImpl();
        serializerFactory.addSerializer(IQ_CREATE_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_ON_CREATE_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_GET_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_ON_GET_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_COPY_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_ON_COPY_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_DELETE_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_ON_DELETE_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_PUT_IMAGE_SERIALIZER);
        serializerFactory.addSerializer(IQ_ON_PUT_IMAGE_SERIALIZER);

        // Register the binary IQ handlers for the responses.
        connection.addPacketListener(IQ_ON_CREATE_IMAGE_SERIALIZER, this::onCreateImage);
        connection.addPacketListener(IQ_ON_GET_IMAGE_SERIALIZER, this::onGetImage);
        connection.addPacketListener(IQ_ON_COPY_IMAGE_SERIALIZER, this::onCopyImage);
        connection.addPacketListener(IQ_ON_DELETE_IMAGE_SERIALIZER, this::onDeleteImage);
        connection.addPacketListener(IQ_ON_PUT_IMAGE_SERIALIZER, this::onPutImage);
    }

    //
    // Override BaseServiceImpl methods
    //

    @Override
    public void addServiceObserver(@NonNull BaseService.ServiceObserver serviceObserver) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addServiceObserver serviceObserver=" + serviceObserver);
        }
    }

    @Override
    public void configure(@NonNull BaseServiceConfiguration baseServiceConfiguration) {
        if (DEBUG) {
            Log.d(LOG_TAG, "configure: baseServiceConfiguration=" + baseServiceConfiguration);
        }

        if (!(baseServiceConfiguration instanceof ImageServiceConfiguration)) {
            setConfigured(false);

            return;
        }
        ImageServiceConfiguration imageServiceConfiguration = new ImageServiceConfiguration();

        setServiceConfiguration(imageServiceConfiguration);
        setServiceOn(baseServiceConfiguration.serviceOn);
        setConfigured(true);
    }

    @Override
    public void onSignIn() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSignIn");
        }

        super.onSignIn();

        synchronized (this) {
            mUploadErrorCount = 0;
            if (mCheckUpload) {
                if (mUploadJob != null) {
                    mUploadJob.cancel();
                }
                mUploadJob = mJobService.scheduleJob("uploadImages", this::backgroundUpload, JobService.Priority.UPDATE);
            }
        }
    }

    @AnyThread
    @Nullable
    @Override
    public Bitmap getCachedImage(@NonNull ImageId imageId, @NonNull Kind kind) {
        WeakReference<Bitmap> cachedImage;
        if (kind == Kind.THUMBNAIL) {
            cachedImage = mThumbnailCache.get(imageId);
        } else {
            cachedImage = mImageCache.get(imageId);
        }

        if (cachedImage != null) {
            return cachedImage.get();
        }

        return null;
    }
    /**
     * Get the image identified by the UUID from the local cache.  If the image is not found
     * locally, it is necessary to call getImage and the image will be loaded asynchronously.
     *
     * @param imageId the image identifier.
     * @param kind    the image to retrieve between thumbnail or normal.
     * @return the cached image bitmap or null.
     */
    @WorkerThread
    @Nullable
    @Override
    public Bitmap getImage(@NonNull ImageId imageId, @NonNull ImageService.Kind kind) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getImage: imageId=" + imageId + " kind=" + kind);
        }

        // Look at the cache first if the image was already loaded.
        final Bitmap cachedImage = getCachedImage(imageId, kind);
        if (cachedImage != null) {
            return cachedImage;
        }

        final ImageInfo info = mServiceProvider.loadImage(imageId);
        if (info == null || info.imageId == null) {
            return null;
        }

        if (kind == Kind.THUMBNAIL) {
            // Look in the database if the image was already loaded.
            if (info.data != null) {
                Bitmap image = BitmapFactory.decodeByteArray(info.data, 0, info.data.length);
                if (image != null) {
                    mThumbnailCache.put(imageId, new WeakReference<>(image));
                }
                return image;
            }
        } else {
            // Look in the database if the image is known.
            if (info.status == ImageInfo.Status.MISSING) {
                return null;
            }

            File imagePath;
            final UUID uuid = info.copiedImageId != null ? info.copiedImageId : info.imageId;
            if (info.status == ImageInfo.Status.LOCALE) {
                imagePath = getLocalImagePath(uuid);
                if (!imagePath.exists()) {
                    // Old versions were saving local images in the Cache, check if the local image
                    // was present in the cache and move it to the new location.
                    File oldImagePath = getCachedImagePath(info.imageId, kind);
                    if (!oldImagePath.exists()) {
                        return null;
                    }
                    if (!mLocalImagesDir.exists() && !mLocalImagesDir.mkdirs()) {
                        Logger.warn("image", "creation of " + mLocalImagesDir + " failed");
                    }
                    if (!oldImagePath.renameTo(imagePath)) {
                        Logger.warn("image", "cannot move image");
                        return null;
                    }
                }
            } else {
                imagePath = getCachedImagePath(uuid, kind);
                // If the large image does not exist, try to look for the normal image size.
                if (kind == Kind.LARGE && !imagePath.exists()) {
                    imagePath = getCachedImagePath(uuid, Kind.NORMAL);
                }
                if (!imagePath.exists()) {
                    return null;
                }
            }
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = false;
                Bitmap image = BitmapFactory.decodeFile(imagePath.getPath(), opts);
                if (image != null) {
                    mImageCache.put(imageId, new WeakReference<>(image));
                    return image;
                }
            } catch (Throwable throwable) {
                if (Logger.ERROR) {
                    Logger.exception(LOG_TAG, throwable,"getCachedImage", throwable.getMessage());
                }

                // the image cannot be decoded on this device - return thumbnail if available
                return getImage(imageId, Kind.THUMBNAIL);
            }
        }
        return null;
    }

    /**
     * Get the image identified by the UUID and call the consumer onGet operation with it.
     * If the image is not found locally, download it from the server.
     * When the image info was not found, or its status is MISSING, the onGet() receives the ITEM_NOT_FOUND error and a null image.
     *
     * @param imageId  the image identifier.
     * @param kind     the image to retrieve between thumbnail or normal.
     * @param consumer the consumer handler.
     */
    @Override
    public void getImageFromServer(@NonNull ImageId imageId, @NonNull ImageService.Kind kind, @NonNull Consumer<Bitmap> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getImageFromServer: imageId=" + imageId + " kind=" + kind);
        }

        // Look at the cache first if the image was already loaded.
        final Bitmap cachedImage = getCachedImage(imageId, kind);
        if (cachedImage != null) {
            consumer.onGet(ErrorCode.SUCCESS, cachedImage);
            return;
        }

        final ImageInfo info = mServiceProvider.loadImage(imageId);
        if (info == null || info.imageId == null) {
            consumer.onGet(ErrorCode.ITEM_NOT_FOUND, null);
            return;
        }

        if (kind == Kind.THUMBNAIL) {
            // Look in the database if the image was already loaded.
            if (info.data != null) {
                Bitmap image = BitmapFactory.decodeByteArray(info.data, 0, info.data.length);
                if (image != null) {
                    mThumbnailCache.put(imageId, new WeakReference<>(image));
                    consumer.onGet(ErrorCode.SUCCESS, image);
                    return;
                }
                consumer.onGet(ErrorCode.NO_STORAGE_SPACE, null);
                return;
            }

            // The server already told us that this image does not exist.
            if (info.status == ImageInfo.Status.MISSING) {
                consumer.onGet(ErrorCode.ITEM_NOT_FOUND, null);
                return;
            }

        } else {
            if (info.status == ImageInfo.Status.MISSING) {
                consumer.onGet(ErrorCode.ITEM_NOT_FOUND, null);
                return;
            }

            File imagePath;
            final UUID uuid = info.copiedImageId != null ? info.copiedImageId : info.imageId;
            if (info.status == ImageInfo.Status.LOCALE) {
                imagePath = getLocalImagePath(uuid);
                if (!imagePath.exists()) {
                    // Old versions were saving local images in the Cache, check if the local image
                    // was present in the cache and move it to the new location.
                    File oldImagePath = getCachedImagePath(info.imageId, kind);
                    if (!oldImagePath.exists()) {
                        consumer.onGet(ErrorCode.ITEM_NOT_FOUND, null);
                        return;
                    }
                    if (!mLocalImagesDir.exists() && !mLocalImagesDir.mkdirs()) {
                        Logger.warn("image", "creation of " + mLocalImagesDir + " failed");
                    }
                    if (!oldImagePath.renameTo(imagePath)) {
                        Logger.warn("image", "cannot move image");
                        consumer.onGet(ErrorCode.ITEM_NOT_FOUND, null);
                        return;
                    }
                }
            } else {
                imagePath = getCachedImagePath(uuid, kind);
                // If the large image does not exist, try to look for the normal image size.
                if (kind == Kind.LARGE && !imagePath.exists()) {
                    imagePath = getCachedImagePath(uuid, Kind.NORMAL);
                }
            }
            if (imagePath.exists()) {
                try {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = false;
                    Bitmap image = BitmapFactory.decodeFile(imagePath.getPath(), opts);
                    if (image != null) {
                        mImageCache.put(imageId, new WeakReference<>(image));
                        consumer.onGet(ErrorCode.SUCCESS, image);
                        return;
                    }
                } catch (Throwable throwable) {
                    if (Logger.ERROR) {
                        Logger.exception(LOG_TAG, throwable, "getCachedImage", throwable.getMessage());
                    }

                    // the image cannot be decoded on this device - return thumbnail if available
                    getImageFromServer(imageId, Kind.THUMBNAIL, consumer);
                    return;
                }
            }
        }

        // Get the image from the server.
        long requestId = newRequestId();
        GetImageIQ getImageIQ = new GetImageIQ(IQ_GET_IMAGE_SERIALIZER, requestId, info.imageId, kind);

        GetImagePendingRequest request = new GetImagePendingRequest(imageId, info.imageId, kind, consumer);
        synchronized (mPendingRequests) {
            // Look for the pending requests and if we are already asking for this same image
            // don't make a new request to the server but keep it in the chain.
            for (PendingRequest pendingRequest : mPendingRequests.values()) {
                if (pendingRequest instanceof GetImagePendingRequest) {
                    GetImagePendingRequest imagePendingRequest = (GetImagePendingRequest) pendingRequest;
                    if (imagePendingRequest.kind == kind && imageId.equals(imagePendingRequest.imageId)) {
                        request.nextRequest = imagePendingRequest.nextRequest;
                        imagePendingRequest.nextRequest = request;
                        return;
                    }
                }
            }
            mPendingRequests.put(requestId, request);
        }
        sendDataPacket(getImageIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Nullable
    public ImageInfo getImageInfo(@NonNull ImageId imageId) {
        return mServiceProvider.loadImage(imageId);
    }

    /**
     * Read the image data from the local image file or from the image cache.  This does not
     * access the database.
     *
     * @param imageId the public image identifier.
     * @return the image data or null if the image file is not available.
     */
    @Nullable
    public byte[] readLocalImageData(@NonNull UUID imageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "readLocalImageData: imageId=" + imageId);
        }

        File path = getLocalImagePath(imageId);
        if (!path.exists()) {
            path = getCachedImagePath(imageId, Kind.NORMAL);
            if (!path.exists()) {
                return null;
            }
        }

        try (FileInputStream input = new FileInputStream(path)) {
            final byte[] data = new byte[(int) path.length()];
            int offset = 0;
            while (offset < data.length) {
                final int count = input.read(data, offset, data.length - offset);
                if (count <= 0) {
                    break;
                }
                offset += count;
            }
            return offset == data.length ? data : Arrays.copyOf(data, offset);

        } catch (IOException exception) {
            if (Logger.ERROR) {
                Logger.exception(LOG_TAG, exception, "Could not read image ", path);
            }
            return null;
        }
    }

    /**
     * Create an image identifier associated with the given image and its thumbnail.
     * The image can be retrieved through `getImage`.  Once the image is saved and an identifier
     * allocated, the consumer onGet operation is called with the new image identifier.
     *
     * @param imagePath the path to the file holding the image.
     * @param thumbnail the thumbnail image bitmap.
     * @param consumer  the consumer handler.
     */
    @Override
    public void createImage(@Nullable File imagePath, @NonNull Bitmap thumbnail, @NonNull Consumer<ExportedImageId> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createImage: imagePath=" + imagePath + " thumbnail=" + thumbnail);
        }

        File largeFile = null;
        File normalFile = null;

        if (imagePath != null) {
            ExportedImageId tempId = new ExportedImageId(0, UUID.randomUUID());
            normalFile = getCachedImagePath(tempId.getExportedId(), Kind.NORMAL);
            boolean scaled = false;
            try {
                scaled = mImageTools.copyImage(imagePath, normalFile, NORMAL_IMAGE_WIDTH, NORMAL_IMAGE_HEIGHT, false);
                if (normalFile.length() > MAX_IMAGE_SIZE) {
                    mTwinlifeImpl.assertion(ImageAssertPoint.COPY_IMAGE, AssertPoint.createLength(normalFile.length()));

                    Utils.deleteFile(LOG_TAG, normalFile);
                    normalFile = null;
                }
            } catch (Exception exception) {
                if (Logger.ERROR) {
                    Logger.exception(LOG_TAG, exception, "copyImage 1", exception.getMessage());
                }
                normalFile = null;
            }
            if (scaled && normalFile != null && imagePath.length() < MAX_IMAGE_SIZE) {
                try {
                    largeFile = getCachedImagePath(tempId.getExportedId(), Kind.LARGE);
                    mImageTools.copyImage(imagePath, largeFile, LARGE_IMAGE_WIDTH, LARGE_IMAGE_HEIGHT, false);
                    if (largeFile.length() > MAX_IMAGE_SIZE) {
                        mTwinlifeImpl.assertion(ImageAssertPoint.COPY_IMAGE, AssertPoint.createLength(largeFile.length()));

                        Utils.deleteFile(LOG_TAG, largeFile);
                        largeFile = null;
                    }
                } catch (Exception exception) {
                    if (Logger.ERROR) {
                        Logger.exception(LOG_TAG, exception, "copyImage 2", exception.getMessage());
                    }
                    largeFile = null;
                }
            }
        }

        byte[] imageSha;
        byte[] largeImageSha;
        long total1Length;
        long total2Length;

        if (normalFile != null) {
            imageSha = computeFileSHA256(normalFile);
            total1Length = normalFile.length();
        } else {
            imageSha = null;
            total1Length = 0;
        }

        if (largeFile != null) {
            largeImageSha = computeFileSHA256(largeFile);
            total2Length = largeFile.length();
        } else {
            largeImageSha = null;
            total2Length = 0;
        }

        byte[] thumbnailData = mImageTools.getImageData(thumbnail);
        byte[] thumbnailSha = computeSHA256(thumbnailData);
        if (thumbnailSha == null) {
            // Delete the temporary image files when the creation failed.
            deleteTemporaryFiles(normalFile, largeFile);
            consumer.onGet(ErrorCode.NO_STORAGE_SPACE, null);
            return;
        }

        // Create the image on the server.
        long requestId = newRequestId();
        CreateImageIQ createImageIQ = new CreateImageIQ(IQ_CREATE_IMAGE_SERIALIZER, requestId, thumbnailSha, imageSha, largeImageSha, thumbnailData);

        CreateImagePendingRequest request = new CreateImagePendingRequest(normalFile, largeFile, thumbnailData,
                thumbnailSha, imageSha, largeImageSha, total1Length, total2Length, consumer);
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, request);
        }
        sendDataPacket(createImageIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * Store locally an image that can be retrieved with getImage and the given image id.
     *
     * @param imagePath the path to the file holding the image.
     * @param thumbnail the thumbnail image bitmap.
     * @param consumer  the consumer handler.
     */
    @Override
    public void createLocalImage(@Nullable File imagePath, @NonNull Bitmap thumbnail, @NonNull Consumer<ExportedImageId> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "createLocalImage: imagePath=" + imagePath + " thumbnail=" + thumbnail);
        }

        final byte[] thumbnailData = mImageTools.getImageData(thumbnail);

        final ExportedImageId imageId = mServiceProvider.createImage(UUID.randomUUID(), true, thumbnailData,
                new byte[] {}, 0, 0);
        if (imageId == null) {
            // Delete the image file when the creation failed.
            if (imagePath != null) {
                Utils.deleteFile("image", imagePath);
            }
            consumer.onGet(ErrorCode.NO_STORAGE_SPACE, null);
        } else {
            if (imagePath != null) {
                final File saveImagePath = getLocalImagePath(imageId.getExportedId());
                try {
                    mImageTools.copyImage(imagePath, saveImagePath, LOCAL_IMAGE_WIDTH, LOCAL_IMAGE_HEIGHT, true);

                } catch (Exception exception) {
                    if (Logger.ERROR) {
                        Logger.exception(LOG_TAG, exception, "createLocalImage 1", exception.getMessage());
                    }
                    consumer.onGet(ErrorCode.NO_STORAGE_SPACE, null);
                    return;
                }
                Utils.deleteFile("image", imagePath);
            }
            consumer.onGet(ErrorCode.SUCCESS, imageId);
        }
    }

    @Nullable
    public ExportedImageId restoreLocalImage(@NonNull UUID imageId, boolean locale, @Nullable File imagePath, @Nullable Bitmap thumbnail) {
        if (DEBUG) {
            Log.d(LOG_TAG, "restoreLocalImage: imageId=" + imageId + " imagePath=" + imagePath + " thumbnail=" + thumbnail);
        }

        final byte[] thumbnailData = thumbnail != null ? mImageTools.getImageData(thumbnail) : null;

        final ExportedImageId exportedImageId = mServiceProvider.createImage(imageId, locale, thumbnailData,
                new byte[]{}, 0, 0);
        if (exportedImageId != null && imagePath != null) {
            File restoredImagePath = getRestoredImagePath(imageId, locale);
            if (restoredImagePath.getParentFile() != null && !restoredImagePath.getParentFile().exists()) {
                restoredImagePath.getParentFile().mkdirs();
            }

            try {
                mImageTools.copyImage(imagePath, restoredImagePath, LOCAL_IMAGE_WIDTH, LOCAL_IMAGE_HEIGHT, true);
                imagePath.delete();
            } catch (IOException e) {
                if (Logger.ERROR) {
                    Logger.exception(LOG_TAG, e, "Could not copy restored image ", imageId, e.getMessage());
                }
                return null;
            }
        }

        return exportedImageId;
    }

    public ErrorCode commitRestoredImages() {
        if (DEBUG) {
            Log.d(LOG_TAG, "commitRestoredImages");
        }

        if (mRestoredImagesDir.exists()) {
            // The current local images are replaced by the restored ones: the directory must be
            // removed with its content, File.delete() does nothing on a non-empty directory.
            if (mLocalImagesDir.exists() && !Utils.deleteDirectory(mLocalImagesDir)) {
                Log.e(LOG_TAG, "Could not delete " + mLocalImagesDir);
                return ErrorCode.NO_STORAGE_SPACE;
            }
            final File parentDir = mLocalImagesDir.getParentFile();
            if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                Log.e(LOG_TAG, "Could not create " + parentDir);
                return ErrorCode.NO_STORAGE_SPACE;
            }
            if (!mRestoredImagesDir.renameTo(mLocalImagesDir)) {
                Log.e(LOG_TAG, "Could not move " + mRestoredImagesDir + " to " + mLocalImagesDir);
                return ErrorCode.NO_STORAGE_SPACE;
            }
        }

        final File[] restoredImages = mRestoredCacheDir.listFiles();
        if (restoredImages == null || restoredImages.length == 0) {
            if (DEBUG) {
                Log.d(LOG_TAG, "No restored images in cache directory");
            }
            Utils.deleteFile(LOG_TAG, mRestoredCacheDir);
            return ErrorCode.SUCCESS;
        }

        if (!mCacheDir.exists() && !mCacheDir.mkdirs()) {
            Log.e(LOG_TAG, "Could not create " + mCacheDir);
            return ErrorCode.NO_STORAGE_SPACE;
        }
        for (File file : restoredImages) {
            final File dest = new File(mCacheDir, file.getName());
            Utils.deleteFile(LOG_TAG, dest);
            if (!file.renameTo(dest)) {
                Log.e(LOG_TAG, "Could not move " + file + " to " + dest);
                return ErrorCode.NO_STORAGE_SPACE;
            }
        }
        Utils.deleteFile(LOG_TAG, mRestoredCacheDir);

        return ErrorCode.SUCCESS;
    }

    /**
     * Create a copy of an existing image.  Once the server has copied the image and allocated
     * a new image identifier, the consumer onGet operation is called with the new identifier.
     * When the image identified was not found, the onGet operation receives the ITEM_NOT_FOUND
     * error and a null identifier.
     *
     * @param exportedImageId  the image identifier.
     * @param consumer the consumer handler.
     */
    @Override
    public void copyImage(@NonNull ImageId exportedImageId, @NonNull Consumer<ExportedImageId> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "copyImage: imageId=" + exportedImageId);
        }

        // We must know the original image Id (it can be different than imageId).
        final ImageInfo image = mServiceProvider.loadImage(exportedImageId);
        if (image == null || image.imageId == null) {
            consumer.onGet(ErrorCode.ITEM_NOT_FOUND, null);
            return;
        }

        // This is a local image and the server does not know it, create an image with the bitmap.
        if (image.status == ImageInfo.Status.LOCALE) {
            final byte[] thumbnailSha = image.data != null ? computeSHA256(image.data) : null;
            if (thumbnailSha == null) {
                consumer.onGet(ErrorCode.NO_STORAGE_SPACE, null);
                return;
            }
            final long requestId = newRequestId();
            final CreateImageIQ createImageIQ = new CreateImageIQ(IQ_CREATE_IMAGE_SERIALIZER, requestId, thumbnailSha, null, null, image.data);

            final CreateImagePendingRequest request = new CreateImagePendingRequest(null, null, image.data,
                    thumbnailSha, null, null, 0, 0, consumer);
            synchronized (mPendingRequests) {
                mPendingRequests.put(requestId, request);
            }
            sendDataPacket(createImageIQ, DEFAULT_REQUEST_TIMEOUT);
            return;
        }

        // Now we can ask the server to copy the specified image Id.
        long requestId = newRequestId();
        CopyImageIQ copyImageIQ = new CopyImageIQ(IQ_COPY_IMAGE_SERIALIZER, requestId, image.imageId);

        CopyImagePendingRequest request = new CopyImagePendingRequest(exportedImageId, consumer);
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, request);
        }
        sendDataPacket(copyImageIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * Delete the image identified by the UUID.  The image is first removed from the local
     * cache and if it was created by the current user it is also removed on the server.
     * The onGet operation is called when the image is removed.
     *
     * @param exportedImageId  the image identifier.
     * @param consumer the consumer handler.
     */
    @Override
    public void deleteImage(@NonNull ImageId exportedImageId, @NonNull Consumer<ImageId> consumer) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteImage: imageId=" + exportedImageId);
        }

        final DeleteImageInfo info = mServiceProvider.deleteImage(exportedImageId, true);
        if (info == null) {
            consumer.onGet(ErrorCode.ITEM_NOT_FOUND, exportedImageId);
            return;
        }

        if (info.status == DeleteImageInfo.Status.DELETE_NONE) {
            // We must keep the image data because a copy exist.
            mThumbnailCache.remove(exportedImageId);
            mImageCache.remove(exportedImageId);

            consumer.onGet(ErrorCode.SUCCESS, exportedImageId);
            return;
        }

        if (info.status == DeleteImageInfo.Status.DELETE_LOCAL) {
            // No copy exist, we can remove the image.
            removeCachedImagePath(info.publicId);
            File file = getLocalImagePath(info.publicId);
            Utils.deleteFile(LOG_TAG, file);
            mThumbnailCache.remove(exportedImageId);
            mImageCache.remove(exportedImageId);

            consumer.onGet(ErrorCode.SUCCESS, exportedImageId);
            return;
        }

        final long requestId = newRequestId();
        final DeleteImageIQ deleteImageIQ = new DeleteImageIQ(IQ_DELETE_IMAGE_SERIALIZER, requestId, info.publicId);
        final DeleteImagePendingRequest request = new DeleteImagePendingRequest(exportedImageId, info.publicId, consumer);
        synchronized (mPendingRequests) {
            mPendingRequests.put(requestId, request);
        }
        sendDataPacket(deleteImageIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * Remove the image identified by the UUID from the local cache.
     *
     * @param exportedImageId the image identifier.
     */
    @Override
    public void evictImage(@NonNull ImageId exportedImageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "evictImage: imageId=" + exportedImageId);
        }

        // Remove local images from the database.
        final UUID result = mServiceProvider.evictImage(exportedImageId);
        if (result != null) {
            removeCachedImagePath(result);
        }

        mThumbnailCache.remove(exportedImageId);
        mImageCache.remove(exportedImageId);
    }

    @Override
    @NonNull
    public Map<ImageId, ImageId> listCopiedImages() {
        if (DEBUG) {
            Log.d(LOG_TAG, "listCopiedImages");
        }

        return mServiceProvider.listCopiedImages();
    }

    @Override
    @Nullable
    public ExportedImageId getPublicImageId(@NonNull ImageId exportedImageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getPublicImageId");
        }

        return mServiceProvider.getPublicImageId(exportedImageId);
    }

    @Override
    @Nullable
    public ExportedImageId getImageId(@NonNull UUID exportedImageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getImageId");
        }

        return mServiceProvider.getImageId(exportedImageId);
    }

    @NonNull
    public List<ImageId> getLocalImageInfos() {
        return mServiceProvider.listLocalImages();
    }

    @Override
    public void notifyDeleted(@NonNull ImageId exportedImageId, @NonNull UUID publicImageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "notifyDeleted imageId=" + exportedImageId + " publicImageId=" + publicImageId);
        }

        mTwinlifeExecutor.execute(() -> {
            removeCachedImagePath(publicImageId);

            // Cleanup the cache.
            mThumbnailCache.remove(exportedImageId);
            mImageCache.remove(exportedImageId);
        });
    }

    /**
     * Upload the image file on the server.  The image is sent in chunks with at most MAX_SEND_IMAGE_IQ
     * chunks in flight, the other chunks are queued and sent when a response is received (see onPutImage).
     *
     * @param uploadInfo the upload information.
     * @param file the image file to upload.
     * @param kind the image kind.
     * @param serverChunkSize the chunk size proposed by the server.
     * @return true if the upload was started.
     */
    private boolean uploadImage(@NonNull UploadInfo uploadInfo, @NonNull File file, @NonNull ImageService.Kind kind, int serverChunkSize) {
        if (DEBUG) {
            Log.d(LOG_TAG, "uploadImage: uploadInfo=" + uploadInfo + " file=" + file + " kind=" + kind + " serverChunkSize=" + serverChunkSize);
        }

        final ImageId imageId = new ImageId(uploadInfo.imageId);
        final long length = file.length();
        if (length <= 0) {
            // The file is empty or was removed: there is nothing to upload.
            mServiceProvider.saveRemainUploadSize(imageId, kind, 0);
            return false;
        }

        final long remainSize = mServiceProvider.getUploadRemainSize(imageId, kind);
        final long requestId = newRequestId();
        final UploadImagePendingRequest request = new UploadImagePendingRequest(imageId, kind, length);
        synchronized (mPendingRequests) {
            if (mUploadRequest != null) {
                return true;
            }
            mPendingRequests.put(requestId, request);
            mUploadRequest = request;
        }

        try (FileInputStream fs = new FileInputStream(file)) {
            // Send the image in chunks, we don't wait for server to acknowledge the upload.
            final int chunkSize = computeChunkSize((int) length, serverChunkSize);

            long offset;
            if (remainSize <= 0 || remainSize >= length) {
                offset = 0;
            } else {
                offset = length - remainSize;
                if (fs.skip(offset) != offset) {
                    throw new IOException("skip failed at " + offset);
                }
            }

            boolean sent = false;
            while (offset < length) {
                int size = (int) (length - offset);
                if (size > chunkSize) {
                    size = chunkSize;
                }
                final byte[] data = new byte[size];
                final int ret = fs.read(data, 0, size);
                if (ret <= 0) {
                    break;
                }
                final PutImageIQ iq = new PutImageIQ(IQ_PUT_IMAGE_SERIALIZER, requestId, uploadInfo.imagePublicId, kind, data, 0, offset, ret, length);
                if (DEBUG) {
                    Log.d(LOG_TAG, "uploadImage: imageId=" + uploadInfo.imagePublicId + " file=" + file + " kind=" + kind + " iq=" + iq);
                }
                final boolean queued;
                synchronized (mPendingRequests) {
                    queued = request.sendCount >= MAX_SEND_IMAGE_IQ;
                    if (queued) {
                        request.queue.add(iq);
                    } else {
                        request.sendCount++;
                    }
                }
                if (!queued) {
                    sendDataPacket(iq, DEFAULT_REQUEST_TIMEOUT);
                }
                sent = true;
                offset += ret;
            }
            if (!sent) {
                throw new IOException("cannot read " + file);
            }
            return true;

        } catch (Exception ex) {
            if (Logger.ERROR) {
                Logger.exception(LOG_TAG, ex, "Exception while uploading image: ", ex.getMessage());
            }

            // Release the upload so that it can be retried later.
            synchronized (mPendingRequests) {
                mPendingRequests.remove(requestId);
                if (mUploadRequest == request) {
                    mUploadRequest = null;
                }
            }
            return false;
        }
    }

    /**
     * Response received after create-image operation.
     *
     * @param iq the create-image response.
     */
    private void onCreateImage(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreateImage: iq=" + iq);
        }

        if (!(iq instanceof OnCreateImageIQ)) {
            return;
        }

        receivedIQ(iq.getRequestId());

        final OnCreateImageIQ onCreateImageIQ = (OnCreateImageIQ) iq;
        final long requestId = onCreateImageIQ.getRequestId();

        // Get the pending request or terminate.
        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof CreateImagePendingRequest)) {
            return;
        }

        final CreateImagePendingRequest request = (CreateImagePendingRequest) pendingRequest;
        final ExportedImageId imageId = mServiceProvider.createImage(onCreateImageIQ.imageId, false, request.thumbnailData,
                request.imageShas, request.total1Length, request.total2Length);
        if (imageId == null) {
            // Delete the temporary image files when the creation failed.
            deleteTemporaryFiles(request.imagePath, request.imageLargePath);
            request.consumer.onGet(ErrorCode.NO_STORAGE_SPACE, null);
            return;
        }

        // Save the normal and large images to the cache.
        boolean needUpload = false;
        if (request.imagePath != null) {
            moveTemporaryFile(request.imagePath, getCachedImagePath(imageId.getExportedId(), Kind.NORMAL));
            needUpload = true;
        }
        if (request.imageLargePath != null) {
            moveTemporaryFile(request.imageLargePath, getCachedImagePath(imageId.getExportedId(), Kind.LARGE));
            needUpload = true;
        }

        if (needUpload) {
            synchronized (this) {
                mUploadChunkSize = (int) onCreateImageIQ.chunkSize;
            }
            backgroundUpload();
        }

        request.consumer.onGet(ErrorCode.SUCCESS, imageId);
    }

    /**
     * Response received after get-image operation.
     *
     * @param iq the get-image response.
     */
    private void onGetImage(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onGetImage: iq=" + iq);
        }

        if (!(iq instanceof OnGetImageIQ)) {
            return;
        }

        receivedIQ(iq.getRequestId());

        final OnGetImageIQ onGetImageIQ = (OnGetImageIQ) iq;
        final long requestId = onGetImageIQ.getRequestId();

        // We can receive the image in several chunks, the last one contains the image signature
        // and the pending request is removed only when we get it.
        final boolean lastChunk = onGetImageIQ.imageSha != null;
        final GetImagePendingRequest request;
        synchronized (mPendingRequests) {
            final PendingRequest pendingRequest = lastChunk ? mPendingRequests.remove(requestId) : mPendingRequests.get(requestId);
            if (!(pendingRequest instanceof GetImagePendingRequest)) {
                return;
            }
            request = (GetImagePendingRequest) pendingRequest;
        }

        // Don't accept an image that is too big for us and verify the chunk is within the image.
        final long totalSize = onGetImageIQ.totalSize;
        final byte[] chunk = onGetImageIQ.imageData;
        if (totalSize <= 0 || totalSize > MAX_IMAGE_SIZE || onGetImageIQ.offset < 0 || onGetImageIQ.offset + chunk.length > totalSize) {
            failGetImage(requestId, request, lastChunk, ErrorCode.NO_STORAGE_SPACE);
            return;
        }

        final byte[] imageData;
        if (request.imageReceived == null && lastChunk) {
            // Only one chunk.
            imageData = chunk;

        } else {
            if (request.imageReceived == null) {
                // We received the first chunk, allocate the data buffer.
                try {
                    request.imageReceived = new byte[(int) totalSize];

                } catch (OutOfMemoryError ex) {
                    failGetImage(requestId, request, lastChunk, ErrorCode.NO_STORAGE_SPACE);
                    return;
                }
            } else if (request.imageReceived.length != totalSize) {
                failGetImage(requestId, request, lastChunk, ErrorCode.NO_STORAGE_SPACE);
                return;
            }
            System.arraycopy(chunk, 0, request.imageReceived, (int) onGetImageIQ.offset, chunk.length);
            if (!lastChunk) {
                // Restart timer for next chunk.
                packetTimeout(requestId, DEFAULT_REQUEST_TIMEOUT, true);
                return;
            }
            imageData = request.imageReceived;
        }

        // Check the image signature.
        final byte[] sha256 = computeSHA256(imageData);
        if (!Arrays.equals(sha256, onGetImageIQ.imageSha)) {
            request.dispatch(ErrorCode.NO_STORAGE_SPACE, null);
            return;
        }

        Bitmap image = null;

        // Save the image either in the database or in the cache directory.
        if (request.kind == Kind.THUMBNAIL) {
            boolean updated = mServiceProvider.importImage(request.imageId, request.status, imageData, onGetImageIQ.imageSha);

            image = BitmapFactory.decodeByteArray(imageData, 0, imageData.length);
            if (image == null || !updated) {
                request.dispatch(ErrorCode.NO_STORAGE_SPACE, null);
                return;
            }
            mThumbnailCache.put(request.imageId, new WeakReference<>(image));
        } else {
            File imagePath = getCachedImagePath(request.imagePublicId, request.kind);
            File parentDir = imagePath.getParentFile();
            if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && Logger.ERROR) {
                Logger.error(LOG_TAG, "Cannot create cache directory: ", parentDir);
            }
            try (FileOutputStream out = new FileOutputStream(imagePath)) {
                out.write(imageData, 0, imageData.length);
                image = BitmapFactory.decodeByteArray(imageData, 0, imageData.length);
            } catch (Exception exception) {
                if (Logger.ERROR) {
                    Logger.exception(LOG_TAG, exception, "Cannot save image: ", exception.getMessage());
                }
            }

            if (image == null) {
                request.dispatch(ErrorCode.NO_STORAGE_SPACE, null);
                return;
            }
            mImageCache.put(request.imageId, new WeakReference<>(image));
        }

        request.dispatch(ErrorCode.SUCCESS, image);
    }

    /**
     * Response received after copy-image operation.
     *
     * @param iq the copy-image response.
     */
    private void onCopyImage(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCopyImage: iq=" + iq);
        }

        if (!(iq instanceof OnCopyImageIQ)) {
            return;
        }

        receivedIQ(iq.getRequestId());

        final OnCopyImageIQ onCopyImageIQ = (OnCopyImageIQ) iq;
        final long requestId = onCopyImageIQ.getRequestId();

        // Get the pending request or terminate.
        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof CopyImagePendingRequest)) {
            return;
        }

        final CopyImagePendingRequest request = (CopyImagePendingRequest) pendingRequest;
        final ExportedImageId copiedImageId = mServiceProvider.copyImage(onCopyImageIQ.imageId, request.imageId);
        request.consumer.onGet(copiedImageId != null ? ErrorCode.SUCCESS : ErrorCode.NO_STORAGE_SPACE, copiedImageId);
    }

    /**
     * Response received after delete-image operation.
     *
     * @param iq the delete-image response.
     */
    private void onDeleteImage(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDeleteImage: iq=" + iq);
        }

        if (!(iq instanceof OnDeleteImageIQ)) {
            return;
        }

        receivedIQ(iq.getRequestId());

        final OnDeleteImageIQ onDeleteImageIQ = (OnDeleteImageIQ) iq;
        final long requestId = onDeleteImageIQ.getRequestId();

        // Get the pending request or terminate.
        final PendingRequest pendingRequest;
        synchronized (mPendingRequests) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (!(pendingRequest instanceof DeleteImagePendingRequest)) {
            return;
        }

        deleteLocalImage((DeleteImagePendingRequest) pendingRequest);
    }

    /**
     * Response received after put-image operation (upload of an image chunk).
     *
     * @param iq the put-image response.
     */
    private void onPutImage(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onPutImage: iq=" + iq);
        }

        if (!(iq instanceof OnPutImageIQ)) {
            return;
        }

        receivedIQ(iq.getRequestId());

        final OnPutImageIQ onPutImageIQ = (OnPutImageIQ) iq;
        final long requestId = onPutImageIQ.getRequestId();
        final boolean incomplete = onPutImageIQ.status == OnPutImageIQ.Status.INCOMPLETE;

        // Get the pending request or terminate: the request is identified by its id so that a late
        // response for an aborted upload does not alter the current upload.
        final UploadImagePendingRequest request;
        PutImageIQ nextIQ = null;
        boolean inFlight = false;
        boolean aborted = false;
        synchronized (mPendingRequests) {
            final PendingRequest pendingRequest = mPendingRequests.get(requestId);
            if (!(pendingRequest instanceof UploadImagePendingRequest)) {
                return;
            }
            request = (UploadImagePendingRequest) pendingRequest;
            if (!incomplete) {
                mPendingRequests.remove(requestId);
            } else if (!request.queue.isEmpty()) {
                // Send the next chunk: the number of chunks in flight does not change.
                nextIQ = request.queue.remove(0);
            } else {
                request.sendCount--;
                inFlight = request.sendCount > 0;
                if (!inFlight) {
                    // Every chunk was acknowledged but the server did not report the completion.
                    aborted = true;
                    mPendingRequests.remove(requestId);
                }
            }
            if ((!incomplete || aborted) && mUploadRequest == request) {
                mUploadRequest = null;
            }
        }

        // Record what remains for the upload so that we can recover a partial upload.
        if (onPutImageIQ.status == OnPutImageIQ.Status.ERROR || aborted) {
            mServiceProvider.saveRemainUploadSize(request.imageId, request.kind, request.length);
        } else {
            mServiceProvider.saveRemainUploadSize(request.imageId, request.kind, request.length - onPutImageIQ.offset);
        }

        if (nextIQ != null) {
            sendDataPacket(nextIQ, DEFAULT_REQUEST_TIMEOUT);

        } else if (inFlight) {
            // Restart the timer for the chunks still in flight (receivedIQ() has removed it).
            packetTimeout(requestId, DEFAULT_REQUEST_TIMEOUT, true);

        } else if (onPutImageIQ.status == OnPutImageIQ.Status.COMPLETE) {
            synchronized (this) {
                mUploadErrorCount = 0;
            }
            backgroundUpload();

        } else {
            scheduleUploadRetry();
        }
    }

    //
    // Override BaseServiceImpl methods
    //

    @Override
    protected void onErrorPacket(@NonNull BinaryErrorPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onErrorPacket: iq=" + iq);
        }

        receivedIQ(iq.getRequestId());

        final PendingRequest request;
        final boolean uploadFailed;
        synchronized (mPendingRequests) {
            request = mPendingRequests.remove(iq.getRequestId());
            if (request == null) {
                return;
            }
            uploadFailed = request == mUploadRequest;
            if (uploadFailed) {
                mUploadRequest = null;
            }
        }

        final ErrorCode errorCode = iq.getErrorCode();
        if (request instanceof GetImagePendingRequest) {
            final GetImagePendingRequest imagePendingRequest = (GetImagePendingRequest) request;
            if (errorCode == ErrorCode.ITEM_NOT_FOUND) {
                // Remember that the server does not have this image to avoid asking it again.
                mServiceProvider.setRemoteImageStatus(imagePendingRequest.imageId, ImageInfo.Status.MISSING);
            }
            imagePendingRequest.dispatch(errorCode, null);

        } else if (request instanceof CreateImagePendingRequest) {
            final CreateImagePendingRequest createPendingRequest = (CreateImagePendingRequest) request;
            deleteTemporaryFiles(createPendingRequest.imagePath, createPendingRequest.imageLargePath);
            createPendingRequest.consumer.onGet(errorCode, null);

        } else if (request instanceof CopyImagePendingRequest) {
            ((CopyImagePendingRequest) request).consumer.onGet(errorCode, null);

        } else if (request instanceof DeleteImagePendingRequest) {
            final DeleteImagePendingRequest deletePendingRequest = (DeleteImagePendingRequest) request;
            if (errorCode == ErrorCode.ITEM_NOT_FOUND) {
                // The server does not know the image: remove it locally as if it was deleted.
                deleteLocalImage(deletePendingRequest);
            } else {
                deletePendingRequest.consumer.onGet(errorCode, null);
            }

        } else if (uploadFailed && errorCode != ErrorCode.TWINLIFE_OFFLINE) {
            // The upload is retried when we are connected again, otherwise retry later.
            scheduleUploadRetry();
        }
    }

    //
    // Private Methods
    //

    @Nullable
    UploadInfo getNextUpload() {

        return mServiceProvider.getNextUpload();
    }

    /**
     * Remove the image from the database and the local caches after the server deleted it or
     * reported it does not exist.
     *
     * @param request the delete pending request.
     */
    private void deleteLocalImage(@NonNull DeleteImagePendingRequest request) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteLocalImage: request=" + request.imageId);
        }

        // Remove from the database.
        final DeleteImageInfo info = mServiceProvider.deleteImage(request.imageId, false);
        if (info != null && info.status == DeleteImageInfo.Status.DELETE_LOCAL_REMOTE) {
            removeCachedImagePath(request.imagePublicId);
        }

        // Cleanup the cache.
        mThumbnailCache.remove(request.imageId);
        mImageCache.remove(request.imageId);

        request.consumer.onGet(ErrorCode.SUCCESS, request.imageId);
    }

    /**
     * Upload the next image that must be sent to the server.  Only one image is uploaded at a time,
     * the next upload is started when the current one completes (see onPutImage).
     */
    private void backgroundUpload() {
        if (DEBUG) {
            Log.d(LOG_TAG, "backgroundUpload");
        }

        final int chunkSize;
        synchronized (this) {
            mUploadJob = null;
            chunkSize = mUploadChunkSize;
        }

        long lastImageId = 0;
        while (true) {
            final UploadInfo info = getNextUpload();
            synchronized (this) {
                mCheckUpload = info != null;
            }
            if (info == null) {
                return;
            }
            synchronized (mPendingRequests) {
                if (mUploadRequest != null) {
                    return;
                }
            }

            // Protect against an image that cannot be fixed in the database and would loop forever.
            if (info.imageId == lastImageId) {
                return;
            }
            lastImageId = info.imageId;

            if (info.remainNormalImage > 0) {
                final File imagePath = getCachedImagePath(info.imagePublicId, Kind.NORMAL);
                if (imagePath.exists()) {
                    if (uploadImage(info, imagePath, Kind.NORMAL, chunkSize)) {
                        return;
                    }
                } else {
                    mServiceProvider.saveRemainUploadSize(new ImageId(info.imageId), Kind.NORMAL, 0);
                }
            }

            if (info.remainLargeImage > 0) {
                final File imagePath = getCachedImagePath(info.imagePublicId, Kind.LARGE);
                if (imagePath.exists()) {
                    if (uploadImage(info, imagePath, Kind.LARGE, chunkSize)) {
                        return;
                    }
                } else {
                    mServiceProvider.saveRemainUploadSize(new ImageId(info.imageId), Kind.LARGE, 0);
                }
            }

            // Nothing could be uploaded for this image, look at the next one.
        }
    }

    /**
     * Schedule a new upload attempt after the server reported an error.  After several consecutive
     * errors, the upload is retried only at the next sign in.
     */
    private void scheduleUploadRetry() {
        if (DEBUG) {
            Log.d(LOG_TAG, "scheduleUploadRetry");
        }

        synchronized (this) {
            mUploadErrorCount++;
            if (mUploadErrorCount > MAX_UPLOAD_ERRORS) {
                return;
            }
            if (mUploadJob != null) {
                mUploadJob.cancel();
            }
            mUploadJob = mJobService.scheduleAfter("uploadImages", this::backgroundUpload,
                    System.currentTimeMillis() + UPLOAD_RETRY_DELAY, JobService.Priority.UPDATE);
        }
    }

    /**
     * Report a download error to the consumers and remove the pending request if it is still registered.
     *
     * @param requestId the request id.
     * @param request the pending request.
     * @param removed true if the pending request was already removed.
     * @param errorCode the error to report.
     */
    private void failGetImage(long requestId, @NonNull GetImagePendingRequest request, boolean removed, @NonNull ErrorCode errorCode) {
        if (DEBUG) {
            Log.d(LOG_TAG, "failGetImage: requestId=" + requestId + " errorCode=" + errorCode);
        }

        if (!removed) {
            synchronized (mPendingRequests) {
                mPendingRequests.remove(requestId);
            }
        }
        request.dispatch(errorCode, null);
    }

    /**
     * Move a temporary image file to its final location in the cache (copy and delete when the rename fails).
     *
     * @param source the temporary file.
     * @param destination the destination file.
     */
    private static void moveTemporaryFile(@NonNull File source, @NonNull File destination) {
        if (DEBUG) {
            Log.d(LOG_TAG, "moveTemporaryFile: source=" + source + " destination=" + destination);
        }

        if (!source.renameTo(destination)) {
            if (Utils.copyFile(source, destination) != ErrorCode.SUCCESS && Logger.ERROR) {
                Logger.error(LOG_TAG, "Cannot copy ", source, " to ", destination);
            }
            Utils.deleteFile(LOG_TAG, source);
        }
    }

    private static void deleteTemporaryFiles(@Nullable File normalFile, @Nullable File largeFile) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteTemporaryFiles: normalFile=" + normalFile + " largeFile=" + largeFile);
        }

        if (normalFile != null) {
            Utils.deleteFile(LOG_TAG, normalFile);
        }
        if (largeFile != null) {
            Utils.deleteFile(LOG_TAG, largeFile);
        }
    }

    private void removeCachedImagePath(@NonNull UUID exportedImageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "removeCachedImagePath: imageId=" + exportedImageId);
        }

        File file;

        file = getCachedImagePath(exportedImageId, Kind.NORMAL);
        Utils.deleteFile(LOG_TAG, file);
        file = getCachedImagePath(exportedImageId, Kind.LARGE);
        Utils.deleteFile(LOG_TAG, file);
    }

    @NonNull
    private File getLocalImagePath(@NonNull UUID exportedImageId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getLocalImagePath: imageId=" + exportedImageId);
        }

        // Note: we must use the same format as on iOS: UUID in lower case with .img extension.
        return new File(mLocalImagesDir, exportedImageId + ".img");
    }

    @NonNull
    private File getCachedImagePath(@NonNull UUID exportedImageId, @NonNull ImageService.Kind kind) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getCachedImagePath: imageId=" + exportedImageId + " kind=" + kind);
        }

        switch (kind) {
            case THUMBNAIL:
                return new File(mCacheDir, exportedImageId + "-thumb.jpg");

            case LARGE:
                return new File(mCacheDir, exportedImageId + "-large.jpg");

            case NORMAL:
            default:
                return new File(mCacheDir, exportedImageId + "-normal.jpg");
        }
    }

    @NonNull
    private File getRestoredImagePath(@NonNull UUID exportedImageId, boolean locale) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getRestoredImagePath: exportedImageId=" + exportedImageId + " locale=" + locale);
        }

        if (locale) {
            return new File(mRestoredImagesDir, exportedImageId + ".img");
        } else {
            return new File(mRestoredCacheDir, exportedImageId + "-normal.jpg");
        }
    }

    private byte[] computeFileSHA256(@NonNull File imagePath) {
        try (FileInputStream input = new FileInputStream(imagePath)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            byte[] data = new byte[4096];
            while (true) {
                int count = input.read(data);
                if (count <= 0) {
                    break;
                }
                digest.update(data, 0, count);
            }
            return digest.digest();

        } catch (Exception ex) {
            return null;
        }
    }

    // Be conservative and use a default < 64K.
    private static final int DEFAULT_CHUNK_SIZE = 32768;

    private static int computeChunkSize(int total, int serverChunkSize) {

        // Todo: look at the session to choose a specific chunk for this device/network connection.
        if (serverChunkSize <= 0) {
            serverChunkSize = DEFAULT_CHUNK_SIZE;
        }
        if (total <= 0) {
            return serverChunkSize;
        }

        int defaultChunkCount = (total + serverChunkSize - 1) / serverChunkSize;

        // Make each chunk the same size but aligned on 4 bytes upper boundary.
        int chunkSize = 1 + total / (4 * defaultChunkCount);
        return 4 * chunkSize;
    }

    private byte[] computeSHA256(@NonNull byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(data);

        } catch (Exception ex) {
            return null;
        }
    }

}
