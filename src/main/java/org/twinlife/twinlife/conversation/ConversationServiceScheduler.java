/*
 *  Copyright (c) 2019-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Christian Jacquemot (Christian.Jacquemot@twinlife-systems.com)
 *   Houssem Temanni (Houssem.Temanni@twinlife-systems.com)
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinlife.conversation;

import android.util.Log;
import android.util.Pair;

import org.twinlife.twinlife.BuildConfig;
import org.twinlife.twinlife.ConversationService;
import org.twinlife.twinlife.DatabaseIdentifier;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.JobService;
import org.twinlife.twinlife.PeerCallService;
import org.twinlife.twinlife.PeerCallService.SessionPriority;
import org.twinlife.twinlife.PeerCallService.SessionTarget;
import org.twinlife.twinlife.PushNotificationContent;
import org.twinlife.twinlife.TerminateReason;
import org.twinlife.twinlife.TwinlifeImpl;
import org.twinlife.twinlife.ConversationService.Conversation;
import org.twinlife.twinlife.conversation.ConversationConnection.State;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Scheduler for running the conversation operations.
 * <p>
 * 1. Initialization
 * loadOperations() is called during startup to get the pending operations from the database.
 * prepareOperationsBeforeSchedule() is then called once we are connected to the Twinlife server.
 * It retrieves the conversation objects and prepares to schedule the operations.  It also handles
 * the askConversationSynchronize() during the Twinlife re-connection phase.
 * scheduleOperations() is then called to decide which conversation operations to execute.
 * <p>
 * 2. Scheduling
 * For the conversations that need a P2P connection, scheduleOperations() first asks the server with
 * a session-prepare whether the peers can be reached.  The outgoing P2P connections are then created
 * from onSessionPrepare() for the peers that have a positive priority, the highest priority first and
 * within the limit of active P2P connections.  A negative priority means the peer is revoked and
 * the conversation is deleted.  A zero priority means the peer cannot be awakened: the conversation
 * is tried again later and the peer is asked to synchronize as when a P2P connection is closed.
 * <p>
 * The scheduler does not create outgoing P2P connections before the next schedule time: it is set
 * 500ms after a P2P connection is closed, after the first P2P connection is opened and after we get
 * online in background.  When scheduleOperations() is called before that time, it only handles the
 * active conversations and it setups the job to run again at that time.  This delay only applies to
 * the scheduler: scheduleConversationOperations(), which is used when an operation is added for
 * a conversation, creates the P2P connection immediately if the limit is not reached.
 * <p>
 * 3. P2P connection
 * Before starting an outgoing P2P connection, the prepareNotification() method
 * builds the notification object that indicates what operations are queued.  The list of active
 * operations is updated.
 * <p>
 * When a P2P connection is started, the startOperation() must be called to
 * tell the scheduler there are some active P2P connection and operations.  If the P2P connection
 * is opened, the scheduler will let the conversation service execute the operations (if any).
 * The list of conversations with an opened P2P connection is updated.
 * <p>
 * When a P2P connection is closed (successfully, with error, with timeout, ...), the scheduler
 * must also be notified through the close() method.  It is then able to schedule
 * a new P2P connection if necessary.  The list of opened conversations is updated, the active
 * operations is also updated.  The pending operations are put back in the waiting queue with
 * a deadline that depends on the retry delay of the conversation.
 * <p>
 * While the P2P connection is opened, the getFirstOperation() method is used
 * to get the first operation to execute.  The getOperation() is then used when
 * the result IQ is processed and the operation is removed with finishOperation() which
 * executes the next operation.
 * <p>
 * While the list of conversations with opened P2P connection is not empty, a job is scheduled
 * 10 seconds after the first P2P connection is opened and then every 5 seconds to look at
 * idle P2P connection and close them.
 */
public class ConversationServiceScheduler implements JobService.Observer {

    private static final String LOG_TAG = "ConversationServiceSch";
    private static final boolean INFO = BuildConfig.ENABLE_INFO_LOG;
    private static final boolean DEBUG = false;

    // Limit the number of P2P conversation that can be opened at a time.
    // If we are running in foreground, a higher limit is used.
    private static final int MAX_FOREGROUND_ACTIVE_CONVERSATIONS = 16;
    private static final int MAX_BACKGROUND_ACTIVE_CONVERSATIONS = 8;

    private static final int MAX_FOREGROUND_IDLE_TIME = 120 * 1000; // ms
    private static final int MAX_BACKGROUND_IDLE_TIME = 5 * 1000; // ms
    private static final int IDLE_FIRST_CHECK_DELAY = 10 * 1000; // First check on idle P2P connection after 10000ms.
    private static final int IDLE_CHECK_DELAY = 5 * 1000; // Then, other check for idle P2P connection each 5000 ms.
    private static final int DELAY_AFTER_ONLINE = 500; // ms to wait after we get online to schedule operations
    private static final int DELAY_BEFORE_SCHEDULE = 500; // ms to wait after scheduling again some operations
    private static final int DELAY_SCHEDULE_PENDING = 100; // ms to wait to schedule the other pending operations
    private static final long EXPIRATION_DELAY = 14 * 24 * 3600 * 1000; // ms (14 days)
    private static final int DELAY_BETWEEN_CONNECT = 50; // ms to wait between two outgoing P2P connections

    // Special priority returned by the server when the peer twincode has expired.
    private static final int PRIORITY_REVOKED = -2;

    // Maximum number of conversations that are checked by a single session-prepare request.
    private static final int MAX_SESSION_PREPARE_CONVERSATIONS = 64;
    private static final int SESSION_PREPARE_RETRY_DELAY = 10 * 1000; // ms to wait after a session-prepare timeout

    private final ConversationServiceImpl mConversationService;
    private final PeerCallService mPeerCallService;
    private final JobService mJobService;
    private final ScheduledExecutorService mExecutor;
    private final ConversationServiceProvider mServiceProvider;
    private final List<OperationList> mActiveOperations;
    private final Set<ConversationConnection> mActiveConnections;
    private final TreeSet<OperationList> mWaitingOperations;
    private final Map<DatabaseIdentifier, OperationList> mConversationId2Operations;
    @Nullable
    private Map<ConversationImpl, List<Operation>> mDeferrableOperations;
    private long mNextIdleCheckTime;
    @Nullable
    private JobService.Job mScheduleJob;
    // The scheduler must not create outgoing P2P connections before that time (ms).  When it is in
    // the future, a call to scheduleOperations() is planned at that time.
    private long mNextScheduleTime;
    private int mCurrentLimit;
    // The operation queues for which a session-prepare request is in progress (null if there is none).
    @Nullable
    private List<OperationList> mPreparingOperations;

    ConversationServiceScheduler(@NonNull TwinlifeImpl twinlifeImpl, @NonNull ConversationServiceImpl conversationService,
                                 @NonNull ConversationServiceProvider serviceProvider, @NonNull ScheduledExecutorService executor) {
        if (DEBUG) {
            Log.d(LOG_TAG, "ConversationServiceScheduler");
        }

        mExecutor = executor;
        mServiceProvider = serviceProvider;
        mJobService = twinlifeImpl.getJobService();
        mConversationService = conversationService;
        mPeerCallService = twinlifeImpl.getPeerCallService();
        mActiveOperations = new ArrayList<>();
        mActiveConnections = new HashSet<>();
        mWaitingOperations = new TreeSet<>();
        mConversationId2Operations = new HashMap<>();
        mNextIdleCheckTime = 0;
        mNextScheduleTime = 0;
        mCurrentLimit = 0;

        // We want to be informed when we enter in background.
        mJobService.setObserver(this);
    }

    @Override
    public void onEnterForeground() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onEnterForeground");
        }
    }

    @Override
    public void onEnterBackground() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onEnterBackground");
        }

        boolean schedule = false;
        synchronized (this) {
            if (mDeferrableOperations == null) {

                return;
            }

            // Move the deferrable operations to their final operation queue.
            for (Map.Entry<ConversationImpl, List<Operation>> item : mDeferrableOperations.entrySet()) {
                final ConversationImpl conversationImpl = item.getKey();
                final DatabaseIdentifier conversationId = conversationImpl.getDatabaseId();
                final ConversationConnection connection = conversationImpl.getConnection();
                final boolean isActive = connection != null && mActiveConnections.contains(connection);

                OperationList operations = mConversationId2Operations.get(conversationId);
                if (operations == null) {
                    operations = new OperationList(conversationImpl);
                    mConversationId2Operations.put(conversationId, operations);
                } else {
                    // Temporarily remove the operations from the waiting list because adding an item may re-order the list.
                    if (!isActive) {
                        mWaitingOperations.remove(operations);
                    }
                }
                operations.addOperations(item.getValue());
                if (!isActive) {
                    mWaitingOperations.add(operations);
                }
                schedule |= isActive || mActiveOperations.size() < MAX_BACKGROUND_ACTIVE_CONVERSATIONS;
            }
            mDeferrableOperations = null;
        }

        if (schedule) {
            scheduleOperations();
        }
    }

    @Override
    public void onBackgroundNetworkStart() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onBackgroundNetworkStart");
        }
    }

    @Override
    public void onBackgroundNetworkStop() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onBackgroundNetworkStop");
        }
    }

    @Override
    public void onActivePeers(int count) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onActivePeers count=" + count);
        }
    }

    public void loadOperations() {
        if (DEBUG) {
            Log.d(LOG_TAG, "loadOperations");
        }

        mExecutor.execute(this::loadOperationsInternal);
    }

    /**
     * Load the pending operations from the database and setup the waiting operation queues.
     */
    private void loadOperationsInternal() {
        if (DEBUG) {
            Log.d(LOG_TAG, "loadOperationsInternal");
        }

        List<Operation> operations = mServiceProvider.loadOperations();
        List<Operation> expiredOperations = null;
        long expireDeadline = System.currentTimeMillis() - EXPIRATION_DELAY;
        boolean hasOperations = false;
        synchronized (this) {
            // The operation lists that must be put in the waiting queue once they are loaded and initialized.
            final List<OperationList> waitingLists = new ArrayList<>();
            final Set<OperationList> loadedLists = new HashSet<>();
            for (Operation operation : operations) {
                final DatabaseIdentifier conversationId = operation.getConversationId();

                if (DEBUG) {
                    Log.d(LOG_TAG, "loadOperationsInternal operation " + operation.getType()
                            + " conversation " + conversationId);
                }

                // If the operation is queued for a very long time, update the associated descriptor and drop it.
                if (operation.getTimestamp() < expireDeadline) {
                    if (expiredOperations == null) {
                        expiredOperations = new ArrayList<>();
                    }
                    expiredOperations.add(operation);
                    continue;
                }

                OperationList lOperations = mConversationId2Operations.get(conversationId);
                if (lOperations == null) {
                    lOperations = new OperationList(conversationId);
                    mConversationId2Operations.put(conversationId, lOperations);
                    loadedLists.add(lOperations);
                    waitingLists.add(lOperations);

                } else if (loadedLists.add(lOperations)) {
                    // An operation was added for this conversation before we finished loading: the list must be
                    // removed from the waiting queue before being modified and it must not be put in that queue
                    // if it is active.
                    if (mWaitingOperations.remove(lOperations)) {
                        waitingLists.add(lOperations);
                    }
                }

                lOperations.addOperation(operation);
                hasOperations = true;
            }

            // Collect the waiting operations when all the operation queues are known and initialized (for the comparison).
            mWaitingOperations.addAll(waitingLists);
        }

        if (INFO) {
            Log.i(LOG_TAG, "loadOperationsInternal loaded " + operations.size() + " operations");
        }

        // If we are online and have some operation, prepare and schedule them.
        if (hasOperations && mConversationService.isTwinlifeOnline()) {
            prepareOperationsBeforeSchedule();
            scheduleOperations();
        }

        if (expiredOperations != null) {
            if (INFO) {
                Log.i(LOG_TAG, "loadOperationsInternal found " + expiredOperations.size() + " expired operations");
            }

            expireOperations(expiredOperations);
        }
    }

    /**
     * Prepare the operations by getting the conversation object.
     */
    private void prepareOperationsBeforeSchedule() {
        if (DEBUG) {
            Log.d(LOG_TAG, "prepareOperationsBeforeSchedule");
        }

        // Look at the pending operations which have no conversation object.
        List<OperationList> toUpdateList = null;
        synchronized (this) {
            for (OperationList operations : mWaitingOperations) {
                if (!operations.hasConversation()) {
                    if (toUpdateList == null) {
                        toUpdateList = new ArrayList<>();
                    }
                    toUpdateList.add(operations);
                }
            }
        }

        if (toUpdateList == null) {

            return;
        }

        if (INFO) {
            Log.i(LOG_TAG, "prepareOperationsBeforeSchedule prepare " + toUpdateList.size() + " operation queues");
        }

        // Find the conversation object and prepare it to start scheduling its operations.
        for (OperationList operations : toUpdateList) {
            Conversation conversation = mConversationService.getConversationWithId(operations.getConversationId());
            if (conversation instanceof ConversationImpl) {
                ConversationImpl conversationImpl = (ConversationImpl) conversation;

                operations.setConversation(conversationImpl);

                // Reset the retry delay to make sure we are trying to connect again.
                conversationImpl.resetDelay();

                // A twinlife::conversation::synchronize was asked in the past but it didn't complete.
                // do it immediately because we have the connection to Twinlife server and this may not
                // be the case if the P2P connection reaches the timeout.
                if (conversationImpl.needSynchronize()) {
                    mConversationService.askConversationSynchronize(conversationImpl);
                }
            } else {
                final List<Operation> toDelete = new ArrayList<>();
                synchronized (this) {
                    mConversationId2Operations.remove(operations.getConversationId());
                    mWaitingOperations.remove(operations);
                    for (Operation operation : operations.iterator()) {
                        toDelete.add(operation);
                    }
                }
                for (Operation operation : toDelete) {
                    mServiceProvider.deleteOperation(operation);
                }
            }
        }
    }

    void onTwinlifeOnline() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTwinlifeOnline");
        }

        // Invalidate a possible job that was created in the past.  If it is still enabled, the runJob()
        // could be executed immediately when that job has expired and because we are also online,
        // this would execute `scheduleOperations()` and we could try to start creating outgoing P2P
        // connections before the DELAY_AFTER_ONLINE below (we want to accept first incoming P2P).
        setScheduleJob(null);

        // A session-prepare that was sent on the previous connection will not be answered.
        synchronized (this) {
            mPreparingOperations = null;
        }
        prepareOperationsBeforeSchedule();
        if (mJobService.isForeground()) {
            scheduleOperations();
        } else {
            synchronized (this) {
                deferSchedule(System.currentTimeMillis(), DELAY_AFTER_ONLINE, true);
            }

            // When we are in background and get the connection, there is a great chance that we are
            // awaken due to a push and we can receive an incoming P2P connection.
            // It's best to process them before trying to create outgoing P2P connections.  The goal is
            // to reduce the possible BUSY termination that occurs when the 2 devices open a P2P
            // connection at the same time.
            mJobService.schedule(this::scheduleOperations, DELAY_AFTER_ONLINE);
        }
    }

    private void expireOperation(@NonNull Operation operation, @NonNull DescriptorImpl descriptorImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "expireOperation: operation=" + operation);
        }

        // Mark the descriptor to show that the send operation failed.
        if (descriptorImpl.getSentTimestamp() == 0) {
            final Conversation conversation = mConversationService.getConversationWithId(operation.getConversationId());

            descriptorImpl.setSentTimestamp(-1);
            descriptorImpl.setReadTimestamp(-1);
            descriptorImpl.setReceivedTimestamp(-1);
            mServiceProvider.updateDescriptorImplTimestamps(descriptorImpl);

            if (conversation != null) {
                mServiceProvider.setAnnotation(descriptorImpl, conversation.getPeerTwincodeOutbound(), ConversationService.AnnotationType.ERROR, ErrorCode.fromErrorCode(ErrorCode.EXPIRED));
            }
        }
    }

    private void expireOperations(@NonNull List<Operation> operations) {
        if (DEBUG) {
            Log.d(LOG_TAG, "expireOperations: operations=" + operations);
        }

        for (Operation operation : operations) {
            final long descriptorId = operation.getDescriptorId();
            if (descriptorId != 0) {
                final DescriptorImpl descriptorImpl = mServiceProvider.loadDescriptorWithId(descriptorId);
                if (descriptorImpl != null && operation.expire(descriptorImpl)) {
                    expireOperation(operation, descriptorImpl);
                }
            }

            mServiceProvider.deleteOperation(operation);
        }
    }

    /**
     * Get the limit for the number of active P2P connections.
     *
     * @return the limit for active P2P connections.
     */
    private int getActiveConversationLimit() {

        int limit = mJobService.isForeground() ? MAX_FOREGROUND_ACTIVE_CONVERSATIONS : MAX_BACKGROUND_ACTIVE_CONVERSATIONS;

        if (INFO && limit != mCurrentLimit) {
            Log.i(LOG_TAG, "getActiveConversationLimit set to " + limit);
        }
        mCurrentLimit = limit;
        return limit;
    }

    /**
     * Schedule the operations associated with the conversation.
     * <p>
     * If the conversation has no pending operation, this operation does nothing.
     *
     * @param conversationImpl the conversation to schedule.
     */
    void scheduleConversationOperations(@NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "scheduleConversationOperations: conversationImpl=" + conversationImpl);
        }

        int limit = getActiveConversationLimit();
        boolean canExecute;
        boolean needReschedule = false;
        OperationList operations;
        synchronized (this) {
            operations = mConversationId2Operations.get(conversationImpl.getDatabaseId());
            if (operations == null || operations.isEmpty()) {
                return;
            }

            canExecute = conversationImpl.getConnection() != null;
            if (!canExecute && conversationImpl.hasPeer() && mConversationService.isTwinlifeOnline()) {
                final long now = System.currentTimeMillis();
                canExecute = mActiveOperations.size() < limit
                    && (operations.getDeadline() == 0 || operations.getDeadline() < now);

                // Check if we must trigger the scheduler for other pending operations.
                if (!canExecute && !mWaitingOperations.isEmpty()) {
                    needReschedule = deferSchedule(now, DELAY_SCHEDULE_PENDING, false);
                }
            }
        }

        if (canExecute) {
            if (INFO) {
                Log.i(LOG_TAG, "Execute operations conversationId=" + conversationImpl.getId()
                        + " operations=" + operations.getCount());
            }
            mConversationService.executeOperation(conversationImpl);

        } else if (needReschedule) {
            mExecutor.schedule(this::scheduleOperations, DELAY_SCHEDULE_PENDING, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Schedule the operations to be executed once we are online.
     */
    void scheduleOperations() {
        if (DEBUG) {
            Log.d(LOG_TAG, "scheduleOperations");
        }

        boolean isOnline = mConversationService.isTwinlifeOnline();
        int limit = getActiveConversationLimit();
        int scheduled = 0;
        int active;
        int pending;
        int nbConnections;
        List<OperationList> prepareList = null;
        List<SessionTarget> targets = null;

        // Look at the pending operations and get the closest deadline.
        long now = System.currentTimeMillis();
        long deadline = 0;
        long idleDelay = Long.MAX_VALUE;
        long nextDelay = Long.MAX_VALUE;
        synchronized (this) {
            // Outgoing P2P connections must not be created before the next schedule time.
            final boolean isDeferred = now < mNextScheduleTime;

            Iterator<OperationList> pendingIterator = mWaitingOperations.iterator();

            // Run the operations for the conversation if the deadline has passed and the limit is not reached.
            nbConnections = mActiveConnections.size();
            active = mActiveOperations.size();
            pending = mWaitingOperations.size();
            if (isOnline) {
                for (OperationList operations : mActiveOperations) {
                    final ConversationImpl conversationImpl = operations.getConversation();
                    final Operation firstOperation = operations.getFirstOperation();
                    if (firstOperation != null && conversationImpl != null && firstOperation.canExecute(conversationImpl)) {
                        mConversationService.executeFirstOperation(conversationImpl, firstOperation);
                    }
                }

                // Look at the waiting conversations when we can create P2P connections and there is no
                // session-prepare in progress (the scheduler is called again when we get the response).
                final boolean canPrepare = !isDeferred && mPreparingOperations == null;
                while (canPrepare && active + scheduled < limit && pendingIterator.hasNext()) {
                    final OperationList operations = pendingIterator.next();
                    final ConversationImpl conversationImpl = operations.getConversation();

                    if (conversationImpl == null) {
                        continue;
                    }

                    if (!conversationImpl.hasPeer()) {
                        continue;
                    }

                    if (conversationImpl.getConnection() != null) {
                        // A P2P connection exists for the conversation: no need to ask the server.
                        mExecutor.schedule(() -> mConversationService.executeOperationInternal(conversationImpl),
                                scheduled * (long) DELAY_BETWEEN_CONNECT, TimeUnit.MILLISECONDS);
                        scheduled++;
                        continue;
                    }

                    if (now < operations.getDeadline()) {
                        deadline = operations.getDeadline();
                        break;
                    }

                    // A P2P connection is required: ask the server whether the peer can be reached.
                    // We can check more conversations than the limit: it is enforced when we get the response.
                    if (prepareList == null) {
                        prepareList = new ArrayList<>();
                        targets = new ArrayList<>();
                    } else if (prepareList.size() >= MAX_SESSION_PREPARE_CONVERSATIONS) {
                        break;
                    }
                    prepareList.add(operations);
                    targets.add(new SessionTarget(conversationImpl.getTwincodeOutboundId(),
                            conversationImpl.getPeerTwincodeOutboundId()));
                }
                if (prepareList != null) {
                    mPreparingOperations = prepareList;
                }
            } else if (pendingIterator.hasNext()) {
                final OperationList operations = pendingIterator.next();

                // When we are offline, get the next deadline so that we can schedule a job for it.
                // This allows the job scheduler to be aware that some operations are pending.
                deadline = operations.getDeadline();
                if (deadline == 0) {
                    deadline = now;
                }
            }

            // We were called too early: make sure the scheduler runs again at the next schedule time.
            if (isDeferred && pending > 0 && (deadline == 0 || mNextScheduleTime < deadline)) {
                deadline = mNextScheduleTime;
            }

            if (mNextIdleCheckTime > 0) {
                idleDelay = mNextIdleCheckTime - now;
            }
            if (deadline != 0) {
                nextDelay = deadline - now;
            }
            if (idleDelay < nextDelay) {
                nextDelay = idleDelay;
            }
        }
        if (INFO) {
            if (nbConnections == 0 && active == 0 && scheduled == 0 && pending == 0) {
                Log.i(LOG_TAG, "no operations in queue deadline=" + deadline + " nextDelay=" + nextDelay);
            } else {
                Log.i(LOG_TAG, "scheduleOperations connections=" + nbConnections + " active=" + active + " scheduled=" + scheduled
                        + " preparing=" + (prepareList == null ? 0 : prepareList.size())
                        + " pending=" + pending + " limit=" + limit + " deadline=" + deadline + " nextDelay=" + nextDelay + " isOnline=" + isOnline);
            }
        }
        if (nextDelay != Long.MAX_VALUE) {
            setScheduleJob(mJobService.scheduleIn("Conversation scheduler", this::runJob, nextDelay,
                    JobService.Priority.MESSAGE));
        } else {
            setScheduleJob(null);
        }

        // Ask the server the priority of the peers before creating the P2P connections.
        if (prepareList != null) {
            final List<OperationList> preparingOperations = prepareList;

            mPeerCallService.sessionPrepare(targets, (ErrorCode errorCode, List<SessionPriority> priorities) ->
                    onSessionPrepare(preparingOperations, errorCode, priorities));
        }
    }

    /**
     * Response received from the server after the session-prepare: create the P2P connections for the
     * conversations whose peer has a positive priority, starting with the highest priority and without
     * exceeding the limit of active P2P connections.  The conversations whose peer cannot be awakened are
     * put back in the waiting queue with a new deadline and the peer is asked to synchronize.
     * The conversations whose peer twincode is not valid are deleted as for a REVOKED termination.
     *
     * @param preparingOperations the operation queues that were checked by the session-prepare.
     * @param errorCode the error code returned by the server.
     * @param priorities the list of peer twincodes with their priority.
     */
    private void onSessionPrepare(@NonNull List<OperationList> preparingOperations, @NonNull ErrorCode errorCode,
                                  @Nullable List<SessionPriority> priorities) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onSessionPrepare: errorCode=" + errorCode + " priorities=" + priorities);
        }

        final int limit = getActiveConversationLimit();
        final long now = System.currentTimeMillis();
        final List<ConversationImpl> startList = new ArrayList<>();
        List<ConversationImpl> revokedList = null;
        List<ConversationImpl> synchronizeList = null;
        int unreachable = 0;
        long delay;
        boolean needReschedule = false;
        synchronized (this) {
            // Ignore the response of an old request (re-connection or sign out in the middle).
            if (mPreparingOperations != preparingOperations) {

                return;
            }
            mPreparingOperations = null;

            // We are disconnected: ignore and wait for the re-connection to schedule the operations again.
            // If we are still connected, the request has timed out and we must try again later.
            if (errorCode == ErrorCode.TWINLIFE_OFFLINE) {
                if (mConversationService.isTwinlifeOnline()) {
                    mExecutor.schedule(this::scheduleOperations, SESSION_PREPARE_RETRY_DELAY, TimeUnit.MILLISECONDS);
                }

                return;
            }

            // Keep the highest priority for each peer twincode.  If the server failed to handle the request,
            // there is no priority and we proceed as if every peer can be reached.
            final Map<UUID, Integer> peerPriorities;
            if (errorCode == ErrorCode.SUCCESS && priorities != null) {
                peerPriorities = new HashMap<>();
                for (SessionPriority priority : priorities) {
                    final Integer current = peerPriorities.get(priority.peerTwincodeOutboundId);
                    if (current == null || current < priority.priority) {
                        peerPriorities.put(priority.peerTwincodeOutboundId, priority.priority);
                    }
                }
            } else {
                peerPriorities = null;
            }

            final List<Pair<Integer, ConversationImpl>> candidates = new ArrayList<>();
            for (OperationList operations : preparingOperations) {
                final ConversationImpl conversationImpl = operations.getConversation();

                // The conversation was removed or it became active while we were waiting for the server.
                if (conversationImpl == null || !mWaitingOperations.contains(operations)) {
                    continue;
                }

                final int priority;
                if (peerPriorities == null) {
                    priority = 1;
                } else {
                    final Integer value = peerPriorities.get(conversationImpl.getPeerTwincodeOutboundId());
                    priority = value == null ? 0 : value;
                }
                if (priority > 0) {
                    candidates.add(new Pair<>(priority, conversationImpl));
                    continue;
                }

                // The peer twincode is not valid: the conversation is deleted as for a REVOKED termination.
                if (priority == PRIORITY_REVOKED) {
                    if (revokedList == null) {
                        revokedList = new ArrayList<>();
                    }
                    revokedList.add(conversationImpl);
                    continue;
                }

                // The peer is not connected and it cannot be awakened: don't create the P2P connection and try
                // again later with the highest retry delay as for a GONE termination.
                // The list must be removed from the waiting queue to change its deadline.
                mWaitingOperations.remove(operations);
                conversationImpl.nextDelay(TerminateReason.NO_WAKEUP);
                operations.setDeadline(now + conversationImpl.getDelay());
                mWaitingOperations.add(operations);
                unreachable++;

                // Ask the peer to synchronize as we do when the P2P connection is closed, unless the
                // first operation is already a synchronize (see OperationList.resetOperations()).
                final Operation firstOperation = operations.getFirstOperation();
                if (firstOperation != null && firstOperation.getType() != Operation.Type.SYNCHRONIZE_CONVERSATION) {
                    if (synchronizeList == null) {
                        synchronizeList = new ArrayList<>();
                    }
                    synchronizeList.add(conversationImpl);
                }
            }

            // Highest priority first (the sort is stable: the waiting order is kept for a same priority).
            Collections.sort(candidates, (Pair<Integer, ConversationImpl> c1, Pair<Integer, ConversationImpl> c2)
                    -> Integer.compare(c2.first, c1.first));

            // Do not create more P2P connections than the limit: the remaining conversations stay in the
            // waiting queue and they are scheduled again when a P2P connection is closed.
            final int active = mActiveOperations.size();
            for (Pair<Integer, ConversationImpl> candidate : candidates) {
                if (active + startList.size() >= limit) {
                    break;
                }
                startList.add(candidate.second);
            }

            // A P2P connection was closed while we were waiting for the server: the outgoing P2P
            // connections must not be created before the next schedule time.
            delay = now < mNextScheduleTime ? mNextScheduleTime - now : 0;

            // Run the scheduler again once the P2P connections are started to setup the job for the new
            // deadlines or to check the next waiting conversations when the limit is not reached.
            if ((!startList.isEmpty() || unreachable > 0 || active < limit) && !mWaitingOperations.isEmpty()) {
                final long scheduleDelay = delay + startList.size() * (long) DELAY_BETWEEN_CONNECT + DELAY_BEFORE_SCHEDULE;
                needReschedule = deferSchedule(now, scheduleDelay, true);
            }
        }

        if (INFO) {
            Log.i(LOG_TAG, "onSessionPrepare errorCode=" + errorCode + " prepared=" + preparingOperations.size()
                    + " start=" + startList.size() + " unreachable=" + unreachable
                    + " revoked=" + (revokedList == null ? 0 : revokedList.size()) + " limit=" + limit);
        }

        // Delete the revoked conversations and ask the peers that cannot be awakened to synchronize
        // (from the conversation executor to release the thread that received the response).
        if (revokedList != null) {
            for (ConversationImpl conversationImpl : revokedList) {
                mExecutor.execute(() -> mConversationService.revokeConversation(conversationImpl));
            }
        }
        if (synchronizeList != null) {
            for (ConversationImpl conversationImpl : synchronizeList) {
                mExecutor.execute(() -> mConversationService.askConversationSynchronize(conversationImpl));
            }
        }

        for (ConversationImpl conversationImpl : startList) {
            mExecutor.schedule(() -> mConversationService.executeOperationInternal(conversationImpl),
                    delay, TimeUnit.MILLISECONDS);
            delay += DELAY_BETWEEN_CONNECT;
        }
        if (needReschedule) {
            mExecutor.schedule(this::scheduleOperations, delay + DELAY_BEFORE_SCHEDULE, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Set the next schedule time before which the scheduler must not create outgoing P2P connections.
     * This method must be called with the scheduler lock.  When it returns true, the caller must
     * call scheduleOperations() after the given delay.
     *
     * @param now the current time in ms.
     * @param delay the delay in ms to wait before the scheduler can create outgoing P2P connections.
     * @param extend when true, a next schedule time which is in the future is moved if it is before
     *               the new delay.  When false, it is kept since the scheduler will already be called.
     * @return true if the next schedule time was changed.
     */
    private boolean deferSchedule(long now, long delay, boolean extend) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deferSchedule: now=" + now + " delay=" + delay + " extend=" + extend);
        }

        final long time = now + delay;
        if (now < mNextScheduleTime && (!extend || time <= mNextScheduleTime)) {

            return false;
        }
        mNextScheduleTime = time;
        return true;
    }

    /**
     * Install the job that runs the scheduler and cancel the previous job.  The scheduleOperations()
     * is called from several threads: the job reference is protected by the scheduler lock but the
     * job service is called outside of that lock.
     *
     * @param job the new job or null.
     */
    private void setScheduleJob(@Nullable JobService.Job job) {
        if (DEBUG) {
            Log.d(LOG_TAG, "setScheduleJob: job=" + job);
        }

        final JobService.Job previousJob;
        synchronized (this) {
            previousJob = mScheduleJob;
            mScheduleJob = job;
        }
        if (previousJob != null) {
            previousJob.cancel();
        }
    }

    private void runJob() {
        if (DEBUG) {
            Log.d(LOG_TAG, "runJob");
        }

        // The job is running: forget it so that scheduleOperations() does not cancel it.
        synchronized (this) {
            mScheduleJob = null;
        }
        processIdleConnections();
        scheduleOperations();
    }

    /**
     * Get the operation with the given request ID.
     *
     * @param conversationId the conversation id.
     * @param requestId the request id.
     * @return the operation or null if the operation was not found.
     */
    @Nullable
    Operation getOperation(@NonNull DatabaseIdentifier conversationId, long requestId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getOperation: conversationId=" + conversationId + " requestId=" + requestId);
        }

        synchronized (this) {
            OperationList operations = mConversationId2Operations.get(conversationId);
            if (operations != null) {
                Operation result = operations.getOperation(requestId);
                if (result != null) {
                    if (INFO) {
                        Log.i(LOG_TAG, "getOperation " + conversationId
                                + " requestId=" + requestId + " operation=" + result.getType());
                    }
                    return result;
                }
            }
        }
        if (INFO) {
            Log.i(LOG_TAG, "getOperation " + conversationId + " requestId=" + requestId + " operation not found");
        }
        return null;
    }

    /**
     * Get the first pending operation for the conversation.
     *
     * @param conversationImpl the conversation object.
     * @return the first operation or null.
     */
    @Nullable
    Operation getFirstOperation(@NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getFirstOperation: conversationImpl=" + conversationImpl);
        }

        Operation operation;
        synchronized (this) {
            OperationList operations = mConversationId2Operations.get(conversationImpl.getDatabaseId());

            if (operations == null) {

                return null;
            }
            operation = operations.getFirstOperation();
            if (operation == null) {

                return null;
            }
        }

        if (operation.getRequestId() != Operation.NO_REQUEST_ID) {

            return null;
        }

        if (INFO) {
            Log.i(LOG_TAG, "getFirstOperation " + conversationImpl.getDatabaseId() + " operation=" + operation.getType());
        }
        return operation;
    }

    /**
     * Get the first active operation for the conversation.
     * <p>
     * Similar to getFirstOperation() but used exclusively to handle the ErrorIQ: we must get the first
     * operation which has a valid request id.
     *
     * @param conversationImpl the conversation object.
     * @return the first active operation or null.
     */
    @Nullable
    Operation getFirstActiveOperation(@NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getFirstActiveOperation: conversationImpl=" + conversationImpl);
        }

        Operation operation;
        synchronized (this) {
            OperationList operations = mConversationId2Operations.get(conversationImpl.getDatabaseId());

            if (operations == null) {

                return null;
            }
            operation = operations.getFirstOperation();
            if (operation == null) {

                return null;
            }
        }

        if (operation.getRequestId() == Operation.NO_REQUEST_ID) {

            return null;
        }

        if (INFO) {
            Log.i(LOG_TAG, "getFirstActiveOperation " + conversationImpl.getDatabaseId() + " operation=" + operation.getType());
        }
        return operation;
    }

    /**
     * Before opening the P2P connection, get the notification according to the pending operations.
     *
     * @param conversationImpl the conversation object.
     * @return the notification content or null if there is no pending operation.
     */
    @Nullable
    PushNotificationContent prepareNotification(@NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "prepareNotification: conversationId=" + conversationImpl.getId());
        }

        PushNotificationContent notificationContent;
        OperationList operations;
        synchronized (this) {
            operations = mConversationId2Operations.get(conversationImpl.getDatabaseId());
            if (operations == null) {
                if (INFO) {
                    Log.i(LOG_TAG, "prepareNotification: conversationId=" + conversationImpl.getId() + " no operation");
                }

                return null;
            }

            // Move the operations from the waiting list to the active list.
            mWaitingOperations.remove(operations);
            if (operations.isEmpty()) {
                mConversationId2Operations.remove(conversationImpl.getDatabaseId());
                mActiveOperations.remove(operations);
                if (INFO) {
                    Log.i(LOG_TAG, "prepareNotification: conversationId=" + conversationImpl.getId() + " empty list");
                }

                return null;
            }

            if (!mActiveOperations.contains(operations)) {
                operations.clearDeadline();
                mActiveOperations.add(operations);
            }

            notificationContent = operations.getNotificationContent();
        }

        if (INFO) {
            Log.i(LOG_TAG, "prepareNotification: conversationId=" + conversationImpl.getId()
                    + " operations=" + notificationContent.operationCount);
        }
        return notificationContent;
    }

    /**
     * Notify the scheduler that a connection is started or opened for the given conversation.
     *
     * @param connection the connection object.
     * @param state the conversation state.
     * @return the first operation to execute if the connection is now ready.
     */
    @Nullable
    Operation startOperation(@NonNull ConversationConnection connection, @NonNull State state) {
        if (DEBUG) {
            Log.d(LOG_TAG, "startOperation: connection=" + connection + " state=" + state);
        }

        boolean needScheduleUpdate = false;
        final ConversationImpl conversationImpl = connection.getConversation();
        final DatabaseIdentifier conversationId = conversationImpl.getDatabaseId();
        Operation operation = null;
        synchronized (this) {
            // Operations for the conversation are now active: move them from waiting to active list.
            OperationList operations = mConversationId2Operations.get(conversationId);
            if (operations != null) {
                if (!mActiveOperations.contains(operations)) {
                    mActiveOperations.add(operations);
                }
                mWaitingOperations.remove(operations);
                operations.clearDeadline();
            }

            // Keep track of opened conversations even if they have no operations.
            if (state == State.OPEN) {
                if (mDeferrableOperations != null) {
                    final List<Operation> deferredList = mDeferrableOperations.get(conversationImpl);
                    if (deferredList != null) {
                        // We have some deferred operations, move them to the active list of operations.
                        mDeferrableOperations.remove(conversationImpl);
                        if (mDeferrableOperations.isEmpty()) {
                            mDeferrableOperations = null;
                        }
                        if (operations == null) {
                            operations = new OperationList(conversationImpl);
                            mConversationId2Operations.put(conversationId, operations);
                        }
                        operations.addOperations(deferredList);
                    }
                }
                connection.touch();
                if (operations != null && !operations.isEmpty()) {
                    operation = operations.getFirstOperation();
                    if (operation.getRequestId() != Operation.NO_REQUEST_ID) {
                        operation = null;
                    }
                }
            }
            mActiveConnections.add(connection);

            // P2P connection is opened, setup the IDLE timer for the first opened connection.
            if (state == State.OPEN && mNextIdleCheckTime == 0) {
                final long now = System.currentTimeMillis();
                mNextIdleCheckTime = now + IDLE_FIRST_CHECK_DELAY;
                needScheduleUpdate = deferSchedule(now, DELAY_BEFORE_SCHEDULE, true);
            }
        }
        if (needScheduleUpdate) {
            mExecutor.schedule(this::scheduleOperations, DELAY_BEFORE_SCHEDULE, TimeUnit.MILLISECONDS);
        }
        if (state == State.OPEN) {
            if (INFO) {
                Log.i(LOG_TAG, "startOperation conversationId=" + conversationId + " operation=" + operation);
            }
            conversationImpl.resetDelay();
        }
        return operation;
    }

    /**
     * Notify the scheduler that the connection for the conversation has closed.
     *
     * @param connection the connection object being closed.
     * @param retryImmediately when true, try to re-connect as soon as possible.
     * @return true if a synchronize peer notification is required.
     */
    boolean close(@NonNull ConversationConnection connection, boolean retryImmediately) {
        if (DEBUG) {
            Log.d(LOG_TAG, "close: connection=" + connection);
        }

        OperationList operations;
        final ConversationImpl conversationImpl = connection.getConversation();
        final DatabaseIdentifier conversationId = conversationImpl.getDatabaseId();
        boolean synchronizePeerNotification = false;
        final boolean needReschedule;
        synchronized (this) {
            if (!mActiveConnections.remove(connection) && INFO) {
                Log.i(LOG_TAG, "The conversation " + conversationId + " was not active");
            }

            operations = mConversationId2Operations.get(conversationId);
            if (operations != null) {
                mActiveOperations.remove(operations);
                mWaitingOperations.remove(operations);

                // Reset the operations so that we can restart them for the next P2P connection.
                synchronizePeerNotification = operations.resetOperations();

                // Put back the operations in the waiting queue with a new deadline.
                if (!operations.isEmpty()) {
                    final long delay;
                    if (retryImmediately) {
                        synchronizePeerNotification = false;
                        delay = 500;
                    } else {
                        delay = conversationImpl.getDelay();
                    }
                    operations.setDeadline(System.currentTimeMillis() + delay);
                    mWaitingOperations.add(operations);
                } else {
                    mConversationId2Operations.remove(conversationId);
                    operations = null;
                }
            }

            // The scheduler must wait before creating other outgoing P2P connections and it must then
            // be triggered for the other pending operations.
            needReschedule = deferSchedule(System.currentTimeMillis(), DELAY_BEFORE_SCHEDULE, true);

            // No active conversation, clear immediately the idle check delay to avoid a spurious schedule
            // created by scheduleOperations() for the IDLE detection check.
            if (mActiveConnections.isEmpty()) {
                mNextIdleCheckTime = 0;
            }
        }

        if (INFO) {
            Log.i(LOG_TAG, "close: conversationId=" + conversationId + " pending operations "
                    + (operations == null ? 0 : operations.getCount()) + " needReschedule=" + needReschedule
                    + " delay=" + conversationImpl.getDelay());
        }
        if (needReschedule) {
            mExecutor.schedule(this::scheduleOperations, DELAY_BEFORE_SCHEDULE, TimeUnit.MILLISECONDS);
        }
        return synchronizePeerNotification;
    }

    /**
     * Handle idle connections and close them.
     */
    private void processIdleConnections() {
        if (DEBUG) {
            Log.d(LOG_TAG, "processIdleConnections");
        }

        // Use a longer idle time if we are in foreground.
        long idleDelay = mJobService.isForeground() ? MAX_FOREGROUND_IDLE_TIME : MAX_BACKGROUND_IDLE_TIME;

        // Upon completion, holds a list of P2P connection Id that must be closed.
        boolean hasActive = false;
        List<ConversationConnection> toClose = null;
        synchronized (this) {

            // Look at active conversations to check if the conversation is idle.
            for (ConversationConnection connection : mActiveConnections) {

                // If there are pending operations, give more time for the idle delay and data transfer.
                OperationList operations = mConversationId2Operations.get(connection.getDatabaseId());
                long checkDelay = !connection.isTransferingFile() && (operations == null || operations.getCount() == 0) ? idleDelay : 2 * idleDelay;

                // Give 5s more if the peer has some pending operations.
                int deviceState = connection.getPeerDeviceState();
                if ((deviceState & ConversationConnection.DEVICE_STATE_HAS_OPERATIONS) != 0) {
                    checkDelay += MAX_BACKGROUND_IDLE_TIME;
                }

                if (connection.idleTime() > checkDelay) {
                    if (toClose == null) {
                        toClose = new ArrayList<>();
                    }
                    toClose.add(connection);
                } else {
                    hasActive = true;
                }
            }

            // Check in 5 seconds if the situation has changed (foreground and idle state).
            if (hasActive) {
                mNextIdleCheckTime = System.currentTimeMillis() + IDLE_CHECK_DELAY;
            } else {
                mNextIdleCheckTime = 0;
            }
        }

        // Close the P2P conversation which are idle.
        if (toClose != null) {
            for (ConversationConnection connection : toClose) {
                mConversationService.closeConnection(connection, TerminateReason.SUCCESS);
            }
        }

        if (INFO && !hasActive) {
            Log.i(LOG_TAG, "processIdleConnections stopping because there is no active operations");
        }
    }

    /**
     * Add the operation for the conversation and schedule its execution.
     *
     * @param conversationImpl the conversation object.
     * @param operation the operation to add.
     * @param delay the initial delay to wait before starting the operation
     */
    void addOperationAndSchedule(@NonNull ConversationImpl conversationImpl, @NonNull Operation operation, boolean schedule, long delay) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addOperationAndSchedule: conversationImpl=" + conversationImpl + " operation=" + operation);
        }

        OperationList operations;
        final boolean canExecute;
        final DatabaseIdentifier conversationId = conversationImpl.getDatabaseId();
        final long now = System.currentTimeMillis();
        final int limit = getActiveConversationLimit();
        synchronized (this) {
            final boolean isActive;
            operations = mConversationId2Operations.get(conversationId);
            if (operations == null) {
                operations = new OperationList(conversationImpl);
                mConversationId2Operations.put(conversationId, operations);

                // If we are connected, we can proceed with execution of this first operation.
                canExecute = operation.canExecute(conversationImpl);
                isActive = false;

            } else {
                isActive = !mWaitingOperations.contains(operations);
                if (isActive) {
                    // We can execute if we are connected and this is a first operation.
                    canExecute = operations.isEmpty() && operation.canExecute(conversationImpl);

                } else {
                    // Temporarily remove the operations from the waiting list because adding an item may re-order the list.
                    mWaitingOperations.remove(operations);
                    canExecute = false;
                }
            }

            // When a delay is defined, we don't want to trigger an execution of the operations for that conversation immediately,
            // and we have to wait that delay before trying to connect.  This is used when a SYNCHRONIZE operation is added when we
            // received a conversation::synchronize invocation.  We may also receive after that invocation an incoming P2P
            // for the same conversation and if we try to execute the SYNCHRONIZE, we will create an outgoing P2P before
            // trying to accept the incoming P2P: it will be rejected with BUSY.  There is no way to be aware whether such
            // incoming P2P is pending or not and the small delay is here to avoid that.
            if (delay > 0 && operations.getDeadline() <= now) {
                operations.setDeadline(now + delay);
            }
            operations.addOperation(operation);
            if (!isActive) {
                mWaitingOperations.add(operations);
            }

            schedule = schedule && (isActive || mActiveOperations.size() < limit);
        }

        if (canExecute) {
            if (INFO) {
                Log.i(LOG_TAG, "Add operation execute conversationId=" + conversationId
                        + " operations=" + operations.getCount() + " first=" + operation.getType());
            }
            mConversationService.executeFirstOperation(conversationImpl, operation);

        } else if (schedule) {
            if (INFO) {
                Log.i(LOG_TAG, "addOperation " + conversationId + " count " + operations.getCount());
            }
            scheduleConversationOperations(conversationImpl);
        }
    }

    /**
     * Add the operation for the conversation and schedule its execution.
     *
     * @param conversationImpl the conversation object.
     * @param operation the operation to add.
     * @param delay the initial delay to wait before starting the operation
     */
    void addOperation(@NonNull ConversationImpl conversationImpl, @NonNull Operation operation, long delay) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addOperation: conversationImpl=" + conversationImpl + " operation=" + operation);
        }

        addOperationAndSchedule(conversationImpl, operation, true, delay);
    }

    /**
     * Add the operation for the conversation but don't schedule its execution immediately unless we are connected.
     *
     * @param conversationImpl the conversation object.
     * @param operation the operation to add.
     */
    void addDeferrableOperation(@NonNull ConversationImpl conversationImpl, @NonNull Operation operation) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addDeferrableOperation: conversationImpl=" + conversationImpl + " operation=" + operation);
        }

        // If the conversation is opened, add the operation immediately.
        if (conversationImpl.getState() == State.OPEN) {
            addOperation(conversationImpl, operation, 0);
            return;
        }

        synchronized (this) {
            if (mDeferrableOperations == null) {
                mDeferrableOperations = new HashMap<>();
            }
            List<Operation> operations = mDeferrableOperations.get(conversationImpl);
            if (operations == null) {
                operations = new ArrayList<>();
                mDeferrableOperations.put(conversationImpl, operations);
            }
            operations.add(operation);
        }
    }

    /**
     * Remove the operation.
     *
     * @param operation operation to remove.
     */
    void removeOperation(@NonNull Operation operation) {
        if (DEBUG) {
            Log.d(LOG_TAG, "removeOperation: operation=" + operation);
        }

        mServiceProvider.deleteOperation(operation);

        final DatabaseIdentifier conversationId = operation.getConversationId();
        synchronized (this) {
            final OperationList operations = mConversationId2Operations.get(conversationId);
            if (operations != null) {
                // We must remove the list of operations from the waiting TreeSet when we modify it.
                final boolean removed = mWaitingOperations.remove(operations);
                operations.removeOperation(operation);

                // Remove the list of operations when it becomes empty and it is in the waiting queue.
                if (operations.isEmpty() && !mActiveOperations.contains(operations)) {
                    mConversationId2Operations.remove(conversationId);
                } else if (removed) {
                    mWaitingOperations.add(operations);
                }
            }
        }
    }

    /**
     * Returns YES if the conversation has pending operations.
     *
     * @param conversationImpl the conversation.
     * @return true if we have pending operations.
     */
    boolean hasOperations(@NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "hasOperations: conversationImpl=" + conversationImpl.getDatabaseId());
        }

        synchronized (this) {
            final OperationList operations = mConversationId2Operations.get(conversationImpl.getDatabaseId());
            return operations != null && !operations.isEmpty();
        }
    }

    /**
     * Remove the operation and schedule the next execution if necessary for the associated conversation.
     *
     * @param operation operation to remove.
     * @param connection the current connection object.
     */
    void finishOperation(@Nullable Operation operation, @NonNull ConversationConnection connection) {
        if (DEBUG) {
            Log.d(LOG_TAG, "finishOperation: operation=" + operation);
        }

        if (operation != null) {
            mServiceProvider.deleteOperation(operation);
        }

        final ConversationImpl conversationImpl = connection.getConversation();
        DatabaseIdentifier conversationId = conversationImpl.getDatabaseId();
        Operation nextOperation = null;
        final boolean canExecute;
        synchronized (this) {
            final OperationList operations = mConversationId2Operations.get(conversationId);
            if (operations != null) {
                // We must remove the list of operations from the waiting TreeSet when we modify it.
                final boolean removed = mWaitingOperations.remove(operations);
                if (operation != null) {
                    operations.removeOperation(operation);
                }
                nextOperation = operations.getFirstOperation();
                if (nextOperation == null) {

                    // Remove the list of operations when it becomes empty and it is in the waiting queue.
                    if (!mActiveOperations.contains(operations)) {
                        mConversationId2Operations.remove(conversationId);
                    }
                } else if (removed) {
                    mWaitingOperations.add(operations);
                }
            }
            canExecute = nextOperation != null && nextOperation.canExecute(conversationImpl);
        }

        if (canExecute) {
            mConversationService.executeNextOperation(connection, nextOperation);

        } else {
            int deviceState = connection.getPeerDeviceState();

            // The device state is not valid: we use the default idle detection mechanism.
            if ((deviceState & ConversationConnection.DEVICE_STATE_VALID) == 0) {
                return;
            }

            // The peer has some operations: keep the P2P connection opened.
            if ((deviceState & (ConversationConnection.DEVICE_STATE_HAS_OPERATIONS | ConversationConnection.DEVICE_STATE_SYNCHRONIZE_KEYS)) != 0) {
                return;
            }

            // We and the peer are in foreground: keep the P2P connection opened.
            if ((deviceState & ConversationConnection.DEVICE_STATE_FOREGROUND) != 0 && mJobService.isForeground()) {
                return;
            }

            // We can terminate the P2P since there is no operation on both sides.
            mConversationService.closeConnection(connection, TerminateReason.SUCCESS);
        }
    }

    /**
     * Reset the operation after it was executed on a P2P connection that was closed in the meantime:
     * the packet was not sent and the operation must be executed again with the next P2P connection.
     * If a new P2P connection is already opened, execute the operation immediately.
     *
     * @param connection the closed connection on which the operation was executed.
     * @param operation the operation to reset.
     */
    void resetOperation(@NonNull ConversationConnection connection, @NonNull Operation operation) {
        if (DEBUG) {
            Log.d(LOG_TAG, "resetOperation: connection=" + connection + " operation=" + operation);
        }

        final ConversationImpl conversationImpl = connection.getConversation();
        final boolean canExecute;
        synchronized (this) {
            operation.updateRequestId(Operation.NO_REQUEST_ID);

            final OperationList operations = mConversationId2Operations.get(conversationImpl.getDatabaseId());
            canExecute = operations != null && operations.getFirstOperation() == operation
                    && operation.canExecute(conversationImpl);
        }

        if (canExecute) {
            mConversationService.executeFirstOperation(conversationImpl, operation);
        }
    }

    /**
     * Remove the operation and schedule the next execution if necessary for the associated conversation.
     *
     * @param operation operation to remove.
     * @param conversationImpl the conversation object.
     */
    void finishInvokeOperation(@Nullable Operation operation, @NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "finishInvokeOperation: operation=" + operation);
        }

        if (operation != null) {
            mServiceProvider.deleteOperation(operation);
        }

        final DatabaseIdentifier conversationId = conversationImpl.getDatabaseId();
        Operation nextOperation = null;
        final boolean canExecute;
        synchronized (this) {
            final OperationList operations = mConversationId2Operations.get(conversationId);
            if (operations != null) {
                // We must remove the list of operations from the waiting TreeSet when we modify it.
                final boolean removed = mWaitingOperations.remove(operations);
                if (operation != null) {
                    operations.removeOperation(operation);
                }
                nextOperation = operations.getFirstOperation();
                if (nextOperation == null) {

                    // Remove the list of operations when it becomes empty and it is in the waiting queue.
                    if (!mActiveOperations.contains(operations)) {
                        mConversationId2Operations.remove(conversationId);
                    }
                } else if (removed) {
                    mWaitingOperations.add(operations);
                }
            }
            canExecute = nextOperation != null && nextOperation.canExecute(conversationImpl);
        }

        if (canExecute) {
            mConversationService.executeFirstOperation(conversationImpl, nextOperation);
        }
    }

    /**
     * Delete the conversation.
     *
     * @param conversationImpl the conversation object.
     */
    void deleteConversation(@NonNull ConversationImpl conversationImpl) {
        if (DEBUG) {
            Log.d(LOG_TAG, "deleteConversation");
        }

        removeOperations(conversationImpl, null);
        final ConversationConnection connection = conversationImpl.getConnection();
        if (connection != null) {
            synchronized (this) {
                mActiveConnections.remove(connection);
            }
        }
    }

    /**
     * Remove all operations associated with the conversation.  When a map of descriptors indexed by twincodes is
     * passed, it indicates a set of descriptors that have been removed and we must remove all operations that
     * are using such past descriptor.
     *
     * @param conversationImpl the conversation object.
     * @param deletedOperations optional list of operation ids that have been deleted.
     */
    void removeOperations(@NonNull ConversationImpl conversationImpl, @Nullable List<Long> deletedOperations) {
        if (DEBUG) {
            Log.d(LOG_TAG, "removeOperations");
        }

        final DatabaseIdentifier id = conversationImpl.getDatabaseId();
        synchronized (this) {
            final OperationList operations = mConversationId2Operations.get(id);
            if (operations != null) {
                final boolean removed = mWaitingOperations.remove(operations);
                if (deletedOperations != null) {
                    operations.removeOperations(deletedOperations);
                    if (operations.isEmpty()) {
                        mConversationId2Operations.remove(id);
                        mActiveOperations.remove(operations);
                    } else if (removed) {
                        mWaitingOperations.add(operations);
                    }
                } else {
                    mConversationId2Operations.remove(id);
                    mActiveOperations.remove(operations);
                }
            }
            if (deletedOperations == null && mDeferrableOperations != null) {
                mDeferrableOperations.remove(conversationImpl);
            }
        }
    }

    /**
     * Remove all operations from all conversations (called when we are doing a sign out).
     */
    void removeAllOperations() {
        if (DEBUG) {
            Log.d(LOG_TAG, "removeAllOperations");
        }

        synchronized (this) {
            mActiveConnections.clear();
            mActiveOperations.clear();
            mWaitingOperations.clear();
            mConversationId2Operations.clear();
            mDeferrableOperations = null;
            mNextIdleCheckTime = 0;
            mNextScheduleTime = 0;
            mPreparingOperations = null;
        }
        setScheduleJob(null);
    }
}
