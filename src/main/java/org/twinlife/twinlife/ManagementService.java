/*
 *  Copyright (c) 2013-2026 twinlife SA.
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

import java.util.Map;

@SuppressWarnings("unused")
public interface ManagementService extends BaseService<ManagementService.ServiceObserver> {

    String VERSION = "2.2.1";

    String PUSH_NOTIFICATION_APNS_VARIANT = "APNS";
    String PUSH_NOTIFICATION_FIREBASE_VARIANT = "Firebase";
    String PUSH_NOTIFICATION_HUAWEI_VARIANT = "Huawei";

    class ManagementServiceConfiguration extends BaseServiceConfiguration {

        public ManagementServiceConfiguration() {

            super(BaseServiceId.MANAGEMENT_SERVICE_ID, VERSION, true);
        }
    }

    interface ServiceObserver extends BaseService.ServiceObserver {

        void onValidateConfiguration(long requestId);
    }

    class DefaultServiceObserver extends BaseService.DefaultServiceObserver implements ServiceObserver {

        @Override
        public void onValidateConfiguration(long requestId) {
        }
    }

    /**
     * Technical details of a push token failure, reported with the PUSH_TOKEN assertion.
     */
    class PushTokenFailure {
        // Class of the innermost exception raised by the push provider.
        @Nullable
        public final Class<?> exceptionClass;
        // Class of the innermost IOException of the chain when it is not the innermost exception.
        @Nullable
        public final Class<?> ioExceptionClass;
        // Status code reported by the push provider (0 if none).
        public final int providerStatus;
        // Version code of the push provider services installed on the device (0 if unknown or missing).
        public final int providerVersion;

        public PushTokenFailure(@Nullable Class<?> exceptionClass, @Nullable Class<?> ioExceptionClass,
                                int providerStatus, int providerVersion) {

            this.exceptionClass = exceptionClass;
            this.ioExceptionClass = ioExceptionClass;
            this.providerStatus = providerStatus;
            this.providerVersion = providerVersion;
        }
    }

    void setPushNotificationToken(@NonNull String pushNotificationVariant, @NonNull String pushNotificationToken);

    /**
     * Send an assertion to the server if the device had previously obtained a push token successfully.
     * A transient failure is reported only when it persists: it must occur on several days
     * without a token in between, and it is then reported once per day at most.
     * @param newPushProvider The push provider which failed to give us a token.
     * @param reason The provider specific failure code reported with the assertion.
     * @param isTransient True if the failure is expected to be fixed by a later request.
     * @param failure The optional details of the failure reported with the assertion.
     */
    void handleNoPushNotificationToken(@Nullable String newPushProvider, int reason, boolean isTransient,
                                       @Nullable PushTokenFailure failure);

    void validateConfiguration(long requestId);

    void updateConfiguration(long requestId);

    /**
     * Check if we have the configuration to receive remote push notification to wakeup the application.
     *
     * @return true if the remote push notification is supported.
     */
    boolean hasPushNotification();

    void sendFeedback(@NonNull String email, @NonNull String subject, @NonNull String description,
                      @Nullable String logReport, @NonNull Consumer<Boolean> complete);

    void error(@NonNull ErrorCode errorCode, @Nullable String errorParameter);

    void logEvent(@NonNull String eventId, @NonNull Map<String, String> attributes, boolean flush);

    @NonNull
    String getLogReport();

    /**
     * Get the configuration returned by the server to make WebRTC connexions.
     * (this is not exposed for Android).
     *
     * @return the WebRTC configuration provided by the server.
     */
    @NonNull
    Configuration getConfiguration();

    /**
     * Report a failed assertion in the application.  The report contains only technical data
     * to indicate the failed assertion, an optional list of values composed of integers, longs
     * or UUIDs, and an optional exception.
     *
     * @param assertPoint the control point representing the assertion.
     * @param values the optional list of values.
     * @param stackTrace send a stack trace of the position where assertion is called.
     * @param exception the optional exception.
     */
    void assertion(@NonNull AssertPoint assertPoint, @Nullable AssertPoint.Values values,
                   boolean stackTrace, @Nullable Throwable exception);
}
