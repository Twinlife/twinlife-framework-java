/*
 *  Copyright (c) 2012-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Tengfei Wang (Tengfei.Wang@twinlife-systems.com)
 *   Zhuoyu Ma (Zhuoyu.Ma@twinlife-systems.com)
 *   Xiaobo Xie (Xiaobo.Xie@twinlife-systems.com)
 *   Chedi Baccari (Chedi.Baccari@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.management;

import android.annotation.SuppressLint;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import android.util.Log;

import org.libwebsockets.ConnectionStats;
import org.twinlife.twinlife.AndroidAssertPoint;
import org.twinlife.twinlife.AssertPoint;
import org.twinlife.twinlife.Consumer;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.ProxyDescriptor;
import org.twinlife.twinlife.Configuration;
import org.twinlife.twinlife.Connection;
import org.twinlife.twinlife.ErrorStats;
import org.twinlife.twinlife.BaseServiceImpl;
import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.ConfigurationService;
import org.twinlife.twinlife.DeviceInfo;
import org.twinlife.twinlife.Hostname;
import org.twinlife.twinlife.JobService;
import org.twinlife.twinlife.ManagementService;
import org.twinlife.twinlife.PackageInfo;
import org.twinlife.twinlife.SNIProxyDescriptor;
import org.twinlife.twinlife.TurnServer;
import org.twinlife.twinlife.TwinlifeAssertPoint;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.account.AccountServiceImpl;
import org.twinlife.twinlife.util.BinaryErrorPacketIQ;
import org.twinlife.twinlife.util.BinaryPacketIQ;
import org.twinlife.twinlife.util.Logger;
import org.twinlife.twinlife.util.Utf8;
import org.twinlife.twinlife.util.Utils;
import org.twinlife.twinlife.util.Version;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;

public class ManagementServiceImpl extends BaseServiceImpl<ManagementService.ServiceObserver> implements ManagementService {
    private static final String LOG_TAG = "ManagementServiceImpl";
    private static final boolean DEBUG = false;

    private static final String HARDWARE_CPU_ABI = "cpu-abi";
    private static final String HARDWARE_DEVICE = "device";
    private static final String HARDWARE_HARDWARE = "hardware";
    private static final String HARDWARE_ID = "id";
    private static final String HARDWARE_MANUFACTURER = "manufacturer";
    private static final String HARDWARE_PRODUCT = "product";

    private static final String SOFTWARE_PACKAGE_NAME = "package";
    private static final String SOFTWARE_INSTALLER = "installer";
    private static final String SOFTWARE_SDK = "sdk";

    private static final String DEVICE_BUCKET = "bucket";
    private static final String DEVICE_CHARGING = "charging";
    private static final String DEVICE_BATTERY = "battery";
    private static final String DEVICE_LOW_RAM = "low-ram";
    private static final String DEVICE_RESTRICTED = "restricted";
    private static final String DEVICE_POWER_WHITE_LIST = "power-white-list";

    private static final String CONNECT_DNS_TIME = "dnsTime";
    private static final String CONNECT_TCP_TIME = "tcpTime";
    private static final String CONNECT_TLS_TIME = "tlsTime";
    private static final String CONNECT_TXN_TIME = "txnTime";

    private static final String DNS_ERROR_COUNTER = "dnsError";
    private static final String TCP_ERROR_COUNTER = "tcpError";
    private static final String TLS_ERROR_COUNTER = "tlsError";
    private static final String TXN_ERROR_COUNTER = "txnError";
    private static final String PROXY_ERROR_COUNTER = "proxyError";
    private static final String TLS_HOST_ERROR_COUNTER = "tlsHostError";
    private static final String TLS_VERIFY_ERROR_COUNTER = "tlsVerifyError";
    private static final String WEBSOCKET_COUNTER = "wsCount";

    private static final String VALIDATE_CONFIGURATION_HARDWARE = "hardware";
    private static final String VALIDATE_CONFIGURATION_SOFTWARE = "software";
    private static final String VALIDATE_CONFIGURATION_POWER_MANAGEMENT = "power-management";
    private static final String VALIDATE_CONFIGURATION_CONNECT_STATS = "connect-stats";
    private static final String VALIDATE_CONFIGURATION_TIMEZONE = "timezone";

    private static final String PREFERENCES = "ManagementService";
    private static final String PREFERENCES_ENVIRONMENT_ID = "EnvironmentId";
    private static final String PREFERENCES_PUSH_NOTIFICATION_TOKEN = "PushNotificationToken";
    private static final String PREFERENCES_PUSH_NOTIFICATION_VARIANT = "PushNotificationVariant";
    // Date of the last successful push token request, number of days with a failed request since then
    // (one failure is counted per day at most) and date of the last failure which was counted.
    private static final String PREFERENCES_PUSH_NOTIFICATION_TOKEN_DATE = "PushNotificationTokenDate";
    private static final String PREFERENCES_PUSH_NOTIFICATION_FAILURE_COUNT = "PushNotificationFailureCount";
    private static final String PREFERENCES_PUSH_NOTIFICATION_FAILURE_DATE = "PushNotificationFailureDate";
    private static final long ONE_DAY = 24L * 3600L * 1000L;
    // Number of days with a failed request before a transient push token failure is reported.
    private static final int PUSH_NOTIFICATION_TRANSIENT_FAILURE_DAYS = 3;

    private static final int MAX_EVENTS = 16;
    private static final int MAX_ASSERTIONS = 16;

    private static final long MIN_UPDATE_TTL = 120; // 2 min (in seconds)

    // Delay before sending again the validate configuration when the response was not received.
    private static final long VALIDATE_RETRY_DELAY = 10 * 1000; // 10s

    // Delay before sending again the update configuration when the response was not received.
    private static final long REFRESH_RETRY_DELAY = 60 * 1000; // 1 min

    private static final UUID VALIDATE_CONFIGURATION_SCHEMA_ID = UUID.fromString("437466BB-B2AC-4A53-9376-BFE263C98220");
    private static final UUID SET_PUSH_TOKEN_SCHEMA_ID = UUID.fromString("3c1115d7-ed74-4445-b689-63e9c10eb50c");
    private static final UUID UPDATE_CONFIGURATION_SCHEMA_ID = UUID.fromString("3b726b45-c3fc-4062-8ecd-0ddab2dd1537");
    private static final UUID LOG_EVENT_SCHEMA_ID = UUID.fromString("a2065d6f-a7aa-43cd-9c0e-030ece70d234");
    private static final UUID ASSERTION_SCHEMA_ID = UUID.fromString("debcf418-2d3d-4477-97e1-8f7b4507ce8a");
    private static final UUID FEEDBACK_SCHEMA_ID = UUID.fromString("B3ED091A-4DB9-4C9B-9501-65F11811738B");

    private static final UUID ON_VALIDATE_CONFIGURATION_SCHEMA_ID = UUID.fromString("A0589646-2B24-4D22-BE5B-6215482C8748");
    private static final UUID ON_SET_PUSH_TOKEN_SCHEMA_ID = UUID.fromString("e7596131-6e4d-47f1-b8a0-c747d3ae70f9");
    private static final UUID ON_UPDATE_CONFIGURATION_SCHEMA_ID = UUID.fromString("2ab7ff5b-3043-4cbb-bb12-dda405fcd285");
    private static final UUID ON_LOG_EVENT_SCHEMA_ID = UUID.fromString("99286975-56dc-40d1-8df5-bce6b9e914f9");
    private static final UUID ON_FEEDBACK_SCHEMA_ID = UUID.fromString("DF59B7F3-D0D3-4A96-9B7A-1671B1627AEF");

    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_VALIDATE_CONFIGURATION_SERIALIZER = ValidateConfigurationIQ.createSerializer(VALIDATE_CONFIGURATION_SCHEMA_ID, 3);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_SET_PUSH_TOKEN_SERIALIZER = SetPushTokenIQ.createSerializer(SET_PUSH_TOKEN_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_UPDATE_CONFIGURATION_SERIALIZER = UpdateConfigurationIQ.createSerializer(UPDATE_CONFIGURATION_SCHEMA_ID, 3);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_LOG_EVENT_SERIALIZER = LogEventIQ.createSerializer(LOG_EVENT_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_FEEDBACK_SERIALIZER = FeedbackIQ.createSerializer(FEEDBACK_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ASSERTION_SERIALIZER = AssertionIQ.createSerializer(ASSERTION_SCHEMA_ID, 1);

    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_VALIDATE_CONFIGURATION_SERIALIZER = OnValidateConfigurationIQ.createSerializer(ON_VALIDATE_CONFIGURATION_SCHEMA_ID, 3);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_UPDATE_CONFIGURATION_SERIALIZER = OnValidateConfigurationIQ.createSerializer(ON_UPDATE_CONFIGURATION_SCHEMA_ID, 3);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_SET_PUSH_TOKEN_SERIALIZER = BinaryPacketIQ.createDefaultSerializer(ON_SET_PUSH_TOKEN_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_LOG_EVENT_SERIALIZER = BinaryPacketIQ.createDefaultSerializer(ON_LOG_EVENT_SCHEMA_ID, 1);
    private static final BinaryPacketIQ.BinaryPacketIQSerializer IQ_ON_FEEDBACK_SERIALIZER = BinaryPacketIQ.createDefaultSerializer(ON_FEEDBACK_SCHEMA_ID, 1);

    static class Event {
        @NonNull
        final String eventId;
        final long timestamp;
        @NonNull
        final Map<String, String> attributes;

        Event(@NonNull String eventId, @NonNull Map<String, String> attributes) {

            this.eventId = eventId;
            this.timestamp = System.currentTimeMillis();
            this.attributes = attributes;
        }
    }

    static class PendingRequest {

        PendingRequest() {
        }
    }

    static class ValidateRequest extends PendingRequest {

        ValidateRequest() {
        }
    }

    static class PushTokenRequest extends PendingRequest {
        @NonNull
        final String variant;
        @NonNull
        final String token;

        PushTokenRequest(@NonNull String variant, @NonNull String token) {
            this.variant = variant;
            this.token = token;
        }
    }

    static class EventsRequest extends PendingRequest {
        @NonNull
        final List<Event> events;

        EventsRequest(@NonNull List<Event> events) {
            this.events = events;
        }
    }

    static class FeedbackRequest extends PendingRequest {
        @NonNull
        final Consumer<Boolean> complete;

        FeedbackRequest(@NonNull Consumer<Boolean> complete) {
            this.complete = complete;
        }
    }

    @Nullable
    private volatile UUID mEnvironmentId;
    // The push notification token and variant are updated together under the service lock.
    @Nullable
    private volatile String mPushNotificationToken;
    @Nullable
    private volatile String mPushNotificationVariant;
    private volatile boolean mSetPushNotificationToken = true;

    // Events waiting to be sent, guarded by itself.
    @NonNull
    private final List<Event> mEvents = new ArrayList<>(MAX_EVENTS);
    // Assertions waiting to be sent, guarded by itself (also guards mAssertionCount and mFirstAssertionTime).
    @NonNull
    private final List<AssertionIQ> mAssertions = new ArrayList<>(MAX_ASSERTIONS);
    // Requests waiting for a server response, guarded by the service lock.
    @SuppressLint("UseSparseArrays")
    @NonNull
    private final HashMap<Long, PendingRequest> mPendingRequests = new HashMap<>();
    @NonNull
    private final UUID mApplicationId;
    @NonNull
    private volatile Configuration mConfiguration;
    // Jobs guarded by the service lock.
    @Nullable
    private JobService.Job mRefreshJob;
    @Nullable
    private JobService.Job mValidateJob;
    private int mAssertionCount;
    private long mFirstAssertionTime;

    public ManagementServiceImpl(@NonNull TwinlifeImpl twinlifeImpl, @NonNull Connection connection,
                                 @NonNull UUID applicationId) {
        super(twinlifeImpl, connection);

        setServiceConfiguration(new ManagementServiceConfiguration());
        mApplicationId = applicationId;
        mAssertionCount = 0;
        mFirstAssertionTime = 0;
        mConfiguration = new Configuration(new TurnServer[]{}, new Hostname[]{}, null);

        mSerializerFactory.addSerializer(IQ_VALIDATE_CONFIGURATION_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_SET_PUSH_TOKEN_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_UPDATE_CONFIGURATION_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_LOG_EVENT_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_FEEDBACK_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_ASSERTION_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_ON_VALIDATE_CONFIGURATION_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_ON_UPDATE_CONFIGURATION_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_ON_SET_PUSH_TOKEN_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_ON_LOG_EVENT_SERIALIZER);
        mSerializerFactory.addSerializer(IQ_ON_FEEDBACK_SERIALIZER);

        // Register the binary IQ handlers for the responses.
        connection.addPacketListener(IQ_ON_VALIDATE_CONFIGURATION_SERIALIZER, this::onValidateConfigurationIQ);
        connection.addPacketListener(IQ_ON_UPDATE_CONFIGURATION_SERIALIZER, this::onUpdateConfigurationIQ);
        connection.addPacketListener(IQ_ON_SET_PUSH_TOKEN_SERIALIZER, this::onSetPushNotificationTokenIQ);
        connection.addPacketListener(IQ_ON_LOG_EVENT_SERIALIZER, this::onLogEventIQ);
        connection.addPacketListener(IQ_ON_FEEDBACK_SERIALIZER, this::onFeedbackIQ);
    }

    @Nullable
    public String getNotificationKey() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getNotificationKey");
        }

        final UUID environmentId = mEnvironmentId;
        if (environmentId != null) {
            try {
                MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
                byte[] hash = messageDigest.digest(Utf8.getBytes(environmentId.toString()));
                return Utils.encodeBase64(hash);

            } catch (Exception exception) {
                if (Logger.ERROR) {
                    Logger.exception(LOG_TAG, exception, "getNotificationKey", exception.getMessage());
                }
            }
        }

        return null;
    }

    //
    // Override BaseServiceImpl methods
    //

    @Override
    public void configure(@NonNull BaseServiceConfiguration baseServiceConfiguration) {
        if (DEBUG) {
            Log.d(LOG_TAG, "configure: baseServiceConfiguration=" + baseServiceConfiguration);
        }

        if (!(baseServiceConfiguration instanceof ManagementServiceConfiguration)) {
            setConfigured(false);

            return;
        }

        ManagementServiceConfiguration managementServiceConfiguration = new ManagementServiceConfiguration();

        setServiceConfiguration(managementServiceConfiguration);
        setServiceOn(true);
        setConfigured(true);
    }

    @Override
    public void onCreate() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreate");
        }

        super.onCreate();

        ConfigurationService configurationService = mTwinlifeImpl.getConfigurationService();
        ConfigurationService.Configuration savedConfig = configurationService.getConfiguration(PREFERENCES);

        // Get the environment from the account service.
        AccountServiceImpl accountServiceImpl = mTwinlifeImpl.getAccountServiceImpl();
        UUID environmentId = accountServiceImpl.getEnvironmentId();
        if (environmentId == null) {

            String value = savedConfig.getString(PREFERENCES_ENVIRONMENT_ID, null);
            environmentId = Utils.UUIDFromString(value);
        }
        mEnvironmentId = environmentId;

        final String pushNotificationToken = savedConfig.getString(PREFERENCES_PUSH_NOTIFICATION_TOKEN, null);
        String pushNotificationVariant = savedConfig.getString(PREFERENCES_PUSH_NOTIFICATION_VARIANT, null);
        if (pushNotificationToken != null && pushNotificationVariant == null) {
            // Older versions saved the token without its variant (Bug #449): Firebase was the only variant.
            pushNotificationVariant = ManagementService.PUSH_NOTIFICATION_FIREBASE_VARIANT;
        }
        synchronized (this) {
            mPushNotificationToken = pushNotificationToken;
            mPushNotificationVariant = pushNotificationVariant;
        }
    }

    @Override
    public void onDisconnect() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDisconnect");
        }

        super.onDisconnect();

        cancelJobs();
    }

    @Override
    public void onSignIn() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSignIn");
        }

        super.onSignIn();

        validateConfiguration(newRequestId());
    }

    @Override
    public void onSignOut() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSignOut");
        }

        // Send the pending events while we are still signed in.
        sendEvents();

        super.onSignOut();

        // Erase the saved push notification token.  The token is kept in memory so that it is
        // sent again with the validate configuration if we sign in again with another account.
        ConfigurationService configurationService = mTwinlifeImpl.getConfigurationService();
        ConfigurationService.Configuration savedConfig = configurationService.getConfiguration(PREFERENCES);
        configurationService.deleteConfiguration(savedConfig);

        mEnvironmentId = null;
        cancelJobs();
    }

    //
    // Implement ManagementService interface
    //

    @NonNull
    private static String getPowerConfiguration(@NonNull DeviceInfo device) {

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(DEVICE_BUCKET);
        stringBuilder.append(":");
        stringBuilder.append(device.getAppStandbyBucket());
        stringBuilder.append(",");
        stringBuilder.append(DEVICE_RESTRICTED);
        stringBuilder.append(":");
        stringBuilder.append(device.isBackgroundRestricted() ? "1" : "0");
        stringBuilder.append(",");
        stringBuilder.append(DEVICE_POWER_WHITE_LIST);
        stringBuilder.append(":");
        stringBuilder.append(device.isIgnoringBatteryOptimizations() ? "1" : "0");
        stringBuilder.append(",");
        stringBuilder.append(DEVICE_LOW_RAM);
        stringBuilder.append(":");
        stringBuilder.append(device.isLowRamDevice() ? "1" : "0");
        stringBuilder.append(",");
        stringBuilder.append(DEVICE_CHARGING);
        stringBuilder.append(":");
        stringBuilder.append(device.isCharging() ? "1" : "0");
        stringBuilder.append(",");
        stringBuilder.append(DEVICE_BATTERY);
        stringBuilder.append(":");
        stringBuilder.append(device.getBatteryLevel());
        stringBuilder.append(",run:");
        stringBuilder.append(device.getBackgroundTime());
        stringBuilder.append(":");
        stringBuilder.append(device.getForegroundTime());
        stringBuilder.append(":");
        stringBuilder.append(device.getAlarmCount());
        stringBuilder.append(":");
        stringBuilder.append(device.getNetworkLockCount());
        stringBuilder.append(":");
        stringBuilder.append(device.getProcessingLockCount());
        stringBuilder.append(":");
        stringBuilder.append(device.getInteractiveLockCount());
        stringBuilder.append(":");
        stringBuilder.append(device.getFCMCount());
        stringBuilder.append(":");
        stringBuilder.append(device.getFCMDowngradeCount());
        stringBuilder.append(":");
        stringBuilder.append(device.getFCMTotalDelay());

        return stringBuilder.toString();
    }

    /**
     * Build the connection statistics string.
     *
     * @param reset true to reset the connection error counters once they are collected.
     * @return the connection statistics or null if there is no connection statistics.
     */
    @Nullable
    private String getConnectConfiguration(boolean reset) {

        ConnectionStats stats = mConnection.getConnectStats();
        if (stats == null) {
            return null;
        }

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(CONNECT_DNS_TIME);
        stringBuilder.append(":");
        stringBuilder.append(stats.dnsTime);
        stringBuilder.append(",");
        stringBuilder.append(CONNECT_TCP_TIME);
        stringBuilder.append(":");
        stringBuilder.append(stats.tcpConnectTime);
        stringBuilder.append(",");
        stringBuilder.append(CONNECT_TLS_TIME);
        stringBuilder.append(":");
        stringBuilder.append(stats.tlsConnectTime);
        stringBuilder.append(",");
        stringBuilder.append(CONNECT_TXN_TIME);
        stringBuilder.append(":");
        stringBuilder.append(stats.txnResponseTime);
        ErrorStats errorStats = mConnection.getErrorStats(reset);
        if (errorStats != null) {
            if (errorStats.dnsErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(DNS_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.dnsErrorCount);
            }
            if (errorStats.tcpErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(TCP_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.tcpErrorCount);
            }
            if (errorStats.tlsErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(TLS_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.tlsErrorCount);
            }
            if (errorStats.txnErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(TXN_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.txnErrorCount);
            }
            if (errorStats.tlsVerifyErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(TLS_VERIFY_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.tlsVerifyErrorCount);
            }
            if (errorStats.tlsHostErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(TLS_HOST_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.tlsHostErrorCount);
            }
            if (errorStats.proxyErrorCount != 0) {
                stringBuilder.append(",");
                stringBuilder.append(PROXY_ERROR_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.proxyErrorCount);
            }
            if (errorStats.createCounter != 0) {
                stringBuilder.append(",");
                stringBuilder.append(WEBSOCKET_COUNTER);
                stringBuilder.append(":");
                stringBuilder.append(errorStats.createCounter);
            }
        }
        stringBuilder.append(",connect:");
        stringBuilder.append(mConnection.getConnectCounter());
        stringBuilder.append(",rtt:");
        stringBuilder.append(mTwinlifeImpl.getEstimatedRTT());
        stringBuilder.append(",drift:");
        stringBuilder.append(mTwinlifeImpl.getServerTimeCorrection());
        final ProxyDescriptor proxy = mConnection.getActiveProxyDescriptor();
        if (proxy != null) {
            stringBuilder.append(",proxy:");
            if (proxy.isUserProxy()) {
                stringBuilder.append("2");
            } else if (proxy instanceof SNIProxyDescriptor) {
                stringBuilder.append("1");
            } else {
                stringBuilder.append("3");
            }
        }

        return stringBuilder.toString();
    }

    @Override
    public void validateConfiguration(long requestId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "validateConfiguration: requestId=" + requestId);
        }

        if (!isServiceOn()) {

            return;
        }

        // Get the environment id from the account service as this is the reference:
        // - If it is known, it means this is an upgrade from an old version and as soon as the
        //   upgrade is finished, the account service will remember the environmentId.
        // - If it does not match, it means this is a re-installation and we got an old environmentId
        //   from the default preferences and we created a new account with its environmentId.
        AccountServiceImpl accountServiceImpl = mTwinlifeImpl.getAccountServiceImpl();
        UUID environmentId = accountServiceImpl.getEnvironmentId();
        if (environmentId == null) {
            environmentId = mEnvironmentId;
        } else {
            mEnvironmentId = environmentId;
        }

        final DeviceInfo device = mJobService.getDeviceInfo(false);
        final Map<String, String> services = mTwinlifeImpl.getTwinlifeConfiguration();
        final Map<String, String> configs = new HashMap<>();

        StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(HARDWARE_CPU_ABI);
        stringBuilder.append(":");
        stringBuilder.append(Build.CPU_ABI);
        if (Build.DEVICE != null) {
            stringBuilder.append(",");
            stringBuilder.append(HARDWARE_DEVICE);
            stringBuilder.append(":");
            stringBuilder.append(Build.DEVICE);
        }
        if (Build.HARDWARE != null) {
            stringBuilder.append(",");
            stringBuilder.append(HARDWARE_HARDWARE);
            stringBuilder.append(":");
            stringBuilder.append(Build.HARDWARE);
        }
        if (Build.ID != null) {
            stringBuilder.append(",");
            stringBuilder.append(HARDWARE_ID);
            stringBuilder.append(":");
            stringBuilder.append(Build.ID);
        }
        if (Build.MANUFACTURER != null) {
            stringBuilder.append(",");
            stringBuilder.append(HARDWARE_MANUFACTURER);
            stringBuilder.append(":");
            stringBuilder.append(Build.MANUFACTURER);
        }
        if (Build.PRODUCT != null) {
            stringBuilder.append(",");
            stringBuilder.append(HARDWARE_PRODUCT);
            stringBuilder.append(":");
            stringBuilder.append(Build.PRODUCT);
        }
        configs.put(VALIDATE_CONFIGURATION_HARDWARE, stringBuilder.toString());

        PackageInfo packageInfo = mTwinlifeImpl.getPackageInfo();
        stringBuilder = new StringBuilder();
        stringBuilder.append(SOFTWARE_PACKAGE_NAME);
        stringBuilder.append(":");
        stringBuilder.append(packageInfo == null ? "" : packageInfo.packageName);
        stringBuilder.append(",");
        stringBuilder.append(SOFTWARE_INSTALLER);
        stringBuilder.append(":");
        String installer = packageInfo == null ? null : packageInfo.installerName;
        if (installer == null) {
            installer = "-";
        }
        stringBuilder.append(installer);
        stringBuilder.append(",");
        stringBuilder.append(SOFTWARE_SDK);
        stringBuilder.append(":");
        stringBuilder.append(Build.VERSION.SDK_INT);

        configs.put(VALIDATE_CONFIGURATION_SOFTWARE, stringBuilder.toString());

        if (BuildConfig.ENABLE_POWER_MANAGEMENT_REPORT) {
            configs.put(VALIDATE_CONFIGURATION_POWER_MANAGEMENT, getPowerConfiguration(device));
        }

        // The connection error counters are reset once they are reported to the server.
        final String connectConfiguration = getConnectConfiguration(true);
        if (connectConfiguration != null) {
             configs.put(VALIDATE_CONFIGURATION_CONNECT_STATS, connectConfiguration);
        }

        // Send the timezone offset in seconds.
        configs.put(VALIDATE_CONFIGURATION_TIMEZONE, String.valueOf(TimeZone.getDefault().getRawOffset() / 1000L));

        // Send the default locale to have the language, country, variant, script and extension.
        final String locale = Locale.getDefault().toString();

        final String pushNotificationToken;
        final String pushNotificationVariant;
        synchronized (this) {
            pushNotificationToken = mPushNotificationToken;
            pushNotificationVariant = pushNotificationToken == null ? null : mPushNotificationVariant;
        }

        ValidateConfigurationIQ iq = new ValidateConfigurationIQ(IQ_VALIDATE_CONFIGURATION_SERIALIZER, requestId,
                mJobService.getState(), environmentId, pushNotificationVariant, pushNotificationToken,
                services, Build.BRAND, Build.MODEL, device.getOsName(), locale, "", configs);

        // Remember the request so that we can send it again if the response is lost.
        synchronized (this) {
            mPendingRequests.put(requestId, new ValidateRequest());
        }
        sendDataPacket(iq, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void updateConfiguration(long requestId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateConfiguration: requestId=" + requestId);
        }

        if (!isServiceOn()) {

            return;
        }

        // The environment is known only after the first validate configuration response.
        final UUID environmentId = mEnvironmentId;
        if (environmentId == null) {

            return;
        }

        UpdateConfigurationIQ updateConfigurationIQ = new UpdateConfigurationIQ(IQ_UPDATE_CONFIGURATION_SERIALIZER, requestId, environmentId);
        sendDataPacket(updateConfigurationIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void setPushNotificationToken(@NonNull String pushNotificationVariant, @NonNull String pushNotificationToken) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setPushNotificationToken: pushNotificationVariant=" + pushNotificationVariant + " pushNotificationToken=" + pushNotificationToken);
        }

        if (!pushNotificationVariant.isEmpty() && !ManagementService.PUSH_NOTIFICATION_FIREBASE_VARIANT.equals(pushNotificationVariant) && !ManagementService.PUSH_NOTIFICATION_HUAWEI_VARIANT.equals(pushNotificationVariant)) {

            return;
        }

        if (!pushNotificationToken.isEmpty()) {
            // The push provider gave us a token, even if it is the one we already have.
            updatePushNotificationTokenDate();
        }

        synchronized (this) {
            if (Objects.equals(pushNotificationToken, mPushNotificationToken) && Objects.equals(pushNotificationVariant, mPushNotificationVariant)) {

                return;
            }

            mPushNotificationToken = pushNotificationToken;
            mPushNotificationVariant = pushNotificationVariant;
            mSetPushNotificationToken = false;
        }

        ConfigurationService configurationService = mTwinlifeImpl.getConfigurationService();
        ConfigurationService.Configuration savedConfig = configurationService.getConfiguration(PREFERENCES);

        savedConfig.setString(PREFERENCES_PUSH_NOTIFICATION_TOKEN, pushNotificationToken);
        savedConfig.setString(PREFERENCES_PUSH_NOTIFICATION_VARIANT, pushNotificationVariant);
        savedConfig.save();

        setPushNotificationTokenInternal();
    }

    @Override
    public void handleNoPushNotificationToken(@Nullable String newPushProvider, int reason, boolean isTransient,
                                              @Nullable PushTokenFailure failure) {
        if (DEBUG) {
            Log.d(LOG_TAG, "handleNoPushNotificationToken: newPushProvider=" + newPushProvider + " reason=" + reason
                    + " isTransient=" + isTransient + " failure=" + failure);
        }

        if (hasPushNotification()) {
            // Count the days with a failed request since the last token: the token is requested each time
            // the application starts, one failure is counted per day at most.
            final ConfigurationService.Configuration savedConfig = mTwinlifeImpl.getConfigurationService().getConfiguration(PREFERENCES);
            final long now = System.currentTimeMillis();
            final long failureDate = savedConfig.getLong(PREFERENCES_PUSH_NOTIFICATION_FAILURE_DATE, 0);
            int failureCount = savedConfig.getInt(PREFERENCES_PUSH_NOTIFICATION_FAILURE_COUNT, 0);
            final boolean isNewFailureDay = failureCount == 0 || now < failureDate || now - failureDate >= ONE_DAY;
            if (isNewFailureDay) {
                failureCount++;
                savedConfig.setInt(PREFERENCES_PUSH_NOTIFICATION_FAILURE_COUNT, failureCount);
                savedConfig.setLong(PREFERENCES_PUSH_NOTIFICATION_FAILURE_DATE, now);
                savedConfig.save();
            }

            // A transient failure is reported when it persists, once per day: the token registered
            // on the server is still valid and the next request is expected to succeed.
            if (isTransient && (!isNewFailureDay || failureCount < PUSH_NOTIFICATION_TRANSIENT_FAILURE_DAYS)) {

                return;
            }

            // Age of the last token (-1 if not known).
            final long tokenDate = savedConfig.getLong(PREFERENCES_PUSH_NOTIFICATION_TOKEN_DATE, 0);
            final long tokenDays = tokenDate <= 0 ? -1 : (now - tokenDate) / ONE_DAY;

            // Days since the application was installed or updated (-1 if not known).  Firebase gets a new token
            // from the network at the first start after an update, then each time its cached token is 7 days old.
            // A failure on day 0, 7, 14... after the update is one of these round trips, while a failure on any
            // day points to something else (a provider incident, a device that cannot get a token at all).
            final PackageInfo packageInfo = mTwinlifeImpl.getPackageInfo();
            final long updateTime = packageInfo == null ? 0 : packageInfo.lastUpdateTime;
            final long updateDays = updateTime <= 0 ? -1 : (now - updateTime) / ONE_DAY;

            // A null value is not reported: Void means there is no exception.
            final Class<?> exceptionClass = failure == null ? null : failure.exceptionClass;
            final Class<?> ioExceptionClass = failure == null ? null : failure.ioExceptionClass;

            // Send an assertion with the new push provider, the failure reason and its details.
            // The previous one will be filled in by the server.
            // New values must be added at the end: the server reports them by position.
            assertion(AndroidAssertPoint.PUSH_TOKEN, AssertPoint.create(ManagementService.class)
                    .put(pushVariantToAssertionValue(newPushProvider))
                    .put(reason)
                    .put(exceptionClass == null ? Void.class : exceptionClass)
                    .put(ioExceptionClass == null ? Void.class : ioExceptionClass)
                    .put(failure == null ? 0 : failure.providerStatus)
                    .put(failureCount)
                    .put(tokenDays)
                    .put(failure == null ? 0 : failure.providerVersion)
                    .put(updateDays));
        }
    }

    /**
     * Record that the push provider gave us a token: the failure count is cleared.
     * The date is saved once per day at most to avoid writing the configuration each time the application starts.
     */
    private void updatePushNotificationTokenDate() {
        if (DEBUG) {
            Log.d(LOG_TAG, "updatePushNotificationTokenDate");
        }

        final ConfigurationService.Configuration savedConfig = mTwinlifeImpl.getConfigurationService().getConfiguration(PREFERENCES);
        final long now = System.currentTimeMillis();
        final long tokenDate = savedConfig.getLong(PREFERENCES_PUSH_NOTIFICATION_TOKEN_DATE, 0);
        if (savedConfig.getInt(PREFERENCES_PUSH_NOTIFICATION_FAILURE_COUNT, 0) != 0
                || now < tokenDate || now - tokenDate >= ONE_DAY) {
            savedConfig.setLong(PREFERENCES_PUSH_NOTIFICATION_TOKEN_DATE, now);
            savedConfig.setInt(PREFERENCES_PUSH_NOTIFICATION_FAILURE_COUNT, 0);
            savedConfig.save();
        }
    }

    private static int pushVariantToAssertionValue(@Nullable String pushNotificationVariant) {
        if (ManagementService.PUSH_NOTIFICATION_FIREBASE_VARIANT.equals(pushNotificationVariant)) {
            return 1;
        } else if (ManagementService.PUSH_NOTIFICATION_HUAWEI_VARIANT.equals(pushNotificationVariant)) {
            return 2;
        }

        return 0;
    }

    @Override
    public boolean hasPushNotification() {
        if (DEBUG) {
            Log.d(LOG_TAG, "hasPushNotification");
        }

        final String pushNotificationToken = mPushNotificationToken;
        return pushNotificationToken != null && !pushNotificationToken.isEmpty();
    }

    @Override
    public void sendFeedback(@NonNull String email, @NonNull String subject, @NonNull String description,
                             @Nullable String logReport, @NonNull Consumer<Boolean> complete) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendFeedback: email=" + email + " subject=" + subject
                    + " description=" + description + " logReport=" + logReport);
        }

        StringBuilder stringBuilder = new StringBuilder();
        gatherInformation(stringBuilder);

        if (logReport != null) {
            stringBuilder.append("LogReport:\n");
            stringBuilder.append(logReport);
        }

        final long requestId = newRequestId();
        final FeedbackIQ feedbackIQ = new FeedbackIQ(IQ_FEEDBACK_SERIALIZER, requestId, email, subject, description, stringBuilder.toString());
        final PendingRequest pendingRequest = new FeedbackRequest(complete);
        synchronized (this) {
            mPendingRequests.put(requestId, pendingRequest);
        }
        sendDataPacket(feedbackIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    @Override
    public void error(@NonNull ErrorCode errorCode, @Nullable String errorParameter) {
        if (DEBUG) {
            Log.d(LOG_TAG, "error: errorCode=" + errorCode + " errorParameter=" + errorParameter);
        }

        onError(DEFAULT_REQUEST_ID, errorCode, errorParameter);
    }

    @Override
    public void logEvent(@NonNull String eventId, @NonNull Map<String, String> attributes, boolean flush) {
        if (DEBUG) {
            Log.d(LOG_TAG, "logEvent: eventId=" + eventId + " attributes=" + attributes + " flush=" + flush);
        }

        final boolean full;
        synchronized (mEvents) {
            mEvents.add(new Event(eventId, attributes));
            full = mEvents.size() >= MAX_EVENTS;
        }
        if (flush || full) {
            sendEvents();
        }
    }

    @Override
    public void assertion(@NonNull AssertPoint assertPoint, @Nullable AssertPoint.Values values,
                          boolean stackTrace, @Nullable Throwable exception) {
        if (DEBUG) {
            Log.d(LOG_TAG, "assertion: assertPoint=" + assertPoint + " values=" + values + " exception=" + exception);
        }
        if (Logger.ERROR) {
            if (exception != null) {
                Logger.exception(LOG_TAG, exception, "assertion: assertPoint=" + assertPoint + " values=" + values);
            } else {
                Logger.error(LOG_TAG, "assertion: assertPoint=" + assertPoint + " values=" + values);
            }
        }

        if (stackTrace && exception == null) {
            // Capture the stack trace of the assertion position.
            exception = new Exception();
        } else {
            stackTrace = false;
        }

        final long now = System.currentTimeMillis();
        final long requestId = newRequestId();
        final AssertionIQ assertionIQ = new AssertionIQ(IQ_ASSERTION_SERIALIZER, requestId, mApplicationId,
                new Version(mTwinlifeImpl.getApplicationVersion()), assertPoint, values, stackTrace, exception);
        synchronized (mAssertions) {
            // Limit to MAX_ASSERTIONS the number of assertions we can report during the last 10 seconds
            // This is a simplified token bucket algorithm but we want to keep consecutive assertions
            // even if the rate is higher than the limit and fills the 10s time slot completely.
            final long dt = now - mFirstAssertionTime;
            if (dt > 10000) {
                mAssertionCount = mAssertionCount / 2;
                mFirstAssertionTime = now;
            }
            mAssertionCount++;
            if (mAssertionCount >= MAX_ASSERTIONS) {
                return;
            }

            // And in case we are not connected, also limit the queue to MAX_ASSERTIONS.
            if (mAssertions.size() >= MAX_ASSERTIONS) {
                return;
            }
            mAssertions.add(assertionIQ);
        }
        if (isSignIn()) {
            flushAssertions();
        }
    }

    @Override
    @NonNull
    public String getLogReport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getLogReport");
        }

        final String dbDump = mTwinlifeImpl.getDatabaseService().checkConsistency();
        final DeviceInfo device = mJobService.getDeviceInfo(false);
        final String power = getPowerConfiguration(device);
        final StringBuilder sb = new StringBuilder();

        // Don't reset the connection error counters: they are reported by the validate configuration.
        final String connectConfiguration = getConnectConfiguration(false);

        sb.append(dbDump);
        sb.append("\nPower: ");
        sb.append(power);
        if (connectConfiguration != null) {
            sb.append("\nConnection: ");
            sb.append(connectConfiguration);
        }
        sb.append("\nTimezone: ");
        sb.append(TimeZone.getDefault().getRawOffset() / 1000L);

        final Map<String, ServiceStats> serviceStats = mTwinlifeImpl.getServiceStats();
        for (Map.Entry<String, ServiceStats> stat : serviceStats.entrySet()) {
            ServiceStats info = stat.getValue();
            if (info.sendPacketCount > 0 || info.sendErrorCount > 0 || info.sendDisconnectedCount > 0 || info.sendTimeoutCount > 0) {
                sb.append("\n");
                sb.append(stat.getKey());
                sb.append(": ");
                sb.append(Long.valueOf(info.sendPacketCount));
                sb.append(":");
                sb.append(Long.valueOf(info.sendDisconnectedCount));
                sb.append(":");
                sb.append(Long.valueOf(info.sendErrorCount));
                sb.append(":");
                sb.append(Long.valueOf(info.sendTimeoutCount));
            }
        }
        sb.append("\n");

        return sb.toString();
    }

    //
    // Public methods
    //

    @Override
    @NonNull
    public Configuration getConfiguration() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getConfiguration");
        }

        return mConfiguration;
    }

    //
    // Private methods
    //

    private void onValidateConfigurationIQ(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onValidateConfigurationIQ: iq=" + iq);
        }

        if (!(iq instanceof OnValidateConfigurationIQ)) {
            return;
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        synchronized (this) {
            mPendingRequests.remove(requestId);
            if (mValidateJob != null) {
                mValidateJob.cancel();
                mValidateJob = null;
            }
        }

        updateConfigurationInternal((OnValidateConfigurationIQ) iq);
        mTwinlifeImpl.onTwinlifeOnline();

        for (ManagementService.ServiceObserver serviceObserver : getServiceObservers()) {
            mTwinlifeExecutor.execute(() -> serviceObserver.onValidateConfiguration(requestId));
        }

        setPushNotificationTokenInternal();

        flushAssertions();

        // If there are pending events, flush them now.
        sendEvents();
    }

    private void onUpdateConfigurationIQ(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onUpdateConfigurationIQ: iq=" + iq);
        }

        if (!(iq instanceof OnValidateConfigurationIQ)) {
            return;
        }

        receivedIQ(iq.getRequestId());

        updateConfigurationInternal((OnValidateConfigurationIQ) iq);
    }

    private void updateConfigurationInternal(@NonNull OnValidateConfigurationIQ onValidateConfigurationIQ) {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateConfigurationInternal: onValidateConfigurationIQ=" + onValidateConfigurationIQ);
        }

        final UUID environmentId = mEnvironmentId;
        if (environmentId == null) {
            mEnvironmentId = onValidateConfigurationIQ.environmentId;

        } else if (!onValidateConfigurationIQ.environmentId.equals(environmentId)) {
            mTwinlifeImpl.assertion(TwinlifeAssertPoint.ENVIRONMENT_ID, AssertPoint.createEnvironmentId(environmentId)
                    .putEnvironmentId(onValidateConfigurationIQ.environmentId));

            mEnvironmentId = onValidateConfigurationIQ.environmentId;
        }

        // Refresh the configuration before the TURN credentials expire.
        long ttl = onValidateConfigurationIQ.turnTTL;
        if (ttl < MIN_UPDATE_TTL) {
            ttl = MIN_UPDATE_TTL;
        }
        scheduleRefresh(ttl * 1000 / 2);

        Configuration configuration = new Configuration(onValidateConfigurationIQ.turnServers, onValidateConfigurationIQ.hostnames, onValidateConfigurationIQ.attributes);

        configuration.features = onValidateConfigurationIQ.features;
        configuration.environmentId = onValidateConfigurationIQ.environmentId;

        mConfiguration = configuration;

        mTwinlifeImpl.onUpdateConfiguration(configuration);
    }

    private void setPushNotificationTokenInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "setPushNotificationTokenInternal");
        }

        if (mSetPushNotificationToken) {

            return;
        }
        if (!isSignIn()) {

            return;
        }

        final UUID environmentId = mEnvironmentId;
        final String pushNotificationToken;
        final String pushNotificationVariant;
        synchronized (this) {
            pushNotificationToken = mPushNotificationToken;
            pushNotificationVariant = mPushNotificationVariant;
        }
        if (environmentId == null || pushNotificationToken == null || pushNotificationVariant == null) {

            return;
        }

        final long requestId = newRequestId();
        SetPushTokenIQ pushTokenIQ = new SetPushTokenIQ(IQ_SET_PUSH_TOKEN_SERIALIZER, requestId,
                environmentId, pushNotificationVariant, pushNotificationToken);
        synchronized (this) {
            mPendingRequests.put(requestId, new PushTokenRequest(pushNotificationVariant, pushNotificationToken));
        }
        sendDataPacket(pushTokenIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    private void onSetPushNotificationTokenIQ(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSetPushNotificationTokenIQ iq=" + iq);
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        synchronized (this) {
            final PendingRequest pendingRequest = mPendingRequests.remove(requestId);
            if (pendingRequest instanceof PushTokenRequest) {
                final PushTokenRequest pushTokenRequest = (PushTokenRequest) pendingRequest;

                // Now we know the server has our push token, unless it was changed while the request was pending.
                if (pushTokenRequest.token.equals(mPushNotificationToken) && pushTokenRequest.variant.equals(mPushNotificationVariant)) {
                    mSetPushNotificationToken = true;
                }
            }
        }
    }

    private void flushAssertions() {
        if (DEBUG) {
            Log.d(LOG_TAG, "flushAssertions");
        }

        while (true) {
            final AssertionIQ assertionIQ;
            synchronized (mAssertions) {
                if (mAssertions.isEmpty()) {
                    return;
                }
                assertionIQ = mAssertions.remove(0);
            }
            if (sendDataPacket(assertionIQ, DEFAULT_REQUEST_TIMEOUT) != ErrorCode.SUCCESS && !isSignIn()) {
                // We are disconnected: keep the assertion for the next sign in.
                synchronized (mAssertions) {
                    mAssertions.add(0, assertionIQ);
                }
                return;
            }
        }
    }

    private void sendEvents() {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendEvents");
        }

        if (!isSignIn()) {

            return;
        }

        final List<Event> events;
        synchronized (mEvents) {
            if (mEvents.isEmpty()) {

                return;
            }
            events = new ArrayList<>(mEvents);
            mEvents.clear();
        }

        long requestId = newRequestId();
        LogEventIQ logEventIQ = new LogEventIQ(IQ_LOG_EVENT_SERIALIZER, requestId, events);
        PendingRequest pendingRequest = new EventsRequest(events);
        synchronized (this) {
            mPendingRequests.put(requestId, pendingRequest);
        }
        sendDataPacket(logEventIQ, DEFAULT_REQUEST_TIMEOUT);
    }

    private void onLogEventIQ(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onLogEventIQ iq=" + iq);
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        synchronized (this) {
            mPendingRequests.remove(requestId);
        }
    }

    private void onFeedbackIQ(@NonNull BinaryPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onFeedbackIQ iq=" + iq);
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (this) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (pendingRequest instanceof FeedbackRequest) {
            final FeedbackRequest feedbackRequest = (FeedbackRequest) pendingRequest;
            feedbackRequest.complete.onGet(ErrorCode.SUCCESS, Boolean.TRUE);
        }
    }

    @Override
    protected void onErrorPacket(@NonNull BinaryErrorPacketIQ iq) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onErrorPacket iq=" + iq);
        }

        final long requestId = iq.getRequestId();
        receivedIQ(requestId);

        final PendingRequest pendingRequest;
        synchronized (this) {
            pendingRequest = mPendingRequests.remove(requestId);
        }
        if (pendingRequest == null) {
            return;
        }

        final ErrorCode errorCode = iq.getErrorCode();
        if (pendingRequest instanceof FeedbackRequest) {
            final FeedbackRequest feedbackRequest = (FeedbackRequest) pendingRequest;
            feedbackRequest.complete.onGet(errorCode, Boolean.FALSE);

        } else if (pendingRequest instanceof EventsRequest) {
            // Prepare to send again the events if we failed due to network error.
            if (errorCode == ErrorCode.TWINLIFE_OFFLINE || errorCode == ErrorCode.TIMEOUT_ERROR) {
                final EventsRequest eventsRequest = (EventsRequest) pendingRequest;
                synchronized (mEvents) {
                    mEvents.addAll(0, eventsRequest.events);
                }
            }

        } else if (pendingRequest instanceof ValidateRequest) {
            // Without the response we never get online: try again while we are signed in.
            scheduleValidateRetry();
        }
    }

    //
    // Private Methods
    //

    private void gatherInformation(@NonNull StringBuilder stringBuilder) {
        if (DEBUG) {
            Log.d(LOG_TAG, "gatherInformation");
        }

        // Send the default locale to have the language, country, variant, script and extension.
        String locale = Locale.getDefault().toString();

        stringBuilder.append("Locale: ");
        stringBuilder.append(locale);
        stringBuilder.append("\n");

        PackageInfo packageInfo = mTwinlifeImpl.getPackageInfo();
        if (packageInfo != null) {
            stringBuilder.append("Package name: ");
            stringBuilder.append(packageInfo.packageName);
            stringBuilder.append("\n");
            stringBuilder.append("Package version: ");
            stringBuilder.append(packageInfo.versionName);
            stringBuilder.append(" (");
            stringBuilder.append(packageInfo.versionCode);
            stringBuilder.append(")\n");
            stringBuilder.append("Installer package name: ");
            stringBuilder.append(packageInfo.installerName);
            stringBuilder.append("\n");
        }
        stringBuilder.append("Board: ");
        stringBuilder.append(Build.BOARD);
        stringBuilder.append("\n");
        stringBuilder.append("BootLoader: ");
        stringBuilder.append(Build.BOOTLOADER);
        stringBuilder.append("\n");
        stringBuilder.append("Brand: ");
        stringBuilder.append(Build.BRAND);
        stringBuilder.append("\n");
        stringBuilder.append("CPU ABI: ");
        stringBuilder.append(Build.CPU_ABI);
        stringBuilder.append("\n");
        stringBuilder.append("Device: ");
        stringBuilder.append(Build.DEVICE);
        stringBuilder.append("\n");
        stringBuilder.append("Display: ");
        stringBuilder.append(Build.DISPLAY);
        stringBuilder.append("\n");
        stringBuilder.append("Hardware: ");
        stringBuilder.append(Build.HARDWARE);
        stringBuilder.append("\n");
        stringBuilder.append("Id: ");
        stringBuilder.append(Build.ID);
        stringBuilder.append("\n");
        stringBuilder.append("Manufacturer: ");
        stringBuilder.append(Build.MANUFACTURER);
        stringBuilder.append("\n");
        stringBuilder.append("Model: ");
        stringBuilder.append(Build.MODEL);
        stringBuilder.append("\n");
        stringBuilder.append("Product: ");
        stringBuilder.append(Build.PRODUCT);
        stringBuilder.append("\n");
        stringBuilder.append("Radio: ");
        stringBuilder.append(Build.getRadioVersion());
        stringBuilder.append("\n");
        stringBuilder.append("OS version code name: ");
        stringBuilder.append(Build.VERSION.CODENAME);
        stringBuilder.append("\n");
        stringBuilder.append("OS version release: ");
        stringBuilder.append(Build.VERSION.RELEASE);
        stringBuilder.append("\n");
        stringBuilder.append("OS version SDK: ");
        stringBuilder.append(Build.VERSION.SDK_INT);
        stringBuilder.append("\n");
    }

    private void refreshConfiguration() {
        if (DEBUG) {
            Log.d(LOG_TAG, "refreshConfiguration");
        }

        // Schedule the next refresh in case the response is lost, the response re-schedules it with the server TTL.
        scheduleRefresh(REFRESH_RETRY_DELAY);

        if (Logger.INFO) {
            Logger.info(LOG_TAG, "Refresh configuration");
        }
        updateConfiguration(newRequestId());
    }

    private void retryValidateConfiguration() {
        if (DEBUG) {
            Log.d(LOG_TAG, "retryValidateConfiguration");
        }

        synchronized (this) {
            mValidateJob = null;
        }
        if (!isSignIn()) {

            return;
        }

        if (Logger.INFO) {
            Logger.info(LOG_TAG, "Validate configuration again");
        }
        validateConfiguration(newRequestId());
    }

    private void scheduleRefresh(long delay) {
        if (DEBUG) {
            Log.d(LOG_TAG, "scheduleRefresh: delay=" + delay);
        }

        synchronized (this) {
            if (mRefreshJob != null) {
                mRefreshJob.cancel();
            }
            mRefreshJob = mJobService.scheduleIn("Refresh configuration", this::refreshConfiguration,
                    delay, JobService.Priority.UPDATE);
        }
    }

    private void scheduleValidateRetry() {
        if (DEBUG) {
            Log.d(LOG_TAG, "scheduleValidateRetry");
        }

        if (!isSignIn()) {

            return;
        }

        synchronized (this) {
            if (mValidateJob != null) {
                mValidateJob.cancel();
            }
            mValidateJob = mJobService.scheduleIn("Validate configuration", this::retryValidateConfiguration,
                    VALIDATE_RETRY_DELAY, JobService.Priority.CONNECT);
        }
    }

    private void cancelJobs() {
        if (DEBUG) {
            Log.d(LOG_TAG, "cancelJobs");
        }

        synchronized (this) {
            if (mRefreshJob != null) {
                mRefreshJob.cancel();
                mRefreshJob = null;
            }
            if (mValidateJob != null) {
                mValidateJob.cancel();
                mValidateJob = null;
            }
        }
    }
}
