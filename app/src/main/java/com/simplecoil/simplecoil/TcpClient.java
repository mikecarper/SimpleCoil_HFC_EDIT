/*
 * Copyright (C) 2018 Ethan Yonker
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.simplecoil.simplecoil;

import com.simplecoil.protocol.EventMode;

import com.simplecoil.protocol.GpsOffset;
import com.simplecoil.protocol.GpsDelta;
import com.simplecoil.protocol.RoundRoster;
import com.simplecoil.protocol.Powerups;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;

public class TcpClient extends Service {
    private String mQrJoinRoundToken;
    private static final String TAG = "TCPClient";

    public static final String TCP_CLIENT_PONG = "pong";
    private static final int MAX_REJOIN_TRIES = 3;
    private static final int CONNECTION_TIMEOUT_MS = 1000;
    private static final int RECONNECT_RETRY_DELAY_MS = 1000;
    // A Bluetooth bridge can temporarily buffer traffic while its radio also
    // services the gun. Preserve the virtual stream through that delay; native
    // Wi-Fi keeps its existing faster failure detection.
    private static final int RELAY_SERVER_IDLE_TIMEOUT_MS = 15000;
    private static final int SHUTDOWN_FLUSH_TIMEOUT_MS = 1000;
    // A disconnected player can retain elimination reports until it rejoins.
    // Keep that recovery buffer finite on memory-constrained game phones.
    static final int MAX_QUEUED_PERSISTENT_MESSAGES = 64;
    // A blocked socket must not let pings or gameplay updates accumulate an
    // unbounded executor queue on a client phone.
    static final int MAX_PENDING_SEND_TASKS = 64;
    private static final int MAX_PENDING_PRIORITY_SEND_TASKS = 4;
    private static final int MAX_PENDING_PERSISTENT_DRAINS = 4;
    // Scoreboards sum values by team, so keep every untrusted row low enough
    // that a supported lobby cannot overflow an integer total.
    static final int MAX_SCOREBOARD_VALUE = Globals.MAX_SCOREBOARD_VALUE;
    static final String EXTRA_TERMINAL_EVENT_ID = "com.simplecoil.simplecoil.TCP_TERMINAL_EVENT_ID";
    static final String EXTRA_START_EVENT_ID = "com.simplecoil.simplecoil.TCP_START_EVENT_ID";
    static final String EXTRA_ROUND_END = "com.simplecoil.simplecoil.TCP_ROUND_END";
    private static final AtomicLong terminalEventIds = new AtomicLong();

    private volatile boolean keepListening = false;
    private volatile boolean isListening = false;
    private volatile boolean mIsDedicatedServer = false;
    private boolean mLobbyRegistered;
    private SharedLobby.Kind mLobbyHostKind = SharedLobby.Kind.AUTO_PHONE;
    private InetAddress mLobbyHostAddress;
    private long mLobbyHostStartedAt;
    private boolean mLobbyHostPlaying;
    private volatile long mLastServerTrafficAt;
    private boolean mDestroyed;
    private long mSessionGeneration;
    // A takeover receives the new UDP endpoint before it is safe to start a
    // second TCP reader. Let the retiring reader finish, then open one fresh
    // session to the replacement host.
    private boolean mRestartAfterHostTakeover;
    private InetAddress mSessionServerAddress;
    // Registration binds a player seat just as it binds a host. A delayed gun
    // status packet must not change the actor used by this TCP relationship.
    private byte mSessionPlayerID;
    private boolean mReceiverRegistered;
    private Socket mActiveSocket;
    private Thread mClientThread;
    private Intent mPendingTerminalEvent;
    private final GameClock mGameClock = new GameClock();
    private boolean mClockSynchronized;
    private String mClockEpoch;
    private boolean mClockResumePending;
    private boolean mRelayClockConnection;
    private boolean mClockGpsFixSent;
    private boolean mClockRequestQueued;
    private long mPendingClockRequest = -1;
    private long mLastClockSync;
    private long mLastStartRound;
    // Numeric round order belongs to one connection. The completed token also
    // survives automatic reconnects, where a restarted host may begin at ID 1.
    private long mLastCompletedRound;
    private String mLastCompletedRoundToken;
    private JSONObject mPendingStartInfo;
    private Intent mPendingStartIntent;
    private Intent mPendingGameStartEvent;
    private static final long CLOCK_REFRESH_MS = 30000;
    // Native Wi-Fi samples above 80 ms are unusable; do not spend five seconds
    // waiting for a lost probe before trying again on a recovering Wi-Fi link.
    private static final long CLOCK_REQUEST_TIMEOUT_MS = 500;
    // Let a valid 800 ms relay sample return before replacing its request.
    // Native Wi-Fi keeps its existing quicker lost-probe recovery.
    private static final long RELAY_CLOCK_REQUEST_TIMEOUT_MS = 2000;
    // Once a shared countdown has been announced, take one inexpensive probe
    // per second.  The probe only improves an already-good NTP estimate; it
    // never delays the countdown or floods the dedicated host with a new
    // calibration burst.
    private static final long COUNTDOWN_CLOCK_REFRESH_MS = 1000;
    private static final long START_CLOCK_ADJUSTMENT_THRESHOLD_MS = 50;
    // GPS time is optional and only refines an NTP-derived start when both
    // estimates already agree within the game's one-second sync target.
    private static final long GPS_START_REFINEMENT_LIMIT_MS = 1000;
    private long mActiveHostStartAt = -1;
    private long mActiveStartDuration;
    private long mActiveLocalStartAt = -1;
    private long mActiveStartRound;
    private String mActiveStartToken;
    private RoundReport mCompletedRoundReport;
    // Countdown clock refinement clears mActiveStartToken at GO. Statistics
    // retain a separate accepted token through the entire round/reconnect.
    private String mStatisticsRoundToken;
    private long mStatisticsStartAt = -1;
    private long mStatisticsEndAt;
    private String mTelemetryToken;
    private long mTelemetrySequence;
    private int mTelemetryShots;
    // Coalesce only cumulative shot statistics. Keep the tail outside the
    // reconnect queue so continuous firing cannot evict earlier hit reports.
    private static final long SHOT_REPORT_INTERVAL_MS = 250;
    private final Handler mShotHandler = new Handler(Looper.getMainLooper());
    private final Runnable mShotTimer = this::sendShotsWhenReady;
    private int mPendingShots, mShotLife, mShotGeneration;
    private long mNextShotReportAt;
    private JSONObject mPendingTelemetryResume;
    // Local-clock snapshots survive a transport reconnect, but never a new
    // round. They carry scan credits as well as buffs for peer-host takeover.
    private final Powerups.Authority mPowerupCache = new Powerups.Authority();
    private String mPowerupRoundToken;
    private final String[] mPowerupSeatIdentities = new String[Globals.MAX_PLAYER_ID + 1];
    private JSONObject mPendingPowerupFrame;
    private final Set<Long> mPendingLivePowerups = new LinkedHashSet<>();
    private final Set<Long> mUnacknowledgedPowerups = new LinkedHashSet<>();
    private final Set<Long> mSeenLivePowerups = new LinkedHashSet<>();
    private long mLastPowerupHostClock = -1;

    private volatile DataOutputStream out = null;
    private Queue<String> messageQueue = new ConcurrentLinkedQueue<>();
    private final Semaphore mSendTaskSlots = new Semaphore(MAX_PENDING_SEND_TASKS);
    // Session control frames retain reserved capacity when ordinary updates
    // already fill their bounded backlog.
    private final Semaphore mPrioritySendTaskSlots = new Semaphore(MAX_PENDING_PRIORITY_SEND_TASKS);
    // Persistent events are retained separately, so reserve only a few drain
    // tasks. A reconnect must retain its position behind registration but ahead
    // of follow-up state, even while a stale connection is still unwinding.
    private final Semaphore mPersistentDrainTaskSlots = new Semaphore(MAX_PENDING_PERSISTENT_DRAINS);
    private boolean mPersistentDrainRequested;
    private boolean mPongQueued;
    private final ExecutorService sendExecutor = new ThreadPoolExecutor(1, 1, 0L,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(MAX_PENDING_SEND_TASKS
            + MAX_PENDING_PRIORITY_SEND_TASKS + MAX_PENDING_PERSISTENT_DRAINS),
            runnable -> new Thread(runnable, "SimpleCoil TCP send"),
            new ThreadPoolExecutor.AbortPolicy());

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Reconnecting after a process restart must be initiated by the UI so it
        // uses the current lobby and player state.
        return START_NOT_STICKY;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        return super.onUnbind(intent);
    }

    public class LocalBinder extends Binder {
        TcpClient getService() {
            return TcpClient.this;
        }
    }

    private final IBinder mBinder = new LocalBinder();

    @Override
    public void onCreate() {
        super.onCreate();
        ContextCompat.registerReceiver(this, mGPSUpdateReceiver,
                new IntentFilter(NetMsg.NETMSG_GPSLOCUPDATE), ContextCompat.RECEIVER_NOT_EXPORTED);
        mReceiverRegistered = true;
    }

    @Override
    public void onDestroy() {
        final Socket socket;
        final Thread clientThread;
        synchronized (this) {
            mDestroyed = true;
            mSessionGeneration++;
            keepListening = false;
            out = null;
            resetPersistentMessagesLocked();
            mPendingTerminalEvent = null;
            mIsDedicatedServer = false;
            resetClockSyncLocked();
            socket = mActiveSocket;
            clientThread = mClientThread;
        }
        // Closing the socket also interrupts any sender blocked in a write.
        try { if (socket != null) socket.close(); } catch (IOException e) { /* ignored */ }
        if (clientThread != null)
            clientThread.interrupt();
        sendExecutor.shutdownNow();
        if (mReceiverRegistered) {
            unregisterReceiver(mGPSUpdateReceiver);
            mReceiverRegistered = false;
        }
        super.onDestroy();
    }

    public void sendTCPMessage(final String message) {
        sendTCPMessage(message, false);
    }

    public synchronized void sendTCPMessage(final String message, final boolean queueMessage) {
        if (mDestroyed)
            return;
        if (queueMessage) {
            enqueuePersistentLocked(message);
            return;
        }
        final DataOutputStream writer = out;
        if (writer == null) {
            Log.d(TAG, "Writer is null");
            return;
        }
        if (sendExecutor.isShutdown())
            return;
        scheduleSendTask(() -> {
            if (writer == out)
                writeMessage(writer, message);
        }, mSendTaskSlots);
    }

    private synchronized void sendPriorityTCPMessage(final String message) {
        if (mDestroyed)
            return;
        final DataOutputStream writer = out;
        if (writer == null || sendExecutor.isShutdown())
            return;
        scheduleSendTask(() -> {
            if (writer == out)
                writeMessage(writer, message);
        }, mPrioritySendTaskSlots);
    }

    private boolean scheduleSendTask(Runnable task, Semaphore slots) {
        if (!slots.tryAcquire())
            return false;
        try {
            sendExecutor.execute(() -> {
                try {
                    task.run();
                } finally {
                    slots.release();
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            // The service can be torn down after the caller checked its state.
            slots.release();
            Log.w(TAG, "TCP sender is shutting down", e);
            return false;
        }
    }

    private volatile String mGpsDeliveryRound;
    private volatile boolean mGpsDeliveryUdp;

    // Reuse the heartbeat worker to switch a single receiver back to TCP
    // even when that phone is stationary or has no location permission.
    private void updateGpsDelivery(DataOutputStream writer) {
        Globals g = Globals.getInstance();
        String active = g.mGpsLink.active(g, SystemClock.elapsedRealtime());
        final String token;
        synchronized (this) {
            if (!g.mGpsLink.supported || !g.mUseGPS || g.mLocalLobbyBenched
                    || g.mGameState == Globals.GAME_STATE_NONE || mStatisticsRoundToken == null
                    || mStatisticsRoundToken.equals(mLastCompletedRoundToken)) return;
            token = mStatisticsRoundToken;
        }
        boolean udp = token.equals(active);
        if (token.equals(mGpsDeliveryRound) && udp == mGpsDeliveryUdp) return;
        try {
            JSONObject mode = new JSONObject().put(GpsDelta.CAPABILITY, udp)
                    .put(TcpServer.JSON_ROUND_TOKEN, token);
            if (writer == out && writeMessage(writer, TcpServer.TCPMESSAGE_PREFIX
                    + TcpServer.TCPPREFIX_JSON + mode) && writer == out) {
                mGpsDeliveryUdp = udp;
                mGpsDeliveryRound = token;
            }
        } catch (JSONException e) {
            Log.w(TAG, "Cannot switch GPS delivery", e);
        }
    }

    private void sendPong() {
        synchronized (this) {
            if (mDestroyed || mPongQueued || out == null || sendExecutor.isShutdown())
                return;
            final DataOutputStream writer = out;
            mPongQueued = true;
            if (!scheduleSendTask(() -> {
                try {
                    if (writer == out && writeMessage(writer, TCP_CLIENT_PONG))
                        updateGpsDelivery(writer);
                } finally {
                    synchronized (TcpClient.this) {
                        mPongQueued = false;
                    }
                }
            }, mSendTaskSlots)) {
                mPongQueued = false;
            }
        }
    }

    private void resetPersistentMessagesLocked() {
        resetShotBatchLocked();
        messageQueue = new ConcurrentLinkedQueue<>();
        mPersistentDrainRequested = false;
    }

    private void enqueuePersistentLocked(String message) {
        // Record persistent events before scheduling work, so a reconnect
        // cannot drain the queue before an old writer reports its failure.
        while (messageQueue.size() >= MAX_QUEUED_PERSISTENT_MESSAGES)
            messageQueue.poll();
        messageQueue.offer(message);
        requestDrainLocked();
    }

    private synchronized void sendQueuedMessages() {
        // Registration and settings have already been scheduled on reconnect.
        if (out != null && mPendingShots > 0) {
            if (messageQueue.size() < MAX_QUEUED_PERSISTENT_MESSAGES) {
                flushShotsLocked();
                return;
            }
            // Let the writer free a slot before adding the offline total.
            sendShotsWhenReady();
        }
        requestDrainLocked();
    }

    private void requestDrainLocked() {
        mPersistentDrainRequested = true;
        scheduleQueuedMessagesLocked();
    }

    private void scheduleQueuedMessagesLocked() {
        final DataOutputStream writer = out;
        final Queue<String> pending = messageQueue;
        if (!mPersistentDrainRequested || writer == null || sendExecutor.isShutdown())
            return;
        if (!mPersistentDrainTaskSlots.tryAcquire())
            return;
        mPersistentDrainRequested = false;
        try {
            sendExecutor.execute(() -> {
                try {
                    while (writer == out) {
                        String message = pending.peek();
                        if (message == null || !writeMessage(writer, message))
                            return;
                        synchronized (TcpClient.this) {
                            // An overflowing queue may have retired the head
                            // while the native write was blocked.
                            if (pending.peek() == message) pending.poll();
                        }
                    }
                } finally {
                    mPersistentDrainTaskSlots.release();
                    synchronized (TcpClient.this) {
                        scheduleQueuedMessagesLocked();
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            mPersistentDrainTaskSlots.release();
            mPersistentDrainRequested = true;
            Log.w(TAG, "TCP sender is shutting down", e);
        }
    }

    private boolean writeMessage(DataOutputStream writer, String message) {
        try {
            writer.writeUTF(message);
            writer.flush();
            if (BuildConfig.DEBUG && !message.equals(TCP_CLIENT_PONG))
                Log.i(TAG, "sent: " + message);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "TCP write failed", e);
            synchronized (this) {
                // A failed write may have left a partial frame on the wire. Do
                // not send later events (or events after a failed registration)
                // on that stream; the reader loop will reconnect instead.
                if (out == writer)
                    out = null;
            }
            return false;
        }
    }

    private void resetClockSyncLocked() {
        resetClockSyncLocked(false);
    }

    private void resetClockSyncLocked(boolean retainOffset) {
        mClockResumePending = retainOffset && mClockEpoch != null
                && mGameClock.hasRecentCalibration(SystemClock.elapsedRealtime());
        mLobbyRegistered = false;
        mLobbyHostAddress = null;
        mLastServerTrafficAt = 0;
        if (!mClockResumePending) {
            mGameClock.reset();
            mClockEpoch = null;
        }
        mClockSynchronized = false;
        mRelayClockConnection = false;
        mClockGpsFixSent = false;
        mClockRequestQueued = false;
        mPendingClockRequest = -1;
        mLastClockSync = 0;
        mLastStartRound = 0;
        mLastCompletedRound = 0;
        mPendingStartInfo = null;
        mPendingStartIntent = null;
        mPendingGameStartEvent = null;
        clearActiveStartLocked();
        mPongQueued = false;
        mPendingPowerupFrame = null;
        mPendingLivePowerups.clear();
        mLastPowerupHostClock = -1;
    }

    public synchronized boolean isClockSynchronized() { return mClockSynchronized; }

    private void clearActiveStartLocked() {
        mActiveHostStartAt = -1;
        mActiveStartDuration = 0;
        mActiveLocalStartAt = -1;
        mActiveStartRound = 0;
        mActiveStartToken = null;
    }

    /**
     * The initial calibration burst establishes the start deadline. While
     * that deadline is still in the future, small follow-up probes can replace
     * it only with a materially better clock estimate.  Once the deadline has
     * passed, changing it would make an already-started round jump backwards.
     */
    private boolean hasActiveStartCountdownLocked(long now) {
        if (mActiveHostStartAt < 0 || mActiveLocalStartAt < 0)
            return false;
        if (now < mActiveLocalStartAt)
            return true;
        clearActiveStartLocked();
        return false;
    }

    private synchronized void requestClockSync() {
        if (mDestroyed || !keepListening || out == null || sendExecutor.isShutdown() || mClockRequestQueued)
            return;
        long now = SystemClock.elapsedRealtime();
        long requestTimeout = mRelayClockConnection ? RELAY_CLOCK_REQUEST_TIMEOUT_MS : CLOCK_REQUEST_TIMEOUT_MS;
        if (mPendingClockRequest >= 0 && now - mPendingClockRequest < requestTimeout)
            return;
        if (!mClockResumePending && mGameClock.samples() >= GameClock.SAMPLES_PER_SYNC) {
            boolean countdownActive = hasActiveStartCountdownLocked(now);
            long refreshInterval = countdownActive ? COUNTDOWN_CLOCK_REFRESH_MS : CLOCK_REFRESH_MS;
            if (now - mLastClockSync < refreshInterval)
                return;
            // The initial synchronization and ordinary background refreshes
            // use a fresh low-latency sample batch. A running countdown uses one
            // probe against the current best sample instead, which lets a
            // better low-latency exchange refine the deadline without making
            // every phone repeatedly enter a high-rate sampling burst.
            if (!countdownActive)
                mGameClock.beginSampling();
        }
        final DataOutputStream writer = out;
        final long generation = mSessionGeneration;
        mClockRequestQueued = true;
        if (!scheduleSendTask(() -> {
                final long sentAt;
                synchronized (TcpClient.this) {
                    if (!isCurrentSession(generation) || writer != out)
                        return;
                    // Timestamp at the writer, not when work was queued behind other frames.
                    sentAt = SystemClock.elapsedRealtime();
                    mPendingClockRequest = sentAt;
                    mClockRequestQueued = false;
                }
                try {
                    JSONObject request = new JSONObject().put(TcpServer.JSON_CLOCK_REQUEST, sentAt);
                    Globals.LocalGpsFix fix = Globals.getInstance().mLocalGpsFix;
                    final boolean includeGpsFix;
                    synchronized (TcpClient.this) {
                        // Seed this connection once, including reconnects with a known
                        // origin. Repeating the same fix in all twelve probes makes
                        // every clock reply wait for the host's shared GPS-state lock.
                        includeGpsFix = !mClockGpsFixSent && Globals.getInstance().mUseGPS
                                && fix != null && Globals.isFreshGpsFix(fix.elapsedMs, sentAt);
                    }
                    if (includeGpsFix) {
                        GpsWire.putPosition(request, null, fix.latitude, fix.longitude);
                        request.put(TcpServer.JSON_GPS_FIX_AGE, sentAt - fix.elapsedMs);
                    }
                    long gpsTime = Globals.getInstance().mGpsGameTime.utcTimeAtElapsed(sentAt, sentAt);
                    if (GpsGameTime.isValidUtcTime(gpsTime))
                        request.put(TcpServer.JSON_GPS_CLOCK, gpsTime);
                    if (writeMessage(writer, TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + request)
                            && includeGpsFix) {
                        synchronized (TcpClient.this) {
                            if (isCurrentSession(generation) && writer == out)
                                mClockGpsFixSent = true;
                        }
                    }
                } catch (JSONException e) {
                    Log.w(TAG, "Unable to request clock synchronization", e);
                }
            }, mPrioritySendTaskSlots)) {
            mClockRequestQueued = false;
        }
    }

    private void receiveClockSync(JSONObject reply, long receivedAt, long generation) throws JSONException {
        GpsOffset gpsOrigin = reply.has(GpsWire.ORIGIN) ? GpsWire.readOrigin(reply) : null;
        long sentAt = TcpJson.getLong(reply, TcpServer.JSON_CLOCK_REQUEST);
        long hostReceived = TcpJson.getLong(reply, TcpServer.JSON_CLOCK_RECEIVE);
        long hostSent = TcpJson.getLong(reply, TcpServer.JSON_CLOCK_SEND);
        Object epochValue = reply.opt(TcpServer.JSON_CLOCK_EPOCH);
        String epoch = epochValue instanceof String && !((String) epochValue).isEmpty()
                && ((String) epochValue).length() <= 64 ? (String) epochValue : null;
        boolean ready;
        boolean announceReady = false;
        synchronized (this) {
            if (!isCurrentSession(generation) || sentAt != mPendingClockRequest || sentAt < 0)
                return;
            mPendingClockRequest = -1;
            boolean resumed = false;
            if (mClockResumePending && mClockEpoch.equals(epoch)) {
                // A delayed reply cannot validate the retained offset. Leave
                // it available for the next low-latency verification probe.
                if (!GameClock.usableSample(sentAt, hostReceived, hostSent, receivedAt, mRelayClockConnection))
                    return;
                resumed = mGameClock.resume(sentAt, hostReceived, hostSent, receivedAt, mRelayClockConnection);
            }
            boolean epochChanged = mClockEpoch == null ? epoch != null && mGameClock.samples() > 0
                    : !mClockEpoch.equals(epoch);
            if (mClockResumePending || epochChanged) {
                if (!resumed) {
                    mGameClock.reset();
                    mClockSynchronized = false;
                }
                mClockResumePending = false;
            }
            mClockEpoch = epoch;
            boolean accepted = resumed || (mRelayClockConnection
                    ? mGameClock.recordRelay(sentAt, hostReceived, hostSent, receivedAt)
                    : mGameClock.record(sentAt, hostReceived, hostSent, receivedAt));
            if (!accepted) {
                // A follow-up probe can be rejected for excessive delay.  Keep
                // the last good estimate, but do not immediately retry in a
                // tight loop while a busy Wi-Fi link is recovering.
                if (mClockSynchronized)
                    mLastClockSync = receivedAt;
                return;
            }
            commitGpsOriginLocked(gpsOrigin);
            ready = mGameClock.samples() >= GameClock.SAMPLES_PER_SYNC;
            if (ready) {
                announceReady = !mClockSynchronized;
                mClockSynchronized = true;
                mLastClockSync = receivedAt;
                if (announceReady) {
                    JSONObject acknowledgment = new JSONObject().put(TcpServer.JSON_CLOCK_READY, true);
                    if (mClockEpoch != null)
                        acknowledgment.put(TcpServer.JSON_CLOCK_EPOCH, mClockEpoch);
                    sendPriorityTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON
                            + acknowledgment);
                }
            }
        }
        if (ready) {
            publishPendingStart(generation);
            publishClockAdjustedStart(generation);
            publishPendingPowerups(generation);
        } else {
            requestClockSync();
        }
    }

    private static JSONObject readStartInfo(JSONObject message) throws JSONException {
        long roundID = TcpJson.getLong(message, TcpServer.JSON_ROUND_ID);
        Object roundTokenValue = message.get(TcpServer.JSON_ROUND_TOKEN);
        if (!(roundTokenValue instanceof String))
            throw new JSONException("Invalid synchronized game round token");
        String roundToken = (String) roundTokenValue;
        long startAt = TcpJson.getLong(message, TcpServer.JSON_GAMESTART);
        long duration = TcpJson.getLong(message, TcpServer.JSON_GAMEDURATION);
        long gpsStartTime = GpsGameTime.INVALID_TIME;
        if (message.has(TcpServer.JSON_GPS_START_TIME)) {
            gpsStartTime = TcpJson.getLong(message, TcpServer.JSON_GPS_START_TIME);
            if (!GpsGameTime.isValidUtcTime(gpsStartTime))
                throw new JSONException("Invalid GPS synchronized start");
        }
        if (roundID <= 0 || !GameClock.validTimestamp(roundID) || !GameClock.validTimestamp(startAt)
                || duration < 0 || duration > Globals.MAX_GAME_LIMIT * 60000L
                || !TcpServer.isValidRoundToken(roundToken))
            throw new JSONException("Invalid synchronized game start");
        return TcpServer.createStartInfo(roundID, startAt, duration, roundToken, gpsStartTime);
    }

    private void queueSynchronizedStart(long generation, JSONObject startInfo, Intent intent) throws JSONException {
        synchronized (this) {
            if (!isCurrentSession(generation))
                return;
            long roundID = TcpJson.getLong(startInfo, TcpServer.JSON_ROUND_ID);
            if (startInfo.optString(TcpServer.JSON_ROUND_TOKEN).equals(mLastCompletedRoundToken))
                return;
            // Clock sync can delay publication of a start. Keep the newest plan
            // during that delay; otherwise a late packet for an older round can
            // replace a newer pending plan and start the wrong game.
            long pendingRoundID = mPendingStartInfo == null ? 0
                    : TcpJson.getLong(mPendingStartInfo, TcpServer.JSON_ROUND_ID);
            if (roundID <= mLastCompletedRound || roundID < mLastStartRound || (roundID == mLastStartRound
                    && NetMsg.NETMSG_STARTGAME.equals(intent.getAction()))
                    || roundID < pendingRoundID)
                return;
            mPendingStartInfo = startInfo;
            mPendingStartIntent = intent;
        }
        publishPendingStart(generation);
    }

    private synchronized void publishPendingStart(long generation) throws JSONException {
        if (!isCurrentSession(generation) || !mClockSynchronized || mPendingStartInfo == null)
            return;
        long hostStartAt = TcpJson.getLong(mPendingStartInfo, TcpServer.JSON_GAMESTART);
        long startAt = mGameClock.toLocalTime(hostStartAt);
        if (mPendingStartInfo.has(TcpServer.JSON_GPS_START_TIME)) {
            long gpsStartTime = TcpJson.getLong(mPendingStartInfo, TcpServer.JSON_GPS_START_TIME);
            long gpsStartAt = Globals.getInstance().mGpsGameTime.elapsedTimeForUtc(gpsStartTime,
                    SystemClock.elapsedRealtime());
            if (gpsStartAt >= 0 && Math.abs(gpsStartAt - startAt) <= GPS_START_REFINEMENT_LIMIT_MS)
                startAt = gpsStartAt;
        }
        long duration = TcpJson.getLong(mPendingStartInfo, TcpServer.JSON_GAMEDURATION);
        long roundID = TcpJson.getLong(mPendingStartInfo, TcpServer.JSON_ROUND_ID);
        Object roundTokenValue = mPendingStartInfo.get(TcpServer.JSON_ROUND_TOKEN);
        if (!(roundTokenValue instanceof String))
            throw new JSONException("Invalid pending game round token");
        String roundToken = (String) roundTokenValue;
        long now = SystemClock.elapsedRealtime();
        Intent intent = mPendingStartIntent;
        mPendingStartInfo = null;
        mPendingStartIntent = null;
        if (startAt - now > Globals.MAX_RESPAWN_TIME_SECONDS * 1000 + GameClock.MAX_ROUND_TRIP_MS)
            throw new JSONException("Synchronized start is too far in the future");
        mLastStartRound = roundID;
        if (duration > 0 && startAt + duration <= now) {
            // A start plan may reach a paused client after its timed round has
            // already expired. Finish that round without discarding the host's
            // calibrated lobby connection. Parser-only callers still receive
            // an end event instead of starting a fresh countdown.
            if (keepListening)
                finishRoundFromHost(roundToken);
            else {
                finishRoundToLobbyLocked(roundToken, roundID);
                broadcastIfCurrentSession(generation, new Intent(NetMsg.NETMSG_ENDGAME));
            }
            return;
        }
        mActiveHostStartAt = hostStartAt;
        mActiveStartDuration = duration;
        mActiveLocalStartAt = startAt;
        mActiveStartRound = roundID;
        if (!roundToken.equals(mActiveStartToken)) {
            Globals.getInstance().mEndGameVotes = 0;
            Globals.getInstance().mEndGameVoteRequested = false;
        }
        mActiveStartToken = roundToken;
        if (!roundToken.equals(mStatisticsRoundToken)) resetShotBatchLocked();
        mStatisticsRoundToken = roundToken;
        mStatisticsStartAt = startAt;
        mStatisticsEndAt = duration == 0 ? 0 : startAt + duration;
        applyTelemetryResumeLocked();
        intent.putExtra(NetMsg.INTENT_START_AT, startAt)
                .putExtra(NetMsg.INTENT_END_AT, duration == 0 ? 0 : startAt + duration)
                .putExtra(NetMsg.INTENT_ROUND_ID, roundID)
                .putExtra(NetMsg.INTENT_ROUND_TOKEN, roundToken)
                .putExtra(NetMsg.INTENT_PEER_GAME, !mIsDedicatedServer)
                .putExtra(EXTRA_START_EVENT_ID, terminalEventIds.incrementAndGet());
        if (roundToken.equals(mQrJoinRoundToken)) intent.putExtra(LiveJoin.INTENT, true);
        mPendingGameStartEvent = new Intent(intent);
        broadcastIfCurrentSession(generation, intent);
        // TCP remains a low-rate roster/control channel throughout peer rounds.
    }

    /**
     * Broadcast a local-only adjustment for a start that the activity is
     * already counting down to.  The host deadline itself remains unchanged;
     * only this phone's conversion from the host monotonic clock is refined.
     */
    private synchronized void publishClockAdjustedStart(long generation) {
        if (!isCurrentSession(generation) || !mClockSynchronized
                || mActiveHostStartAt < 0 || mActiveStartToken == null)
            return;
        long now = SystemClock.elapsedRealtime();
        if (!hasActiveStartCountdownLocked(now))
            return;
        final long adjustedStartAt;
        try {
            adjustedStartAt = mGameClock.toLocalTime(mActiveHostStartAt);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (Math.abs(adjustedStartAt - mActiveLocalStartAt) < START_CLOCK_ADJUSTMENT_THRESHOLD_MS)
            return;
        long adjustedEndAt = mActiveStartDuration == 0 ? 0 : adjustedStartAt + mActiveStartDuration;
        Intent adjustment = new Intent(NetMsg.NETMSG_STARTGAME)
                .putExtra(NetMsg.INTENT_START_TIME_ADJUSTMENT, true)
                .putExtra(NetMsg.INTENT_START_AT, adjustedStartAt)
                .putExtra(NetMsg.INTENT_END_AT, adjustedEndAt)
                .putExtra(NetMsg.INTENT_ROUND_ID, mActiveStartRound)
                .putExtra(NetMsg.INTENT_ROUND_TOKEN, mActiveStartToken)
                .putExtra(NetMsg.INTENT_PEER_GAME, !mIsDedicatedServer);
        mActiveLocalStartAt = adjustedStartAt;
        mStatisticsEndAt = adjustedEndAt;
        broadcastIfCurrentSession(generation, adjustment);
    }

    public synchronized Intent consumePendingGameStart(long eventId) {
        if (mPendingGameStartEvent == null || (eventId != 0
                && mPendingGameStartEvent.getLongExtra(EXTRA_START_EVENT_ID, 0) != eventId))
            return null;
        Intent event = new Intent(mPendingGameStartEvent);
        event.removeExtra(EXTRA_START_EVENT_ID);
        mPendingGameStartEvent = null;
        return event;
    }

    void startTcpClient() {
        synchronized (this) {
            if (mDestroyed || sendExecutor.isShutdown()) {
                Log.d(TAG, "Cannot start a destroyed TCP client");
                return;
            }
            if (keepListening) {
                Log.d(TAG, "Client is already listening");
                return;
            }
            if (isListening) {
                Log.e(TAG, "Please wait for client to stop listening");
                return;
            }
            final InetAddress serverAddress = Globals.getInstance().mServerIP;
            if (serverAddress == null) {
                Log.w(TAG, "Cannot start TCP client without a server address");
                return;
            }
            mSessionServerAddress = serverAddress;
            mSessionPlayerID = Globals.getInstance().mPlayerID;
            // An explicit start joins a new session. Only automatic reconnects
            // inside runTcpClientSession may replay events from the previous link.
            resetPersistentMessagesLocked();
            mPendingTerminalEvent = null;
            mLastCompletedRound = 0;
            mLastCompletedRoundToken = null;
            mIsDedicatedServer = false;
            resetClockSyncLocked();
            mSessionGeneration++;
            if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
                Globals.getInstance().mGpsOffset = null;
            keepListening = true;
            isListening = true;
            mClientThread = new Thread(() -> runTcpClient(serverAddress), "SimpleCoil TCP client");
            mClientThread.start();
        }
    }

    private void runTcpClient(InetAddress serverAddress) {
        try {
            runTcpClientSession(serverAddress);
        } catch (RuntimeException e) {
            // Shutdown may interrupt acquisition of a shared state lock before
            // the socket loop is entered. Never leave the service marked running.
            if (keepListening) {
                Log.e(TAG, "TCP client stopped unexpectedly", e);
                finishServerSession(NetMsg.NETMSG_SERVERUNREACHABLE);
            }
        } finally {
            final boolean restart;
            synchronized (this) {
                keepListening = false;
                isListening = false;
                mClientThread = null;
                restart = mRestartAfterHostTakeover && !mDestroyed;
                mRestartAfterHostTakeover = false;
            }
            if (restart)
                startTcpClient();
        }
    }

    private void runTcpClientSession(InetAddress serverAddress) {
        Globals.getmGPSDataSemaphore();
        try {
            synchronized (this) {
                if (!keepListening || mDestroyed)
                    return;
                if (Globals.getInstance().mGPSData == null)
                    Globals.getInstance().mGPSData = new HashMap<>();
                else
                    Globals.getInstance().mGPSData.clear();
            }
        } finally {
            Globals.getInstance().mGPSDataSemaphore.release();
        }
        Log.d(TAG, "Starting client...");
        Socket s = null;
        InputStream is = null;
        DataInputStream in = null;
        OutputStream os = null;
        int retryCount = MAX_REJOIN_TRIES;
        boolean rejoin = false;
        boolean wasConnected = false;
        while (retryCount > 0 && keepListening) {
            DataOutputStream connectionOut = null;
            try {
                if (wasConnected) {
                    wasConnected = false;
                    sendBroadcast(new Intent(NetMsg.NETMSG_NETWORKDISCONNECTED));
                }
                // Once connected, retain this host while a nearby relay forms.
                // Its Bluetooth setup can outlast the initial three join attempts,
                // including in the lobby before the operator starts a round.
                if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE && !rejoin)
                    retryCount--;
                s = new Socket();
                synchronized (this) {
                    if (!keepListening || mDestroyed)
                        break;
                    mActiveSocket = s;
                }
                // Discovery may find another host while this session is reconnecting.
                // Pending events belong only to the server selected at explicit start.
                s = connectGameSocket(s, serverAddress);
                synchronized (this) {
                    if (!keepListening || mDestroyed) { s.close();break; }
                    mActiveSocket = s;
                }
                s.setTcpNoDelay(true);
                is = s.getInputStream();
                in = new DataInputStream(is);
                TcpMessageReader messageReader = new TcpMessageReader();
                os = s.getOutputStream();
                connectionOut = new DataOutputStream(new BufferedOutputStream(os));
                synchronized (this) {
                    if (!keepListening || mDestroyed)
                        break;
                    // Publish the writer and enqueue registration as one operation,
                    // before gameplay threads can enqueue events for this connection.
                    out = connectionOut;
                    boolean relay = s instanceof com.simplecoil.protocol.RelayMesh.VirtualSocket;
                    // An automatic reconnect is still the same selected host.
                    // Retain its monotonic offset, but gate starts until one
                    // reply verifies the host epoch, delay and clock agreement.
                    resetClockSyncLocked(rejoin && relay == mRelayClockConnection);
                    mGpsDeliveryRound = null;
                    Globals.getInstance().mGpsLink.supported = false;
                    Globals.getInstance().mGpsReveals = 0;
                    mRelayClockConnection = relay;
                    sendPlayerInfo(rejoin);
                }
                wasConnected = true;
                if (rejoin)
                    sendBroadcast(new Intent(NetMsg.NETMSG_NETWORKCONNECTED));
                rejoin = true;
                long lastMessageAt = SystemClock.elapsedRealtime();
                retryCount = MAX_REJOIN_TRIES;
                while (keepListening && out == connectionOut) {
                    requestClockSync();
                    String message = messageReader.poll(in);
                    if (message != null) {
                        lastMessageAt = SystemClock.elapsedRealtime();
                        mLastServerTrafficAt = lastMessageAt;
                        if (message.equals(TcpServer.TCP_SERVER_PING))
                            sendPong();
                        else {
                            if (BuildConfig.DEBUG)
                                Log.i(TAG, "received: '" + message + "'");
                            if (message.startsWith(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON)) {
                                message = message.substring(TcpServer.TCPMESSAGE_PREFIX.length() + TcpServer.TCPPREFIX_JSON.length());
                                parseGameInfo(message);
                            } else if (message.startsWith(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG)) {
                                message = message.substring(TcpServer.TCPMESSAGE_PREFIX.length() + TcpServer.TCPPREFIX_MESG.length());
                                if (message.startsWith(NetMsg.NETMSG_ELIMINATED)) {
                                    message = message.substring(NetMsg.NETMSG_ELIMINATED.length());
                                    final int playerID;
                                    try {
                                        playerID = Integer.parseInt(message);
                                    } catch (NumberFormatException e) {
                                        Log.w(TAG, "Ignoring malformed elimination player ID");
                                        continue;
                                    }
                                    if (!Globals.isValidPlayerID(playerID) || playerID <= 0) {
                                        Log.w(TAG, "Ignoring elimination for invalid player ID " + playerID);
                                        continue;
                                    }
                                    byte id = (byte) playerID;
                                    Intent intent = new Intent(NetMsg.NETMSG_ELIMINATED);
                                    intent.putExtra(UDPListenerService.INTENT_PLAYERID, id);
                                    sendBroadcast(intent);
                                } else if (message.equals(NetMsg.NETMSG_TEAMELIMINATED)) {
                                    sendBroadcast(new Intent(NetMsg.NETMSG_TEAMELIMINATED));
                                } else if (message.equals(NetMsg.NETMSG_RESPAWNGRANTED)) {
                                    sendBroadcast(new Intent(NetMsg.NETMSG_RESPAWNGRANTED));
                                } else if (message.equals(NetMsg.NETMSG_ENDGAME)) {
                                    finishRoundFromHost(null);
                                } else if (message.equals(NetMsg.NETMSG_STARTGAME)) {
                                    Log.w(TAG, "Ignoring a start without a synchronized deadline");
                                } else if (message.equals(NetMsg.NETMSG_CLOCKSYNCWAITING)) {
                                    sendBroadcast(new Intent(NetMsg.NETMSG_CLOCKSYNCWAITING));
                                } else if (message.equals(NetMsg.NETMSG_SERVERCANCEL)) {
                                    finishServerSession(NetMsg.NETMSG_SERVERCANCEL);
                                    break;
                                }
                            } else if (message.equals(NetMsg.NETMSG_VERSIONERROR)) {
                                finishServerSession(NetMsg.NETMSG_VERSIONERROR);
                                break;
                            } else {
                                Log.d(TAG, "unknown tcp message received");
                            }
                        }
                    } else {
                        int readWait = mIsDedicatedServer ? TcpServer.TCP_DEDICATED_READ_WAIT_MS : TcpServer.TCP_READ_WAIT_MS;
                        boolean sampling;
                        synchronized (this) {
                            sampling = mClockResumePending || mGameClock.samples() < GameClock.SAMPLES_PER_SYNC
                                    || mPendingClockRequest >= 0;
                        }
                        sleep(sampling ? TcpServer.CLOCK_READ_WAIT_MS : readWait);
                        long now = SystemClock.elapsedRealtime();
                        long idleTimeout = s instanceof com.simplecoil.protocol.RelayMesh.VirtualSocket
                                ? RELAY_SERVER_IDLE_TIMEOUT_MS : 35L * readWait;
                        if (now - lastMessageAt >= idleTimeout) {
                            Log.d(TAG, "no ping from server, disconnecting");
                            break;
                        }
                    }
                }
            } catch (ConnectException e) {
                Log.d(TAG, "Server not running: " + e.getLocalizedMessage());
                waitBeforeReconnect();
            } catch (IOException e) {
                e.printStackTrace();
                waitBeforeReconnect();
            } catch (RuntimeException e) {
                Log.e(TAG, "Invalid TCP data; reconnecting", e);
                waitBeforeReconnect();
            } finally {
                if (!keepListening)
                    flushBeforeDisconnect(connectionOut);
                try { if (s != null) s.close(); } catch (Exception e) { /* ignored */ }
                try { if (is != null) is.close(); } catch (Exception e) { /* ignored */ }
                try { if (in != null) in.close(); } catch (Exception e) { /* ignored */ }
                try { if (os != null) os.close(); } catch (Exception e) { /* ignored */ }
                try { if (connectionOut != null) connectionOut.close(); } catch (Exception e) { /* ignored */ }
                synchronized (this) {
                    if (out == connectionOut && connectionOut != null) {
                        out = null;
                        Globals globals = Globals.getInstance();
                        if (globals.mGpsReveals != 0) {
                            globals.mGpsReveals = 0;
                            sendBroadcast(new Intent(NetMsg.NETMSG_GPSDATAUPDATE)
                                    .putExtra(GpsDelta.REVEALS, true));
                        }
                    }
                    if (mActiveSocket == s)
                        mActiveSocket = null;
                }
            }
        }
        if (retryCount == 0 && keepListening) {
            finishServerSession(NetMsg.NETMSG_SERVERUNREACHABLE);
        }
        Log.d(TAG, "Client stopping");
    }

    /** Resolve the native or nearby transport while the worker owns cancellation. */
    Socket connectGameSocket(Socket nativeSocket, InetAddress serverAddress) throws IOException {
        try {
            nativeSocket.connect(new InetSocketAddress(serverAddress, TcpServer.TCP_SERVER_PORT), CONNECTION_TIMEOUT_MS);
            return nativeSocket;
        } catch (IOException wifiUnavailable) {
            try { nativeSocket.close(); } catch (IOException ignored) { }
            Socket fallback = GameRelayService.open(serverAddress, TcpServer.TCP_SERVER_PORT, CONNECTION_TIMEOUT_MS);
            if (fallback == null) throw wifiUnavailable;
            return fallback;
        }
    }

    private void finishServerSession(String action) {
        final Intent notification;
        synchronized (this) {
            // A terminal frame can already be parsed when the user leaves or
            // stops the client. Do not let that retired session restore an
            // ENDGAME/CANCEL event after its state was deliberately cleared.
            if (mDestroyed || !keepListening)
                return;
            // Terminal messages must stop reconnecting even while the activity
            // is paused and its broadcast receiver is not registered.
            keepListening = false;
            mSessionGeneration++;
            out = null;
            resetPersistentMessagesLocked();
            // This terminal event ends the server relationship. Retaining the
            // old dedicated flag makes the next peer-host lobby send its
            // gameplay traffic down a stopped TCP connection.
            mIsDedicatedServer = false;
            mPowerupCache.resetRound();
            mPowerupRoundToken = null;
            mSeenLivePowerups.clear();
            mUnacknowledgedPowerups.clear();
            notification = new Intent(action).putExtra(EXTRA_TERMINAL_EVENT_ID, terminalEventIds.incrementAndGet());
            mPendingTerminalEvent = notification;
            resetClockSyncLocked();
        }
        sendBroadcast(new Intent(notification));
    }

    /** Retire gameplay only; the same host and clock remain valid for the next round. */
    public synchronized void finishRoundToLobby(String roundToken) {
        if (roundToken == null || roundToken.equals(mLastCompletedRoundToken))
            return;
        if (!roundToken.equals(mStatisticsRoundToken)
                && !roundToken.equals(mActiveStartToken)
                && (mPendingStartInfo == null
                || !roundToken.equals(mPendingStartInfo.optString(TcpServer.JSON_ROUND_TOKEN))))
            return;
        long completed = mLastStartRound;
        if (mPendingStartInfo != null)
            completed = Math.max(completed, mPendingStartInfo.optLong(TcpServer.JSON_ROUND_ID));
        finishRoundToLobbyLocked(roundToken, completed);
    }

    private void finishRoundToLobbyLocked(String roundToken, long completed) {
        if (out != null) flushShotsLocked();
        mLastCompletedRound = Math.max(mLastCompletedRound, completed);
        if (roundToken == null) roundToken = mStatisticsRoundToken;
        if (roundToken != null) mLastCompletedRoundToken = roundToken;
        mGpsDeliveryRound = null;
        Globals.getInstance().mGpsReveals = 0;
        mPendingStartInfo = null;
        mPendingStartIntent = null;
        mPendingGameStartEvent = null;
        clearActiveStartLocked();
        mPowerupCache.resetRound();
        mPowerupRoundToken = null;
        mPendingPowerupFrame = null;
        mPendingLivePowerups.clear();
        mSeenLivePowerups.clear();
        mUnacknowledgedPowerups.clear();
        mPendingTelemetryResume = null;
        resetPersistentMessagesLocked();
    }

    private void finishRoundFromHost(String roundToken) {
        final Intent notification;
        synchronized (this) {
            if (mDestroyed || !keepListening) return;
            if (roundToken == null) roundToken = mStatisticsRoundToken;
            long completed = mLastStartRound;
            if (mPendingStartInfo != null) {
                completed = Math.max(completed, mPendingStartInfo.optLong(TcpServer.JSON_ROUND_ID));
                if (roundToken == null)
                    roundToken = mPendingStartInfo.optString(TcpServer.JSON_ROUND_TOKEN, null);
            }
            finishRoundToLobbyLocked(roundToken, completed);
            mLobbyHostPlaying = false;
            notification = new Intent(NetMsg.NETMSG_ENDGAME)
                    .putExtra(EXTRA_ROUND_END, true)
                    .putExtra(EXTRA_TERMINAL_EVENT_ID, terminalEventIds.incrementAndGet());
            if (roundToken != null) notification.putExtra(NetMsg.INTENT_ROUND_TOKEN, roundToken);
            mPendingTerminalEvent = notification;
        }
        sendBroadcast(new Intent(notification));
    }

    public Intent consumePendingTerminalEvent() {
        return consumePendingTerminalEvent(0);
    }

    public synchronized Intent consumePendingTerminalEvent(long eventId) {
        if (mPendingTerminalEvent == null || (eventId != 0
                && mPendingTerminalEvent.getLongExtra(EXTRA_TERMINAL_EVENT_ID, 0) != eventId))
            return null;
        Intent event = new Intent(mPendingTerminalEvent);
        event.removeExtra(EXTRA_TERMINAL_EVENT_ID);
        mPendingTerminalEvent = null;
        return event;
    }

    private void flushBeforeDisconnect(DataOutputStream writer) {
        synchronized (this) {
            // A rejected/ended session or destroyed service should close immediately.
            if (writer == null || writer != out || mDestroyed || sendExecutor.isShutdown())
                return;
        }
        Future<?> barrier = null;
        try {
            // This runs only on the reader thread. UI shutdown never waits for
            // networking, and the socket stays open for already queued messages.
            barrier = sendExecutor.submit(() -> { });
            barrier.get(SHUTDOWN_FLUSH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            if (barrier != null) barrier.cancel(false);
            Log.w(TAG, "Closing TCP connection after sender shutdown timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | RejectedExecutionException e) {
            Log.w(TAG, "TCP sender stopped before pending writes completed", e);
        }
    }

    public void sendPlayerNameChange() {
        try {
            JSONObject playerInfo = new JSONObject();
            playerInfo.put(TcpServer.JSON_PLAYERID, sessionPlayerID());
            playerInfo.put(TcpServer.JSON_PLAYERNAMECHANGE, Globals.getInstance().mPlayerName);
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + playerInfo.toString();
            sendTCPMessage(message);
            sendQueuedMessages();
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    public void sendBalancedCheckIn() {
        try {
            JSONObject checkIn = new JSONObject().put(TcpServer.JSON_BALANCED_CHECKIN, true);
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + checkIn);
        } catch (JSONException e) {
            Log.w(TAG, "Unable to send balanced team check-in", e);
        }
    }

    /** Requests are retryable, source-bound, and scoped to the current life. */
    public synchronized boolean requestPowerup(int scannedMask, int life) {
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        if (mDestroyed || !keepListening || out == null || sendExecutor.isShutdown()
                || roster == null || scannedMask < 1 || scannedMask > 255 || life < 0
                || life > MAX_SCOREBOARD_VALUE) return false;
        try {
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON
                    + new JSONObject().put(TcpServer.JSON_POWERUP_SCAN, scannedMask)
                    .put(TcpServer.JSON_POWERUP_LIFE, life).put(TcpServer.JSON_ROUND_TOKEN, roster.token);
            final DataOutputStream writer = out;
            return scheduleSendTask(() -> {
                if (writer == out) writeMessage(writer, message);
            }, mSendTaskSlots);
        } catch (JSONException e) { return false; }
    }

    private static boolean samePowerup(Powerups.Grant first, Powerups.Grant second) {
        return first.id == second.id && first.source == second.source && first.sourceLife == second.sourceLife
                && first.kind == second.kind && first.scanCost == second.scanCost && first.expiresAt == second.expiresAt
                && Arrays.equals(first.targets, second.targets) && Arrays.equals(first.targetLives, second.targetLives);
    }

    private void receivePowerupFrame(JSONObject frame, long generation) throws JSONException {
        Object tokenValue = frame.get(TcpServer.JSON_ROUND_TOKEN);
        if (!(tokenValue instanceof String) || !TcpServer.isValidRoundToken((String) tokenValue))
            throw new JSONException("Invalid power-up round token");
        String token = (String) tokenValue;
        Powerups.Snapshot snapshot = TcpServer.readPowerupSnapshot(frame);
        // Validate relationships and target ordering before touching any cache.
        if (!new Powerups.Authority().restore(snapshot, snapshot.capturedAt))
            throw new JSONException("Invalid power-up authority snapshot");
        Powerups.Grant live = frame.has(TcpServer.JSON_POWERUP_GRANT)
                ? TcpServer.readPowerupGrant(frame.getJSONObject(TcpServer.JSON_POWERUP_GRANT), snapshot.capturedAt) : null;
        if (live != null) {
            boolean found = false;
            for (Powerups.Grant grant : snapshot.grants) if (samePowerup(live, grant)) found = true;
            if (!found) throw new JSONException("Live power-up missing from authority snapshot");
        }
        synchronized (this) {
            RoundRoster roster = Globals.getInstance().mRoundRoster;
            if (!isCurrentSession(generation) || token.equals(mLastCompletedRoundToken)
                    || roster == null || !token.equals(roster.token)) return;
            if (!token.equals(mPowerupRoundToken)) {
                mPowerupCache.resetRound();
                Arrays.fill(mPowerupSeatIdentities, null);
                mSeenLivePowerups.clear();
                mUnacknowledgedPowerups.clear();
                mPendingLivePowerups.clear();
                mPowerupRoundToken = token;
                mLastPowerupHostClock = -1;
            }
            // Calibration can precede a reconnect snapshot. Retain one complete
            // bounded snapshot and its live-event IDs until the clock is ready.
            if (snapshot.capturedAt < mLastPowerupHostClock) return;
            if (mPendingPowerupFrame != null && (snapshot.nextId < TcpServer.readPowerupSnapshot(mPendingPowerupFrame).nextId
                    || snapshot.capturedAt < TcpServer.readPowerupSnapshot(mPendingPowerupFrame).capturedAt))
                return;
            mPendingPowerupFrame = new JSONObject(frame.toString());
            if (live != null && !mSeenLivePowerups.contains(live.id)) {
                mPendingLivePowerups.add(live.id);
                while (mPendingLivePowerups.size() > Powerups.MAX_ACTIVE_GRANTS)
                    mPendingLivePowerups.remove(mPendingLivePowerups.iterator().next());
            }
        }
        publishPendingPowerups(generation);
    }

    private synchronized void publishPendingPowerups(long generation) throws JSONException {
        if (!isCurrentSession(generation) || !mClockSynchronized || mPendingPowerupFrame == null) return;
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        if (roster == null || !roster.token.equals(mPowerupRoundToken)) {
            mPendingPowerupFrame = null;
            mPendingLivePowerups.clear();
            return;
        }
        Powerups.Snapshot remote = TcpServer.readPowerupSnapshot(mPendingPowerupFrame);
        long now = SystemClock.elapsedRealtime();
        syncPowerupSeatsLocked(roster);
        List<Powerups.Grant> local = new ArrayList<>();
        for (Powerups.Grant grant : remote.grants) {
            long expiry = Math.min(mGameClock.toLocalTime(grant.expiresAt), now + Powerups.durationMillis(grant.kind));
            // Even delayed delivery/import keeps the original absolute expiry.
            if (expiry <= now) continue;
            local.add(new Powerups.Grant(grant.id, grant.source, grant.sourceLife, grant.kind,
                    grant.targets, grant.targetLives, expiry, grant.scanCost));
        }
        boolean accepted = mPowerupCache.restore(new Powerups.Snapshot(remote.nextId, now, local, remote.players), now);
        mPendingPowerupFrame = null;
        if (accepted) {
            mLastPowerupHostClock = remote.capturedAt;
            for (Powerups.Grant grant : mPowerupCache.activeGrants(now)) {
                if (mPendingLivePowerups.contains(grant.id) && !mSeenLivePowerups.contains(grant.id))
                    mUnacknowledgedPowerups.add(grant.id);
                boolean live = mUnacknowledgedPowerups.contains(grant.id);
                if (live || !Powerups.isInstant(grant.kind))
                    broadcastIfCurrentSession(generation, TcpServer.powerupIntent(grant, mPowerupRoundToken, !live));
            }
            while (mUnacknowledgedPowerups.size() > Powerups.MAX_ACTIVE_GRANTS)
                mUnacknowledgedPowerups.remove(mUnacknowledgedPowerups.iterator().next());
        }
        mPendingLivePowerups.clear();
    }

    /** Only an applied live event is acknowledged; a missed broadcast remains retryable. */
    public synchronized void acknowledgePowerup(long id) {
        if (!mUnacknowledgedPowerups.remove(id)) return;
        mSeenLivePowerups.add(id);
        while (mSeenLivePowerups.size() > Powerups.MAX_ACTIVE_GRANTS)
            mSeenLivePowerups.remove(mSeenLivePowerups.iterator().next());
    }

    private void syncPowerupSeatsLocked(RoundRoster roster) {
        for (int id = 1; id <= Globals.MAX_PLAYER_ID; id++) {
            RoundRoster.Member member = roster.seat(id);
            String identity = member == null ? null : member.identity;
            if (mPowerupSeatIdentities[id] != null && !mPowerupSeatIdentities[id].equals(identity))
                mPowerupCache.resetPlayer(id);
            mPowerupSeatIdentities[id] = identity;
        }
    }

    /** A paused activity restores buffs and unacknowledged, unexpired live events. */
    public synchronized void replayPowerups() {
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        if (mDestroyed || roster == null || !roster.token.equals(mPowerupRoundToken)) return;
        syncPowerupSeatsLocked(roster);
        for (Powerups.Grant grant : mPowerupCache.activeGrants(SystemClock.elapsedRealtime())) {
            boolean live = mUnacknowledgedPowerups.contains(grant.id);
            if (live || !Powerups.isInstant(grant.kind))
                sendBroadcast(TcpServer.powerupIntent(grant, mPowerupRoundToken, !live));
        }
    }

    /** Export local absolute deadlines for a seamless playing-phone takeover. */
    public synchronized JSONObject powerupAuthoritySnapshot() {
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        if (mDestroyed || roster == null || !roster.token.equals(mPowerupRoundToken)) return null;
        syncPowerupSeatsLocked(roster);
        try { return TcpServer.powerupSnapshotJson(mPowerupRoundToken, mPowerupCache.snapshot(SystemClock.elapsedRealtime())); }
        catch (JSONException e) { return null; }
    }

    private void sendPlayerInfo(boolean rejoin) {
        try {
            JSONObject playerInfo = new JSONObject();
            playerInfo.put(TcpServer.JSON_PLAYERID, sessionPlayerID());
            playerInfo.put(TcpServer.JSON_PLAYERNAME, Globals.getInstance().mPlayerName);
            // A laptop resolves this device to its saved person. Peer hosts
            // must keep the original device identity across reconnects too.
            playerInfo.put(LiveJoin.IDENTITY, LiveJoin.deviceIdentity(this));
            playerInfo.put(EventMode.DEVICE_IDENTITY, LiveJoin.deviceIdentity(this));
            playerInfo.put(EventMode.CAPABILITY, 2);
            playerInfo.put(com.simplecoil.protocol.RelayConfig.NODE, GameRelayService.node(this));
            playerInfo.put(com.simplecoil.protocol.RelayConfig.P2P, GameRelayService.p2p());
            playerInfo.put(com.simplecoil.protocol.RelayConfig.BLUETOOTH, GameRelayService.bluetoothAddress());
            if (Globals.getInstance().mRequestedJoinTeam > 0)
                playerInfo.put(LiveJoin.TEAM, Globals.getInstance().mRequestedJoinTeam);
            playerInfo.put(TcpServer.JSON_LOBBY_READY, Globals.getInstance().mLocalLobbyReady);
            playerInfo.put(TcpServer.JSON_LOBBY_BENCHED, Globals.getInstance().mLocalLobbyBenched);
            RoundRoster activeRoster = Globals.getInstance().mRoundRoster;
            String historyToken = Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                    && activeRoster != null ? activeRoster.token : null;
            playerInfo.put(TcpServer.JSON_PRIOR_KILLS, historyToken == null ? PlayerHistory.kills(this)
                    : PlayerHistory.baselineKills(this, historyToken));
            playerInfo.put(TcpServer.JSON_PRIOR_DEATHS, historyToken == null ? PlayerHistory.deaths(this)
                    : PlayerHistory.baselineDeaths(this, historyToken));
            String savedBaselineToken = PlayerHistory.baselineRoundToken(this);
            if (TcpServer.isValidRoundToken(savedBaselineToken)) {
                playerInfo.put(TcpServer.JSON_HISTORY_ROUND_TOKEN, savedBaselineToken);
                playerInfo.put(TcpServer.JSON_HISTORY_BASELINE_KILLS,
                        PlayerHistory.baselineKills(this, savedBaselineToken));
                playerInfo.put(TcpServer.JSON_HISTORY_BASELINE_DEATHS,
                        PlayerHistory.baselineDeaths(this, savedBaselineToken));
            }
            playerInfo.put(TcpServer.JSON_ROUND_ANALYTICS, true);
            if (rejoin) {
                Log.d(TAG, "Attempting to rejoin server");
                playerInfo.put(TcpServer.JSON_REJOIN, true);
            }
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + playerInfo.toString();
            sendPriorityTCPMessage(message);
            // The registration frame establishes the player ID that authorizes
            // the settings frame. Send saved settings immediately afterward so
            // a player does not silently use server defaults until opening the
            // settings dialog again.
            sendPlayerSettings(true);
            sendQueuedMessages();
        } catch (JSONException e) {
            e.printStackTrace();
        }
        // A disarm can happen while offline. Re-publish zero as well as paired
        // IDs on registration so reconnecting cannot resurrect stale ownership.
        sendPlayerGrenade(true);
    }
//TODO player presets
    public void sendLobbyReady() {
        try {
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON
                    + new JSONObject().put(TcpServer.JSON_LOBBY_READY,
                    Globals.getInstance().mLocalLobbyReady)
                            .put(com.simplecoil.protocol.RelayConfig.NODE, GameRelayService.node(this))
                            .put(com.simplecoil.protocol.RelayConfig.P2P, GameRelayService.p2p())
                            .put(com.simplecoil.protocol.RelayConfig.BLUETOOTH, GameRelayService.bluetoothAddress()), false);
        } catch (JSONException e) {
            Log.w(TAG, "Unable to publish lobby readiness", e);
        }
    }

    public void sendEventLockStatus(String status) {
        if (!java.util.Arrays.asList("locked", "pinned", "none", "error").contains(status)) return;
        try {
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON
                    + new JSONObject().put(EventMode.LOCK_STATUS, status), false);
        } catch (JSONException exception) { Log.w(TAG, "Unable to publish event lock status", exception); }
    }

    public void sendBatteryStatus(JSONObject report) {
        try { sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON
                + new JSONObject().put(EventMode.BATTERY, report), false); }
        catch (JSONException exception) { Log.w(TAG, "Unable to publish battery status", exception); }
    }

    public boolean voteToEndGame(String roundToken, boolean approve) {
        synchronized (this) {
            if (!isDedicatedServer() || !TcpServer.isValidRoundToken(roundToken)
                    || !roundToken.equals(mStatisticsRoundToken) || !keepListening) return false;
        }
        try {
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON
                    + new JSONObject().put(TcpServer.JSON_END_VOTE, approve)
                    .put(TcpServer.JSON_ROUND_TOKEN, roundToken), true);
            return true;
        } catch (JSONException e) { return false; }
    }

    /** A lobby snapshot may arrive while its activity is paused for gun pairing. */
    synchronized boolean hasClientSession() {
        return !mDestroyed && (keepListening || isListening);
    }

    /** Includes automatic reconnects, but excludes stopped or replaced sessions. */
    synchronized boolean hasClientSession(InetAddress host) {
        return !mDestroyed && keepListening && host != null && host.equals(mSessionServerAddress);
    }

    private synchronized byte sessionPlayerID() {
        return !mDestroyed && keepListening && mSessionServerAddress != null
                ? mSessionPlayerID : Globals.getInstance().mPlayerID;
    }

    public synchronized boolean hasLobbyConnection() {
        return !mDestroyed && keepListening && out != null && mLobbyRegistered;
    }

    synchronized SharedLobby.Host lobbyHost(long now) {
        if (!hasLobbyConnection() || mLobbyHostAddress == null
                || now - mLastServerTrafficAt >= SharedLobby.EXPIRY_MS) return null;
        return new SharedLobby.Host(mLobbyHostAddress, mLobbyHostKind, mLobbyHostPlaying,
                mLastServerTrafficAt, mLastServerTrafficAt - mLobbyHostStartedAt);
    }

    public void sendPlayerSettings() {
        sendPlayerSettings(false);
    }

    private void sendPlayerSettings(boolean priority) {
        try {
            JSONObject playerSettings = new JSONObject();
            playerSettings.put(TcpServer.JSON_PLAYERSETTINGS, true);
            playerSettings.put(TcpServer.JSON_PLAYERID, sessionPlayerID());
            playerSettings.put(TcpServer.JSON_HEALTH, Globals.getInstance().mFullHealth);
            playerSettings.put(TcpServer.JSON_RELOAD_SHOTS, Globals.getInstance().mFullReload & 0xff);
            playerSettings.put(TcpServer.JSON_RELOAD_TIME, Globals.getInstance().mReloadTime);
            playerSettings.put(TcpServer.JSON_RELOAD_ON_EMPTY, Globals.getInstance().mReloadOnEmpty);
            playerSettings.put(TcpServer.JSON_SPAWN_TIME, Globals.getInstance().mRespawnTime);
            playerSettings.put(TcpServer.JSON_DAMAGE, Globals.getInstance().mDamage);
            if (Globals.getInstance().mOverrideLives)
                playerSettings.put(TcpServer.JSON_LIVESLIMIT, Globals.getInstance().mOverrideLivesVal);
            playerSettings.put(TcpServer.JSON_SHOT_MODE_SINGLE, Globals.getInstance().mAllowSingleShotMode);
            playerSettings.put(TcpServer.JSON_SHOT_MODE_BURST3, Globals.getInstance().mAllowBurst3ShotMode);
            playerSettings.put(TcpServer.JSON_SHOT_MODE_AUTO, Globals.getInstance().mAllowAutoShotMode);
            playerSettings.put(TcpServer.JSON_FIRING_MODE, Globals.getInstance().mCurrentFiringMode);
     // TODO checks
          //  playerSettings.put(TcpServer.JSON_PLAYER_PRESET, Globals.getInstance().mCurrentPlayerPreset);
          //  playerSettings.put(TcpServer.JSON_WEAPON_PRESET, Globals.getInstance().mCurrentWeaponPreset);
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + playerSettings.toString();
            if (priority)
                sendPriorityTCPMessage(message);
            else
                sendTCPMessage(message);
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    public void sendPlayerGrenade() {
        sendPlayerGrenade(false);
    }

    /** Send the first ammo decrement immediately, then one total per window. */
    public synchronized void reportHostedShots(int count) {
        if (count < 1 || count > Globals.MAX_RELOAD_COUNT) return;
        RoundRoster.Member member = telemetryMember();
        if (member == null) return;
        if (mPendingShots > 0 && member.generation != mShotGeneration)
            resetShotBatchLocked();
        mShotGeneration = member.generation;
        mShotLife = member.deaths;
        boolean first = mPendingShots == 0;
        mPendingShots = (int) Math.min(Globals.MAX_SCOREBOARD_VALUE, (long) mPendingShots + count);
        // Once the host freezes its final report it cannot accept a late
        // total. Avoid holding even the trailing shot near a timed ending.
        if (mStatisticsEndAt > 0 && mStatisticsEndAt - SystemClock.elapsedRealtime() <= 1000
                && out != null && mPersistentDrainTaskSlots.availablePermits() > 0
                && messageQueue.size() < MAX_QUEUED_PERSISTENT_MESSAGES)
            flushShotsLocked();
        else if (first)
            sendShotsWhenReady();
    }

    private synchronized void sendShotsWhenReady() {
        if (mPendingShots == 0 || out == null) return;
        long delay = mNextShotReportAt - SystemClock.elapsedRealtime();
        // A blocked writer already has an earlier event to deliver. Keep
        // accumulating until it advances or an ordering boundary forces a flush.
        if (delay <= 0 && messageQueue.isEmpty())
            flushShotsLocked();
        else {
            mShotHandler.removeCallbacks(mShotTimer);
            mShotHandler.postDelayed(mShotTimer, delay > 0 ? delay : SHOT_REPORT_INTERVAL_MS);
        }
    }

    private void resetShotBatchLocked() {
        mShotHandler.removeCallbacks(mShotTimer);
        mPendingShots = 0;
        mNextShotReportAt = 0;
    }

    private void flushShotsLocked() {
        if (mPendingShots == 0 || out == null
                || messageQueue.size() >= MAX_QUEUED_PERSISTENT_MESSAGES) return;
        int count = mPendingShots;
        resetShotBatchLocked();
        mNextShotReportAt = SystemClock.elapsedRealtime() + SHOT_REPORT_INTERVAL_MS;
        try {
            JSONObject telemetry = telemetryFrame(mShotGeneration, mShotLife);
            mTelemetryShots = (int) Math.min(Globals.MAX_SCOREBOARD_VALUE, (long) mTelemetryShots + count);
            telemetry.put(TcpServer.JSON_TELEMETRY, TcpServer.JSON_TELEMETRY_SHOT);
            // A long outage may span several magazines. Both hosts use the
            // cumulative total for replay and require a count from 1 to 255.
            telemetry.put(TcpServer.JSON_TELEMETRY_COUNT, Math.min(count, Globals.MAX_RELOAD_COUNT));
            telemetry.put(TcpServer.JSON_TELEMETRY_TOTAL, mTelemetryShots);
            enqueuePersistentLocked(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + telemetry);
        } catch (JSONException e) {
            Log.w(TAG, "Unable to encode hosted shot telemetry", e);
        }
    }

    /**
     * The receiving phone is the one that can verify an IR hit. Reporting the
     * attacker's ID lets any host draw a verified trace, count a hit, and grant
     * the two involved opponents a short-lived GPS reveal without trusting a
     * self-reported miss or kill.
     */
    public synchronized void reportHostedHit(int attackerID) {
        // The receiving blaster is the authoritative source of a hit in both
        // phone-hosted and dedicated games.  A normal phone host uses this
        // report for the short enemy-GPS reveal as well as the dashboard.
        if (attackerID <= 0 || !Globals.isValidPlayerID(attackerID))
            return;
        try {
            JSONObject telemetry = createRoundTelemetry();
            if (telemetry == null) return;
            telemetry.put(TcpServer.JSON_TELEMETRY, TcpServer.JSON_TELEMETRY_HIT);
            if (!putRoundAttacker(telemetry, attackerID)) return;
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + telemetry, true);
        } catch (JSONException e) {
            Log.w(TAG, "Unable to encode hosted hit telemetry", e);
        }
    }

    /** Report a verified grenade hit without inventing a shooter position. */
    public synchronized void reportHostedGrenadeHit(int grenadeID) {
        if (grenadeID <= 0 || !Globals.isValidGrenadeID(grenadeID))
            return;
        try {
            JSONObject telemetry = createRoundTelemetry();
            if (telemetry == null) return;
            telemetry.put(TcpServer.JSON_TELEMETRY, TcpServer.JSON_TELEMETRY_GRENADE_HIT);
            telemetry.put(TcpServer.JSON_TELEMETRY_GRENADE_ID, grenadeID);
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + telemetry, true);
        } catch (JSONException e) {
            Log.w(TAG, "Unable to encode hosted grenade hit telemetry", e);
        }
    }

    /** Call before the local roster advances its death/life counter. */
    public synchronized void reportRoundElimination(int attackerID) {
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member member = roster == null ? null : roster.seat(Globals.getInstance().mPlayerID);
        reportRoundElimination(attackerID, member == null ? -1 : member.deaths);
    }

    public synchronized void reportRoundElimination(int attackerID, int lifeBefore) {
        if (attackerID < 0 || !Globals.isValidPlayerID(attackerID)) return;
        Globals globals = Globals.getInstance();
        // Friendly and self grenade damage can still kill the victim. Record
        // that death so a dedicated checkpoint may revive them, without giving
        // a teammate (or the victim) a kill or increasing their streak.
        if (attackerID == globals.mPlayerID || attackerID > 0
                && globals.mGameMode != Globals.GAME_MODE_FFA
                && globals.calcNetworkTeam((byte) attackerID) == globals.calcNetworkTeam(globals.mPlayerID))
            attackerID = 0;
        try {
            JSONObject telemetry = createRoundTelemetry();
            if (telemetry == null || lifeBefore < 0 || lifeBefore > Globals.MAX_SCOREBOARD_VALUE) return;
            telemetry.put(TcpServer.JSON_TELEMETRY_LIFE, lifeBefore);
            telemetry.put(TcpServer.JSON_TELEMETRY, TcpServer.JSON_TELEMETRY_ELIMINATION);
            if (!putRoundAttacker(telemetry, attackerID))
                telemetry.put(TcpServer.JSON_TELEMETRY_ATTACKER, 0);
            sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + telemetry, true);
        } catch (JSONException e) { Log.w(TAG, "Unable to encode round elimination", e); }
    }

    private RoundRoster.Member telemetryMember() {
        Globals globals = Globals.getInstance();
        RoundRoster roster = globals.mRoundRoster;
        RoundRoster.Member member = roster == null ? null : roster.seat(globals.mPlayerID);
        if (mDestroyed || globals.mGameState != Globals.GAME_STATE_RUNNING
                || member == null || !member.active || !roster.token.equals(mStatisticsRoundToken)
                || roster.token.equals(mLastCompletedRoundToken)
                || mStatisticsStartAt >= 0 && SystemClock.elapsedRealtime() < mStatisticsStartAt)
            return null;
        if (!roster.token.equals(mTelemetryToken)) {
            resetShotBatchLocked();
            mTelemetryToken = roster.token;
            mTelemetrySequence = 0;
            mTelemetryShots = 0;
        }
        return member;
    }

    private JSONObject createRoundTelemetry() throws JSONException {
        RoundRoster.Member member = telemetryMember();
        if (member == null) return null;
        // Preserve order when the writer is caught up. During an outage
        // reserve the queue for individual events. Shot totals are cumulative
        // across lives, and can receive their sequence after those events.
        if (out != null && messageQueue.isEmpty()) flushShotsLocked();
        return telemetryFrame(member.generation, member.deaths);
    }

    private JSONObject telemetryFrame(int generation, int life) throws JSONException {
        return new JSONObject().put(TcpServer.JSON_ROUND_TOKEN, mTelemetryToken)
                .put(TcpServer.JSON_TELEMETRY_GENERATION, generation)
                .put(TcpServer.JSON_TELEMETRY_LIFE, life)
                .put(TcpServer.JSON_TELEMETRY_SEQUENCE, ++mTelemetrySequence);
    }

    private boolean putRoundAttacker(JSONObject telemetry, int attackerID) throws JSONException {
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member attacker = roster == null ? null : roster.seat(attackerID);
        if (attackerID > 0) {
            if (attacker == null || !roster.token.equals(telemetry.get(TcpServer.JSON_ROUND_TOKEN))) return false;
            telemetry.put(TcpServer.JSON_TELEMETRY_ATTACKER_GENERATION, attacker.generation);
        }
        telemetry.put(TcpServer.JSON_TELEMETRY_ATTACKER, attackerID);
        return true;
    }

    public synchronized RoundReport getCompletedRoundReport(String token) {
        return mCompletedRoundReport != null && mCompletedRoundReport.roundToken.equals(token)
                ? mCompletedRoundReport : null;
    }

    private void receiveTelemetryResumeLocked(JSONObject resume) throws JSONException {
        Object token = resume.get(TcpServer.JSON_ROUND_TOKEN);
        int generation = TcpJson.getInt(resume, TcpServer.JSON_TELEMETRY_GENERATION);
        int life = TcpJson.getInt(resume, TcpServer.JSON_TELEMETRY_LIFE);
        long sequence = TcpJson.getLong(resume, TcpServer.JSON_TELEMETRY_SEQUENCE);
        int total = TcpJson.getInt(resume, TcpServer.JSON_TELEMETRY_TOTAL);
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member member = roster == null ? null : roster.seat(Globals.getInstance().mPlayerID);
        if (!(token instanceof String) || !TcpServer.isValidRoundToken((String) token)
                || generation < 0 || generation > 255 || life < 0 || life > Globals.MAX_SCOREBOARD_VALUE
                || sequence < 0 || total < 0 || total > Globals.MAX_SCOREBOARD_VALUE
                || member == null || !member.active || !roster.token.equals(token)
                || member.generation != generation || life > member.deaths) return;
        mPendingTelemetryResume = resume;
        applyTelemetryResumeLocked();
    }

    private void applyTelemetryResumeLocked() throws JSONException {
        if (mPendingTelemetryResume == null || !mPendingTelemetryResume.get(TcpServer.JSON_ROUND_TOKEN)
                .equals(mStatisticsRoundToken)) return;
        if (!mStatisticsRoundToken.equals(mTelemetryToken)) {
            resetShotBatchLocked();
            mTelemetryToken = mStatisticsRoundToken;
            mTelemetryShots = 0;
            mTelemetrySequence = 0;
        }
        mTelemetryShots = Math.max(mTelemetryShots, TcpJson.getInt(mPendingTelemetryResume, TcpServer.JSON_TELEMETRY_TOTAL));
        mTelemetrySequence = Math.max(mTelemetrySequence,
                TcpJson.getLong(mPendingTelemetryResume, TcpServer.JSON_TELEMETRY_SEQUENCE));
        mPendingTelemetryResume = null;
    }

    private void sendPlayerGrenade(boolean priority) {
        try {
            JSONObject playerGrenade = new JSONObject();
            playerGrenade.put(TcpServer.JSON_PLAYERID, sessionPlayerID());
            playerGrenade.put(TcpServer.JSON_PAIRED_GRENADE_ID, Globals.getInstance().mPairedGrenadeID);
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + playerGrenade.toString();
            if (priority)
                sendPriorityTCPMessage(message);
            else
                sendTCPMessage(message);
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    public void stopTcpClient() {
        final Socket connectingSocket;
        final Thread connectingThread;
        synchronized (this) {
            flushShotsLocked();
            mSessionGeneration++;
            keepListening = false;
            mRestartAfterHostTakeover = false;
            // A later lobby can be peer-hosted. Do not let a prior dedicated
            // roster influence its score, grenade, or leave routing.
            mIsDedicatedServer = false;
            resetClockSyncLocked();
            // Established connections are drained by the reader before closing.
            // Startup/retry waits have no outgoing writer and can be interrupted now.
            connectingSocket = out == null ? mActiveSocket : null;
            connectingThread = out == null ? mClientThread : null;
        }
        try { if (connectingSocket != null) connectingSocket.close(); } catch (IOException e) { /* ignored */ }
        if (connectingThread != null)
            connectingThread.interrupt();
    }

    /**
     * Retire the current TCP session and connect to the current
     * {@link Globals#mServerIP} once its reader has completely stopped. This
     * is used by an explicit pre-game host takeover, where immediately starting
     * a second reader can otherwise leave the old session owning the client.
     */
    public void restartAfterHostTakeover() {
        final Socket socket;
        final Thread clientThread;
        final boolean startImmediately;
        synchronized (this) {
            if (mDestroyed || sendExecutor.isShutdown())
                return;
            mSessionGeneration++;
            keepListening = false;
            mIsDedicatedServer = false;
            resetClockSyncLocked();
            out = null;
            resetPersistentMessagesLocked();
            mPendingTerminalEvent = null;
            socket = mActiveSocket;
            clientThread = mClientThread;
            startImmediately = !isListening;
            mRestartAfterHostTakeover = !startImmediately;
        }
        try { if (socket != null) socket.close(); } catch (IOException e) { /* ignored */ }
        if (clientThread != null)
            clientThread.interrupt();
        if (startImmediately)
            startTcpClient();
    }

    public void leaveServer() {
        if (keepListening) {
            synchronized (this) { flushShotsLocked(); }
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG + NetMsg.NETMSG_LEAVE;
            sendPriorityTCPMessage(message);
            stopTcpClient();
        }
    }

    /** Leave a dedicated game without requesting that the host end its round. */
    public void quitGame() {
        if (keepListening) {
            synchronized (this) { flushShotsLocked(); }
            String message = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG + NetMsg.NETMSG_QUIT;
            sendPriorityTCPMessage(message);
            stopTcpClient();
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            keepListening = false;
        }
    }

    private void waitBeforeReconnect() {
        if (keepListening)
            sleep(RECONNECT_RETRY_DELAY_MS);
    }

    private static boolean isSameGPSData(Globals.GPSData current, Globals.GPSData incoming) {
        return current != null && current.team == incoming.team
                && Double.compare(current.longitude, incoming.longitude) == 0
                && Double.compare(current.latitude, incoming.latitude) == 0;
    }

    private void parseGameInfo(String message) {
        final long receivedAt = SystemClock.elapsedRealtime();
        final long generation;
        final byte localPlayerID;
        synchronized (this) {
            if (mDestroyed || (isListening && !keepListening))
                return;
            generation = mSessionGeneration;
            localPlayerID = sessionPlayerID();
        }
        try {
            JSONObject game = TcpJson.parseObject(message);
            if (Boolean.TRUE.equals(game.opt(EventMode.BATTERY_REQUEST))) {
                Log.d(TAG, "Host requested a battery refresh");
                broadcastIfCurrentSession(generation, new Intent(NetMsg.NETMSG_BATTERYREQUEST));
                return;
            }
            if (Boolean.TRUE.equals(game.opt(EventMode.TRANSFERRED_OUT))) {
                synchronized (this) {
                    if (!isCurrentSession(generation)) return;
                    Globals.getInstance().mEventMode = false;
                    Globals.getInstance().mEventPinning = false;
                    Globals.getInstance().mHostPlayerIdentity = null;
                }
                finishServerSession(NetMsg.NETMSG_PLAYERTRANSFERRED);
                return;
            }
            if (game.has(TcpServer.JSON_TELEMETRY_RESUME)) {
                synchronized (this) {
                    if (!isCurrentSession(generation)) return;
                    receiveTelemetryResumeLocked(game.getJSONObject(TcpServer.JSON_TELEMETRY_RESUME));
                }
                return;
            }
            if (game.has(RoundReport.KEY)) {
                RoundReport report = RoundReport.fromJson(game.getJSONObject(RoundReport.KEY));
                synchronized (this) {
                    if (!isCurrentSession(generation) || !report.roundToken.equals(mStatisticsRoundToken)
                            || report.playerID != Globals.getInstance().mPlayerID
                            || mCompletedRoundReport != null
                            && report.roundToken.equals(mCompletedRoundReport.roundToken)) return;
                    mCompletedRoundReport = report;
                }
                return;
            }
            // Parse the origin now, but commit only with the validated message.
            // A malformed snapshot must not leave a new decoding frame behind.
            final GpsOffset gpsOrigin = game.has(GpsWire.ORIGIN)
                    ? GpsWire.readOrigin(game) : Globals.getInstance().mGpsOffset;
            if (Boolean.TRUE.equals(game.opt(LiveJoin.REJECTED))) {
                synchronized (this) {
                    if (!isCurrentSession(generation)) return;
                    Globals.getInstance().mRequestedJoinTeam = 0;
                    mQrJoinRoundToken = null;
                }
                finishServerSession(NetMsg.NETMSG_QRJOINREJECTED);
                return;
            }
            if (game.has(LiveJoin.ASSIGNED)) {
                int id = TcpJson.getInt(game, LiveJoin.ASSIGNED);
                String token = game.getString(TcpServer.JSON_ROUND_TOKEN);
                synchronized (this) {
                    if (!isCurrentSession(generation) || Globals.getInstance().mRequestedJoinTeam == 0
                            || !Globals.isValidPlayerID(id) || !TcpServer.isValidRoundToken(token)) return;
                    Globals.getInstance().mPlayerID = (byte) id;
                    mSessionPlayerID = (byte) id;
                    Globals.getInstance().mRequestedJoinTeam = 0;
                    Globals.getInstance().mLocalLobbyBenched = false;
                    Globals.getInstance().mWaitingForLobbyRoundEnd = false;
                    mQrJoinRoundToken = token;
                }
                return;
            }
            RoundRoster roundRoster = game.has(LiveJoin.ROSTER)
                    ? RoundRoster.decode(game.getString(LiveJoin.ROSTER)) : null;
            if (game.has(TcpServer.JSON_END_VOTES)) {
                long votes = TcpJson.getLong(game, TcpServer.JSON_END_VOTES);
                String token = game.getString(TcpServer.JSON_ROUND_TOKEN);
                synchronized (this) {
                    if (!isCurrentSession(generation) || !mIsDedicatedServer
                            || !token.equals(mStatisticsRoundToken) || votes < 0
                            || (votes & ~EndGameVotes.VALID_MASK) != 0) return;
                    Globals.getInstance().mEndGameVotes = votes;
                    Globals.getInstance().mEndGameVoteRequested = true;
                }
                broadcastIfCurrentSession(generation, new Intent(NetMsg.NETMSG_ENDVOTE)
                        .putExtra(NetMsg.INTENT_ROUND_TOKEN, token));
                return;
            }
            if (Boolean.TRUE.equals(game.opt(TcpServer.JSON_LOBBY_WAIT))) {
                synchronized (this) {
                    if (!isCurrentSession(generation)) return;
                    Globals.getInstance().mLobbyRoundActive = true;
                    Globals.getInstance().mLocalLobbyBenched = true;
                    Globals.getInstance().mWaitingForLobbyRoundEnd = true;
                }
                broadcastIfCurrentSession(generation, new Intent(NetMsg.NETMSG_LOBBYWAIT));
                return;
            }
            if (game.has(TcpServer.JSON_CLOCK_REQUEST)) {
                receiveClockSync(game, receivedAt, generation);
                return;
            }
            if (game.has(TcpServer.JSON_POWERUP_STATE) && !game.has(TcpServer.JSON_PLAYERS)) {
                receivePowerupFrame(game, generation);
                return;
            }
            JSONObject startInfo = game.has(TcpServer.JSON_GAMESTART) ? readStartInfo(game) : null;
            synchronized (this) {
                if (startInfo != null
                        && (TcpJson.getLong(startInfo, TcpServer.JSON_ROUND_ID) <= mLastCompletedRound
                        || startInfo.optString(TcpServer.JSON_ROUND_TOKEN).equals(mLastCompletedRoundToken)))
                    return;
            }
            if (startInfo != null && !game.has(TcpServer.JSON_PLAYERS)) {
                if (Globals.getInstance().mLocalLobbyBenched) return;
                if (roundRoster != null) Globals.getInstance().installRoundRoster(roundRoster);
                queueSynchronizedStart(generation, startInfo, new Intent(NetMsg.NETMSG_STARTGAME));
                return;
            }
            if (game.has(TcpServer.JSON_GRENADE_PAIRINGS)) {
                int[] pairings = new int[Globals.MAX_GRENADE_IDS];
                boolean[] pairedGrenades = new boolean[Globals.MAX_GRENADE_IDS];
                boolean[] pairedPlayers = new boolean[Globals.MAX_PLAYER_ID + 1];
                Arrays.fill(pairings, Globals.INVALID_PLAYER_ID);
                JSONArray grenadePairings = game.getJSONArray(TcpServer.JSON_GRENADE_PAIRINGS);
                if (grenadePairings.length() > Globals.MAX_GRENADE_IDS)
                    throw new JSONException("Too many grenade pairings in snapshot");
                for (int x = 0; x < grenadePairings.length(); x++) {
                    JSONObject grenadePairing = grenadePairings.getJSONObject(x);
                    int grenadeID = TcpJson.getInt(grenadePairing, TcpServer.JSON_PAIRED_GRENADE_ID);
                    int playerID = TcpJson.getInt(grenadePairing, TcpServer.JSON_PLAYERID);
                    if (!Globals.isValidGrenadeID(grenadeID) || grenadeID <= 0
                            || !Globals.isValidPlayerID(playerID) || playerID <= 0)
                        throw new JSONException("Invalid grenade pairing snapshot");
                    if (pairedGrenades[grenadeID] || pairedPlayers[playerID])
                        throw new JSONException("Conflicting grenade pairing snapshot");
                    pairedGrenades[grenadeID] = true;
                    pairedPlayers[playerID] = true;
                    pairings[grenadeID] = playerID;
                }
                // Parse the complete snapshot before replacing any live state.
                Globals.getmGrenadePairingsSemaphore();
                try {
                    synchronized (this) {
                        if (!isCurrentSession(generation))
                            return;
                        System.arraycopy(pairings, 0, Globals.getInstance().mGrenadePairings, 0, pairings.length);
                    }
                } finally {
                    Globals.getInstance().mGrenadePairingsSemaphore.release();
                }
                return;
            }
            if (game.has(GpsDelta.REVEALS)) {
                String token = game.getString(TcpServer.JSON_ROUND_TOKEN);
                long mask = TcpJson.getLong(game, GpsDelta.REVEALS);
                if (mask < 0 || mask > 0xffffffffL) return;
                synchronized (this) {
                    if (!isCurrentSession(generation) || !token.equals(mStatisticsRoundToken)
                            || token.equals(mLastCompletedRoundToken)) return;
                    Globals.getInstance().mGpsReveals = mask;
                }
                broadcastIfCurrentSession(generation, new Intent(NetMsg.NETMSG_GPSDATAUPDATE)
                        .putExtra(GpsDelta.REVEALS, true));
                return;
            }
            if (game.has(TcpServer.JSON_GPSUPDATE)) {
                JSONArray updates = game.getJSONArray(TcpServer.JSON_GPSUPDATE);
                if (updates.length() > Globals.MAX_PLAYER_ID)
                    throw new JSONException("Too many GPS updates in snapshot");
                Map<Byte, Globals.GPSData> locations = new HashMap<>();
                boolean[] seenPlayers = new boolean[Globals.MAX_PLAYER_ID + 1];
                boolean fullUpdate = game.has(TcpServer.JSON_GPSFULLUPDATE)
                        && game.getBoolean(TcpServer.JSON_GPSFULLUPDATE);
                for (int x = 0; x < updates.length(); x++) {
                    JSONObject update = updates.getJSONObject(x);
                    int rawPlayerID = TcpJson.getInt(update, TcpServer.JSON_PLAYERID);
                    if (!Globals.isValidPlayerID(rawPlayerID) || rawPlayerID <= 0)
                        throw new JSONException("Invalid GPS player ID " + rawPlayerID);
                    if (seenPlayers[rawPlayerID])
                        throw new JSONException("Conflicting GPS player snapshot");
                    seenPlayers[rawPlayerID] = true;
                    byte playerID = (byte) rawPlayerID;
                    if (playerID != localPlayerID) {
                        double[] position = GpsWire.readPosition(update, gpsOrigin);
                        double latitude = position[0];
                        double longitude = position[1];
                        if (!Globals.isValidCoordinates(longitude, latitude))
                            throw new JSONException("Invalid GPS coordinates");
                        Globals.GPSData gps = new Globals.GPSData();
                        gps.longitude = longitude;
                        gps.latitude = latitude;
                        long ageMs = update.has(TcpServer.JSON_GPS_FIX_AGE)
                                ? TcpJson.getLong(update, TcpServer.JSON_GPS_FIX_AGE) : 0;
                        if (ageMs < 0 || ageMs > Globals.GPS_DISPLAY_FIX_MAX_AGE_MS)
                            throw new JSONException("Invalid GPS fix age");
                        gps.fixElapsedMs = receivedAt - ageMs;
                        // Refresh team membership too: the host may have changed game modes.
                        gps.team = TcpJson.getInt(update, TcpServer.JSON_TEAM);
                        gps.hasUpdate = true; // Anything that the server sends us is considered an update
                        locations.put(playerID, gps);
                    }
                }
                Globals.getmGPSDataSemaphore();
                try {
                    synchronized (this) {
                        if (!isCurrentSession(generation))
                            return;
                        commitGpsOriginLocked(gpsOrigin);
                        Map<Byte, Globals.GPSData> currentLocations = Globals.getInstance().mGPSData;
                        if (currentLocations == null) {
                            currentLocations = new HashMap<>();
                            Globals.getInstance().mGPSData = currentLocations;
                        }
                        if (fullUpdate) {
                            // Reconcile rather than clear-and-recreate unchanged entries.  That
                            // lets the map retain its native marker objects during the periodic
                            // full snapshot, while still removing players absent from it.
                            Iterator<Map.Entry<Byte, Globals.GPSData>> existing
                                    = currentLocations.entrySet().iterator();
                            while (existing.hasNext()) {
                                if (!locations.containsKey(existing.next().getKey()))
                                    existing.remove();
                            }
                        }
                        for (Map.Entry<Byte, Globals.GPSData> entry : locations.entrySet()) {
                            Globals.GPSData current = currentLocations.get(entry.getKey());
                            if (!isSameGPSData(current, entry.getValue())) {
                                currentLocations.put(entry.getKey(), entry.getValue());
                            } else {
                                // A compact no-GPS row must not expire this full-precision
                                // fallback merely because its coordinates are unchanged.
                                current.fromPeerState = false;
                                current.fixElapsedMs = entry.getValue().fixElapsedMs;
                            }
                            // If the previous event is still waiting for the UI, preserve its
                            // update marker; otherwise identical data needs no map rebuild.
                        }
                    }
                } finally {
                    Globals.getInstance().mGPSDataSemaphore.release();
                }
                Intent intent = new Intent(NetMsg.NETMSG_GPSDATAUPDATE);
                intent.putExtra(NetMsg.INTENT_FULLUPDATE, fullUpdate);
                broadcastIfCurrentSession(generation, intent);
                return;
            }
            if (game.has(TcpServer.JSON_PLAYERDATA)) {
                JSONArray playerData = game.getJSONArray(TcpServer.JSON_PLAYERDATA);
                if (playerData.length() > Globals.MAX_PLAYER_ID)
                    throw new JSONException("Too many players in scoreboard snapshot");
                boolean[] seenPlayers = new boolean[Globals.MAX_PLAYER_ID + 1];
                for (int x = 0; x < playerData.length(); x++) {
                    JSONObject player = playerData.getJSONObject(x);
                    int playerID = TcpJson.getInt(player, TcpServer.JSON_PLAYERID);
                    int points = TcpJson.getInt(player, TcpServer.JSON_PLAYERPOINTS);
                    int eliminated = TcpJson.getInt(player, TcpServer.JSON_PLAYERELIMINATED);
                    if (!Globals.isValidPlayerID(playerID) || playerID <= 0 || seenPlayers[playerID]
                            || points < 0 || points > MAX_SCOREBOARD_VALUE
                            || eliminated < 0 || eliminated > MAX_SCOREBOARD_VALUE) {
                        throw new JSONException("Invalid player-data scoreboard snapshot");
                    }
                    TcpJson.getPlayerName(player, TcpServer.JSON_PLAYERNAME);
                    seenPlayers[playerID] = true;
                }
                Intent intent = new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE);
                intent.putExtra(NetMsg.INTENT_PLAYERDATA, message);
                broadcastIfCurrentSession(generation, intent);
                return;
            }
            Map<Byte, Globals.PlayerSettings> settingsUpdate = null;
            boolean allowPlayerSettings = false;
            final boolean tournamentModeSpecified = game.has(TcpServer.JSON_TOURNAMENT_MODE);
            final boolean advertisedTournamentMode = tournamentModeSpecified
                    && TcpJson.getBoolean(game, TcpServer.JSON_TOURNAMENT_MODE);
            final boolean tournamentMode = Globals.TOURNAMENT_RULES_REQUIRED
                    || advertisedTournamentMode;
            if (Globals.TOURNAMENT_RULES_REQUIRED && !advertisedTournamentMode)
                throw new JSONException("Server does not enforce the required tournament rules");
            final boolean bossMode = game.has(TcpServer.JSON_BOSS_MODE)
                    && TcpJson.getBoolean(game, TcpServer.JSON_BOSS_MODE);
            final boolean ctfMode = game.has(TcpServer.JSON_CTF_MODE)
                    && TcpJson.getBoolean(game, TcpServer.JSON_CTF_MODE);
            final boolean infectionMode = game.has(TcpServer.JSON_INFECTION_MODE)
                    && TcpJson.getBoolean(game, TcpServer.JSON_INFECTION_MODE);
            if (bossMode && !tournamentMode)
                throw new JSONException("Boss mode requires tournament weapon rules");
            if (ctfMode && (!tournamentMode || bossMode))
                throw new JSONException("Capture the flag requires two-team tournament rules");
            if (infectionMode && (!tournamentMode || bossMode || ctfMode))
                throw new JSONException("Infection requires two-team tournament rules");
            final Boolean onlyServerSettingsUpdate = game.has(TcpServer.JSON_ONLY_SERVER_SETTINGS)
                    ? TcpJson.getBoolean(game, TcpServer.JSON_ONLY_SERVER_SETTINGS) : null;
            if (game.has(TcpServer.JSON_PLAYERSETTINGS)) {
                JSONArray settings = game.getJSONArray(TcpServer.JSON_PLAYERSETTINGS);
                if (settings.length() > Globals.MAX_PLAYER_ID)
                    throw new JSONException("Too many player settings in snapshot");
                settingsUpdate = new HashMap<>();
                allowPlayerSettings = game.getBoolean(TcpServer.JSON_ALLOWPLAYERSETTINGS);
                for (int x = 0; x < settings.length(); x++) {
                    JSONObject setting = settings.getJSONObject(x);
                    int rawPlayerID = TcpJson.getInt(setting, TcpServer.JSON_PLAYERID);
                    int health = TcpJson.getInt(setting, TcpServer.JSON_HEALTH);
                    int reloadShots = TcpJson.getInt(setting, TcpServer.JSON_RELOAD_SHOTS);
                    long reloadTime = TcpJson.getLong(setting, TcpServer.JSON_RELOAD_TIME);
                    boolean reloadOnEmpty = setting.getBoolean(TcpServer.JSON_RELOAD_ON_EMPTY);
                    long spawnTime = TcpJson.getLong(setting, TcpServer.JSON_SPAWN_TIME);
                    int damage = TcpJson.getInt(setting, TcpServer.JSON_DAMAGE);
                    boolean overrideLives = setting.has(TcpServer.JSON_LIVESLIMIT);
                    int lives = overrideLives ? TcpJson.getInt(setting, TcpServer.JSON_LIVESLIMIT) : 0;
                    boolean allowSingle = setting.getBoolean(TcpServer.JSON_SHOT_MODE_SINGLE);
                    boolean allowBurst = setting.getBoolean(TcpServer.JSON_SHOT_MODE_BURST3);
                    boolean allowAuto = setting.getBoolean(TcpServer.JSON_SHOT_MODE_AUTO);
                    int firingMode = TcpJson.getInt(setting, TcpServer.JSON_FIRING_MODE);
                    if (!Globals.isValidPlayerID(rawPlayerID) || rawPlayerID <= 0
                            || !Globals.isValidPlayerSettings(health, reloadShots, reloadTime, spawnTime,
                            damage, lives, allowSingle, allowBurst, allowAuto, firingMode)) {
                        throw new JSONException("Invalid player settings from server");
                    }
                    byte playerID = (byte) rawPlayerID;
                    if (settingsUpdate.containsKey(playerID))
                        throw new JSONException("Conflicting player settings in snapshot");
                    Globals.PlayerSettings playerSettings = new Globals.PlayerSettings();
                    playerSettings.health = health;
                    playerSettings.shots = (byte) reloadShots;
                    playerSettings.reloadTime = reloadTime;
                    playerSettings.reloadOnEmpty = reloadOnEmpty;
                    playerSettings.spawnTime = spawnTime;
                    playerSettings.damage = damage;
                    playerSettings.overrideLives = overrideLives;
                    playerSettings.lives = lives;
                    playerSettings.allowShotModeSingle = allowSingle;
                    playerSettings.allowShotModeBurst3 = allowBurst;
                    playerSettings.allowShotModeAuto = allowAuto;
                    playerSettings.firingMode = firingMode;
                    settingsUpdate.put(playerID, playerSettings);
                }
            }
            Intent rosterIntent = null;
            if (game.has(TcpServer.JSON_PLAYERS)) {
                Map<Byte, InetAddress> teamIPs = new HashMap<>();
                Map<InetAddress, Byte> ipTeams = new HashMap<>();
                Map<Byte, String> playerNames = new HashMap<>();
                Map<Byte, LobbyPlayer> lobbyPlayers = new HashMap<>();
                Set<InetAddress> rosterAddresses = new HashSet<>();
                Map<Byte, Integer> balancedTeams = new HashMap<>();
                Set<Byte> balancedCheckedIn = new HashSet<>();
                boolean balancedMode = game.has(TcpServer.JSON_BALANCED_MODE)
                        && TcpJson.getBoolean(game, TcpServer.JSON_BALANCED_MODE);
                boolean balancedQr = game.has(TcpServer.JSON_BALANCED_QR)
                        && TcpJson.getBoolean(game, TcpServer.JSON_BALANCED_QR);
                boolean balancedPrepared = game.has(TcpServer.JSON_BALANCED_PREPARED)
                        ? TcpJson.getBoolean(game, TcpServer.JSON_BALANCED_PREPARED) : balancedMode;
                int powerupQrRequired = game.has(TcpServer.JSON_POWERUP_QR_REQUIRED)
                        ? TcpJson.getInt(game, TcpServer.JSON_POWERUP_QR_REQUIRED) : 0;
                int grenadeDamage = game.has(TcpServer.JSON_GRENADE_DAMAGE)
                        ? TcpJson.getInt(game, TcpServer.JSON_GRENADE_DAMAGE)
                        : Globals.DAMAGE_PER_HIT;
                if (!Globals.isValidGrenadeDamage(grenadeDamage))
                    throw new JSONException("Invalid grenade damage from server");
                boolean respawnQrEnabled = !game.has(TcpServer.JSON_RESPAWN_QR_ENABLED)
                        || TcpJson.getBoolean(game, TcpServer.JSON_RESPAWN_QR_ENABLED);
                if (powerupQrRequired != 0
                        && !PowerupQrProgress.isValidRequiredCount(powerupQrRequired))
                    throw new JSONException("Invalid power-up QR count");
                JSONArray players = game.getJSONArray(TcpServer.JSON_PLAYERS);
                if (players.length() > Globals.MAX_PLAYER_ID)
                    throw new JSONException("Too many players in roster snapshot");
                boolean[] seenPlayers = new boolean[Globals.MAX_PLAYER_ID + 1];
                int rosterBossHunterCount = bossMode ? 0 : -1;
                for (int x = 0; x < players.length(); x++) {
                    JSONObject player = players.getJSONObject(x);
                    int rawPlayerID = TcpJson.getInt(player, TcpServer.JSON_PLAYERID);
                    if (!Globals.isValidPlayerID(rawPlayerID) || rawPlayerID <= 0)
                        throw new JSONException("Invalid roster player ID " + rawPlayerID);
                    if (seenPlayers[rawPlayerID])
                        throw new JSONException("Conflicting player roster snapshot");
                    seenPlayers[rawPlayerID] = true;
                    byte playerID = (byte) rawPlayerID;
                    boolean benched = player.optBoolean(TcpServer.JSON_LOBBY_BENCHED, false);
                    lobbyPlayers.put(playerID, new LobbyPlayer(playerID,
                            TcpJson.getPlayerName(player, TcpServer.JSON_PLAYERNAME),
                            player.optBoolean(TcpServer.JSON_LOBBY_CONNECTED, true),
                            player.optBoolean(TcpServer.JSON_LOBBY_READY, true),
                            player.optBoolean(TcpServer.JSON_CLOCK_READY, false), benched,
                            player.optBoolean(TcpServer.JSON_LOBBY_HOST, false)));
                    if (bossMode && playerID != Globals.BOSS_PLAYER_ID && !benched)
                        rosterBossHunterCount++;
                    if (player.has(TcpServer.JSON_TEAM)) {
                        int assignedTeam = TcpJson.getInt(player, TcpServer.JSON_TEAM);
                        if (!balancedMode || assignedTeam < 1 || assignedTeam > 2)
                            throw new JSONException("Invalid balanced team assignment");
                        balancedTeams.put(playerID, assignedTeam);
                        if (TcpJson.getBoolean(player, TcpServer.JSON_BALANCED_CHECKIN))
                            balancedCheckedIn.add(playerID);
                    }
                    if (playerID != localPlayerID) {
                        InetAddress playerIP;
                        String ip = player.getString(TcpServer.JSON_PLAYERIP);
                        if (ip.startsWith("/")) ip = ip.substring(1);
                        if (ip.trim().isEmpty())
                            throw new JSONException("Empty player address");
                        try {
                            // Resolve before taking shared map locks. DNS can block.
                            playerIP = InetAddress.getByName(ip);
                        } catch (UnknownHostException e) {
                            throw new JSONException("Invalid player address " + ip);
                        }
                        if (!rosterAddresses.add(playerIP))
                            throw new JSONException("Conflicting player IDs or addresses in roster");
                        String playerName = TcpJson.getPlayerName(player, TcpServer.JSON_PLAYERNAME);
                        if (!benched) {
                            teamIPs.put(playerID, playerIP);
                            ipTeams.put(playerIP, playerID);
                        }
                        playerNames.put(playerID, playerName);
                    }
                }
                // Validate all metadata before replacing the live roster or limits.
                Map<Byte, Boolean> lobbyReadiness = new HashMap<>();
                for (int index = 0; index < players.length(); index++) {
                    JSONObject player = players.getJSONObject(index);
                    lobbyReadiness.put((byte) TcpJson.getInt(player, TcpServer.JSON_PLAYERID),
                            player.optBoolean(TcpServer.JSON_LOBBY_READY, true));
                }
                Globals globals = Globals.getInstance();
                int gameLimit = Globals.GAME_LIMIT_NONE;
                int timeLimit = globals.mTimeLimit;
                int livesLimit = globals.mLivesLimit;
                int scoreLimit = globals.mScoreLimit;
                JSONObject limits = game.getJSONObject(TcpServer.JSON_LIMITS);
                if (limits.has(TcpServer.JSON_TIMELIMIT)) {
                    int value = TcpJson.getInt(limits, TcpServer.JSON_TIMELIMIT);
                    if (value > 0 && Globals.isValidGameLimit(value)) {
                        gameLimit |= Globals.GAME_LIMIT_TIME;
                        timeLimit = value;
                    } else {
                        Log.w(TAG, "Ignoring invalid time limit from server: " + value);
                    }
                }
                if (limits.has(TcpServer.JSON_LIVESLIMIT)) {
                    int value = TcpJson.getInt(limits, TcpServer.JSON_LIVESLIMIT);
                    if (value > 0 && Globals.isValidGameLimit(value)) {
                        gameLimit |= Globals.GAME_LIMIT_LIVES;
                        livesLimit = value;
                    } else {
                        Log.w(TAG, "Ignoring invalid lives limit from server: " + value);
                    }
                }
                if (limits.has(TcpServer.JSON_SCORELIMIT)) {
                    int value = TcpJson.getInt(limits, TcpServer.JSON_SCORELIMIT);
                    if (value > 0 && Globals.isValidGameLimit(value)) {
                        gameLimit |= Globals.GAME_LIMIT_SCORE;
                        scoreLimit = value;
                    } else {
                        Log.w(TAG, "Ignoring invalid score limit from server: " + value);
                    }
                }
                int gameMode = TcpJson.getInt(game, TcpServer.JSON_GAMEMODE);
                if (!Globals.isValidGameMode(gameMode)) {
                    Log.w(TAG, "Ignoring invalid game mode from server: " + gameMode);
                    gameMode = globals.mGameMode;
                }
                if (balancedMode && gameMode != Globals.GAME_MODE_2TEAMS)
                    throw new JSONException("Balanced random requires two teams");
                if (bossMode && balancedMode)
                    throw new JSONException("Boss mode cannot use balanced team assignment");
                if (ctfMode && (gameMode != Globals.GAME_MODE_2TEAMS || balancedMode))
                    throw new JSONException("Capture the flag requires ordinary two-team assignment");
                if (infectionMode && (gameMode != Globals.GAME_MODE_2TEAMS || balancedMode))
                    throw new JSONException("Infection requires ordinary two-team assignment");
                int participants = 0;
                for (LobbyPlayer player : lobbyPlayers.values())
                    if (!player.benched) participants++;
                if (!balancedTeams.isEmpty() && balancedTeams.size() != participants)
                    throw new JSONException("Incomplete balanced team assignment");
                boolean useGPS = game.has(TcpServer.JSON_USEGPS);
                int gpsMode = globals.mGPSMode;
                if (useGPS) {
                    int value = TcpJson.getInt(game, TcpServer.JSON_USEGPS);
                    if (Globals.isValidGPSMode(value) && value != Globals.GPS_DISABLED) {
                        gpsMode = value;
                    } else {
                        Log.w(TAG, "Ignoring invalid GPS mode from server: " + value);
                        useGPS = false;
                    }
                }
                if (onlyServerSettingsUpdate == null)
                    throw new JSONException("Missing server settings policy");
                boolean onlyServerSettings = onlyServerSettingsUpdate;
                if (tournamentMode) {
                    if (gameMode != Globals.GAME_MODE_2TEAMS)
                        throw new JSONException("Tournament mode must use two teams");
                    // These rules are deliberately enforced at both ends.  A future server
                    // change cannot accidentally advertise a tournament while permitting a
                    // player-specific auto/burst profile.
                    onlyServerSettings = true;
                    allowPlayerSettings = false;
                }
                Intent intent = new Intent(NetMsg.NETMSG_LISTPLAYERS);
                if (game.has(TcpServer.JSON_PLAYERGAMEUPDATE)) {
                    intent.putExtra(NetMsg.INTENT_HASGAMEUPDATE, true);
                    JSONObject playerGameUpdate = game.getJSONObject(TcpServer.JSON_PLAYERGAMEUPDATE);
                    int points = TcpJson.getInt(playerGameUpdate, TcpServer.JSON_PLAYERPOINTS);
                    int eliminations = TcpJson.getInt(playerGameUpdate, TcpServer.JSON_PLAYERELIMINATED);
                    if (points < 0 || points > MAX_SCOREBOARD_VALUE
                            || eliminations < 0 || eliminations > MAX_SCOREBOARD_VALUE)
                        throw new JSONException("Invalid player game scores from server");
                    intent.putExtra(NetMsg.INTENT_SCORE, points);
                    intent.putExtra(NetMsg.INTENT_ELIMINATIONS, eliminations);
                    if (playerGameUpdate.has(TcpServer.JSON_TEAMPOINTS)) {
                        int teamPoints = TcpJson.getInt(playerGameUpdate, TcpServer.JSON_TEAMPOINTS);
                        if (teamPoints < 0 || teamPoints > Globals.MAX_TEAM_SCOREBOARD_VALUE)
                            throw new JSONException("Invalid team game score from server");
                        intent.putExtra(NetMsg.INTENT_TEAMSCORE, teamPoints);
                    }
                    if (playerGameUpdate.has(TcpServer.JSON_TIMEREMAINING)) {
                        long timeRemaining = TcpJson.getLong(playerGameUpdate, TcpServer.JSON_TIMEREMAINING);
                        long maxGameTimeSeconds = (long) Globals.MAX_GAME_LIMIT * 60 + Globals.MAX_RESPAWN_TIME_SECONDS;
                        if (timeRemaining >= 0 && timeRemaining <= maxGameTimeSeconds)
                            intent.putExtra(NetMsg.INTENT_TIMEREMAINING, timeRemaining);
                        else
                            Log.w(TAG, "Ignoring invalid remaining game time from server: " + timeRemaining);
                    }
                }
                boolean dedicatedServer = game.has(TcpServer.JSON_DEDICATED) && game.getBoolean(TcpServer.JSON_DEDICATED);
                SharedLobby.Kind hostKind = game.has(TcpServer.JSON_HOST_KIND)
                        ? SharedLobby.Kind.parse(game.getString(TcpServer.JSON_HOST_KIND))
                        : dedicatedServer ? SharedLobby.Kind.DEDICATED_PHONE : SharedLobby.Kind.AUTO_PHONE;
                long hostAge = game.has(TcpServer.JSON_HOST_AGE)
                        ? TcpJson.getLong(game, TcpServer.JSON_HOST_AGE) : 0;
                if (hostKind == null || hostKind.dedicated != dedicatedServer
                        || hostAge < 0 || hostAge > SharedLobby.MAX_HOST_AGE_MS)
                    throw new JSONException("Invalid lobby host role/age");
                int mapTilePort = 0;
                if (game.has(TcpServer.JSON_MAP_TILE_PORT)) {
                    int advertisedPort = TcpJson.getInt(game, TcpServer.JSON_MAP_TILE_PORT);
                    if (advertisedPort > 0 && advertisedPort <= 65535)
                        mapTilePort = advertisedPort;
                    else
                        Log.w(TAG, "Ignoring invalid map tile port from server: " + advertisedPort);
                }
                if (dedicatedServer) {
                    int gameState = TcpJson.getInt(game, TcpServer.JSON_GAMESTATE);
                    if (gameState >= Globals.GAME_STATE_NONE && gameState <= Globals.GAME_STATE_ELIMINATED)
                        intent.putExtra(NetMsg.INTENT_GAMESTATE, gameState);
                    else
                        Log.w(TAG, "Ignoring invalid game state from server: " + gameState);
                }
                if (roundRoster != null && (startInfo == null || !roundRoster.token.equals(
                        startInfo.getString(TcpServer.JSON_ROUND_TOKEN))))
                    throw new JSONException("Mismatched round roster");
                com.simplecoil.protocol.RelayConfig relayConfig = null;
                if (game.has(com.simplecoil.protocol.RelayConfig.WIRE)) {
                    try { relayConfig = com.simplecoil.protocol.RelayConfig.decode(game.getString(com.simplecoil.protocol.RelayConfig.WIRE)); }
                    catch (IllegalArgumentException invalid) { throw new JSONException("Invalid relay membership"); }
                }
                final com.simplecoil.protocol.RelayConfig admittedRelay = relayConfig;
                String hostPlayerIdentity = game.has(EventMode.PLAYER_IDENTITY)
                        ? game.getString(EventMode.PLAYER_IDENTITY) : null;
                if (hostPlayerIdentity != null && !RoundRoster.validIdentity(hostPlayerIdentity))
                    throw new JSONException("Invalid hosted player identity");
                boolean eventMode = hostKind == SharedLobby.Kind.LAPTOP && game.optBoolean(EventMode.ENABLED, false);
                boolean adbManagedUpdates = hostKind == SharedLobby.Kind.LAPTOP && dedicatedServer
                        && game.optBoolean("adbmanagedupdates", false);
                String eventTitle = hostKind == SharedLobby.Kind.LAPTOP ? game.optString(EventMode.TITLE, EventMode.APP_NAME) : EventMode.APP_NAME;
                if (!EventMode.validTitle(eventTitle)) throw new JSONException("Invalid event name");
                boolean eventPinning = eventMode && game.optBoolean(EventMode.PINNING, false);
                String eventRevision = game.optString(EventMode.REVISION, "");
                String eventPinHash = game.optString(EventMode.PIN_HASH, "");
                if (eventMode && (!RoundRoster.validIdentity(eventRevision) || !EventMode.validHash(eventPinHash)
                        || hostPlayerIdentity == null)) throw new JSONException("Invalid event policy");
                boolean hostCustomRules = hostKind == SharedLobby.Kind.LAPTOP && !tournamentMode
                        && game.optBoolean(EventMode.CUSTOM_RULES, false);
                boolean hostAssignedTeams = hostKind == SharedLobby.Kind.LAPTOP && balancedMode
                        && game.optBoolean(EventMode.ASSIGNED_TEAMS, false);
                Globals.getmTeamPlayerNameSemaphore();
                try {
                    Globals.getmTeamIPMapSemaphore();
                    try {
                        Globals.getmIPTeamMapSemaphore();
                        try {
                            // Settings can share this message with the roster. Validate
                            // both, and acquire every needed lock, before changing either.
                            if (settingsUpdate != null)
                                Globals.getmPlayerSettingsSemaphore();
                            try {
                                // Never wait for a shared-state lock while holding the
                                // service monitor: stop/destroy must remain responsive.
                                synchronized (this) {
                                    if (!isCurrentSession(generation))
                                        return;
                                    commitGpsOriginLocked(gpsOrigin);
                                    // This validated roster acknowledges the registered
                                    // seat. Restore it if stale local hardware telemetry
                                    // raced with the host's earlier assignment.
                                    if (keepListening && mSessionServerAddress != null)
                                        globals.mPlayerID = mSessionPlayerID;
                                    globals.mTournamentMode = tournamentMode;
                                    globals.mHostCustomRules = hostCustomRules;
                                    globals.mHostAssignedTeams = hostAssignedTeams;
                                    globals.mHostPlayerIdentity = hostPlayerIdentity;
                                    if (admittedRelay != null) GameRelayService.configure(this, admittedRelay);
                                    globals.mEventMode = eventMode;
                                    globals.mAdbManagedUpdates = adbManagedUpdates;
                                    globals.mEventTitle = eventTitle;
                                    globals.mEventPinning = eventPinning;
                                    globals.mEventRevision = eventRevision;
                                    globals.mEventPinHash = eventPinHash;
                                    if (roundRoster != null) {
                                        globals.installRoundRoster(roundRoster);
                                    }
                                    globals.mBossMode = bossMode;
                                    globals.mCaptureTheFlag = ctfMode;
                                    globals.mInfectionMode = infectionMode;
                                    // A roster refresh can arrive during a live round when
                                    // someone joins or leaves. Preserve conversions already
                                    // learned from state gossip instead of briefly turning
                                    // every recruit back into a survivor.
                                    if (!infectionMode
                                            || globals.mGameState == Globals.GAME_STATE_NONE)
                                        globals.resetInfectedPlayers();
                                    // We already hold the team/IP roster locks here. Seed Boss
                                    // scaling from the validated snapshot so applyTournamentRules()
                                    // never tries to reacquire the non-reentrant team-map semaphore.
                                    globals.mBossHunterCount = rosterBossHunterCount;
                                    if (tournamentMode)
                                        globals.applyTournamentRules();
                                    else
                                        globals.applyClassicRules(gameMode);
                                    globals.mGrenadeDamage = grenadeDamage;
                                    if (settingsUpdate != null)
                                        applyPlayerSettingsLocked(settingsUpdate, allowPlayerSettings);
                                    globals.mTeamIPMap.clear();
                                    globals.mTeamIPMap.putAll(teamIPs);
                                    globals.mIPTeamMap.clear();
                                    globals.mIPTeamMap.putAll(ipTeams);
                                    globals.mTeamPlayerNameMap.clear();
                                    globals.mTeamPlayerNameMap.putAll(playerNames);
                                    globals.mLobbyPlayerReady = Collections.unmodifiableMap(lobbyReadiness);
                                    globals.mLobbyPlayers = Collections.unmodifiableMap(lobbyPlayers);
                                    LobbyPlayer localPresence = lobbyPlayers.get(localPlayerID);
                                    // A peer roster can arrive before this phone is admitted,
                                    // while another player still occupies its requested number.
                                    // Only the laptop's identity-bound editor owns local names.
                                    if (hostPlayerIdentity != null && localPresence != null)
                                        globals.mPlayerName = localPresence.name;
                                    globals.mLocalLobbyBenched = localPresence != null && localPresence.benched;
                                    globals.mLobbyRoundActive = game.optBoolean(TcpServer.JSON_LOBBY_PLAYING, false);
                                    // Only a completely validated TCP roster can confirm
                                    // that the original host has reopened its lobby.
                                    if (game.has(TcpServer.JSON_LOBBY_PLAYING)) {
                                        intent.putExtra(NetMsg.INTENT_LOBBY_PLAYING, globals.mLobbyRoundActive);
                                        if (mSessionServerAddress != null)
                                            intent.putExtra(UDPListenerService.INTENT_SERVERIP,
                                                    mSessionServerAddress.getHostAddress());
                                    }
                                    mLobbyRegistered = true;
                                    mLobbyHostKind = hostKind;
                                    mLobbyHostAddress = globals.mServerIP;
                                    mLobbyHostStartedAt = SystemClock.elapsedRealtime() - hostAge;
                                    mLobbyHostPlaying = globals.mLobbyRoundActive;
                                    globals.mGameLimit = gameLimit;
                                    globals.mTimeLimit = timeLimit;
                                    globals.mLivesLimit = livesLimit;
                                    globals.mScoreLimit = scoreLimit;
                                    if (infectionMode) {
                                        globals.applyInfectionGameLimits();
                                    }
                                    globals.mGameMode = gameMode;
                                    globals.mBalancedRandom = balancedMode;
                                    globals.mBalancedRequireQr = balancedQr;
                                    globals.mBalancedGamePrepared = balancedMode && balancedPrepared;
                                    globals.mPowerupQrRequired = powerupQrRequired;
                                    globals.mRespawnQrEnabled = respawnQrEnabled;
                                    globals.setBalancedAssignments(balancedTeams, balancedCheckedIn);
                                    globals.mUseGPS = useGPS;
                                    globals.mGPSMode = gpsMode;
                                    globals.mGpsLink.supported = game.optBoolean(GpsDelta.CAPABILITY, false);
                                    globals.mOnlyServerSettings = onlyServerSettings;
                                    globals.mMapTilePort = mapTilePort;
                                    // Boss health and shields scale from this newly installed roster.
                                    if (tournamentMode)
                                        globals.applyTournamentRules();
                                    mIsDedicatedServer = dedicatedServer;
                                }
                            } finally {
                                if (settingsUpdate != null)
                                    globals.mPlayerSettingsSemaphore.release();
                            }
                        } finally {
                            globals.mIPTeamMapSemaphore.release();
                        }
                    } finally {
                        globals.mTeamIPMapSemaphore.release();
                    }
                } finally {
                    globals.mTeamPlayerNameSemaphore.release();
                }
                Log.d(TAG, "Found " + players.length() + " players");
                rosterIntent = intent;
            } else if (settingsUpdate != null) {
                Globals.getmPlayerSettingsSemaphore();
                try {
                    synchronized (this) {
                        if (!isCurrentSession(generation))
                            return;
                        if (tournamentModeSpecified) {
                            Globals.getInstance().mTournamentMode = tournamentMode;
                            Globals.getInstance().mBossMode = bossMode;
                            if (tournamentMode) {
                                Globals.getInstance().applyTournamentRules();
                                allowPlayerSettings = false;
                            }
                        } else if (onlyServerSettingsUpdate != null) {
                            Globals.getInstance().mBossMode = bossMode;
                            if (Globals.getInstance().mTournamentMode) {
                                Globals.getInstance().applyTournamentRules();
                                allowPlayerSettings = false;
                            }
                        }
                        applyPlayerSettingsLocked(settingsUpdate, allowPlayerSettings);
                    }
                } finally {
                    Globals.getInstance().mPlayerSettingsSemaphore.release();
                }
            }
            if (settingsUpdate != null)
                broadcastIfCurrentSession(generation, new Intent(NetMsg.NETMSG_PLAYERSETTINGSUPDATE));
            if (rosterIntent != null) {
                if (startInfo != null && !Globals.getInstance().mLocalLobbyBenched)
                    queueSynchronizedStart(generation, startInfo, rosterIntent);
                else
                    broadcastIfCurrentSession(generation, rosterIntent);
            }
            if (game.has(TcpServer.JSON_POWERUP_STATE)) receivePowerupFrame(game, generation);
        } catch (JSONException | RuntimeException e) {
            e.printStackTrace();
        }
    }

    // Caller holds both the service monitor and the player-settings semaphore.
    private void applyPlayerSettingsLocked(Map<Byte, Globals.PlayerSettings> settings, boolean allowPlayerSettings) {
        Globals globals = Globals.getInstance();
        // Server messages contain a complete settings snapshot. Retaining entries
        // that are absent here carries old lobby damage or lives settings into a
        // new game when the same player ID is reused.
        globals.mPlayerSettings.clear();
        globals.mPlayerSettings.putAll(settings);
        if (globals.mTournamentMode) {
            // A bundled roster seeds this before taking the map locks. A
            // settings-only update reuses the last authoritative lobby count.
            int bossHunterCount = globals.mBossMode ? globals.mBossHunterCount : -1;
            if (globals.mBossMode) {
                Globals.PlayerSettings boss = globals.mPlayerSettings.get(Globals.BOSS_PLAYER_ID);
                if (boss != null)
                    bossHunterCount = Math.max(0, Math.min(Globals.MAX_PLAYER_ID - 1,
                            boss.health - Globals.BOSS_BASE_HEALTH));
            }
            globals.mBossHunterCount = bossHunterCount;
            for (Map.Entry<Byte, Globals.PlayerSettings> entry : globals.mPlayerSettings.entrySet()) {
                Globals.applyTournamentRules(entry.getValue());
                if (globals.mBossMode)
                    Globals.applyBossHealth(entry.getValue(), entry.getKey(),
                            Math.max(0, bossHunterCount));
            }
            globals.applyTournamentRules();
            return;
        }
        globals.mBossHunterCount = -1;
        Globals.PlayerSettings local = settings.get(sessionPlayerID());
        if (local != null) {
            globals.mFullHealth = local.health;
            globals.mFullReload = local.shots;
            globals.mReloadTime = local.reloadTime;
            globals.mReloadOnEmpty = local.reloadOnEmpty;
            globals.mRespawnTime = local.spawnTime;
            globals.mDamage = local.damage;
            globals.mOverrideLives = local.overrideLives;
            globals.mOverrideLivesVal = local.lives;
            globals.mAllowSingleShotMode = local.allowShotModeSingle;
            globals.mAllowBurst3ShotMode = local.allowShotModeBurst3;
            globals.mAllowAutoShotMode = local.allowShotModeAuto;
            globals.mCurrentFiringMode = local.firingMode;
        }
        globals.mAllowPlayerSettings = allowPlayerSettings;
    }

    // Caller holds the service monitor. Parsing or DNS can outlive a session;
    // recheck only after acquiring shared-state locks, immediately before commit.
    private boolean isCurrentSession(long generation) {
        return !mDestroyed && generation == mSessionGeneration;
    }

    // Caller holds the service monitor. The origin stays fixed for this lobby.
    private void commitGpsOriginLocked(GpsOffset origin) throws JSONException {
        if (origin == null) return;
        GpsOffset current = Globals.getInstance().mGpsOffset;
        if (current != null && !current.sameOrigin(origin))
            throw new JSONException("GPS origin changed during the lobby");
        Globals.getInstance().mGpsOffset = origin;
    }

    private synchronized void broadcastIfCurrentSession(long generation, Intent intent) {
        if (isCurrentSession(generation))
            sendBroadcast(intent);
    }

    public boolean isDedicatedServer() { return mIsDedicatedServer; }

    private final BroadcastReceiver mGPSUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            final String action = intent.getAction();
            if (action == null)
                return;
            if (NetMsg.NETMSG_GPSLOCUPDATE.equals(action)) {
                double longitude = intent.getDoubleExtra(NetMsg.INTENT_LONGITUDE, Double.NaN);
                double latitude = intent.getDoubleExtra(NetMsg.INTENT_LATITUDE, Double.NaN);
                if (!Globals.isValidCoordinates(longitude, latitude)) {
                    Log.w(TAG, "Ignoring local GPS update without a usable fix");
                    return;
                }
                long now = SystemClock.elapsedRealtime();
                long fixAt = intent.getLongExtra(NetMsg.INTENT_GPS_FIX_ELAPSED_MS, now);
                if (!Globals.isFreshGpsFix(fixAt, now)) return;
                Globals globals = Globals.getInstance();
                if (globals.mGpsLink.useUdpForFix(globals, now, fixAt, latitude, longitude)) return;
                JSONObject gpsUpdate = new JSONObject();
                try {
                    GpsOffset origin = Globals.getInstance().mGpsOffset;
                    GpsWire.putOrigin(gpsUpdate, origin);
                    GpsWire.putPosition(gpsUpdate, origin, latitude, longitude);
                    gpsUpdate.put(TcpServer.JSON_GPS_FIX_AGE, now - fixAt);
                    sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON + gpsUpdate.toString());
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }
        }
    };
}
