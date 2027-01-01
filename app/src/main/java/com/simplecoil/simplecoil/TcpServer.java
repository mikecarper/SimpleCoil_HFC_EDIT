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

import com.simplecoil.protocol.RoundRoster;
import com.simplecoil.protocol.GpsOffset;
import com.simplecoil.protocol.GpsDelta;
import com.simplecoil.protocol.GameStartCountdown;
import com.simplecoil.protocol.Powerups;

import android.app.Service;
import android.content.Intent;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import androidx.core.content.ContextCompat;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.Random;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class TcpServer extends Service {
    private static final String TAG = "TCPServer";

    public static final int SEND_ALL = -100;
    static final String EXTRA_ROUND_REPORTS_DELIVERED = "com.simplecoil.simplecoil.ROUND_REPORTS_DELIVERED";
    // Rejoin feedback is useful, but a disconnected player must not retain an
    // unlimited round's worth of game events in the host process.
    // One supported 32-player power-up burst must survive a short outage,
    // including instant effects that recovery snapshots cannot replay.
    static final int MAX_QUEUED_CLIENT_EVENTS = Powerups.MAX_ACTIVE_GRANTS;

    public static final int TCP_SERVER_PORT = 17510;
    // Amount of time to sleep before checking if data is available. Lower is more responsive but may gobble up more CPU time
    public static final int TCP_READ_WAIT_MS = 200;
    public static final int TCP_DEDICATED_READ_WAIT_MS = 100;
    static final int CLOCK_READ_WAIT_MS = 10;
    // A valid NTP sample is capped at 80 ms, so one second is ample for the
    // initial twelve-exchange burst. Do not hold every socket in a 10 ms polling
    // loop for the former five-second round-trip timeout after a single probe.
    private static final long CLOCK_SYNC_BURST_WINDOW_MS = 1000;
    private static final long CLOCK_ROSTER_UPDATE_DELAY_MS = 100;
    // Every network snapshot is generated on a separate task so the caller
    // never blocks on a slow socket. Bound queued tasks to prevent a chatty
    // client from exhausting the dedicated host's threads while writes stall.
    static final int MAX_PENDING_CLIENT_TASKS = 32;
    private static final long CLIENT_WRITE_TIMEOUT_MS = 1000;
    static final int MAX_PENDING_CLIENT_WRITES = MAX_QUEUED_CLIENT_EVENTS + 32;
    static final int MAX_PENDING_CLIENT_WRITE_BYTES = 1024 * 1024;
    // Unregistered sockets share the same hard bound as registered writers.
    static final int MAX_CLIENT_WRITERS = Globals.MAX_PLAYER_ID + 8;
    private static final long CLIENT_WRITER_IDLE_MS = 1000;

    private static ScheduledThreadPoolExecutor createWriteWatchdog() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, action -> {
            Thread worker = new Thread(action, "SimpleCoil TCP write watchdog");
            worker.setDaemon(true);
            return worker;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return executor;
    }

    /** Own one write, rather than a socket which a later write may reuse. */
    private static final class SocketWriteDeadline implements Runnable {
        private static final int PENDING = 0, COMPLETED = 1, EXPIRED = 2;
        private final Socket socket;
        private final AtomicInteger state = new AtomicInteger(PENDING);

        SocketWriteDeadline(Socket socket) { this.socket = socket; }
        boolean complete() { return state.compareAndSet(PENDING, COMPLETED); }
        @Override public void run() {
            if (state.compareAndSet(PENDING, EXPIRED)) {
                // A native write can ignore interruption. Close only its captured
                // socket without acquiring the client or roster locks.
                closeSocket(socket);
            }
        }
    }
    public static final String TCP_SERVER_PING = "ping";

    public static final String TCPMESSAGE_PREFIX = NetMsg.MESSAGE_PREFIX + NetMsg.NETWORK_VERSION;
    public static final String TCPPREFIX_MESG = "MESG";
    public static final String TCPPREFIX_JSON = "JSON";

    public static final String JSON_PLAYERS = "players";
    public static final String JSON_PLAYERNAME = "playername";
    public static final String JSON_LOBBY_READY = "lobbyready";
    public static final String JSON_LOBBY_BENCHED = "lobbybenched";
    public static final String JSON_LOBBY_CONNECTED = "lobbyconnected";
    public static final String JSON_LOBBY_HOST = "lobbyhost";
    public static final String JSON_LOBBY_PLAYING = "lobbyplaying";
    public static final String JSON_HOST_KIND = "hostkind";
    public static final String JSON_HOST_AGE = "hostage";
    public static final String JSON_LOBBY_WAIT = "lobbywait";
    public static final String JSON_END_VOTE = "endvote";
    public static final String JSON_END_VOTES = "endvotes";
    public static final String JSON_PLAYERNAMECHANGE = "playernamechange";
    public static final String JSON_PLAYERID = "playerID";
    public static final String JSON_PLAYERIP = "playerIP";
    public static final String JSON_LIMITS = "limits";
    public static final String JSON_TIMELIMIT = "timelimit";
    public static final String JSON_LIVESLIMIT = "liveslimit";
    public static final String JSON_SCORELIMIT = "scorelimit";
    public static final String JSON_GAMEMODE = "gamemode";
    public static final String JSON_BALANCED_MODE = "balancedrandom";
    public static final String JSON_BALANCED_QR = "balancedqr";
    public static final String JSON_BALANCED_PREPARED = "balancedprepared";
    public static final String JSON_POWERUP_QR_REQUIRED = "powerupqrrequired";
    public static final String JSON_POWERUP_SCAN = "powerupscan";
    public static final String JSON_POWERUP_LIFE = "poweruplife";
    public static final String JSON_POWERUP_GRANT = "powerupgrant";
    public static final String JSON_POWERUP_GRANTS = "powerupgrants";
    public static final String JSON_POWERUP_STATE = "powerupstate";
    public static final String JSON_POWERUP_CLOCK = "powerupclock";
    public static final String JSON_RESPAWN_QR_ENABLED = "respawnqrenabled";
    public static final String JSON_BALANCED_CHECKIN = "balancedcheckin";
    public static final String JSON_PRIOR_KILLS = "priorkills";
    public static final String JSON_PRIOR_DEATHS = "priordeaths";
    public static final String JSON_ROUND_ANALYTICS = "roundanalytics";
    public static final String JSON_HISTORY_ROUND_TOKEN = "historyroundtoken";
    public static final String JSON_HISTORY_BASELINE_KILLS = "historybaselinekills";
    public static final String JSON_HISTORY_BASELINE_DEATHS = "historybaselinedeaths";
    public static final String JSON_REJOIN = "rejoin";
    public static final String JSON_DEDICATED = "dedicatedserver";
    public static final String JSON_MAP_TILE_PORT = "maptileport";
    public static final String JSON_USEGPS = "usegps";
    public static final String JSON_TEAM = "team";
    public static final String JSON_GAMESTATE = "gamestate";
    public static final String JSON_ONLY_SERVER_SETTINGS = "onlyserversettings";
    public static final String JSON_TOURNAMENT_MODE = "tournamentmode";
    public static final String JSON_BOSS_MODE = "bossmode";
    public static final String JSON_CTF_MODE = "capturetheflag";
    public static final String JSON_INFECTION_MODE = "infectionmode";
    public static final String JSON_PAIRED_GRENADE_ID = "pairedgrenadeID";
    public static final String JSON_GRENADE_PAIRINGS = "grenadepairings";

    public static final String JSON_GPSLONGITUDE = "gpslongitude";
    public static final String JSON_GPSLATITUDE = "gpslatitude";
    public static final String JSON_GPSUPDATE = "gpsupdate";
    public static final String JSON_GPSFULLUPDATE = "gpsfullupdate";
    public static final String JSON_GPS_FIX_AGE = "gpsage";

    public static final String JSON_PLAYERDATA = "playerdata";
    public static final String JSON_PLAYERPOINTS = "points";
    public static final String JSON_PLAYERELIMINATED = "eliminated";
    // Dedicated hosts may receive lightweight combat telemetry from phones. It is
    // separate from authoritative ELIMINATED messages: shots and hits are display
    // statistics, while kills remain validated by the victim's report.
    public static final String JSON_PLAYER_SHOTS = "shots";
    public static final String JSON_PLAYER_HITS = "hits";
    public static final String JSON_TELEMETRY = "telemetry";
    public static final String JSON_TELEMETRY_COUNT = "count";
    public static final String JSON_TELEMETRY_ATTACKER = "attacker";
    public static final String JSON_TELEMETRY_ATTACKER_GENERATION = "attackergeneration";
    public static final String JSON_TELEMETRY_GRENADE_ID = "grenadeID";
    public static final String JSON_TELEMETRY_SHOT = "shot";
    public static final String JSON_TELEMETRY_HIT = "hit";
    public static final String JSON_TELEMETRY_GRENADE_HIT = "grenadehit";
    public static final String JSON_TELEMETRY_ELIMINATION = "elimination";
    public static final String JSON_TELEMETRY_SEQUENCE = "telemetryseq";
    public static final String JSON_TELEMETRY_TOTAL = "total";
    public static final String JSON_TELEMETRY_GENERATION = "generation";
    public static final String JSON_TELEMETRY_LIFE = "life";
    public static final String JSON_TELEMETRY_RESUME = "telemetryresume";
    public static final String JSON_TEAMPOINTS = "teampoints";
    public static final String JSON_TIMEREMAINING = "timeremaining";
    static final String JSON_CLOCK_REQUEST = "clocksync";
    static final String JSON_CLOCK_RECEIVE = "clockreceive";
    static final String JSON_CLOCK_SEND = "clocksend";
    static final String JSON_CLOCK_READY = "clockready";
    static final String JSON_CLOCK_EPOCH = "clockepoch";
    // Optional GPS UTC calibration. The host still owns the start deadline;
    // this only gives clients with fresh GPS fixes a lower-jitter conversion.
    static final String JSON_GPS_CLOCK = "gpsclock";
    static final String JSON_GPS_START_TIME = "gpsstarttime";
    static final String JSON_GAMESTART = "gamestart";
    static final String JSON_GAMEDURATION = "gameduration";
    static final String JSON_ROUND_ID = "roundid";
    static final String JSON_ROUND_TOKEN = "roundtoken";
    public static final String JSON_PLAYERGAMEUPDATE = "playergameupdate";

    public static final String JSON_PLAYERSETTINGS = "playersettings";
    public static final String JSON_HEALTH = "health";
    public static final String JSON_RELOAD_SHOTS = "reloadshots";
    public static final String JSON_RELOAD_TIME = "reloadtime";
    public static final String JSON_RELOAD_ON_EMPTY = "reloadonempty";
    public static final String JSON_SPAWN_TIME = "spawntime";
    public static final String JSON_DAMAGE = "damage";
    public static final String JSON_GRENADE_DAMAGE = "grenadedamage";
    public static final String JSON_SHOT_MODE_SINGLE = "shotmodesingle";
    public static final String JSON_SHOT_MODE_BURST3 = "shotmodeburst3";
    public static final String JSON_SHOT_MODE_AUTO = "shotmodeauto";
    public static final String JSON_FIRING_MODE = "firingmode";

    public static final String JSON_ALLOWPLAYERSETTINGS = "allowplayersettings";

//TODO PRESET CHECKS
   // public static final String JSON_PLAYER_PRESET = "playerpreset";
  //  public static final String JSON_WEAPON_PRESET = "Weaponpreset";

    private volatile boolean keepListening = false;
    private final Object mServerStateLock = new Object();
    // A retained offset is valid only for this host's monotonic clock instance.
    // Keep it across rounds and socket reconnects; a new service gets a new ID.
    private final String mClockEpoch = UUID.randomUUID().toString();
    private boolean mDestroyed;
    // True only after this instance has bound its listening socket and reset the
    // shared lobby state for the current server session.
    private boolean mTcpServerReady;
    // Guarded by mServerStateLock from scheduling through cleanup completion.
    private boolean mEndingGame;
    private volatile boolean mStartingGame;
    private Thread mStartingGameTask;
    // Retained until round cleanup, including the gap before the UI receives STARTGAME.
    private volatile boolean mStartAnnounced;
    private final Random mBalanceRandom = new Random();
    private static final long BALANCED_QR_CHECK_IN_TIMEOUT_MS = 90_000L;
    private volatile long mBalancedCheckInDeadline = -1;
    private long mBalancedPreparationGeneration;
    private boolean mPreserveBalancedTeamsOnCancellation;
    // Guarded by mServerStateLock; stale callbacks must not start a later lobby.
    private Runnable mBalancedCheckInTimeout;
    private long mScheduledStart = -1;
    private long mScheduledDuration;
    private long mRoundSequence;
    // Frozen when Start succeeds; -1 keeps the lobby preview dynamic.
    private volatile int mBossHunterCount = -1;
    // Unlike the sequence, this nonce remains unique when a new peer host is
    // created for the next lobby. It protects UDP messages that can outlive a
    // closed socket or a prior game session.
    private String mRoundToken;
    private boolean mResumingPeerRound;
    private long mEndVotes;
    private volatile long mClockSamplingUntil;
    private ServerSocket mListenSocket;
    private final java.util.concurrent.ArrayBlockingQueue<Socket> mRelaySockets = new java.util.concurrent.ArrayBlockingQueue<>(32);
    private final java.util.Map<java.util.UUID, com.simplecoil.protocol.RelayConfig.Member> mRelayMembers = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.UUID mRelayKey = java.util.UUID.randomUUID();
    public boolean acceptRelaySocket(Socket socket, int port) {
        return port == TCP_SERVER_PORT && keepListening && mTcpServerReady && !mDestroyed && mRelaySockets.offer(socket);
    }
    private void relayCapabilities(ClientData client, JSONObject data) {
        if (client == null || client.clientSocket == null || client.mPlayerID <= 0) return;
        try {
            java.util.UUID node = com.simplecoil.protocol.RelayConfig.uuid(data.optString("relaynode", ""));
            InetAddress address = client.clientSocket.getInetAddress();
            for (java.util.Map.Entry<java.util.UUID, com.simplecoil.protocol.RelayConfig.Member> entry : mRelayMembers.entrySet())
                if (!entry.getKey().equals(node) && entry.getValue().address.equals(address))
                    mRelayMembers.remove(entry.getKey(), entry.getValue());
            mRelayMembers.put(node, new com.simplecoil.protocol.RelayConfig.Member(node,
                    address, data.optString("relayp2p", ""), data.optString("relaybt", "")));
        } catch (IllegalArgumentException ignored) { }
    }
    private String relayConfiguration() {
        if (getBaseContext() == null) return null;
        try {
            java.util.UUID self = com.simplecoil.protocol.RelayConfig.uuid(GameRelayService.node(this));
            com.simplecoil.protocol.RelayConfig.Member previous = mRelayMembers.get(self);
            InetAddress local = previous == null ? Globals.getIPAddress(this) : previous.address;
            if (local == null) return null;
            mRelayMembers.put(self, new com.simplecoil.protocol.RelayConfig.Member(self, local, GameRelayService.p2p(), GameRelayService.bluetoothAddress()));
            com.simplecoil.protocol.RelayConfig config = new com.simplecoil.protocol.RelayConfig(mRelayKey, self, self, mRelayMembers);
            GameRelayService.configure(this, config);return config.encode();
        } catch (IllegalArgumentException ignored) { return null; }
    }
    private volatile Thread mServerThread = null;
    private volatile Thread mClientThread = null;
    private final Semaphore mClientDataSemaphore = new Semaphore(1);
    private final Semaphore mClientTaskSlots = new Semaphore(MAX_PENDING_CLIENT_TASKS);
    private final Semaphore mClientWriterSlots = new Semaphore(MAX_CLIENT_WRITERS);
    private final Set<Thread> mClientWriters = java.util.Collections.newSetFromMap(
            new ConcurrentHashMap<Thread, Boolean>());
    private final Set<Socket> mClientSockets = java.util.Collections.newSetFromMap(
            new ConcurrentHashMap<Socket, Boolean>());
    private final ScheduledThreadPoolExecutor mWriteWatchdog = createWriteWatchdog();
    // Guarded by mServerStateLock, including registration before Thread.start().
    private final Set<Thread> mClientTasks = new HashSet<>();
    // Cancellation gets a bounded opportunity to notify clients before sockets
    // are closed. Both fields are guarded by mServerStateLock.
    private Thread mCancellationThread;
    private Runnable mCancellationTimeout;
    private final Handler mShutdownHandler = new Handler(Looper.getMainLooper());
    // Clock ACKs arrive together. Publish their latest state once per short
    // window instead of sending a full lobby to every phone for each ACK.
    private Runnable mClockRosterUpdate;
    private long mNextGameStartAllowedAt;
    private boolean mRoundCooldownRecorded;
    private boolean mRoundEndDelivered;
    private StartDelivery mPendingStartDelivery;
    private final Powerups.Authority mPowerupAuthority = new Powerups.Authority();
    private final Random mPowerupRandom = new Random();
    private String mPowerupAuthorityToken;
    private final String[] mPowerupIdentities = new String[Globals.MAX_PLAYER_ID + 1];
    private final Set<Long> mUnacknowledgedLocalPowerups = new HashSet<>();
    private static final long CANCEL_FLUSH_TIMEOUT_MS = 1000;
    private volatile Map<Integer, ClientData> mClientData = null;
    // Explicitly leaving must not reset a player's score or spent lives in this round.
    private final Map<Byte, ScoreData> mDepartedScores = new ConcurrentHashMap<>();
    // Statistics belong to a person, not a reusable lobby seat. All access is
    // protected by mServerStateLock, independently of slow socket writes.
    private String mAnalyticsToken;
    private boolean mAnalyticsComplete;
    private long mAnalyticsEndAt = -1;
    private final Map<String, RoundAnalytics> mRoundAnalytics = new HashMap<>();
    private final Map<String, RoundReport> mCompletedRoundReports = new HashMap<>();
    private volatile boolean mIsDedicated = false;
    private volatile boolean mManualPhoneHost;
    private volatile long mLobbyHostStartedAt = -1;
    // A confirmed IR hit gives both involved teams a temporary view of the
    // opposing participant. Keep this server-authoritative: receiving a GPS
    // frame never lets a client decide that it is entitled to see an enemy.
    // Both maps are guarded by mServerStateLock.
    private static final long HIT_ENEMY_GPS_REVEAL_MS = 10_000L;
    private final Map<Byte, Map<Byte, Long>> mEnemyGPSRevealUntil = new HashMap<>();
    private final Set<Byte> mGPSVisibilityRefreshPlayers = new HashSet<>();
    private boolean mGPSRunning = false;

    // GPS snapshots are JSON-heavy and can fan out to every player.  Keep that work away from
    // the activity/main looper so a busy dedicated host remains responsive to its UI.
    Handler mGPSHandler;
    private HandlerThread mGPSWorkerThread;
    Runnable mGPSRunnable = null;
    // A dedicated dashboard benefits from sub-second position forwarding. The
    // publisher remains change-driven, so stationary players do not create a
    // full roster frame every quarter second.
    private static final long GPS_UPDATE_INTERVAL = 250;
    private static final int SEND_ALL_GPS_INTERVAL = 20; // We will send all GPS data regardless of whether there was a GPS change every xx intervals
    private volatile int mGPSIntervalCount = 0;

    private boolean mGpsOriginReceiverRegistered;

    @Override
    public void onCreate() {
        super.onCreate();
        GameRelayService.register(this);
        ContextCompat.registerReceiver(this, mGpsOriginReceiver,
                new IntentFilter(NetMsg.NETMSG_GPSLOCUPDATE), ContextCompat.RECEIVER_NOT_EXPORTED);
        mGpsOriginReceiverRegistered = true;
    }

    private final BroadcastReceiver mGpsOriginReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!mIsDedicated && keepListening) {
                Globals.LocalGpsFix fix = Globals.getInstance().mLocalGpsFix;
                Globals globals = Globals.getInstance();
                byte id = globals.mPlayerID;
                if (fix == null || !Globals.isFreshGpsFix(fix.elapsedMs, SystemClock.elapsedRealtime())
                        || !Globals.isValidCoordinates(fix.longitude, fix.latitude)) return;
                considerGpsOrigin(fix.latitude, fix.longitude);
                if (id <= 0 || !Globals.isValidPlayerID(id) || !globals.mUseGPS) return;
                // Legacy clients and out-of-area fixes still need the host's
                // own location. A playing host has no TCP connection to itself.
                Globals.getmGPSDataSemaphore();
                try {
                    Globals.GPSData gps = new Globals.GPSData();
                    gps.latitude = fix.latitude;
                    gps.longitude = fix.longitude;
                    gps.fixElapsedMs = fix.elapsedMs;
                    gps.team = globals.calcNetworkTeam(id);
                    gps.serverDirty = true;
                    GpsOffset origin = globals.mGpsOffset;
                    gps.fromPeerState = globals.mGameState != Globals.GAME_STATE_NONE
                            && origin != null && origin.encode(fix.latitude, fix.longitude) != null;
                    globals.mGPSData.put(id, gps);
                } finally { globals.mGPSDataSemaphore.release(); }
            }
        }
    };

    // Once chosen, the origin remains fixed through the lobby, match and host handoff.
    private void considerGpsOrigin(double latitude, double longitude) {
        GpsOffset candidate = GpsOffset.create(latitude, longitude);
        if (candidate == null) return;
        synchronized (mServerStateLock) {
            if (!keepListening || mDestroyed || Globals.getInstance().mGpsOffset != null) return;
            Globals.getInstance().mGpsOffset = candidate;
        }
        sendAllGameInfo(SEND_ALL);
        requestFullGPSUpdate();
    }

    private void storeClientGps(ClientData client, double latitude, double longitude, long ageMs) {
        if (client.lobbyBenched || client.mPlayerID <= 0
                || ageMs < 0 || ageMs > Globals.GPS_DISPLAY_FIX_MAX_AGE_MS
                || !Globals.isValidCoordinates(longitude, latitude)) return;
        Globals globals = Globals.getInstance();
        Globals.getmGPSDataSemaphore();
        try {
            Globals.GPSData gps = globals.mGPSData.get(client.mPlayerID);
            if (gps == null) {
                gps = new Globals.GPSData();
                globals.mGPSData.put(client.mPlayerID, gps);
            }
            gps.longitude = longitude;
            gps.latitude = latitude;
            gps.team = client.getNetworkTeam();
            gps.hasUpdate = true;
            gps.serverDirty = true;
            gps.fromPeerState = false;
            gps.fixElapsedMs = SystemClock.elapsedRealtime() - ageMs;
        } finally {
            globals.mGPSDataSemaphore.release();
        }
        considerGpsOrigin(latitude, longitude);
        if (!mIsDedicated) sendBroadcast(new Intent(NetMsg.NETMSG_GPSDATAUPDATE));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // A server cannot safely resume after its owning activity and lobby state
        // have gone away.
        return START_NOT_STICKY;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        GameRelayService.unregister(this);
        Socket relayPending;while ((relayPending = mRelaySockets.poll()) != null) closeSocket(relayPending);
        synchronized (mServerStateLock) {
            mDestroyed = true;
            stopGPSDataLocked();
        }
        if (mGpsOriginReceiverRegistered) {
            unregisterReceiver(mGpsOriginReceiver);
            mGpsOriginReceiverRegistered = false;
        }
        stopTcpServer();
        mWriteWatchdog.shutdownNow();
        super.onDestroy();
    }

    public class LocalBinder extends Binder {
        TcpServer getService() {
            return TcpServer.this;
        }
    }

    private final IBinder mBinder = new LocalBinder();

    private final class ClientRecipient {
        final int connectionID;
        final ClientData client;
        final byte playerID;
        final int team;
        final String identity;

        ClientRecipient(int connectionID, ClientData client) {
            this.connectionID = connectionID;
            this.client = client;
            playerID = client.mPlayerID;
            identity = client.playerIdentity;
            team = Globals.getInstance().calcNetworkTeam(playerID);
        }

        boolean isCurrent() {
            Map<Integer, ClientData> clients = mClientData;
            return clients != null && clients.get(connectionID) == client
                    && client.mPlayerID == playerID && identity.equals(client.playerIdentity);
        }

        boolean canStartGame() {
            return isConnectedPlayer() && !client.lobbyBenched;
        }

        boolean isConnectedPlayer() {
            // TCP registration reserves zero for an unregistered socket.
            return isCurrent() && playerID > 0 && Globals.isValidPlayerID(playerID)
                    && client.clientSocket != null && client.out != null;
        }
    }

    /** Immutable GPS data copied while the shared location table is locked. */
    private static final class GPSUpdate {
        final byte playerID;
        final int team;
        final double longitude;
        final double latitude;
        final long fixElapsedMs;

        final boolean fromUdp;

        GPSUpdate(byte playerID, int team, double longitude, double latitude, long fixElapsedMs,
                  boolean fromUdp) {
            this.fromUdp = fromUdp;
            this.playerID = playerID;
            this.team = team;
            this.longitude = longitude;
            this.latitude = latitude;
            this.fixElapsedMs = fixElapsedMs;
        }
    }

    /** A player whom the dedicated host can manually return to the round. */
    public static final class RespawnCandidate {
        public final byte playerID;
        // Zero denotes free-for-all, where a team label would be misleading.
        public final int team;

        private RespawnCandidate(byte playerID, int team) {
            this.playerID = playerID;
            this.team = team;
        }
    }

    private List<ClientRecipient> getClientRecipients() {
        List<ClientRecipient> recipients = new ArrayList<>();
        Map<Integer, ClientData> clients = mClientData;
        if (clients != null) {
            for (Map.Entry<Integer, ClientData> entry : clients.entrySet())
                recipients.add(new ClientRecipient(entry.getKey(), entry.getValue()));
        }
        return recipients;
    }

    private boolean isClientTaskActive() {
        synchronized (mServerStateLock) {
            return keepListening && !mDestroyed && !Thread.currentThread().isInterrupted()
                    && (mCancellationThread == null || mCancellationThread == Thread.currentThread());
        }
    }

    private enum RoundTask { NONE, START, END, CANCEL }

    private boolean runClientTask(Runnable action) {
        return runClientTask(action, RoundTask.NONE);
    }

    private boolean runClientTask(Runnable action, RoundTask roundTask) {
        final boolean endsRound = roundTask == RoundTask.END;
        final boolean startsRound = roundTask == RoundTask.START;
        final boolean cancelsServer = roundTask == RoundTask.CANCEL;
        synchronized (mServerStateLock) {
            if (!keepListening || mDestroyed || mCancellationThread != null || (endsRound && mEndingGame))
                return false;
            // An end or cancellation is the bounded escape hatch for all other
            // work. It must still run when ordinary snapshot slots are full.
            final boolean usesTaskSlot = mClientTaskSlots.tryAcquire();
            if (!usesTaskSlot && !endsRound && !cancelsServer) {
                Log.w(TAG, "Dropping stale TCP send because the task backlog is full");
                return false;
            }
            if (endsRound) {
                mEndingGame = true;
                if (mAnalyticsEndAt < 0) mAnalyticsEndAt = SystemClock.elapsedRealtime();
            }
            if (startsRound)
                mStartingGame = true;
            Thread task = new Thread(() -> {
                boolean acquired = false;
                try {
                    // These are new threads. Even a caller that already holds
                    // the client lock cannot lend its ownership to a sender.
                    mClientDataSemaphore.acquire();
                    acquired = true;
                    if (isClientTaskActive())
                        action.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException e) {
                    // The shared-state lock helpers propagate interruption as
                    // an exception. Shutdown must cancel, not crash, this task.
                    if (!Thread.currentThread().isInterrupted())
                        Log.e(TAG, "TCP client task failed", e);
                } finally {
                    if (cancelsServer && acquired) {
                        mClientDataSemaphore.release();
                        acquired = false;
                        awaitClientWrites(CANCEL_FLUSH_TIMEOUT_MS);
                        boolean interruptedBeforeCleanup = Thread.interrupted();
                        try {
                            acquired = mClientDataSemaphore.tryAcquire(CANCEL_FLUSH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException cancelled) {
                            interruptedBeforeCleanup = true;
                        }
                        if (interruptedBeforeCleanup) Thread.currentThread().interrupt();
                        // Cleanup needs exclusive roster access. If cancellation
                        // timed out before it acquired that access, the timeout
                        // has already closed the session and this task must exit
                        // instead of waiting forever behind the stalled owner.
                        boolean interrupted = Thread.interrupted();
                        try {
                            if (acquired) clearCancelledSessionState();
                        } catch (RuntimeException e) {
                            Log.e(TAG, "Failed to clear cancelled TCP session", e);
                        } finally {
                            if (interrupted)
                                Thread.currentThread().interrupt();
                        }
                        stopTcpServer(Thread.currentThread());
                    }
                    if (acquired)
                        mClientDataSemaphore.release();
                    if (usesTaskSlot)
                        mClientTaskSlots.release();
                    synchronized (mServerStateLock) {
                        // Cancellation while waiting for the lock must also
                        // release this reservation so a later round can start.
                        if (endsRound)
                            mEndingGame = false;
                        if (startsRound && mStartingGameTask == Thread.currentThread()) {
                            mStartingGameTask = null;
                            if (mPendingStartDelivery == null) mStartingGame = false;
                        }
                        if (cancelsServer && mCancellationThread == Thread.currentThread()) {
                            if (mCancellationTimeout != null)
                                mShutdownHandler.removeCallbacks(mCancellationTimeout);
                            mCancellationTimeout = null;
                            mCancellationThread = null;
                        }
                        mClientTasks.remove(Thread.currentThread());
                    }
                }
            }, "SimpleCoil TCP send");
            mClientTasks.add(task);
            if (startsRound) mStartingGameTask = task;
            if (cancelsServer) {
                mCancellationThread = task;
                // A stalled writer or held client lock must not keep shutdown
                // alive forever. Identity-check the timeout against this task.
                mCancellationTimeout = () -> stopTcpServer(task);
                mShutdownHandler.postDelayed(mCancellationTimeout, CANCEL_FLUSH_TIMEOUT_MS);
            }
            task.start();
            return true;
        }
    }

    private void awaitClientWrites(long timeoutMs) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Map<Integer, ClientData> clients = mClientData;
        if (clients == null) return;
        for (ClientData client : new ArrayList<>(clients.values())) {
            synchronized (client) {
                while (client.writing || client.hasPendingWritesLocked()) {
                    long remaining = end - System.nanoTime();
                    if (remaining <= 0) return;
                    try {
                        TimeUnit.NANOSECONDS.timedWait(client, remaining);
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    public void sendTCPMessageAll(final String message) {
        sendTCPMessageAll(message, false);
    }

    public void sendTCPMessageAll(final String message, final boolean queueMessage) {
        sendTCPMessageAll(message, queueMessage, getClientRecipients());
    }

    private void sendTCPMessageAll(final String message, final boolean queueMessage,
                                   final List<ClientRecipient> recipients) {
        if (recipients.isEmpty())
            return;
        runClientTask(() -> {
            for (ClientRecipient recipient : recipients) {
                if (!isClientTaskActive())
                    return;
                // Delayed snapshots must not reach players who joined later or
                // reused an ID. A real rejoin retains its original ClientData.
                if (recipient.isCurrent())
                    recipient.client.sendTCPMessage(message, queueMessage);
            }
        });
    }

    private boolean sendTCPMessageID(final String message, final byte playerID, final boolean queueMessage) {
        final List<ClientRecipient> recipients = getClientRecipients();
        if (recipients.isEmpty())
            return false;
        return runClientTask(() -> {
            for (ClientRecipient recipient : recipients) {
                if (!isClientTaskActive())
                    return;
                if (recipient.playerID == playerID && recipient.isCurrent()) {
                    recipient.client.sendTCPMessage(message, queueMessage);
                    break;
                }
            }
        });
    }

    private void sendTCPMessageTeam(final String message, final byte playerID, final boolean includePlayer, final boolean queueMessage) {
        final List<ClientRecipient> recipients = getClientRecipients();
        if (recipients.isEmpty())
            return;
        runClientTask(() -> {
            int team = -1;
            for (ClientRecipient recipient : recipients) {
                if (!isClientTaskActive())
                    return;
                if (recipient.playerID == playerID) {
                    team = recipient.team;
                    if (includePlayer && recipient.isCurrent())
                        recipient.client.sendTCPMessage(message, queueMessage);
                    break;
                }
            }
            if (team != -1) {
                for (ClientRecipient recipient : recipients) {
                    if (!isClientTaskActive())
                        return;
                    if (recipient.team == team && recipient.playerID != playerID && recipient.isCurrent())
                        recipient.client.sendTCPMessage(message, queueMessage);
                }
            }
        });
    }

    public boolean startGame() {
        if (!areLobbyPlayersReady())
            return false;
        if (getNextGameStartWaitMillis() > 0)
            return false;
        if (!balancedStartReady())
            return false;
        final List<ClientRecipient> recipients = getClientRecipients();
        boolean hasPlayers = false;
        boolean hasLocalPlayer = !mIsDedicated && Globals.getInstance().mPlayerID > 0
                && Globals.isValidPlayerID(Globals.getInstance().mPlayerID);
        boolean hasBoss = hasLocalPlayer
                && Globals.getInstance().mPlayerID == Globals.BOSS_PLAYER_ID;
        int activePlayers = hasLocalPlayer ? 1 : 0;
        for (ClientRecipient recipient : recipients) {
            if (recipient.canStartGame()) {
                if (!recipient.client.clockSynchronized)
                    return false;
                hasPlayers = true;
                activePlayers++;
                if (recipient.playerID == Globals.BOSS_PLAYER_ID)
                    hasBoss = true;
            }
        }
        if (!hasPlayers || Globals.getInstance().mBossMode
                && (!hasBoss || activePlayers < 2))
            return false;
        synchronized (mServerStateLock) {
            if (!keepListening || mDestroyed || mEndingGame || mCancellationThread != null
                    || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                    || SystemClock.elapsedRealtime() < mNextGameStartAllowedAt)
                return false;
            // Repeated clicks and remote requests share the pending start instead
            // of scheduling duplicate sends or resetting a confirmed countdown.
            if (mStartingGame || mStartAnnounced)
                return true;
            return runClientTask(() -> {
                if (!areLobbyPlayersReady())
                    return;
                if (!balancedStartReady())
                    return;
                // Send to clients before confirming the start locally. A queued
                // end takes precedence over a start that has not been delivered.
                Set<ClientData> startPlayers = new HashSet<>();
                for (ClientRecipient recipient : recipients) {
                    if (recipient.canStartGame())
                        startPlayers.add(recipient.client);
                }
                // A join, registration, or replacement may have completed while
                // this start waited for the client lock. Do not start only the
                // old recipients and leave another connected player behind.
                // The host can retry against the new roster; registration stays
                // locked out from this check through delivery of the start.
                for (ClientRecipient recipient : getClientRecipients()) {
                    if (recipient.canStartGame()) {
                        if (!startPlayers.contains(recipient.client)) {
                            Log.d(TAG, "Cancelling queued start after the player roster changed");
                            return;
                        }
                        if (!recipient.client.clockSynchronized)
                            return;
                    }
                }
                // Drop players who disconnected while this start waited for the
                // client lock. Boss scaling must use the roster that will actually
                // receive STARTGAME, not the earlier lobby snapshot.
                Set<ClientData> currentStartPlayers = new HashSet<>();
                for (ClientRecipient recipient : recipients) {
                    if (recipient.canStartGame())
                        currentStartPlayers.add(recipient.client);
                }
                startPlayers.retainAll(currentStartPlayers);
                int finalPlayerCount = startPlayers.size() + (mIsDedicated ? 0 : 1);
                boolean finalRosterHasBoss = !mIsDedicated
                        && Globals.getInstance().mPlayerID == Globals.BOSS_PLAYER_ID;
                for (ClientRecipient recipient : recipients) {
                    if (recipient.canStartGame() && recipient.playerID == Globals.BOSS_PLAYER_ID)
                        finalRosterHasBoss = true;
                }
                if (Globals.getInstance().mBossMode
                        && (!finalRosterHasBoss || finalPlayerCount < 2))
                    return;
                final long startAt;
                final long duration;
                final long roundID;
                final String roundToken;
                final long gpsStartTime;
                final boolean bossMode;
                synchronized (mServerStateLock) {
                    if (!isClientTaskActive() || mEndingGame
                            || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                            || SystemClock.elapsedRealtime() < mNextGameStartAllowedAt)
                        return;
                    // The initial round countdown is fixed and separate from
                    // per-player respawn delays, including Balanced Random.
                    if (Globals.getInstance().mInfectionMode)
                        Globals.getInstance().applyInfectionGameLimits();
                    startAt = SystemClock.elapsedRealtime() + GameStartCountdown.DURATION_MS;
                    duration = (Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_TIME) != 0
                            ? Math.max(0, Math.min(Globals.MAX_GAME_LIMIT, Globals.getInstance().mTimeLimit)) * 60000L : 0;
                    roundID = ++mRoundSequence;
                    roundToken = createRoundToken();
                    mRoundToken = roundToken;
                    mRoundEndDelivered = false;
                    mEndVotes = 0;
                    Globals.getInstance().mEndGameVotes = 0;
                    Globals.getInstance().mEndGameVoteRequested = false;
                    gpsStartTime = Globals.getInstance().mGpsGameTime.utcTimeAtElapsed(startAt,
                            SystemClock.elapsedRealtime());
                    bossMode = Globals.getInstance().mBossMode;
                    if (bossMode) {
                        mBossHunterCount = Math.max(0, finalPlayerCount - 1);
                        Globals.getInstance().mBossHunterCount = mBossHunterCount;
                    }
                }
                // These connections survive ordinary round completion. Their
                // final scores stay readable until this next round commits.
                mDepartedScores.clear();
                if (mClientData != null) for (ClientData client : mClientData.values()) {
                    client.points = client.eliminated = client.shots = client.hits = 0;
                    client.awaitingRespawn = false;
                }
                // Send the final Boss profile immediately before STARTGAME on each
                // player's TCP stream. TCP ordering guarantees that the health update
                // is applied before that phone enters the synchronized countdown.
                String bossSettingsMessage = bossMode
                        ? createPlayerSettingsMessage(SEND_ALL, false) : null;
                if (bossMode && bossSettingsMessage == null)
                    return;
                // Lobby connections retain the old round until statistics are
                // saved. Converted survivors must not start the next round as
                // zombies just because the lobby itself was kept alive.
                Globals.getInstance().resetInfectedPlayers();
                RoundRoster roundRoster = new RoundRoster(roundToken);
                for (ClientRecipient recipient : recipients) {
                    if (recipient.canStartGame()) roundRoster.restore(new RoundRoster.Member(
                            recipient.client.playerIdentity, recipient.playerID,
                            Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA ? 0
                                    : Globals.getInstance().calcNetworkTeam(recipient.playerID), 0));
                }
                if (!mIsDedicated) roundRoster.restore(new RoundRoster.Member(LiveJoin.identity(this),
                        Globals.getInstance().mPlayerID,
                        Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA ? 0
                                : Globals.getInstance().calcNetworkTeam(Globals.getInstance().mPlayerID), 0));
                if (Globals.getInstance().mInfectionMode && roundRoster.seat(1) != null)
                    roundRoster.seat(1).infected = true;
                Globals.getInstance().installRoundRoster(roundRoster);
                synchronized (mServerStateLock) {
                    initializeRoundAnalyticsLocked(roundToken, true);
                    for (ClientRecipient recipient : recipients)
                        if (recipient.canStartGame()) analyticsLocked(recipient.client);
                    if (!mIsDedicated) localAnalyticsLocked();
                }
                JSONObject startInfo = createStartInfo(roundID, startAt, duration, roundToken, gpsStartTime);
                try { startInfo.put(LiveJoin.ROSTER, roundRoster.encode()); }
                catch (JSONException e) { return; }
                String message = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + startInfo;
                Globals.getInstance().mLobbyPlayers = java.util.Collections.unmodifiableMap(
                        getLobbyPlayersSnapshot());
                Globals.getInstance().removeBenchedPlayersFromGameRoster();
                StartDelivery delivery = new StartDelivery(roundID, roundToken, startAt, duration);
                synchronized (mServerStateLock) { mPendingStartDelivery = delivery; }
                try {
                    for (ClientRecipient recipient : recipients) {
                        synchronized (mServerStateLock) {
                            if (!isClientTaskActive() || mEndingGame
                                    || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                                    || SystemClock.elapsedRealtime() < mNextGameStartAllowedAt)
                                return;
                        }
                        if (recipient.canStartGame()) {
                            if (bossSettingsMessage != null
                                    && !recipient.client.sendTCPMessage(bossSettingsMessage))
                                continue;
                            delivery.expect();
                            recipient.client.sendStartMessage(message, delivery);
                        } else if (recipient.isConnectedPlayer() && recipient.client.lobbyBenched) {
                            recipient.client.sendTCPMessage(TCPMESSAGE_PREFIX + TCPPREFIX_JSON
                                    + "{\"" + JSON_LOBBY_WAIT + "\":true}");
                        }
                    }
                } finally {
                    delivery.finishEnqueue();
                }
            }, RoundTask.START);
        }
    }

    /** START is confirmed by a real flush, while a slow peer cannot delay a healthy one. */
    private final class StartDelivery {
        final long roundID, startAt, duration;
        final String token;
        int pending = 1;
        boolean enqueued, flushed, confirmed;
        final Map<Integer, List<ClientRecipient>> deferredGameInfo = new HashMap<>();

        StartDelivery(long roundID, String token, long startAt, long duration) {
            this.roundID = roundID;this.token = token;this.startAt = startAt;this.duration = duration;
        }

        void expect() { synchronized (mServerStateLock) { pending++; } }
        void finishEnqueue() {
            synchronized (mServerStateLock) { enqueued = true; }
            complete(false);
        }
        void complete(boolean success) {
            Map<Integer, List<ClientRecipient>> deferred = null;
            synchronized (mServerStateLock) {
                flushed |= success;
                pending--;
                if (mPendingStartDelivery != this) return;
                if (enqueued && flushed && !confirmed && keepListening && !mDestroyed
                        && mCancellationThread == null && !mEndingGame
                        && roundID == mRoundSequence && token.equals(mRoundToken)
                        && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                        && SystemClock.elapsedRealtime() >= mNextGameStartAllowedAt) {
                    confirmed = true;
                    mScheduledStart = startAt;
                    mScheduledDuration = duration;
                    mRoundCooldownRecorded = false;
                    mStartAnnounced = true;
                    cancelBalancedCheckInTimeoutLocked();
                    sendBroadcast(getScheduledGameStart());
                    if (!deferredGameInfo.isEmpty()) {
                        deferred = new HashMap<>(deferredGameInfo);
                        deferredGameInfo.clear();
                    }
                }
                if (pending == 0) {
                    mPendingStartDelivery = null;
                    mStartingGame = false;
                }
            }
            if (deferred != null) publishDeferredStartInfo(this, deferred);
        }
    }

    private boolean isAnnouncedStartLocked(StartDelivery delivery) {
        return keepListening && !mDestroyed && !mEndingGame && mCancellationThread == null
                && mStartAnnounced && delivery.roundID == mRoundSequence
                && delivery.token.equals(mRoundToken);
    }

    private void publishDeferredStartInfo(StartDelivery delivery,
                                          Map<Integer, List<ClientRecipient>> deferred) {
        Runnable publish = new Runnable() {
            @Override public void run() {
                synchronized (mServerStateLock) {
                    if (!isAnnouncedStartLocked(delivery)) return;
                    if (!runClientTask(() -> {
                        synchronized (mServerStateLock) {
                            if (!isAnnouncedStartLocked(delivery)) return;
                        }
                        for (Map.Entry<Integer, List<ClientRecipient>> request : deferred.entrySet()) {
                            if (!isClientTaskActive()) return;
                            sendGameInfo(request.getKey(), request.getValue());
                        }
                    })) {
                        // One round-owned job retries without growing its bounded
                        // request map while ordinary sender slots are full.
                        mShutdownHandler.postDelayed(this, CLOCK_ROSTER_UPDATE_DELAY_MS);
                    }
                }
            }
        };
        publish.run();
    }

    public long getNextGameStartWaitMillis() {
        synchronized (mServerStateLock) {
            return Math.max(0, mNextGameStartAllowedAt - SystemClock.elapsedRealtime());
        }
    }

    public boolean arePlayerClocksSynchronized() {
        for (ClientRecipient recipient : getClientRecipients()) {
            if (recipient.canStartGame() && !recipient.client.clockSynchronized)
                return false;
        }
        return true;
    }

    public Map<Byte, Boolean> getLobbyReadySnapshot() {
        Map<Byte, Boolean> ready = new HashMap<>();
        for (ClientRecipient recipient : getClientRecipients()) {
            if (recipient.canStartGame())
                ready.put(recipient.playerID, recipient.client.lobbyReady);
        }
        if (!mIsDedicated && Globals.getInstance().mPlayerID > 0)
            ready.put(Globals.getInstance().mPlayerID, Globals.getInstance().mLocalLobbyReady);
        return ready;
    }

    public boolean areLobbyPlayersReady() {
        for (LobbyPlayer player : getLobbyPlayersSnapshot().values())
            if (!player.benched && !player.gunReady) return false;
        return true;
    }

    public Map<Byte, LobbyPlayer> getLobbyPlayersSnapshot() {
        Map<Byte, LobbyPlayer> players = new HashMap<>();
        for (ClientRecipient recipient : getClientRecipients()) {
            if (recipient.playerID <= 0 || !Globals.isValidPlayerID(recipient.playerID)) continue;
            ClientData client = recipient.client;
            players.put(recipient.playerID, new LobbyPlayer(recipient.playerID,
                    Globals.getInstance().getPlayerName(recipient.playerID),
                    recipient.isConnectedPlayer(), client.lobbyReady,
                    client.clockSynchronized, client.lobbyBenched, false));
        }
        Globals globals = Globals.getInstance();
        if (!mIsDedicated && globals.mPlayerID > 0)
            players.put(globals.mPlayerID, new LobbyPlayer(globals.mPlayerID, globals.mPlayerName,
                    true, globals.mLocalLobbyReady, true, false, true));
        return players;
    }

    /** Only the host UI can change participation, before a start is committed. */
    public boolean setLobbyPlayerBenched(byte playerID, boolean benched) {
        return runClientTask(() -> {
            synchronized (mServerStateLock) {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                        || mStartingGame || mStartAnnounced) return;
                for (ClientRecipient recipient : getClientRecipients()) {
                    if (recipient.playerID != playerID || !recipient.isConnectedPlayer()) continue;
                    recipient.client.lobbyBenched = benched;
                    updateRetainedBalancedLobby(getClientRecipients());
                    break;
                }
            }
            sendGameInfo(SEND_ALL, getClientRecipients());
            sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
            if (Globals.getInstance().mBalancedRandom)
                sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
        });
    }

    private boolean balancedStartReady() {
        Globals globals = Globals.getInstance();
        return !globals.mBalancedRandom || (!globals.mBalancedTeams.isEmpty()
                && (!globals.mBalancedRequireQr || globals.mBalancedCheckedIn.containsAll(
                globals.mBalancedTeams.keySet()) || hasBalancedCheckInTimedOut()));
    }

    public boolean hasBalancedCheckInTimedOut() {
        long deadline = mBalancedCheckInDeadline;
        return deadline > 0 && SystemClock.elapsedRealtime() >= deadline;
    }

    private void armBalancedCheckInTimeout() {
        synchronized (mServerStateLock) {
            if (!isBalancedLobbyEditableLocked() || !Globals.getInstance().mBalancedGamePrepared)
                return;
            cancelBalancedCheckInTimeoutLocked();
            mBalancedCheckInDeadline = SystemClock.elapsedRealtime()
                    + BALANCED_QR_CHECK_IN_TIMEOUT_MS;
            mBalancedCheckInTimeout = new Runnable() {
                @Override public void run() {
                    synchronized (mServerStateLock) {
                        if (mBalancedCheckInTimeout != this)
                            return;
                        long remaining = mBalancedCheckInDeadline - SystemClock.elapsedRealtime();
                        if (remaining > 0) {
                            mShutdownHandler.postDelayed(this, remaining);
                            return;
                        }
                        if (!keepListening || mDestroyed || mEndingGame || mStartAnnounced
                                || !Globals.getInstance().mBalancedRandom
                                || !Globals.getInstance().mBalancedGamePrepared
                                || Globals.getInstance().mBalancedTeams.isEmpty()) {
                            cancelBalancedCheckInTimeoutLocked();
                            return;
                        }
                    }
                    startGame();
                    // A full sender queue or transient clock/link failure must
                    // not turn the timeout into another indefinite QR wait.
                    synchronized (mServerStateLock) {
                        if (mBalancedCheckInTimeout == this && !mStartAnnounced)
                            mShutdownHandler.postDelayed(this, 1_000L);
                    }
                }
            };
            mShutdownHandler.postDelayed(mBalancedCheckInTimeout,
                    BALANCED_QR_CHECK_IN_TIMEOUT_MS);
        }
    }

    private void cancelBalancedCheckInTimeout() {
        synchronized (mServerStateLock) {
            cancelBalancedCheckInTimeoutLocked();
        }
    }

    private void cancelBalancedCheckInTimeoutLocked() {
        if (mBalancedCheckInTimeout != null)
            mShutdownHandler.removeCallbacks(mBalancedCheckInTimeout);
        mBalancedCheckInTimeout = null;
        mBalancedCheckInDeadline = -1;
    }

    public boolean isBalancedGamePrepared() {
        synchronized (mServerStateLock) {
            return Globals.getInstance().mBalancedGamePrepared;
        }
    }

    private boolean isBalancedLobbyEditableLocked() {
        Globals globals = Globals.getInstance();
        return keepListening && !mDestroyed && !mEndingGame && mCancellationThread == null
                && !mStartAnnounced && !mStartingGame
                && globals.mGameState == Globals.GAME_STATE_NONE
                && globals.mBalancedRandom && globals.mGameMode == Globals.GAME_MODE_2TEAMS;
    }

    /** Explicit host action. Accepted work publishes new teams but does not start a round. */
    public boolean rebalanceTeams() {
        synchronized (mServerStateLock) {
            if (!isBalancedLobbyEditableLocked()) return false;
            Globals globals = Globals.getInstance();
            int players = !mIsDedicated && globals.mPlayerID > 0
                    && Globals.isValidPlayerID(globals.mPlayerID) ? 1 : 0;
            for (ClientRecipient recipient : getClientRecipients())
                if (recipient.canStartGame()) players++;
            if (players < 2) return false;
        }
        return runClientTask(() -> {
            List<ClientRecipient> recipients = getClientRecipients();
            synchronized (mServerStateLock) {
                if (!isBalancedLobbyEditableLocked()) return;
                List<BalancedTeams.Player> players = balancedPlayers(recipients, false);
                if (players == null || players.size() < 2) return;
                Globals globals = Globals.getInstance();
                globals.setBalancedAssignments(BalancedTeams.assign(players, mBalanceRandom),
                        new HashSet<>());
                rememberBalancedTeams(recipients, true);
                globals.mBalancedGamePrepared = false;
                mBalancedPreparationGeneration++;
                cancelBalancedCheckInTimeoutLocked();
            }
            sendGameInfo(SEND_ALL, recipients);
            sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
        });
    }

    private List<BalancedTeams.Player> balancedPlayers(List<ClientRecipient> recipients,
                                                       boolean requireClocks) {
        Globals globals = Globals.getInstance();
        List<BalancedTeams.Player> players = new ArrayList<>();
        if (!mIsDedicated && globals.mPlayerID > 0 && Globals.isValidPlayerID(globals.mPlayerID))
            players.add(new BalancedTeams.Player(globals.mPlayerID,
                    PlayerHistory.kills(this), PlayerHistory.deaths(this)));
        for (ClientRecipient recipient : recipients) {
            if (!recipient.canStartGame()) continue;
            if (requireClocks && !recipient.client.clockSynchronized) return null;
            players.add(new BalancedTeams.Player(recipient.playerID,
                    recipient.client.priorKills, recipient.client.priorDeaths));
        }
        return players;
    }

    private Map<Byte, Integer> retainedBalancedSeats(List<ClientRecipient> recipients) {
        Globals globals = Globals.getInstance();
        Map<Byte, Integer> previous = new HashMap<>();
        // Older in-memory snapshots have no UUID cache yet. Keep their seat assignments
        // until this host first records the identities alongside the current roster.
        if (globals.mRetainedBalancedTeams.isEmpty())
            previous.putAll(globals.mBalancedTeams);
        if (!mIsDedicated && globals.mPlayerID > 0) {
            Integer team = globals.mRetainedBalancedTeams.get(LiveJoin.identity(this));
            if (team != null) previous.put(globals.mPlayerID, team);
        }
        for (ClientRecipient recipient : recipients) {
            if (!recipient.canStartGame()) continue;
            Integer team = globals.mRetainedBalancedTeams.get(recipient.client.playerIdentity);
            if (team != null) previous.put(recipient.playerID, team);
        }
        return previous;
    }

    private void rememberBalancedTeams(List<ClientRecipient> recipients, boolean replace) {
        Globals globals = Globals.getInstance();
        Map<String, Integer> retained = replace ? new HashMap<>()
                : new HashMap<>(globals.mRetainedBalancedTeams);
        if (!mIsDedicated && globals.mPlayerID > 0) {
            Integer team = globals.mBalancedTeams.get(globals.mPlayerID);
            if (team != null) retained.put(LiveJoin.identity(this), team);
        }
        for (ClientRecipient recipient : recipients) {
            if (!recipient.canStartGame()) continue;
            Integer team = globals.mBalancedTeams.get(recipient.playerID);
            if (team != null) retained.put(recipient.client.playerIdentity, team);
        }
        globals.setRetainedBalancedTeams(retained);
    }

    /** Reconcile an idle roster without moving any established player to another team. */
    private void updateRetainedBalancedLobby(List<ClientRecipient> recipients) {
        synchronized (mServerStateLock) {
            Globals globals = Globals.getInstance();
            if (!isBalancedLobbyEditableLocked()
                    || globals.mBalancedTeams.isEmpty() && globals.mRetainedBalancedTeams.isEmpty())
                return;
            List<BalancedTeams.Player> players = balancedPlayers(recipients, false);
            if (players == null || players.isEmpty()) {
                globals.clearBalancedRoundState();
                cancelBalancedCheckInTimeoutLocked();
                mBalancedPreparationGeneration++;
                return;
            }
            Map<Byte, Integer> teams = BalancedTeams.retain(players, retainedBalancedSeats(recipients),
                    mBalanceRandom);
            Set<Byte> checkedIn = new HashSet<>(globals.mBalancedCheckedIn);
            checkedIn.retainAll(teams.keySet());
            globals.setBalancedAssignments(teams, checkedIn);
            rememberBalancedTeams(recipients, false);
        }
    }

    /** Start preparation retains teams and opens a fresh, per-round QR check-in window. */
    public boolean prepareBalancedGame() {
        Globals globals = Globals.getInstance();
        synchronized (mServerStateLock) {
            if (!isBalancedLobbyEditableLocked()) return false;
        }
        return runClientTask(() -> {
            List<ClientRecipient> recipients = getClientRecipients();
            final long preparationGeneration;
            synchronized (mServerStateLock) {
                if (!isBalancedLobbyEditableLocked()) return;
                if (globals.mBalancedGamePrepared) {
                    // A repeated Start must not erase scans or extend the timeout.
                    startGame();
                    return;
                }
                List<BalancedTeams.Player> players = balancedPlayers(recipients, true);
                if (players == null || players.size() < 2) return;
                globals.setBalancedAssignments(BalancedTeams.retain(players,
                        retainedBalancedSeats(recipients), mBalanceRandom), new HashSet<>());
                rememberBalancedTeams(recipients, false);
                globals.mBalancedGamePrepared = true;
                preparationGeneration = ++mBalancedPreparationGeneration;
            }
            sendGameInfo(SEND_ALL, recipients);
            sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
            if (globals.mBalancedRequireQr)
                armBalancedCheckInTimeout();
            else {
                cancelBalancedCheckInTimeout();
                if (!startGame()) {
                    long wait = getNextGameStartWaitMillis();
                    if (wait > 0)
                        mShutdownHandler.postDelayed(() -> {
                            synchronized (mServerStateLock) {
                                if (globals.mBalancedGamePrepared
                                        && mBalancedPreparationGeneration == preparationGeneration
                                        && globals.mBalancedRandom
                                        && globals.mGameState == Globals.GAME_STATE_NONE)
                                    startGame();
                            }
                        }, wait);
                }
            }
        });
    }

    public boolean checkInBalancedHost() {
        Globals globals = Globals.getInstance();
        if (mIsDedicated || !globals.mBalancedRandom || !globals.mBalancedRequireQr)
            return false;
        return confirmBalancedCheckIn(globals.mPlayerID);
    }

    private boolean confirmBalancedCheckIn(byte playerID) {
        Globals globals = Globals.getInstance();
        boolean everyoneCheckedIn;
        synchronized (mServerStateLock) {
            if (!globals.mBalancedRandom || !globals.mBalancedRequireQr
                    || !globals.mBalancedGamePrepared
                    || globals.mGameState != Globals.GAME_STATE_NONE || mStartAnnounced
                    || !globals.mBalancedTeams.containsKey(playerID))
                return false;
            Set<Byte> checkedIn = new HashSet<>(globals.mBalancedCheckedIn);
            checkedIn.add(playerID);
            globals.setBalancedAssignments(globals.mBalancedTeams, checkedIn);
            everyoneCheckedIn = checkedIn.containsAll(globals.mBalancedTeams.keySet());
        }
        sendAllGameInfo(SEND_ALL);
        sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
        if (everyoneCheckedIn)
            startGame();
        return true;
    }

    private boolean isDedicatedRespawnRoundRunning() {
        synchronized (mServerStateLock) {
            return mIsDedicated && keepListening && !mDestroyed && !mEndingGame
                    && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                    && (mScheduledStart < 0 || SystemClock.elapsedRealtime() >= mScheduledStart);
        }
    }

    private boolean clearAwaitingRespawn(ClientData client) {
        synchronized (client) {
            if (!client.awaitingRespawn)
                return false;
            client.awaitingRespawn = false;
            return true;
        }
    }

    /**
     * Returns the current, connected players whose valid elimination has not
     * yet been resolved. The host UI receives a snapshot so it never holds a
     * socket or roster lock while displaying its dialog.
     */
    public List<RespawnCandidate> getGameMasterRespawnCandidates() {
        List<RespawnCandidate> candidates = new ArrayList<>();
        if (!isDedicatedRespawnRoundRunning())
            return candidates;
        Globals globals = Globals.getInstance();
        for (ClientRecipient recipient : getClientRecipients()) {
            if (!recipient.canStartGame())
                continue;
            boolean awaiting;
            synchronized (recipient.client) {
                awaiting = recipient.client.awaitingRespawn;
            }
            if (awaiting) {
                int team = globals.mGameMode == Globals.GAME_MODE_FFA ? 0
                        : globals.calcNetworkTeam(recipient.playerID);
                candidates.add(new RespawnCandidate(recipient.playerID, team));
            }
        }
        return candidates;
    }

    /**
     * Grants one selected player a respawn. The boolean result lets the host
     * UI handle a player who revived or disconnected while its dialog was open.
     */
    public boolean grantGameMasterRespawn(byte playerID) {
        if (!Globals.isValidPlayerID(playerID) || playerID <= 0 || !isDedicatedRespawnRoundRunning())
            return false;
        for (ClientRecipient recipient : getClientRecipients()) {
            if (recipient.playerID != playerID || !recipient.canStartGame())
                continue;
            if (!clearAwaitingRespawn(recipient.client))
                return false;
            if (!sendTCPMessageID(TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_RESPAWNGRANTED,
                    playerID, true)) {
                // Do not mark a player alive if the bounded sender could not
                // accept their grant. They remain available to try again.
                synchronized (recipient.client) {
                    if (recipient.isCurrent())
                        recipient.client.awaitingRespawn = true;
                }
                return false;
            }
            sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
            return true;
        }
        return false;
    }

    boolean hasPendingOrAnnouncedStart() {
        synchronized (mServerStateLock) {
            return !mDestroyed && (mStartingGame || mStartAnnounced);
        }
    }

    /** Atomically retire an idle lobby without racing a concurrent start request. */
    boolean stopIdleLobbyForHandoff() {
        synchronized (mServerStateLock) {
            if (hasPendingOrAnnouncedStart() || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                return false;
            keepListening = false;
        }
        stopTcpServer();
        return true;
    }

    /** Notify lobby players when the phone opts out of hosting before a round. */
    boolean cancelIdleLobby() {
        synchronized (mServerStateLock) {
            if (hasPendingOrAnnouncedStart() || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                return false;
            cancelServer();
            return true;
        }
    }

    Intent getScheduledGameStart() {
        synchronized (mServerStateLock) {
            if (mDestroyed || !mStartAnnounced || mScheduledStart < 0)
                return null;
            String roundToken = getRoundTokenLocked();
            return new Intent(NetMsg.NETMSG_STARTGAME)
                    .putExtra(NetMsg.INTENT_START_AT, mScheduledStart)
                    .putExtra(NetMsg.INTENT_END_AT, mScheduledDuration == 0 ? 0 : mScheduledStart + mScheduledDuration)
                    .putExtra(NetMsg.INTENT_ROUND_ID, mRoundSequence)
                    .putExtra(NetMsg.INTENT_ROUND_TOKEN, roundToken)
                    .putExtra(NetMsg.INTENT_PEER_GAME, !mIsDedicated);
        }
    }

    void clearScheduledStart() {
        synchronized (mServerStateLock) {
            if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) {
                recordRoundCooldownLocked();
                mStartAnnounced = false;
                mScheduledStart = -1;
                mScheduledDuration = 0;
                mRoundToken = null;
                mBossHunterCount = -1;
                Globals.getInstance().mBossHunterCount = -1;
            }
        }
    }

    private boolean hasRoundStarted() {
        synchronized (mServerStateLock) {
            return !mRoundEndDelivered
                    && (mScheduledStart < 0 || SystemClock.elapsedRealtime() >= mScheduledStart);
        }
    }

    static JSONObject powerupGrantJson(Powerups.Grant grant) throws JSONException {
        String recipients;
        try { recipients = Powerups.encodeRecipients(grant); }
        catch (IllegalArgumentException invalid) { throw new JSONException("Invalid power-up recipients"); }
        return new JSONObject().put("id", grant.id).put("source", grant.source)
                .put("sourcelife", grant.sourceLife).put("kind", grant.kind)
                .put("recipients", recipients).put("expires", grant.expiresAt).put("cost", grant.scanCost);
    }

    static Powerups.Grant readPowerupGrant(JSONObject object, long clock) throws JSONException {
        long id = TcpJson.getLong(object, "id"), expiry = TcpJson.getLong(object, "expires");
        int source = TcpJson.getInt(object, "source"), life = TcpJson.getInt(object, "sourcelife");
        int kind = TcpJson.getInt(object, "kind");
        int cost = TcpJson.getInt(object, "cost");
        int[] targets, lives;
        if (object.has("recipients")) {
            Object encoded = object.get("recipients");
            if (!(encoded instanceof String) || object.has("targets") || object.has("lives"))
                throw new JSONException("Invalid compact power-up recipients");
            try {
                Powerups.Recipients recipients = Powerups.decodeRecipients((String) encoded);
                targets = recipients.targets;
                lives = recipients.targetLives;
            } catch (IllegalArgumentException invalid) {
                throw new JSONException("Invalid compact power-up recipients");
            }
        } else {
            JSONArray targetArray = object.getJSONArray("targets"), lifeArray = object.getJSONArray("lives");
            if (targetArray.length() < 1 || targetArray.length() > Globals.MAX_PLAYER_ID
                    || targetArray.length() != lifeArray.length())
                throw new JSONException("Invalid power-up recipient arrays");
            targets = new int[targetArray.length()];
            lives = new int[targets.length];
            for (int n = 0; n < targets.length; n++) {
                JSONObject row = new JSONObject().put("id", targetArray.get(n)).put("life", lifeArray.get(n));
                targets[n] = TcpJson.getInt(row, "id");
                lives[n] = TcpJson.getInt(row, "life");
            }
        }
        if (id <= 0 || id > GameClock.MAX_TIMESTAMP || source < 1 || source > Globals.MAX_PLAYER_ID
                || life < 0 || life > Globals.MAX_SCOREBOARD_VALUE || !Powerups.isValidKind(kind)
                || !Powerups.isValidRequiredCount(cost)
                || !GameClock.validTimestamp(expiry) || expiry - clock > Powerups.durationMillis(kind))
            throw new JSONException("Invalid power-up grant");
        Set<Integer> unique = new HashSet<>();
        for (int n = 0; n < targets.length; n++) {
            if (targets[n] < 1 || targets[n] > Globals.MAX_PLAYER_ID || !unique.add(targets[n])
                    || lives[n] < 0 || lives[n] > Globals.MAX_SCOREBOARD_VALUE)
                throw new JSONException("Invalid power-up target");
        }
        return new Powerups.Grant(id, source, life, kind, targets, lives, expiry, cost);
    }

    static JSONObject powerupSnapshotJson(String token, Powerups.Snapshot snapshot) throws JSONException {
        JSONArray grants = new JSONArray(), players = new JSONArray();
        for (Powerups.Grant grant : snapshot.grants) grants.put(powerupGrantJson(grant));
        for (Powerups.ScanState player : snapshot.players)
            players.put(new JSONObject().put("id", player.player).put("life", player.life)
                    .put("mask", player.mask).put("earned", player.earned).put("required", player.required)
                    .put("spent", player.spent));
        return new JSONObject().put(JSON_ROUND_TOKEN, token).put(JSON_POWERUP_CLOCK, snapshot.capturedAt)
                .put(JSON_POWERUP_GRANTS, grants).put(JSON_POWERUP_STATE,
                        new JSONObject().put("nextid", snapshot.nextId).put("players", players));
    }

    static Powerups.Snapshot readPowerupSnapshot(JSONObject frame) throws JSONException {
        long clock = TcpJson.getLong(frame, JSON_POWERUP_CLOCK);
        if (!GameClock.validTimestamp(clock)) throw new JSONException("Invalid power-up clock");
        JSONObject state = frame.getJSONObject(JSON_POWERUP_STATE);
        long nextId = TcpJson.getLong(state, "nextid");
        JSONArray grantArray = frame.getJSONArray(JSON_POWERUP_GRANTS), playerArray = state.getJSONArray("players");
        if (nextId < 1 || nextId > GameClock.MAX_TIMESTAMP || grantArray.length() > Powerups.MAX_ACTIVE_GRANTS
                || playerArray.length() > Globals.MAX_PLAYER_ID) throw new JSONException("Invalid power-up snapshot size");
        List<Powerups.Grant> grants = new ArrayList<>();
        List<Powerups.ScanState> players = new ArrayList<>();
        Set<Integer> playerIDs = new HashSet<>();
        Set<Long> grantIDs = new HashSet<>();
        for (int n = 0; n < grantArray.length(); n++) {
            Powerups.Grant grant = readPowerupGrant(grantArray.getJSONObject(n), clock);
            if (!grantIDs.add(grant.id) || grant.id >= nextId) throw new JSONException("Invalid grant sequence");
            grants.add(grant);
        }
        for (int n = 0; n < playerArray.length(); n++) {
            JSONObject row = playerArray.getJSONObject(n);
            int id = TcpJson.getInt(row, "id"), life = TcpJson.getInt(row, "life");
            int mask = TcpJson.getInt(row, "mask"), earned = TcpJson.getInt(row, "earned");
            int required = TcpJson.getInt(row, "required");
            int spent = TcpJson.getInt(row, "spent");
            if (id < 1 || id > Globals.MAX_PLAYER_ID || !playerIDs.add(id) || life < 0
                    || life > Globals.MAX_SCOREBOARD_VALUE || mask < 0 || mask > 255 || earned < 0
                    || earned > 4 || required != 0 && (required < Powerups.MIN_REQUIRED || required > Powerups.MAX_REQUIRED)
                    || spent < 0 || spent > Integer.bitCount(mask)
                    || required == 0 && (mask != 0 || earned != 0 || spent != 0)
                    || earned > 0 && (spent < earned * Powerups.MIN_REQUIRED || spent > earned * Powerups.MAX_REQUIRED)
                    || earned == 0 && spent != 0)
                throw new JSONException("Invalid power-up scan state");
            players.add(new Powerups.ScanState(id, life, mask, earned, required, spent));
        }
        return new Powerups.Snapshot(nextId, clock, grants, players);
    }

    static Intent powerupIntent(Powerups.Grant grant, String token, boolean snapshot) {
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member source = roster != null && roster.token.equals(token) ? roster.seat(grant.source) : null;
        return new Intent(NetMsg.NETMSG_POWERUP).putExtra(NetMsg.INTENT_ROUND_TOKEN, token)
                .putExtra(NetMsg.INTENT_POWERUP_ID, grant.id).putExtra(NetMsg.INTENT_POWERUP_SOURCE, grant.source)
                .putExtra(NetMsg.INTENT_POWERUP_SOURCE_LIFE, grant.sourceLife)
                // Capture before Android queues the UI delivery. Looking this
                // up in the activity could attach an old grant to a new owner.
                .putExtra(NetMsg.INTENT_POWERUP_SOURCE_IDENTITY, source == null ? null : source.identity)
                .putExtra(NetMsg.INTENT_POWERUP_KIND, grant.kind).putExtra(NetMsg.INTENT_POWERUP_TARGETS, grant.targets)
                .putExtra(NetMsg.INTENT_POWERUP_COST, grant.scanCost)
                .putExtra(NetMsg.INTENT_POWERUP_LIVES, grant.targetLives)
                .putExtra(NetMsg.INTENT_POWERUP_EXPIRES, grant.expiresAt)
                .putExtra(NetMsg.INTENT_POWERUP_SNAPSHOT, snapshot);
    }

    private void syncPowerupPlayersLocked() {
        Globals globals = Globals.getInstance();
        RoundRoster roster = globals.mRoundRoster;
        if (roster == null || !roster.token.equals(mRoundToken)) return;
        if (!roster.token.equals(mPowerupAuthorityToken)) {
            mPowerupAuthority.resetRound();
            mUnacknowledgedLocalPowerups.clear();
            java.util.Arrays.fill(mPowerupIdentities, null);
            mPowerupAuthorityToken = roster.token;
        }
        for (int id = 1; id <= Globals.MAX_PLAYER_ID; id++) {
            RoundRoster.Member member = roster.seat(id);
            String identity = member == null ? null : member.identity;
            if (mPowerupIdentities[id] != null && !mPowerupIdentities[id].equals(identity))
                mPowerupAuthority.resetPlayer(id);
            mPowerupIdentities[id] = identity;
            if (member != null) {
                ClientData client = mClientData == null ? null : mClientData.get(clientIDFromPlayerID((byte) id));
                mPowerupAuthority.setPlayerLife(id, Math.max(globals.powerupPlayerLife(id),
                        client == null ? 0 : client.eliminated));
            }
        }
    }

    /** Same source-bound authorization path as a remote TCP scan request. */
    public boolean requestHostPowerup(int scannedMask, int life) {
        final String token;
        synchronized (mServerStateLock) {
            if (mIsDedicated || !keepListening || mDestroyed || !mStartAnnounced) return false;
            token = mRoundToken;
        }
        return runClientTask(() -> requestPowerupLocked(null, scannedMask, life, token));
    }

    private void requestPowerupLocked(ClientData client, int scannedMask, int life, String token) {
        Globals globals = Globals.getInstance();
        synchronized (mServerStateLock) {
            RoundRoster roster = globals.mRoundRoster;
            int source = client == null ? globals.mPlayerID & 0xff : client.mPlayerID & 0xff;
            if (!keepListening || mDestroyed || mEndingGame || !mStartAnnounced || !hasRoundStarted()
                    || token == null || !token.equals(mRoundToken) || roster == null || !token.equals(roster.token)
                    || globals.mPowerupQrRequired < Powerups.MIN_REQUIRED || globals.mPowerupQrRequired > Powerups.MAX_REQUIRED
                    || scannedMask < 1 || scannedMask > 255 || life < 0 || source < 1 || source > Globals.MAX_PLAYER_ID
                    || !globals.isPowerupPlayerAlive(source) || life != globals.powerupPlayerLife(source)
                    || roster.seat(source) == null
                    || client != null && (client.lobbyBenched || client.clientSocket == null || client.awaitingRespawn
                    || !client.playerIdentity.equals(roster.seat(source).identity)
                    || mClientData == null || mClientData.get(client.clientID) != client
                    || client.eliminated > life)) return;
            syncPowerupPlayersLocked();
            Map<Integer, Integer> teams = new HashMap<>(), scores = new HashMap<>();
            Set<Integer> alive = new HashSet<>();
            if (globals.mGameMode != Globals.GAME_MODE_FFA)
                for (int team = 1; team <= 4; team++) scores.put(team, roster.archivedScore(team, globals.mCaptureTheFlag));
            for (int id = 1; id <= Globals.MAX_PLAYER_ID; id++) {
                RoundRoster.Member member = roster.seat(id);
                if (member == null) continue;
                int team = globals.mGameMode == Globals.GAME_MODE_FFA ? 0 : globals.calcNetworkTeam((byte) id);
                if (member.active) teams.put(id, team);
                int key = team == 0 ? id : team;
                int contribution = globals.mCaptureTheFlag ? member.captures : member.kills;
                scores.put(key, (int) Math.min(Integer.MAX_VALUE,
                        (long) (scores.containsKey(key) ? scores.get(key) : 0) + contribution));
                ClientData target = mClientData.get(clientIDFromPlayerID((byte) id));
                if (member.active && globals.isPowerupPlayerAlive(id) && (target == null
                        || !target.awaitingRespawn && target.eliminated <= globals.powerupPlayerLife(id))) alive.add(id);
            }
            int ownTeam = teams.containsKey(source) ? teams.get(source) : 0;
            int ownKey = ownTeam == 0 ? source : ownTeam;
            int ownScore = scores.containsKey(ownKey) ? scores.get(ownKey) : 0;
            int bestEnemyScore = 0;
            for (Map.Entry<Integer, Integer> score : scores.entrySet())
                if (score.getKey() != ownKey) bestEnemyScore = Math.max(bestEnemyScore, score.getValue());
            int required = Powerups.effectiveRequired(globals.mPowerupQrRequired, ownScore, bestEnemyScore);
            for (int credit = 0; credit < 4; credit++) {
                Powerups.Grant grant = mPowerupAuthority.request(source, life, scannedMask, required,
                        ownTeam, teams, scores, alive,
                        SystemClock.elapsedRealtime(), mPowerupRandom);
                // Publish incomplete progress too, so a peer takeover cannot
                // forget already scanned checkpoints. Bulk catch-up is bounded.
                if (credit == 0 || grant != null) publishPowerupStateLocked(grant);
                if (grant == null) break;
            }
        }
    }

    private String powerupFrameLocked(Powerups.Grant grant) throws JSONException {
        syncPowerupPlayersLocked();
        JSONObject frame = powerupSnapshotJson(mRoundToken, mPowerupAuthority.snapshot(SystemClock.elapsedRealtime()));
        if (grant != null) frame.put(JSON_POWERUP_GRANT, powerupGrantJson(grant));
        return TCPMESSAGE_PREFIX + TCPPREFIX_JSON + frame;
    }

    private void publishPowerupStateLocked(Powerups.Grant grant) {
        try {
            String message = powerupFrameLocked(grant);
            Set<Long> active = new HashSet<>();
            for (Powerups.Grant current : mPowerupAuthority.activeGrants(SystemClock.elapsedRealtime())) active.add(current.id);
            mUnacknowledgedLocalPowerups.retainAll(active);
            for (ClientRecipient recipient : getClientRecipients())
                if (recipient.isCurrent()) recipient.client.sendTCPMessage(message, true);
            if (!mIsDedicated && grant != null) {
                mUnacknowledgedLocalPowerups.add(grant.id);
                sendBroadcast(powerupIntent(grant, mRoundToken, false));
            }
        } catch (JSONException e) { Log.w(TAG, "Unable to publish power-up state", e); }
    }

    /** The snapshot uses this device's monotonic clock; callers must convert remote clocks first. */
    public boolean restorePowerupAuthority(JSONObject frame) {
        if (frame == null) return false;
        try {
            Powerups.Snapshot snapshot = readPowerupSnapshot(frame);
            String token = frame.getString(JSON_ROUND_TOKEN);
            synchronized (mServerStateLock) {
                RoundRoster roster = Globals.getInstance().mRoundRoster;
                if (!token.equals(mRoundToken) || roster == null || !token.equals(roster.token)) return false;
                long now = SystemClock.elapsedRealtime();
                // Absolute local expiries are retained; re-import must never buy extra buff time.
                if (!mPowerupAuthority.restore(new Powerups.Snapshot(snapshot.nextId, now,
                        snapshot.grants, snapshot.players), now)) return false;
                mPowerupAuthorityToken = token;
                for (int id = 1; id <= Globals.MAX_PLAYER_ID; id++) {
                    RoundRoster.Member member = roster.seat(id);
                    mPowerupIdentities[id] = member == null ? null : member.identity;
                }
                return true;
            }
        } catch (JSONException | IllegalArgumentException e) { return false; }
    }

    public void acknowledgePowerup(long id) {
        synchronized (mServerStateLock) { mUnacknowledgedLocalPowerups.remove(id); }
    }

    public JSONObject powerupAuthoritySnapshot() {
        synchronized (mServerStateLock) {
            if (mDestroyed || !keepListening || !mStartAnnounced) return null;
            syncPowerupPlayersLocked();
            try { return powerupSnapshotJson(mRoundToken, mPowerupAuthority.snapshot(SystemClock.elapsedRealtime())); }
            catch (JSONException e) { return null; }
        }
    }

    /** Local playing hosts have no TcpClient receiver to replay missed UI events. */
    public void replayPowerups() {
        synchronized (mServerStateLock) {
            if (mIsDedicated || mDestroyed || !keepListening || !mStartAnnounced) return;
            syncPowerupPlayersLocked();
            Set<Long> active = new HashSet<>();
            for (Powerups.Grant grant : mPowerupAuthority.activeGrants(SystemClock.elapsedRealtime())) {
                active.add(grant.id);
                boolean live = mUnacknowledgedLocalPowerups.contains(grant.id);
                if (live || !Powerups.isInstant(grant.kind)) sendBroadcast(powerupIntent(grant, mRoundToken, !live));
            }
            mUnacknowledgedLocalPowerups.retainAll(active);
        }
    }

    static String createRoundToken() {
        return UUID.randomUUID().toString();
    }

    static boolean isValidRoundToken(String token) {
        if (token == null || token.length() != 36)
            return false;
        for (int index = 0; index < token.length(); index++) {
            if (index == 8 || index == 13 || index == 18 || index == 23) {
                if (token.charAt(index) != '-')
                    return false;
            } else if (Character.digit(token.charAt(index), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    private String getRoundTokenLocked() {
        if (!isValidRoundToken(mRoundToken))
            mRoundToken = createRoundToken();
        return mRoundToken;
    }

    static JSONObject createStartInfo(long roundID, long startAt, long duration) {
        return createStartInfo(roundID, startAt, duration, createRoundToken());
    }

    static JSONObject createStartInfo(long roundID, long startAt, long duration, String roundToken) {
        return createStartInfo(roundID, startAt, duration, roundToken, GpsGameTime.INVALID_TIME);
    }

    static JSONObject createStartInfo(long roundID, long startAt, long duration, String roundToken,
                                      long gpsStartTime) {
        if (!isValidRoundToken(roundToken))
            throw new IllegalArgumentException("Invalid round token");
        try {
            JSONObject start = new JSONObject().put(JSON_ROUND_ID, roundID).put(JSON_ROUND_TOKEN, roundToken)
                    .put(JSON_GAMESTART, startAt).put(JSON_GAMEDURATION, duration);
            if (GpsGameTime.isValidUtcTime(gpsStartTime))
                start.put(JSON_GPS_START_TIME, gpsStartTime);
            return start;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Invalid game start", e);
        }
    }

    /** A non-playing game master requests consent, but does not count as a player. */
    public void requestEndGameVote() {
        runClientTask(() -> updateEndGameVote(null, null, false));
    }

    private void updateEndGameVote(ClientData voter, String token, boolean approve) {
        synchronized (mServerStateLock) {
            if (!mIsDedicated || !mStartAnnounced || mEndingGame || !isValidRoundToken(mRoundToken)) return;
            if (voter != null && !mRoundToken.equals(token)) return;
            long participants = 0;
            boolean validVoter = voter == null;
            for (ClientRecipient recipient : getClientRecipients()) {
                if (!recipient.canStartGame()) continue;
                participants |= EndGameVotes.playerBit(recipient.playerID);
                if (recipient.client == voter) validVoter = true;
            }
            if (!validVoter) return;
            mEndVotes &= participants;
            if (voter != null) {
                long bit = EndGameVotes.playerBit(voter.mPlayerID);
                mEndVotes = approve ? mEndVotes | bit : mEndVotes & ~bit;
            }
            Globals.getInstance().mEndGameVotes = mEndVotes;
            Globals.getInstance().mEndGameVoteRequested = true;
        }
        publishEndGameVotes();
        if (EndGameVotes.hasQuorum(mEndVotes)) endGame();
    }

    private void publishEndGameVotes() {
        final String token;
        final long votes;
        synchronized (mServerStateLock) {
            if (!mStartAnnounced || !isValidRoundToken(mRoundToken)) return;
            token = mRoundToken;
            votes = mEndVotes;
        }
        try {
            String message = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + new JSONObject()
                    .put(JSON_END_VOTES, votes).put(JSON_END_VOTE, true).put(JSON_ROUND_TOKEN, token);
            for (ClientRecipient recipient : getClientRecipients())
                if (recipient.canStartGame()) recipient.client.sendTCPMessage(message);
            sendBroadcast(new Intent(NetMsg.NETMSG_ENDVOTE).putExtra(NetMsg.INTENT_ROUND_TOKEN, token));
        } catch (JSONException e) { Log.w(TAG, "Unable to publish end-game votes", e); }
    }

    public void endGame() {
        requestOrderedRoundEnd();
    }

    /** The local host can abandon this initial countdown without a player vote. */
    public boolean canCancelGameBeforeStart(String roundToken) {
        synchronized (mServerStateLock) {
            return canCancelGameBeforeStartLocked(roundToken);
        }
    }

    private boolean canCancelGameBeforeStartLocked(String roundToken) {
        if (!keepListening || mDestroyed || mEndingGame || mRoundEndDelivered
                || mCancellationThread != null || !isValidRoundToken(roundToken)
                || !roundToken.equals(mRoundToken)) return false;
        long startAt = mStartAnnounced ? mScheduledStart
                : mStartingGame && mPendingStartDelivery != null ? mPendingStartDelivery.startAt : -1;
        return startAt >= 0 && SystemClock.elapsedRealtime() < startAt;
    }

    public boolean cancelGameBeforeStart(String roundToken) {
        synchronized (mServerStateLock) {
            if (!canCancelGameBeforeStartLocked(roundToken)) return false;
            // Reserve END under this same lock. Crossing the deadline while its
            // worker waits for roster access cannot turn an accepted cancel
            // into a running round or allow a late START confirmation.
            return requestOrderedRoundEnd();
        }
    }

    /** Lets a phone host wait for the ordered report/ENDGAME delivery task. */
    public boolean requestOrderedRoundEnd() {
        synchronized (mServerStateLock) {
            if (mRoundEndDelivered && !mStartAnnounced && mScheduledStart < 0)
                return false;
            recordRoundCooldownLocked();
        }
        return runClientTask(() -> {
            // Keep registration excluded until final scores and reports have
            // preceded ENDGAME on every retained lobby connection.
            if (mClientData != null) {
                sendPlayerData(SEND_ALL);
                freezeRoundReports();
                String message = TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_ENDGAME;
                for (Map.Entry<Integer, ClientData> entry : mClientData.entrySet()) {
                    if (!isClientTaskActive())
                        return;
                    RoundReport report;
                    synchronized (mServerStateLock) {
                        report = mCompletedRoundReports.get(entry.getValue().playerIdentity);
                        if (report != null && !report.roundToken.equals(mRoundToken)) report = null;
                    }
                    if (report != null) {
                        try {
                            entry.getValue().sendTCPMessage(TCPMESSAGE_PREFIX + TCPPREFIX_JSON
                                    + new JSONObject().put(RoundReport.KEY, report.toJson()));
                        } catch (JSONException invalid) { Log.w(TAG, "Unable to encode round report", invalid); }
                    }
                    entry.getValue().sendTCPMessage(message);
                    // The phone records the same frozen report in its history.
                    // Keep this connection's next-round skill baseline current
                    // without requiring another registration or clock burst.
                    if (report != null && !report.roundToken.equals(entry.getValue().historyRoundApplied)) {
                        entry.getValue().priorKills = Math.min(PlayerHistory.MAX_TOTAL,
                                entry.getValue().priorKills + report.kills);
                        entry.getValue().priorDeaths = Math.min(PlayerHistory.MAX_TOTAL,
                                entry.getValue().priorDeaths + report.deaths);
                        entry.getValue().historyRoundApplied = report.roundToken;
                    }
                }
                if (!isClientTaskActive())
                    return;
                mDepartedScores.clear();
            }
            if (!isClientTaskActive())
                return;
            restoreConnectedLobbyRoster();
            synchronized (mServerStateLock) {
                // A playing phone still needs its actual assigned round team
                // when consuming the completion broadcast. Its activity clears
                // this state after saving statistics; dedicated hosts have no
                // local player snapshot to preserve.
                if (mIsDedicated) Globals.getInstance().clearBalancedRoundState();
                mBalancedPreparationGeneration++;
                cancelBalancedCheckInTimeoutLocked();
                if (isClientTaskActive()) {
                    mRoundEndDelivered = true;
                    mPendingStartDelivery = null;
                    mStartingGame = false;
                    mStartingGameTask = null;
                    mStartAnnounced = false;
                    mScheduledStart = -1;
                    mScheduledDuration = 0;
                    mRoundToken = null;
                    mBossHunterCount = -1;
                    Globals.getInstance().mBossHunterCount = -1;
                    mEndVotes = 0;
                    Globals.getInstance().mEndGameVotes = 0;
                    Globals.getInstance().mEndGameVoteRequested = false;
                    mEnemyGPSRevealUntil.clear();
                    mGPSVisibilityRefreshPlayers.clear();
                    mPowerupAuthority.resetRound();
                    mPowerupAuthorityToken = null;
                    mUnacknowledgedLocalPowerups.clear();
                    java.util.Arrays.fill(mPowerupIdentities, null);
                    mRoundAnalytics.clear();
                    mAnalyticsToken = null;
                    mAnalyticsComplete = false;
                    mAnalyticsEndAt = -1;
                    sendBroadcast(new Intent(NetMsg.NETMSG_ENDGAME)
                            .putExtra(EXTRA_ROUND_REPORTS_DELIVERED, true));
                }
            }
        }, RoundTask.END);
    }

    /** Round participation ends; live lobby sockets and their clocks do not. */
    private void restoreConnectedLobbyRoster() {
        Map<Byte, InetAddress> connected = new HashMap<>();
        Map<Byte, InetAddress> previousAddresses = getTeamIPMapSnapshot();
        Set<Byte> disconnected = new HashSet<>();
        for (ClientRecipient recipient : getClientRecipients()) {
            if (recipient.playerID <= 0 || !Globals.isValidPlayerID(recipient.playerID))
                continue;
            if (recipient.isConnectedPlayer() && !recipient.client.connectionFailed) {
                InetAddress address = recipient.client.lobbyAddress;
                if (address == null) address = recipient.client.clientSocket.getInetAddress();
                if (address == null) address = previousAddresses.get(recipient.playerID);
                connected.put(recipient.playerID, address);
            } else {
                disconnected.add(recipient.playerID);
                recipient.client.close();
                mClientData.remove(recipient.connectionID, recipient.client);
            }
        }
        disconnected.removeAll(connected.keySet());
        Globals globals = Globals.getInstance();
        if (!isClientTaskActive()) return;
        Globals.getmGPSDataSemaphore();
        try {
            if (!keepListening || Thread.currentThread().isInterrupted()) return;
            for (byte id : disconnected) globals.mGPSData.remove(id);
        } finally { globals.mGPSDataSemaphore.release(); }
        if (!isClientTaskActive()) return;
        Globals.getmTeamPlayerNameSemaphore();
        try {
            if (!keepListening || Thread.currentThread().isInterrupted()) return;
            for (byte id : disconnected) globals.mTeamPlayerNameMap.remove(id);
        } finally { globals.mTeamPlayerNameSemaphore.release(); }
        if (!isClientTaskActive()) return;
        Globals.getmTeamIPMapSemaphore();
        try {
            if (!keepListening || Thread.currentThread().isInterrupted()) return;
            for (byte id : disconnected) globals.mTeamIPMap.remove(id);
            globals.mTeamIPMap.putAll(connected);
        } finally { globals.mTeamIPMapSemaphore.release(); }
        if (!isClientTaskActive()) return;
        Globals.getmIPTeamMapSemaphore();
        try {
            if (!keepListening || Thread.currentThread().isInterrupted()) return;
            Iterator<Map.Entry<InetAddress, Byte>> endpoints = globals.mIPTeamMap.entrySet().iterator();
            while (endpoints.hasNext()) {
                Map.Entry<InetAddress, Byte> endpoint = endpoints.next();
                if (disconnected.contains(endpoint.getValue())
                        || connected.containsKey(endpoint.getValue())) endpoints.remove();
            }
            for (Map.Entry<Byte, InetAddress> endpoint : connected.entrySet())
                globals.mIPTeamMap.put(endpoint.getValue(), endpoint.getKey());
        } finally { globals.mIPTeamMapSemaphore.release(); }
        requestFullGPSUpdate();
    }

    private void recordRoundCooldownLocked() {
        if (!mRoundCooldownRecorded && (mStartAnnounced || mScheduledStart >= 0
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)) {
            mNextGameStartAllowedAt = Math.max(mNextGameStartAllowedAt,
                    com.simplecoil.protocol.RoundRestart.allowedAt(SystemClock.elapsedRealtime(), mScheduledStart));
            mRoundCooldownRecorded = true;
        }
    }

    private void clearCancelledSessionState() {
        if (mClientData != null) {
            for (ClientData client : mClientData.values())
                client.close();
            mClientData.clear();
        }
        mDepartedScores.clear();
        synchronized (mServerStateLock) {
            if (mPreserveBalancedTeamsOnCancellation)
                Globals.getInstance().clearBalancedRoundState();
            else
                Globals.getInstance().clearBalancedAssignments();
            mBalancedPreparationGeneration++;
            cancelBalancedCheckInTimeoutLocked();
        }
        clearSharedRosterState();
    }

    private void clearSharedRosterState() {
        synchronized (mServerStateLock) {
            mEnemyGPSRevealUntil.clear();
            mGPSVisibilityRefreshPlayers.clear();
        }
        Globals globals = Globals.getInstance();
        Globals.getmGPSDataSemaphore();
        try {
            if (globals.mGPSData == null)
                globals.mGPSData = new HashMap<>();
            else
                globals.mGPSData.clear();
        } finally {
            globals.mGPSDataSemaphore.release();
        }
        Globals.getmTeamPlayerNameSemaphore();
        try {
            globals.mTeamPlayerNameMap.clear();
        } finally {
            globals.mTeamPlayerNameSemaphore.release();
        }
        Globals.getmTeamIPMapSemaphore();
        try {
            globals.mTeamIPMap.clear();
        } finally {
            globals.mTeamIPMapSemaphore.release();
        }
        Globals.getmIPTeamMapSemaphore();
        try {
            globals.mIPTeamMap.clear();
        } finally {
            globals.mIPTeamMapSemaphore.release();
        }
        // A player's physical grenade pairing remains valid across rounds, but the
        // server's ownership table must not leak into the next round.
        Globals.getmGrenadePairingsSemaphore();
        try {
            Globals.ClearGrenadePairings(false);
        } finally {
            globals.mGrenadePairingsSemaphore.release();
        }
    }

    // Player-specific settings are valid for later rounds on this listener, but
    // must not be inherited by a new listener whose players happen to reuse IDs.
    private void clearPlayerSettingsForNewListener() {
        Globals globals = Globals.getInstance();
        Globals.getmPlayerSettingsSemaphore();
        try {
            globals.mPlayerSettings.clear();
            // A peer host is also a player, but it never registers through its
            // own TCP listener. Seed its current local settings so clients use
            // its configured damage, reload, and lives rules from the first
            // lobby snapshot. A dedicated host has no player ID to publish.
            byte localPlayerID = globals.mPlayerID;
            if (!mIsDedicated && localPlayerID > 0 && Globals.isValidPlayerID(localPlayerID)) {
                Globals.PlayerSettings localSettings = localPlayerSettingsSnapshot(globals);
                int lives = localSettings.overrideLives ? localSettings.lives : 0;
                if (Globals.isValidPlayerSettings(localSettings.health, localSettings.shots & 0xff,
                        localSettings.reloadTime, localSettings.spawnTime, localSettings.damage, lives,
                        localSettings.allowShotModeSingle, localSettings.allowShotModeBurst3,
                        localSettings.allowShotModeAuto, localSettings.firingMode)) {
                    globals.mPlayerSettings.put(localPlayerID, localSettings);
                } else {
                    Log.w(TAG, "Not publishing invalid local host settings");
                }
            }
        } finally {
            globals.mPlayerSettingsSemaphore.release();
        }
    }

    static Globals.PlayerSettings localPlayerSettingsSnapshot(Globals globals) {
        Globals.PlayerSettings settings = new Globals.PlayerSettings();
        settings.health = globals.mFullHealth;
        settings.shots = globals.mFullReload;
        settings.reloadTime = globals.mReloadTime;
        settings.reloadOnEmpty = globals.mReloadOnEmpty;
        settings.spawnTime = globals.mRespawnTime;
        settings.damage = globals.mDamage;
        settings.overrideLives = globals.mOverrideLives;
        settings.lives = globals.mOverrideLivesVal;
        settings.allowShotModeSingle = globals.mAllowSingleShotMode;
        settings.allowShotModeBurst3 = globals.mAllowBurst3ShotMode;
        settings.allowShotModeAuto = globals.mAllowAutoShotMode;
        settings.firingMode = globals.mCurrentFiringMode;
        return settings;
    }

    private Map<Byte, InetAddress> getTeamIPMapSnapshot() {
        Globals.getmTeamIPMapSemaphore();
        try {
            return new HashMap<>(Globals.getInstance().mTeamIPMap);
        } finally {
            Globals.getInstance().mTeamIPMapSemaphore.release();
        }
    }

    /**
     * Keep the two player/IP maps consistent when a TCP connection is replaced.
     * A reconnect can legitimately arrive from a different DHCP address.
     */
    private void updatePlayerEndpoint(byte playerID, InetAddress address) {
        if (address == null)
            return;
        Globals.getmIPTeamMapSemaphore();
        try {
            Iterator<Map.Entry<InetAddress, Byte>> iterator = Globals.getInstance().mIPTeamMap.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<InetAddress, Byte> entry = iterator.next();
                Byte mappedPlayerID = entry.getValue();
                if (mappedPlayerID != null && mappedPlayerID.byteValue() == playerID
                        && !address.equals(entry.getKey())) {
                    iterator.remove();
                }
            }
            Globals.getInstance().mIPTeamMap.put(address, playerID);
        } finally {
            Globals.getInstance().mIPTeamMapSemaphore.release();
        }
        Globals.getmTeamIPMapSemaphore();
        try {
            Globals.getInstance().mTeamIPMap.put(playerID, address);
        } finally {
            Globals.getInstance().mTeamIPMapSemaphore.release();
        }
    }

    private void updatePlayerName(byte playerID, String playerName) {
        Globals.getmTeamPlayerNameSemaphore();
        try {
            Globals.getInstance().mTeamPlayerNameMap.put(playerID, playerName);
        } finally {
            Globals.getInstance().mTeamPlayerNameSemaphore.release();
        }
    }

    public void sendAllGameInfo(final int id) {
        final List<ClientRecipient> recipients = getClientRecipients();
        if (recipients.isEmpty())
            return;
        runClientTask(() -> sendGameInfo(id, recipients));
    }

    private void scheduleClockRosterUpdate() {
        synchronized (mServerStateLock) {
            if (!isClientTaskActive() || mClockRosterUpdate != null)
                return;
            mClockRosterUpdate = new Runnable() {
                @Override public void run() {
                    synchronized (mServerStateLock) {
                        if (mClockRosterUpdate != this)
                            return;
                        if (!isClientTaskActive()) {
                            mClockRosterUpdate = null;
                            return;
                        }
                        final List<ClientRecipient> recipients = getClientRecipients();
                        if (recipients.isEmpty()
                                || runClientTask(() -> sendGameInfo(SEND_ALL, recipients))) {
                            mClockRosterUpdate = null;
                        } else {
                            // This is the recovery snapshot for deferred edits.
                            // A full sender backlog must not discard the last ACK.
                            mShutdownHandler.postDelayed(this, CLOCK_ROSTER_UPDATE_DELAY_MS);
                        }
                    }
                }
            };
            mShutdownHandler.postDelayed(mClockRosterUpdate, CLOCK_ROSTER_UPDATE_DELAY_MS);
        }
    }

    private boolean deferLobbySnapshot(ClientData client) {
        return client.initialGameInfoSent && isCalibratingLobbyPlayer(client);
    }

    private boolean isCalibratingLobbyPlayer(ClientData client) {
        return !mStartAnnounced && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                && !client.clockSynchronized;
    }

    private boolean hasCalibratingLobbyPlayers() {
        for (ClientRecipient recipient : getClientRecipients())
            if (recipient.isConnectedPlayer() && isCalibratingLobbyPlayer(recipient.client))
                return true;
        return false;
    }

    // Called with the client lock held, like start/end and registration. Build
    // snapshots in dispatch order: preparing a lobby snapshot before waiting for
    // the lock could send GAME_STATE_NONE after a queued start was announced, or
    // roll back a later score/roster update. Keep the original recipient identities
    // so a new connection cannot inherit work queued for a previous player.
    private void sendGameInfo(int id, List<ClientRecipient> recipients) {
        synchronized (mServerStateLock) {
            if (mPendingStartDelivery != null && !mStartAnnounced) {
                // START frames already occupy each playing recipient's FIFO,
                // but their actual flush has not committed the round yet. A
                // lobby frame built here would follow START and undo it. Keep
                // the original recipients and rebuild only after real success.
                int key = id >= 1 && id <= Globals.MAX_PLAYER_ID ? id : SEND_ALL;
                if (!mPendingStartDelivery.deferredGameInfo.containsKey(key)) {
                    List<ClientRecipient> registered = new ArrayList<>();
                    for (ClientRecipient recipient : recipients)
                        if (recipient.playerID > 0 && Globals.isValidPlayerID(recipient.playerID))
                            registered.add(recipient);
                    if (!registered.isEmpty()) mPendingStartDelivery.deferredGameInfo.put(key, registered);
                }
                return;
            }
        }
        boolean hasRecipient = false;
        for (ClientRecipient recipient : recipients)
            hasRecipient |= recipient.isCurrent() && !deferLobbySnapshot(recipient.client);
        if (!hasRecipient)
            return;
        try {
            final boolean completedRound;
            synchronized (mServerStateLock) { completedRound = mRoundEndDelivered; }
            int publishedGameState = completedRound ? Globals.GAME_STATE_NONE
                    : Globals.getInstance().mGameState;
            JSONArray players = new JSONArray();
            Map<Byte, LobbyPlayer> lobbyPlayers = getLobbyPlayersSnapshot();
            Map<Byte, InetAddress> teamIPMap = getTeamIPMapSnapshot();
            for (ClientRecipient recipient : recipients)
                if (recipient.client.lobbyBenched && recipient.isConnectedPlayer()
                        && recipient.client.lobbyAddress != null)
                    teamIPMap.put(recipient.playerID, recipient.client.lobbyAddress);
            if (teamIPMap.isEmpty())
                return;
            for (Map.Entry<Byte, InetAddress> entry : teamIPMap.entrySet()) {
                if (mStartAnnounced && !LiveJoin.active(entry.getKey())) continue;
                JSONObject player = new JSONObject();
                player.put(JSON_PLAYERNAME, Globals.getInstance().getPlayerName(entry.getKey()));
                player.put(JSON_PLAYERID, entry.getKey());
                LobbyPlayer presence = lobbyPlayers.get(entry.getKey());
                player.put(JSON_LOBBY_READY, presence != null && presence.gunReady);
                player.put(JSON_CLOCK_READY, presence != null && presence.clockReady);
                player.put(JSON_LOBBY_CONNECTED, presence != null && presence.connected);
                player.put(JSON_LOBBY_BENCHED, presence != null && presence.benched);
                player.put(JSON_PLAYERIP, entry.getValue());
                Integer balancedTeam = Globals.getInstance().mBalancedTeams.get(entry.getKey());
                if (balancedTeam != null) {
                    player.put(JSON_TEAM, balancedTeam);
                    player.put(JSON_BALANCED_CHECKIN,
                            Globals.getInstance().mBalancedCheckedIn.contains(entry.getKey()));
                }
                players.put(player);
            }
            if (!mIsDedicated) {
                JSONObject player = new JSONObject();
                player.put(JSON_PLAYERNAME, Globals.getInstance().mPlayerName);
                player.put(JSON_PLAYERID, Globals.getInstance().mPlayerID);
                player.put(JSON_LOBBY_READY, Globals.getInstance().mLocalLobbyReady);
                player.put(JSON_CLOCK_READY, true);
                player.put(JSON_LOBBY_CONNECTED, true);
                player.put(JSON_LOBBY_HOST, true);
                player.put(JSON_PLAYERIP, Globals.getIPAddressStr(getApplicationContext()));
                Integer balancedTeam = Globals.getInstance().mBalancedTeams.get(
                        Globals.getInstance().mPlayerID);
                if (balancedTeam != null) {
                    player.put(JSON_TEAM, balancedTeam);
                    player.put(JSON_BALANCED_CHECKIN, Globals.getInstance().mBalancedCheckedIn.contains(
                            Globals.getInstance().mPlayerID));
                }
                players.put(player);
            }
            JSONObject game = new JSONObject();
            RoundRoster liveRoster = Globals.getInstance().mRoundRoster;
            if (liveRoster != null && liveRoster.token.equals(mRoundToken))
                game.put(LiveJoin.ROSTER, liveRoster.encode());
            game.put(JSON_PLAYERS, players);
            game.put(GpsDelta.CAPABILITY, true);
            String relayConfig = relayConfiguration();
            if (relayConfig != null) game.put(com.simplecoil.protocol.RelayConfig.WIRE, relayConfig);
            GpsWire.putOrigin(game, Globals.getInstance().mGpsOffset);
            game.put(JSON_LOBBY_PLAYING, !completedRound && (mStartAnnounced
                    || publishedGameState != Globals.GAME_STATE_NONE));
            game.put(JSON_HOST_KIND, (mIsDedicated ? SharedLobby.Kind.DEDICATED_PHONE
                    : mManualPhoneHost ? SharedLobby.Kind.MANUAL_PHONE : SharedLobby.Kind.AUTO_PHONE).wire);
            game.put(JSON_HOST_AGE, mLobbyHostStartedAt < 0 ? 0 : Math.max(0,
                    Math.min(SharedLobby.MAX_HOST_AGE_MS, SystemClock.elapsedRealtime() - mLobbyHostStartedAt)));
            JSONObject limits = new JSONObject();
            if ((Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_TIME) != 0) {
                limits.put(JSON_TIMELIMIT, Globals.getInstance().mTimeLimit);
            }
            if ((Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_LIVES) != 0) {
                limits.put(JSON_LIVESLIMIT, Globals.getInstance().mLivesLimit);
            }
            if ((Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_SCORE) != 0) {
                limits.put(JSON_SCORELIMIT, Globals.getInstance().mScoreLimit);
            }
            game.put(JSON_LIMITS, limits);
            game.put(JSON_GAMEMODE, Globals.getInstance().mGameMode);
            game.put(JSON_BALANCED_MODE, Globals.getInstance().mBalancedRandom);
            game.put(JSON_BALANCED_QR, Globals.getInstance().mBalancedRequireQr);
            game.put(JSON_BALANCED_PREPARED, !completedRound && Globals.getInstance().mBalancedGamePrepared);
            game.put(JSON_POWERUP_QR_REQUIRED, Globals.getInstance().mPowerupQrRequired);
            game.put(JSON_RESPAWN_QR_ENABLED, Globals.getInstance().mRespawnQrEnabled);
            game.put(JSON_GRENADE_DAMAGE, Globals.getInstance().mGrenadeDamage);
            if (mIsDedicated) {
                game.put(JSON_DEDICATED, true);
                game.put(JSON_GAMESTATE, publishedGameState);
                if (publishedGameState != Globals.GAME_STATE_NONE && (Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_TIME) != 0)
                    game.put(JSON_TIMEREMAINING, Globals.getInstance().mServerGameTimeRemaining);
            }
            if (Globals.getInstance().mUseGPS)
                game.put(JSON_USEGPS, Globals.getInstance().mGPSMode);
            game.put(JSON_ALLOWPLAYERSETTINGS, Globals.getInstance().mAllowPlayerSettings);
            game.put(JSON_PLAYERSETTINGS, getPlayerSettings(id, false));
            game.put(JSON_ONLY_SERVER_SETTINGS, Globals.getInstance().mOnlyServerSettings);
            game.put(JSON_TOURNAMENT_MODE, Globals.getInstance().mTournamentMode);
            game.put(JSON_BOSS_MODE, Globals.getInstance().mBossMode);
            game.put(JSON_CTF_MODE, Globals.getInstance().mCaptureTheFlag);
            game.put(JSON_INFECTION_MODE, Globals.getInstance().mInfectionMode);
            synchronized (mServerStateLock) {
                if (mScheduledStart >= 0 && (mStartAnnounced
                        || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)) {
                    game.put(JSON_ROUND_ID, mRoundSequence);
                    game.put(JSON_ROUND_TOKEN, getRoundTokenLocked());
                    game.put(JSON_GAMESTART, mScheduledStart);
                    game.put(JSON_GAMEDURATION, mScheduledDuration);
                    // The UI broadcast may not have run yet. A committed start
                    // must not be overwritten by an apparent lobby snapshot.
                    if (mIsDedicated)
                        game.put(JSON_GAMESTATE, Globals.GAME_STATE_RUNNING);
                }
            }
            final String allMessage = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + game.toString();
            String idMessage = allMessage;
            if (id != SEND_ALL && mIsDedicated) {
                // Get update data for this specific player
                ScoreData scoreData = getScore((byte)id);
                JSONObject playerGameUpdate = new JSONObject();
                if (scoreData != null) {
                    playerGameUpdate.put(JSON_PLAYERPOINTS, scoreData.points);
                    playerGameUpdate.put(JSON_PLAYERELIMINATED, scoreData.eliminated);
                } else {
                    playerGameUpdate.put(JSON_PLAYERPOINTS, 0);
                    playerGameUpdate.put(JSON_PLAYERELIMINATED, 0);
                }
                if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
                    int teamPoints = 0;
                    int team = Globals.getInstance().calcNetworkTeam((byte)id);
                    for (byte x = 0; x <= Globals.MAX_PLAYER_ID; x++) {
                        ScoreData teamMemberScore = getScore(x);
                        if (Globals.getInstance().calcNetworkTeam(x) == team && teamMemberScore != null)
                            teamPoints += teamMemberScore.points;
                    }
                    playerGameUpdate.put(JSON_TEAMPOINTS, teamPoints);
                }
                if ((Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_TIME) != 0 && publishedGameState != Globals.GAME_STATE_NONE) {
                    playerGameUpdate.put(JSON_TIMEREMAINING, Globals.getInstance().mServerGameTimeRemaining);
                }
                game.put(JSON_PLAYERGAMEUPDATE, playerGameUpdate);
                idMessage = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + game.toString();
            }
            for (ClientRecipient recipient : recipients) {
                if (!isClientTaskActive())
                    return;
                if (recipient.isCurrent() && !deferLobbySnapshot(recipient.client)) {
                    if (recipient.client.sendTCPMessage(
                            recipient.playerID == id ? idMessage : allMessage, false))
                        recipient.client.initialGameInfoSent = true;
                    synchronized (mServerStateLock) {
                        if (recipient.client.analyticsCapable && mStartAnnounced) {
                            RoundAnalytics stats = analyticsLocked(recipient.client);
                            RoundRoster roster = Globals.getInstance().mRoundRoster;
                            RoundRoster.Member member = roster == null ? null : roster.seat(recipient.playerID);
                            if (stats != null && member != null && member.identity.equals(recipient.client.playerIdentity)) {
                                JSONObject resume = new JSONObject().put(JSON_ROUND_TOKEN, mRoundToken)
                                        .put(JSON_TELEMETRY_GENERATION, member.generation)
                                        .put(JSON_TELEMETRY_LIFE, stats.deaths)
                                        .put(JSON_TELEMETRY_SEQUENCE, stats.lastSequence)
                                        .put(JSON_TELEMETRY_TOTAL, stats.shots);
                                recipient.client.sendTCPMessage(TCPMESSAGE_PREFIX + TCPPREFIX_JSON
                                        + new JSONObject().put(JSON_TELEMETRY_RESUME, resume), false);
                            }
                        }
                        if (mStartAnnounced && Globals.getInstance().mPowerupQrRequired >= Powerups.MIN_REQUIRED)
                            // Keep this bounded authority snapshot in its own UTF frame.
                            // A long roster history must not consume the grant frame's budget.
                            recipient.client.sendTCPMessage(powerupFrameLocked(null), false);
                    }
                }
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    private void ensureGPSWorkerLocked() {
        if (mGPSHandler != null)
            return;
        mGPSWorkerThread = new HandlerThread("SimpleCoil GPS publisher");
        mGPSWorkerThread.start();
        mGPSHandler = new Handler(mGPSWorkerThread.getLooper());
    }

    /**
     * Builds one GPS frame for a recipient. Team members are always eligible;
     * enemy IDs are eligible only while a server-recorded, confirmed-hit reveal
     * is active for that recipient's team.
     */
    private String createGPSMessage(List<GPSUpdate> updates, boolean fullUpdate, int recipientTeam,
                                    Set<Byte> revealedEnemyIDs) {
        try {
            GpsOffset origin = Globals.getInstance().mGpsOffset;
            JSONArray players = new JSONArray();
            for (GPSUpdate update : updates) {
                long now = SystemClock.elapsedRealtime();
                if (!Globals.isFreshGpsFix(update.fixElapsedMs, now)) continue;
                if (recipientTeam != SEND_ALL && update.team != recipientTeam
                        && (revealedEnemyIDs == null || !revealedEnemyIDs.contains(update.playerID)))
                    continue;
                JSONObject player = new JSONObject();
                player.put(JSON_PLAYERID, update.playerID);
                player.put(JSON_TEAM, update.team);
                GpsWire.putPosition(player, origin, update.latitude, update.longitude);
                player.put(JSON_GPS_FIX_AGE, now - update.fixElapsedMs);
                players.put(player);
            }
            // An empty full snapshot intentionally clears departed or hidden markers.
            if (players.length() == 0 && !fullUpdate)
                return null;
            JSONObject game = new JSONObject();
            game.put(JSON_GPSUPDATE, players);
            GpsWire.putOrigin(game, origin);
            if (fullUpdate)
                game.put(JSON_GPSFULLUPDATE, true);
            return TCPMESSAGE_PREFIX + TCPPREFIX_JSON + game.toString();
        } catch (JSONException e) {
            Log.e(TAG, "Unable to encode GPS update", e);
            return null;
        }
    }

    /**
     * Team GPS restricts each phone to its teammates and confirmed-hit enemy reveals.
     * Full snapshots also recover updates deferred during initial clock calibration.
     */
    private void sendGPSUpdates(final List<GPSUpdate> changedUpdates,
                                final List<GPSUpdate> fullSnapshot,
                                final boolean fullUpdate) {
        final List<ClientRecipient> recipients = getClientRecipients();
        runClientTask(() -> {
            if (!Globals.getInstance().mUseGPS
                    || Globals.getInstance().mGPSMode == Globals.GPS_DISABLED)
                return;
            boolean teamOnly = Globals.getInstance().mGPSMode == Globals.GPS_TEAMMATE
                    && Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA;
            Map<Integer, String> messages = new HashMap<>();
            for (ClientRecipient recipient : recipients) {
                if (!recipient.isCurrent() || recipient.playerID <= 0
                        || !Globals.isValidPlayerID(recipient.playerID))
                    continue;
                if (isCalibratingLobbyPlayer(recipient.client)) {
                    // The origin is already in clock replies. Keep bulk map
                    // updates off this stream until calibration completes,
                    // then send a full current map rather than lost deltas.
                    synchronized (mServerStateLock) {
                        mGPSVisibilityRefreshPlayers.add(recipient.playerID);
                    }
                    continue;
                }
                final Set<Byte> revealedEnemyIDs;
                final boolean recipientFullUpdate;
                boolean udp;
                long mask = 0;
                String visibilityToken = null;
                synchronized (mServerStateLock) {
                    Map<Byte, Long> reveals = mEnemyGPSRevealUntil.get(recipient.playerID);
                    revealedEnemyIDs = !teamOnly || reveals == null ? new HashSet<>()
                            : new HashSet<>(reveals.keySet());
                    boolean visibilityRefresh = mGPSVisibilityRefreshPlayers.remove(recipient.playerID);
                    recipientFullUpdate = fullUpdate || visibilityRefresh;
                    GpsDelta.Delivery delivery = recipient.client.gpsDelivery;
                    udp = delivery.usesUdp(mRoundToken);
                    for (byte enemy : revealedEnemyIDs) mask |= 1L << (enemy - 1);
                    if (delivery.negotiated(mRoundToken) && delivery.changed(mask))
                        visibilityToken = mRoundToken;
                }
                if (visibilityToken != null) {
                    try {
                        JSONObject control = new JSONObject().put(GpsDelta.REVEALS, mask)
                                .put(JSON_ROUND_TOKEN, visibilityToken);
                        recipient.client.sendTCPMessage(TCPMESSAGE_PREFIX + TCPPREFIX_JSON + control, false);
                    } catch (JSONException e) {
                        Log.w(TAG, "Cannot encode GPS visibility", e);
                    }
                }
                int recipientTeam = teamOnly ? recipient.team : SEND_ALL;
                if (udp) {
                    // Exceptions are incremental. A full TCP replacement would
                    // remove the in-range players already delivered over UDP.
                    List<GPSUpdate> fallback = new ArrayList<>();
                    for (GPSUpdate update : recipientFullUpdate ? fullSnapshot : changedUpdates)
                        if (!update.fromUdp) fallback.add(update);
                    if (!fallback.isEmpty()) {
                        String frame = createGPSMessage(fallback, false, recipientTeam, revealedEnemyIDs);
                        if (frame != null) recipient.client.sendTCPMessage(frame, false);
                    }
                    continue;
                }
                String message;
                // The ordinary teammate-only case is identical for a team, so retain the
                // compact one-frame-per-team behavior. A temporary enemy reveal is team-wide.
                if (revealedEnemyIDs.isEmpty() && !recipientFullUpdate
                        && messages.containsKey(recipientTeam)) {
                    message = messages.get(recipientTeam);
                } else {
                    List<GPSUpdate> updates = recipientFullUpdate ? fullSnapshot : changedUpdates;
                    message = createGPSMessage(updates, recipientFullUpdate, recipientTeam,
                            revealedEnemyIDs);
                    if (revealedEnemyIDs.isEmpty() && !recipientFullUpdate)
                        messages.put(recipientTeam, message);
                }
                if (message != null)
                    recipient.client.sendTCPMessage(message, false);
            }
        });
    }

    /** Caller holds mServerStateLock. */
    private void grantEnemyGPSRevealLocked(byte firstPlayerID, byte secondPlayerID) {
        if (Globals.getInstance().mGPSMode != Globals.GPS_TEAMMATE
                || Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                || firstPlayerID <= 0 || secondPlayerID <= 0
                || !Globals.isValidPlayerID(firstPlayerID) || !Globals.isValidPlayerID(secondPlayerID)
                || Globals.getInstance().calcNetworkTeam(firstPlayerID)
                == Globals.getInstance().calcNetworkTeam(secondPlayerID))
            return;
        long expiresAt = SystemClock.elapsedRealtime() + HIT_ENEMY_GPS_REVEAL_MS;
        int firstTeam = Globals.getInstance().calcNetworkTeam(firstPlayerID);
        int secondTeam = Globals.getInstance().calcNetworkTeam(secondPlayerID);
        byte local = Globals.getInstance().mPlayerID;
        if (!mIsDedicated && local > 0) {
            int team = Globals.getInstance().calcNetworkTeam(local);
            if (team == firstTeam) grantEnemyGPSRevealLocked(local, secondPlayerID, expiresAt);
            else if (team == secondTeam) grantEnemyGPSRevealLocked(local, firstPlayerID, expiresAt);
        }
        Map<Integer, ClientData> clients = mClientData;
        if (clients == null)
            return;
        for (ClientData client : clients.values()) {
            byte teammateID = client.mPlayerID;
            if (teammateID <= 0 || !Globals.isValidPlayerID(teammateID))
                continue;
            int teammateTeam = Globals.getInstance().calcNetworkTeam(teammateID);
            if (teammateTeam == firstTeam)
                grantEnemyGPSRevealLocked(teammateID, secondPlayerID, expiresAt);
            else if (teammateTeam == secondTeam)
                grantEnemyGPSRevealLocked(teammateID, firstPlayerID, expiresAt);
        }
    }

    /** Caller holds mServerStateLock. */
    private void grantEnemyGPSRevealLocked(byte recipientID, byte enemyID, long expiresAt) {
        Map<Byte, Long> reveals = mEnemyGPSRevealUntil.get(recipientID);
        if (reveals == null) {
            reveals = new HashMap<>();
            mEnemyGPSRevealUntil.put(recipientID, reveals);
        }
        reveals.put(enemyID, expiresAt);
        mGPSVisibilityRefreshPlayers.add(recipientID);
    }

    /** Caller holds mServerStateLock. */
    private void expireEnemyGPSRevealsLocked(long now) {
        Iterator<Map.Entry<Byte, Map<Byte, Long>>> recipients = mEnemyGPSRevealUntil.entrySet().iterator();
        while (recipients.hasNext()) {
            Map.Entry<Byte, Map<Byte, Long>> recipient = recipients.next();
            Map<Byte, Long> reveals = recipient.getValue();
            boolean changed = false;
            Iterator<Map.Entry<Byte, Long>> enemies = reveals.entrySet().iterator();
            while (enemies.hasNext()) {
                Long expiresAt = enemies.next().getValue();
                if (expiresAt == null || expiresAt <= now) {
                    enemies.remove();
                    changed = true;
                }
            }
            if (changed)
                mGPSVisibilityRefreshPlayers.add(recipient.getKey());
            if (reveals.isEmpty())
                recipients.remove();
        }
    }

    /** Caller holds mServerStateLock. End a reveal immediately when either participant dies or leaves. */
    private void clearEnemyGPSRevealsForPlayerLocked(byte playerID) {
        boolean changed = false;
        if (mEnemyGPSRevealUntil.remove(playerID) != null) {
            mGPSVisibilityRefreshPlayers.add(playerID);
            changed = true;
        }
        Iterator<Map.Entry<Byte, Map<Byte, Long>>> recipients = mEnemyGPSRevealUntil.entrySet().iterator();
        while (recipients.hasNext()) {
            Map.Entry<Byte, Map<Byte, Long>> recipient = recipients.next();
            if (recipient.getValue().remove(playerID) != null) {
                mGPSVisibilityRefreshPlayers.add(recipient.getKey());
                changed = true;
            }
            if (recipient.getValue().isEmpty())
                recipients.remove();
        }
        if (changed)
            requestFullGPSUpdate();
    }

    private boolean hasPendingGPSVisibilityRefresh() {
        synchronized (mServerStateLock) {
            return !mGPSVisibilityRefreshPlayers.isEmpty();
        }
    }

    public void sendGPSData() {
        synchronized (mServerStateLock) {
            if (mGPSRunning || mDestroyed || !keepListening || !Globals.getInstance().mUseGPS)
                return;
            ensureGPSWorkerLocked();
            mGPSRunning = true;
            mGPSIntervalCount = 0;
            // Save the callback before posting, so even its first run can be cancelled.
            mGPSRunnable = new Runnable() {
                public void run() {
                    boolean fullUpdate;
                    synchronized (mServerStateLock) {
                        if (!isCurrentGPSCallbackLocked(this))
                            return;
                        // Reserve this tick's refresh before waiting on locations.
                        // A later join/leave request must survive for the next tick.
                        fullUpdate = mGPSIntervalCount >= SEND_ALL_GPS_INTERVAL;
                        mGPSIntervalCount = fullUpdate ? 0 : mGPSIntervalCount + 1;
                    }

                    final List<GPSUpdate> updates = new ArrayList<>();
                    // A per-player visibility change needs a complete snapshot even between
                    // normal five-second refreshes, so retain the valid stationary positions.
                    final List<GPSUpdate> fullSnapshot = new ArrayList<>();
                    final int gpsMode;
                    Globals.getmGPSDataSemaphore();
                    try {
                        synchronized (mServerStateLock) {
                            // Cancellation can happen while this tick waits for the location
                            // lock. Never consume a newer session's updates in that case.
                            if (!isCurrentGPSCallbackLocked(this))
                                return;
                            gpsMode = Globals.getInstance().mGPSMode;
                            expireEnemyGPSRevealsLocked(SystemClock.elapsedRealtime());
                            Globals globals = Globals.getInstance();
                            if (!mIsDedicated && globals.mPlayerID > 0
                                    && mGPSVisibilityRefreshPlayers.remove(globals.mPlayerID)) {
                                Map<Byte, Long> reveals = mEnemyGPSRevealUntil.get(globals.mPlayerID);
                                long mask = 0;
                                if (reveals != null)
                                    for (byte enemy : reveals.keySet()) mask |= 1L << (enemy - 1);
                                globals.mGpsReveals = mask;
                                sendBroadcast(new Intent(NetMsg.NETMSG_GPSDATAUPDATE)
                                        .putExtra(GpsDelta.REVEALS, true));
                            }
                            if (Globals.getInstance().mGPSData != null) {
                                Iterator<Map.Entry<Byte, Globals.GPSData>> locations =
                                        Globals.getInstance().mGPSData.entrySet().iterator();
                                while (locations.hasNext()) {
                                    Map.Entry<Byte, Globals.GPSData> entry = locations.next();
                                    Byte playerID = entry.getKey();
                                    Globals.GPSData gps = entry.getValue();
                                    if (gps == null)
                                        continue;
                                    if (!Globals.isFreshGpsFix(gps.fixElapsedMs, SystemClock.elapsedRealtime())) {
                                        locations.remove();
                                        // A stale last fix must disappear from recipients now,
                                        // rather than being renewed by a periodic full snapshot.
                                        fullUpdate = true;
                                        continue;
                                    }
                                    if (playerID != null && playerID > 0
                                            && Globals.isValidPlayerID(playerID)
                                            && Globals.isValidCoordinates(gps.longitude, gps.latitude)) {
                                        // A stationary player's cached entry can predate a
                                        // lobby game-mode change; use the current layout.
                                        GPSUpdate update = new GPSUpdate(playerID,
                                                Globals.getInstance().calcNetworkTeam(playerID),
                                                gps.longitude, gps.latitude, gps.fixElapsedMs, gps.fromPeerState);
                                        fullSnapshot.add(update);
                                        if (gps.serverDirty || fullUpdate)
                                            updates.add(update);
                                    }
                                    // Invalid or stale entries must not make every periodic
                                    // tick reattempt the same unusable update.
                                    gps.serverDirty = false;
                                }
                            }
                        }
                    } finally {
                        Globals.getInstance().mGPSDataSemaphore.release();
                    }

                    // Build and dispatch off the UI thread. Both visibility modes
                    // defer bulk data while a lobby phone calibrates its clock.
                    if (gpsMode != Globals.GPS_DISABLED && (!updates.isEmpty() || fullUpdate
                            || hasPendingGPSVisibilityRefresh())) {
                        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                                || gpsMode == Globals.GPS_TEAMMATE
                                && Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA
                                || hasCalibratingLobbyPlayers() || hasPendingGPSVisibilityRefresh()) {
                            sendGPSUpdates(updates, fullSnapshot, fullUpdate);
                        } else {
                            String message = createGPSMessage(fullUpdate ? fullSnapshot : updates,
                                    fullUpdate, SEND_ALL, null);
                            if (message != null)
                                sendTCPMessageAll(message, false);
                        }
                    }
                    synchronized (mServerStateLock) {
                        if (isCurrentGPSCallbackLocked(this) && mGPSHandler != null)
                            mGPSHandler.postDelayed(this, GPS_UPDATE_INTERVAL);
                    }
                }
            };
            mGPSHandler.postDelayed(mGPSRunnable, GPS_UPDATE_INTERVAL);
        }
    }

    private boolean isCurrentGPSCallbackLocked(Runnable callback) {
        if (mGPSRunnable != callback)
            return false;
        if (mDestroyed || !keepListening || !Globals.getInstance().mUseGPS) {
            stopGPSDataLocked();
            return false;
        }
        return true;
    }

    private void stopGPSDataLocked() {
        Handler handler = mGPSHandler;
        HandlerThread worker = mGPSWorkerThread;
        if (mGPSRunnable != null && handler != null)
            handler.removeCallbacks(mGPSRunnable);
        mGPSRunnable = null;
        mGPSRunning = false;
        mGPSHandler = null;
        mGPSWorkerThread = null;
        // A dedicated host can remain open after GPS is disabled.  Do not retain an otherwise
        // idle worker thread for the rest of that lobby; it is recreated on the next enable.
        if (worker != null)
            worker.quitSafely();
    }

    private void requestFullGPSUpdate() {
        synchronized (mServerStateLock) {
            mGPSIntervalCount = SEND_ALL_GPS_INTERVAL;
        }
    }

    /** Request a complete snapshot after a host changes the GPS visibility policy. */
    public void requestGPSRefresh() {
        requestFullGPSUpdate();
    }

    public void sendPlayerData(int playerID) {
        if (mClientData == null || mClientData.size() == 0)
            return;
        try {
            JSONArray players = new JSONArray();
            Map<Byte, InetAddress> teamIPMap = getTeamIPMapSnapshot();
            if (teamIPMap.isEmpty() && mDepartedScores.isEmpty())
                return;
            // Scoreboards describe the whole round, not just its current lobby.
            // Keep departed players' results without restoring their endpoints.
            for (byte id = 1; id <= Globals.MAX_PLAYER_ID; id++) {
                ScoreData scoreData = getScore(id);
                boolean inRoster = teamIPMap.containsKey(id);
                if (!inRoster && scoreData == null)
                    continue;
                JSONObject player = new JSONObject();
                player.put(JSON_PLAYERNAME, inRoster ? Globals.getInstance().getPlayerName(id) : scoreData.playerName);
                player.put(JSON_PLAYERID, id);
                if (inRoster)
                    player.put(JSON_PLAYERIP, teamIPMap.get(id));
                player.put(JSON_PLAYERPOINTS, scoreData == null ? 0 : scoreData.points);
                player.put(JSON_PLAYERELIMINATED, scoreData == null ? 0 : scoreData.eliminated);
                player.put(JSON_PLAYER_SHOTS, scoreData == null ? 0 : scoreData.shots);
                player.put(JSON_PLAYER_HITS, scoreData == null ? 0 : scoreData.hits);
                players.put(player);
            }
            JSONObject game = new JSONObject();
            game.put(JSON_PLAYERDATA, players);
            String message = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + game.toString();
            if (playerID != SEND_ALL)
                sendTCPMessageID(message, (byte)playerID, false);
            else {
                // Using sendTCPMessageAll here does not work because the server ends before the messages get sent, mostly due to semaphore locking
                for (Map.Entry<Integer, ClientData> entry : mClientData.entrySet()) {
                    if (!isClientTaskActive())
                        return;
                    entry.getValue().sendTCPMessage(message);
                }
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }
//TODO player presets
    public JSONArray getPlayerSettings(int playerID, boolean applyAll) {
        Globals.getmPlayerSettingsSemaphore();
        try {
            JSONArray players = new JSONArray();
            ensureServerControlledSettingsLocked();
            if (applyAll && playerID != SEND_ALL) {
                Globals.PlayerSettings sourceSettings = Globals.getInstance().mPlayerSettings.get((byte) playerID);
                if (sourceSettings == null) {
                    Log.w(TAG, "Cannot apply settings from unknown player " + playerID);
                    return null;
                }
                for (Byte x = 1; x <= Globals.MAX_PLAYER_ID; x++) {
                    if (x != playerID) {
                        Globals.PlayerSettings playerSettings = Globals.getInstance().mPlayerSettings.get(x);
                        if (playerSettings == null) {
                            playerSettings = new Globals.PlayerSettings();
                            Globals.getInstance().mPlayerSettings.put(x, playerSettings);
                        }
                        playerSettings.health = sourceSettings.health;
                        playerSettings.shots = sourceSettings.shots;
                        playerSettings.reloadTime = sourceSettings.reloadTime;
                        playerSettings.reloadOnEmpty = sourceSettings.reloadOnEmpty;
                        playerSettings.spawnTime = sourceSettings.spawnTime;
                        playerSettings.damage = sourceSettings.damage;
                        playerSettings.overrideLives = sourceSettings.overrideLives;
                        playerSettings.lives = sourceSettings.lives;
                        playerSettings.allowShotModeSingle = sourceSettings.allowShotModeSingle;
                        playerSettings.allowShotModeBurst3 = sourceSettings.allowShotModeBurst3;
                        playerSettings.allowShotModeAuto = sourceSettings.allowShotModeAuto;
                        playerSettings.firingMode = sourceSettings.firingMode;
                    }
                }
            }
            if (mClientData == null || mClientData.size() == 0)
                return null;
            for (Map.Entry<Byte, Globals.PlayerSettings> entry : Globals.getInstance().mPlayerSettings.entrySet()) {
                JSONObject player = new JSONObject();
                player.put(JSON_PLAYERID, entry.getKey());
                player.put(JSON_HEALTH, entry.getValue().health);
                player.put(JSON_RELOAD_SHOTS, entry.getValue().shots & 0xff);
                player.put(JSON_RELOAD_TIME, entry.getValue().reloadTime);
                player.put(JSON_RELOAD_ON_EMPTY, entry.getValue().reloadOnEmpty);
                player.put(JSON_SPAWN_TIME, entry.getValue().spawnTime);
                player.put(JSON_DAMAGE, entry.getValue().damage);
                if (entry.getValue().overrideLives)
                    player.put(JSON_LIVESLIMIT, entry.getValue().lives);
                player.put(JSON_SHOT_MODE_SINGLE, entry.getValue().allowShotModeSingle);
                player.put(JSON_SHOT_MODE_BURST3, entry.getValue().allowShotModeBurst3);
                player.put(JSON_SHOT_MODE_AUTO, entry.getValue().allowShotModeAuto);
                player.put(JSON_FIRING_MODE, entry.getValue().firingMode);
                //TODO checks
             //   player.put(JSON_PLAYER_PRESET,entry.getValue().playerPreset);
              //  player.put(JSON_WEAPON_PRESET,entry.getValue().weaponPreset);

                players.put(player);
            }
            return players;
        } catch (JSONException e) {
            e.printStackTrace();
        } finally {
            Globals.getInstance().mPlayerSettingsSemaphore.release();
        }
        return null;
    }

    // Caller holds the player-settings semaphore.  A disabled client-settings
    // policy must be authoritative even when the operator has not opened an
    // individual player's dialog yet.  Without a record here, an empty
    // snapshot leaves a newly joined phone using its own old weapon settings.
    private void ensureServerControlledSettingsLocked() {
        Globals globals = Globals.getInstance();
        if (globals.mTournamentMode) {
            int hunterCount = bossHunterCountLocked();
            globals.mBossHunterCount = globals.mBossMode ? hunterCount : -1;
            // Normalize both remembered IDs and currently connected clients: a reconnect must
            // not receive a custom profile retained from a previous lobby, even briefly.
            for (Map.Entry<Byte, Globals.PlayerSettings> entry : globals.mPlayerSettings.entrySet()) {
                Globals.PlayerSettings settings = entry.getValue();
                Globals.applyTournamentRules(settings);
                if (globals.mBossMode)
                    Globals.applyBossHealth(settings, entry.getKey(), hunterCount);
            }
            if (mClientData != null) {
                for (ClientData client : mClientData.values()) {
                    byte playerID = client.mPlayerID;
                    if (playerID > 0 && Globals.isValidPlayerID(playerID)) {
                        Globals.PlayerSettings settings = globals.mPlayerSettings.get(playerID);
                        if (settings == null) {
                            settings = new Globals.PlayerSettings();
                            globals.mPlayerSettings.put(playerID, settings);
                        }
                        Globals.applyTournamentRules(settings);
                        if (globals.mBossMode)
                            Globals.applyBossHealth(settings, playerID, hunterCount);
                    }
                }
            }
            if (!mIsDedicated && globals.mPlayerID > 0
                    && Globals.isValidPlayerID(globals.mPlayerID)) {
                Globals.PlayerSettings settings = globals.mPlayerSettings.get(globals.mPlayerID);
                if (settings == null) {
                    settings = new Globals.PlayerSettings();
                    globals.mPlayerSettings.put(globals.mPlayerID, settings);
                }
                Globals.applyTournamentRules(settings);
                if (globals.mBossMode)
                    Globals.applyBossHealth(settings, globals.mPlayerID, hunterCount);
            }
            return;
        }
        if ((globals.mAllowPlayerSettings && !globals.mOnlyServerSettings) || mClientData == null)
            return;
        for (ClientData client : mClientData.values()) {
            byte playerID = client.mPlayerID;
            if (playerID > 0 && Globals.isValidPlayerID(playerID)
                    && !globals.mPlayerSettings.containsKey(playerID)) {
                globals.mPlayerSettings.put(playerID, new Globals.PlayerSettings());
            }
        }
    }

    private int bossHunterCountLocked() {
        if (mBossHunterCount >= 0)
            return mBossHunterCount;
        int players = !mIsDedicated && Globals.getInstance().mPlayerID > 0
                && Globals.isValidPlayerID(Globals.getInstance().mPlayerID) ? 1 : 0;
        if (mClientData != null) {
            for (ClientData client : mClientData.values()) {
                if (client != null && client.clientSocket != null && client.mPlayerID > 0
                        && Globals.isValidPlayerID(client.mPlayerID))
                    players++;
            }
        }
        return Math.max(0, players - 1);
    }

    public void sendPlayerSettings(int playerID, boolean applyAll, boolean allowPlayerSettings) {
        // A host policy change is local state even when nobody is connected yet.
        Globals globals = Globals.getInstance();
        if (globals.mTournamentMode) {
            // Individual dialog saves must not loosen tournament rules between its local
            // mutation and the outbound snapshot.
            globals.mAllowPlayerSettings = false;
            globals.mOnlyServerSettings = true;
            applyAll = true;
        } else {
            globals.mAllowPlayerSettings = allowPlayerSettings;
        }
        sendPlayerSettingsUpdate(playerID, applyAll);
    }

    private void sendPlayerSettingsUpdate(int playerID, boolean applyAll) {
        String message = createPlayerSettingsMessage(playerID, applyAll);
        if (message == null)
            return;
        if (!hasCalibratingLobbyPlayers()) {
            sendTCPMessageAll(message);
            return;
        }
        final List<ClientRecipient> recipients = getClientRecipients();
        runClientTask(() -> {
            for (ClientRecipient recipient : recipients) {
                if (!isClientTaskActive())
                    return;
                // The initial and post-calibration rosters already carry the
                // latest settings. Do not queue a full profile table per join.
                if (recipient.isCurrent() && !isCalibratingLobbyPlayer(recipient.client))
                    recipient.client.sendTCPMessage(message);
            }
        });
    }

    private String createPlayerSettingsMessage(int playerID, boolean applyAll) {
        JSONArray players = getPlayerSettings(playerID, applyAll);
        if (players == null)
            return null;
        try {
            JSONObject game = new JSONObject();
            // A reply must not restore a policy captured before waiting for settings.
            game.put(JSON_ALLOWPLAYERSETTINGS, Globals.getInstance().mAllowPlayerSettings);
            game.put(JSON_PLAYERSETTINGS, players);
            game.put(JSON_ONLY_SERVER_SETTINGS, Globals.getInstance().mOnlyServerSettings);
            game.put(JSON_TOURNAMENT_MODE, Globals.getInstance().mTournamentMode);
            game.put(JSON_BOSS_MODE, Globals.getInstance().mBossMode);
            game.put(JSON_CTF_MODE, Globals.getInstance().mCaptureTheFlag);
            game.put(JSON_INFECTION_MODE, Globals.getInstance().mInfectionMode);
            return TCPMESSAGE_PREFIX + TCPPREFIX_JSON + game.toString();
        } catch (JSONException e) {
            e.printStackTrace();
            return null;
        }
    }

    /**
     * Enable or disable the dedicated tournament ruleset.  The host activity restores the
     * operator's previous settings policy when it disables the mode; the server owns the
     * authoritative parts so a stale or forged client setting cannot create an advantage.
     */
    public void setTournamentMode(boolean enabled) {
        Globals globals = Globals.getInstance();
        enabled = Globals.TOURNAMENT_RULES_REQUIRED || enabled;
        globals.mTournamentMode = enabled;
        globals.mCaptureTheFlag = false;
        globals.mInfectionMode = false;
        if (enabled) {
            globals.applyTournamentRules();
            globals.mGameMode = Globals.GAME_MODE_2TEAMS;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            cancelBalancedCheckInTimeout();
            globals.mAllowPlayerSettings = false;
            globals.mOnlyServerSettings = true;
            Globals.getmPlayerSettingsSemaphore();
            try {
                ensureServerControlledSettingsLocked();
            } finally {
                globals.mPlayerSettingsSemaphore.release();
            }
        }
        // Send both a complete lobby snapshot and a settings update.  A client joining during
        // this transition therefore learns the two-team flag, the locked policy, and the
        // single-shot profile regardless of which queued frame reaches it first.
        sendAllGameInfo(SEND_ALL);
        sendPlayerSettingsUpdate(SEND_ALL, false);
    }

    /** Switch an idle lobby from the locked tournament profile to a classic game mode. */
    public boolean setClassicGameMode(int gameMode) {
        if (!Globals.isValidGameMode(gameMode))
            return false;
        Globals globals = Globals.getInstance();
        synchronized (mServerStateLock) {
            if (globals.mGameState != Globals.GAME_STATE_NONE || mStartingGame || mStartAnnounced)
                return false;
            globals.applyClassicRules(gameMode);
            mBossHunterCount = -1;
            cancelBalancedCheckInTimeoutLocked();
        }
        Globals.getmPlayerSettingsSemaphore();
        try {
            for (Globals.PlayerSettings settings : globals.mPlayerSettings.values())
                Globals.applyClassicRules(settings);
        } finally {
            globals.mPlayerSettingsSemaphore.release();
        }
        sendAllGameInfo(SEND_ALL);
        sendPlayerSettingsUpdate(SEND_ALL, false);
        return true;
    }

    /** Configure Balanced Random on an idle host without preparing or starting a round. */
    public boolean setBalancedGameMode(boolean requireQr) {
        Globals globals = Globals.getInstance();
        final boolean changingProfile;
        final boolean tournamentProfile;
        synchronized (mServerStateLock) {
            if (!keepListening || mDestroyed || mEndingGame || mCancellationThread != null
                    || globals.mGameState != Globals.GAME_STATE_NONE
                    || mStartingGame || mStartAnnounced)
                return false;
            if (globals.mBalancedRandom && globals.mGameMode == Globals.GAME_MODE_2TEAMS
                    && globals.mBalancedRequireQr == requireQr)
                return true;
            changingProfile = !globals.mBalancedRandom || globals.mGameMode != Globals.GAME_MODE_2TEAMS;
            tournamentProfile = globals.mTournamentMode;
            if (changingProfile) {
                if (tournamentProfile) {
                    globals.mBossMode = false;
                    globals.mCaptureTheFlag = false;
                    globals.mInfectionMode = false;
                    globals.resetInfectedPlayers();
                    globals.mBossHunterCount = -1;
                    globals.clearBalancedAssignments();
                    globals.applyTournamentRules();
                } else {
                    globals.applyClassicRules(Globals.GAME_MODE_2TEAMS);
                }
                globals.mBalancedRandom = true;
                mBossHunterCount = -1;
            }
            globals.mBalancedRequireQr = requireQr;
            globals.mBalancedGamePrepared = false;
            globals.clearBalancedCheckIns();
            mBalancedPreparationGeneration++;
            cancelBalancedCheckInTimeoutLocked();
        }
        if (changingProfile) {
            Globals.getmPlayerSettingsSemaphore();
            try {
                for (Globals.PlayerSettings settings : globals.mPlayerSettings.values()) {
                    if (tournamentProfile) Globals.applyTournamentRules(settings);
                    else Globals.applyClassicRules(settings);
                }
            } finally {
                globals.mPlayerSettingsSemaphore.release();
            }
        }
        sendAllGameInfo(SEND_ALL);
        sendPlayerSettingsUpdate(SEND_ALL, false);
        sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
        return true;
    }

    /** Switch between standard Tournament and the fixed Player-1 Boss variant. */
    public boolean setBossMode(boolean enabled) {
        Globals globals = Globals.getInstance();
        synchronized (mServerStateLock) {
            if (globals.mGameState != Globals.GAME_STATE_NONE || mStartingGame
                    || mStartAnnounced)
                return false;
            globals.mBossMode = enabled;
            globals.mCaptureTheFlag = false;
            globals.mInfectionMode = false;
            globals.mBossHunterCount = -1;
            mBossHunterCount = -1;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            globals.applyTournamentRules();
        }
        sendAllGameInfo(SEND_ALL);
        sendPlayerSettingsUpdate(SEND_ALL, false);
        return true;
    }

    /** Switch an idle lobby to the locked two-team QR capture-the-flag mode. */
    public boolean setCaptureTheFlagMode() {
        Globals globals = Globals.getInstance();
        synchronized (mServerStateLock) {
            if (globals.mGameState != Globals.GAME_STATE_NONE || mStartingGame
                    || mStartAnnounced)
                return false;
            globals.mBossMode = false;
            globals.mCaptureTheFlag = true;
            globals.mInfectionMode = false;
            globals.mBossHunterCount = -1;
            mBossHunterCount = -1;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            globals.applyTournamentRules();
        }
        sendAllGameInfo(SEND_ALL);
        sendPlayerSettingsUpdate(SEND_ALL, false);
        return true;
    }

    /** Switch an idle lobby to one-way survivor-to-zombie conversion rules. */
    public boolean setInfectionMode() {
        Globals globals = Globals.getInstance();
        synchronized (mServerStateLock) {
            if (globals.mGameState != Globals.GAME_STATE_NONE || mStartingGame
                    || mStartAnnounced)
                return false;
            globals.mBossMode = false;
            globals.mCaptureTheFlag = false;
            globals.mInfectionMode = true;
            globals.mBossHunterCount = -1;
            mBossHunterCount = -1;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            globals.resetInfectedPlayers();
            globals.applyTournamentRules();
            globals.applyInfectionGameLimits();
        }
        sendAllGameInfo(SEND_ALL);
        sendPlayerSettingsUpdate(SEND_ALL, false);
        return true;
    }

    void startTcpServer() {
        synchronized (mServerStateLock) {
            if (mDestroyed)
                return;
            if ((mServerThread != null && mServerThread.isAlive())
                    || (mClientThread != null && mClientThread.isAlive())
                    || !mClientTasks.isEmpty() || !mClientWriters.isEmpty()) {
                Log.d(TAG, "Server is still starting, listening, or shutting down");
                return;
            }
            keepListening = true;
            mTcpServerReady = false;
            if (mLobbyHostStartedAt < 0) mLobbyHostStartedAt = SystemClock.elapsedRealtime();
            cancelBalancedCheckInTimeoutLocked();
            if (!mResumingPeerRound) {
                mStartAnnounced = false;
                mScheduledStart = -1;
                mScheduledDuration = 0;
                mRoundToken = null;
                mRoundEndDelivered = false;
                mBossHunterCount = -1;
                Globals.getInstance().mBossHunterCount = -1;
            }
            mServerThread = new Thread(this::runTcpServer, "SimpleCoil TCP server");
            mServerThread.start();
        }
    }

    /** Reopen only the control channel after the playing phone host leaves. */
    void resumePeerRound(long roundID, long startAt, long endAt, String token) {
        synchronized (mServerStateLock) {
            if (!isValidRoundToken(token) || startAt < 0 || roundID <= 0 || keepListening) return;
            mResumingPeerRound = true;
            mIsDedicated = false;
            mStartAnnounced = true;
            mRoundToken = token;
            mRoundEndDelivered = false;
            mRoundSequence = roundID;
            mScheduledStart = startAt;
            mScheduledDuration = endAt > 0 ? Math.max(1, endAt - startAt) : 0;
            mRoundCooldownRecorded = false;
            mBossHunterCount = Globals.getInstance().mBossHunterCount;
            initializeRoundAnalyticsLocked(token, false);
        }
        startTcpServer();
    }

    private void runTcpServer() {
        ServerSocket ss = null;
        Socket pendingSocket = null;
        int clientID = 0;
        boolean startupReady = false;
        try {
            ss = new ServerSocket();
            synchronized (mServerStateLock) {
                if (!keepListening || mDestroyed)
                    return;
                mListenSocket = ss;
            }
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(TCP_SERVER_PORT));
            ss.setSoTimeout(1000);
            // A failed bind must not erase another server's active round state.
            // Once bound, this listener owns a fresh lobby: stopTcpServer() is
            // also used for non-destructive lifecycle shutdown, so its old
            // roster must not be allowed to appear in this new session.
            mDepartedScores.clear();
            if (mClientData == null)
                mClientData = new ConcurrentHashMap<>();
            else
                mClientData.clear();
            if (!mResumingPeerRound) {
                // Do not erase an active session's origin if opening this listener failed.
                synchronized (mServerStateLock) {
                    if (!keepListening || mDestroyed) return;
                    Globals.getInstance().mGpsOffset = null;
                    Globals.LocalGpsFix fix = Globals.getInstance().mLocalGpsFix;
                    if (!mIsDedicated && fix != null
                            && Globals.isFreshGpsFix(fix.elapsedMs, SystemClock.elapsedRealtime()))
                        Globals.getInstance().mGpsOffset = GpsOffset.create(fix.latitude, fix.longitude);
                }
                clearSharedRosterState();
                Globals.getInstance().mRoundRoster = null;
                Globals.getInstance().clearBalancedRoundState();
                cancelBalancedCheckInTimeout();
                clearPlayerSettingsForNewListener();
            }
            mResumingPeerRound = false;
            if (!keepListening)
                return;
            synchronized (mServerStateLock) {
                if (!keepListening || mDestroyed)
                    return;
                mTcpServerReady = true;
                startupReady = true;
            }
            relayConfiguration();
            sendBroadcast(new Intent(NetMsg.NETMSG_TCPSERVERREADY));
            Log.d(TAG, "TCP Server listening");
            while (keepListening) {
                try {
                    // Wait for new clients
                    pendingSocket = mRelaySockets.poll();
                    if (pendingSocket == null) pendingSocket = ss.accept();
                    if (!keepListening)
                        break;
                    ClientData client = new ClientData();
                    if (!client.initialize(pendingSocket, clientID + 1)) {
                        pendingSocket = null;
                        continue;
                    }
                    mClientDataSemaphore.acquire();
                    try {
                        synchronized (mServerStateLock) {
                            if (!keepListening || mDestroyed || mCancellationThread != null) {
                                client.close();
                                if (!keepListening || mDestroyed) break;
                                pendingSocket = null;
                                continue;
                            }
                            clientID++;
                            mClientData.put(clientID, client);
                            pendingSocket = null;
                            if (clientID == 1) {
                                mClientThread = new Thread(new ClientThread(), "SimpleCoil TCP clients");
                                mClientThread.start();
                            }
                        }
                    } finally {
                        mClientDataSemaphore.release();
                    }
                } catch (SocketTimeoutException e) {
                    // do nothing
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (keepListening)
                Log.e(TAG, "TCP listener failed", e);
        } catch (RuntimeException e) {
            // Globals' interruptible lock helpers throw when startup is cancelled.
            // Never let service shutdown become an uncaught background exception.
            if (keepListening)
                Log.e(TAG, "TCP server startup failed", e);
        } finally {
            closeSocket(pendingSocket);
            closeListener(ss);
            boolean notifyStartupFailure = false;
            synchronized (mServerStateLock) {
                if (mListenSocket == ss)
                    mListenSocket = null;
                if (Thread.currentThread() == mServerThread) {
                    notifyStartupFailure = !startupReady && keepListening && !mDestroyed;
                    mTcpServerReady = false;
                    keepListening = false;
                    stopGPSDataLocked();
                    mServerThread = null;
                }
            }
            if (notifyStartupFailure)
                sendBroadcast(new Intent(NetMsg.NETMSG_TCPSERVERFAILED));
            Log.d(TAG, "TCP Server done");
        }
    }

    boolean isTcpServerReady() {
        synchronized (mServerStateLock) {
            return keepListening && !mDestroyed && mTcpServerReady;
        }
    }

    private int clientIDFromPlayerID(byte playerID) {
        if (mClientData == null) return -1;
        for (Map.Entry<Integer, ClientData> entry : mClientData.entrySet()) {
            if (entry.getValue().mPlayerID == playerID) {
                return entry.getKey();
            }
        }
        return -1;
    }

    public void lockAccess() {
        try {
            mClientDataSemaphore.acquire();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
    }

    public void unlockAccess() {
        mClientDataSemaphore.release();
    }

    public ScoreData getScore(byte playerID) {
        int clientID = clientIDFromPlayerID(playerID);
        // The dedicated-host UI can render before the asynchronous listener has
        // initialized its client map. Treat that empty startup window like an
        // empty scoreboard instead of dereferencing a null map.
        Map<Integer, ClientData> clients = mClientData;
        ClientData client = clientID < 0 || clients == null ? null : clients.get(clientID);
        ScoreData scoreData = new ScoreData();
        if (client != null) {
            // These fields are volatile. The client monitor also guards socket
            // writes, which must never block the host UI's scoreboard reads.
            scoreData.points = client.points;
            scoreData.eliminated = client.eliminated;
            scoreData.shots = client.shots;
            scoreData.hits = client.hits;
            scoreData.playerIdentity = client.playerIdentity;
            scoreData.isConnected = client.out != null;
        } else {
            ScoreData departed = mDepartedScores.get(playerID);
            if (departed == null)
                return null;
            scoreData.points = departed.points;
            scoreData.eliminated = departed.eliminated;
            scoreData.shots = departed.shots;
            scoreData.hits = departed.hits;
            scoreData.playerName = departed.playerName;
            scoreData.playerIdentity = departed.playerIdentity;
        }
        return scoreData;
    }

    private boolean hasReachedScoreLimit(ClientData scoringPlayer) {
        Globals globals = Globals.getInstance();
        if (!mIsDedicated || globals.mCaptureTheFlag || globals.mInfectionMode
                || (globals.mGameLimit & Globals.GAME_LIMIT_SCORE) == 0
                || globals.mScoreLimit <= 0)
            return false;
        long score = scoringPlayer.points;
        if (globals.mGameMode != Globals.GAME_MODE_FFA) {
            score = 0;
            int team = scoringPlayer.getNetworkTeam();
            for (byte id = 1; id <= Globals.MAX_PLAYER_ID; id++) {
                if (globals.calcNetworkTeam(id) == team) {
                    ScoreData playerScore = getScore(id);
                    if (playerScore != null)
                        score += playerScore.points;
                }
            }
        }
        return score >= globals.mScoreLimit;
    }

    public class ScoreData {
        int points = 0;
        int eliminated = 0;
        int shots = 0;
        int hits = 0;
        boolean isConnected = false;
        // Retained when a player leaves and their name is removed from the lobby.
        String playerName = "";
        String playerIdentity = "";
    }

    private static final class RoundAnalytics {
        String identity;
        int playerID, priorKills, priorDeaths, kills, deaths, shots, hits;
        int killStreak, deathStreak, bestKillStreak, bestDeathStreak;
        long lastSequence;
        boolean complete, capable;

        void killed() {
            kills = Math.min(Globals.MAX_SCOREBOARD_VALUE, kills + 1);
            deathStreak = 0;
            killStreak = Math.min(Globals.MAX_SCOREBOARD_VALUE, killStreak + 1);
            bestKillStreak = Math.max(bestKillStreak, killStreak);
        }

        void died() {
            deaths = Math.min(Globals.MAX_SCOREBOARD_VALUE, deaths + 1);
            killStreak = 0;
            deathStreak = Math.min(Globals.MAX_SCOREBOARD_VALUE, deathStreak + 1);
            bestDeathStreak = Math.max(bestDeathStreak, deathStreak);
        }
    }

    private void initializeRoundAnalyticsLocked(String token, boolean complete) {
        if (token != null && token.equals(mAnalyticsToken)) return;
        mAnalyticsToken = token;
        mAnalyticsComplete = complete;
        mAnalyticsEndAt = -1;
        mRoundAnalytics.clear();
    }

    private RoundAnalytics analyticsLocked(ClientData client) {
        RoundAnalytics stats = analyticsLocked(client.playerIdentity, client.mPlayerID, client.priorKills, client.priorDeaths);
        if (stats != null) stats.capable |= client.analyticsCapable;
        return stats;
    }

    private RoundAnalytics localAnalyticsLocked() {
        RoundAnalytics stats = analyticsLocked(LiveJoin.identity(this), Globals.getInstance().mPlayerID,
                PlayerHistory.baselineKills(this, mRoundToken), PlayerHistory.baselineDeaths(this, mRoundToken));
        if (stats != null) stats.capable = true;
        return stats;
    }

    private RoundAnalytics analyticsLocked(String identity, int playerID, int priorKills, int priorDeaths) {
        if (!isValidRoundToken(mRoundToken) || !RoundRoster.validIdentity(identity)
                || playerID < 1 || !Globals.isValidPlayerID(playerID)) return null;
        if (!mRoundToken.equals(mAnalyticsToken)) initializeRoundAnalyticsLocked(mRoundToken, false);
        RoundAnalytics stats = mRoundAnalytics.get(identity);
        if (stats == null) {
            if (mRoundAnalytics.size() >= RoundRoster.HISTORY_LIMIT) return null;
            stats = new RoundAnalytics();
            stats.identity = identity;
            stats.priorKills = priorKills;
            stats.priorDeaths = priorDeaths;
            stats.complete = mAnalyticsComplete;
            RoundRoster roster = Globals.getInstance().mRoundRoster;
            RoundRoster.Member member = roster == null ? null : roster.person(identity);
            if (!mAnalyticsComplete && member != null) {
                stats.kills = member.kills;
                stats.deaths = member.deaths;
            }
            mRoundAnalytics.put(identity, stats);
        }
        stats.playerID = playerID;
        return stats;
    }

    private boolean analyticsRoundRunningLocked() {
        return keepListening && !mDestroyed && !mEndingGame
                && (mIsDedicated ? Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                : Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) && hasRoundStarted()
                && isValidRoundToken(mRoundToken);
    }

    /** Primary and paired secondary gun decrements share the host player's total. */
    public void reportLocalRoundShots(int count) {
        if (count < 1 || count > Globals.MAX_RELOAD_COUNT) return;
        synchronized (mServerStateLock) {
            if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING || !analyticsRoundRunningLocked()) return;
            RoundAnalytics stats = localAnalyticsLocked();
            if (stats != null) stats.shots = (int) Math.min(Globals.MAX_SCOREBOARD_VALUE, (long) stats.shots + count);
        }
    }

    /** Victim-side IR confirmation, not shooter-side OUT feedback. */
    public void reportLocalRoundHit(int attackerID) {
        synchronized (mServerStateLock) {
            if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING || !analyticsRoundRunningLocked()) return;
            RoundAnalytics victim = localAnalyticsLocked();
            RoundAnalytics attacker = findAnalyticsLocked(attackerID);
            if (opponentsLocked(victim, attacker)) {
                attacker.hits = Math.min(Globals.MAX_SCOREBOARD_VALUE, attacker.hits + 1);
                grantEnemyGPSRevealLocked((byte) attackerID, (byte) victim.playerID);
            }
        }
    }

    /** Called once for an accepted local death, before its local life advances. */
    public void reportLocalRoundDeath(int attackerID) {
        synchronized (mServerStateLock) {
            RoundAnalytics stats = localAnalyticsLocked();
            reportLocalRoundDeath(attackerID, stats == null ? -1 : stats.deaths);
        }
    }

    public void reportLocalRoundDeath(int attackerID, int lifeBefore) {
        synchronized (mServerStateLock) {
            if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING || !analyticsRoundRunningLocked()) return;
            RoundAnalytics victim = localAnalyticsLocked();
            RoundAnalytics attacker = findAnalyticsLocked(attackerID);
            if (victim != null && lifeBefore == victim.deaths) {
                victim.died();
                if (opponentsLocked(victim, attacker)) attacker.killed();
            }
        }
    }

    private RoundAnalytics findAnalyticsLocked(int id) {
        if (!mIsDedicated && id == Globals.getInstance().mPlayerID) return localAnalyticsLocked();
        if (mClientData != null) {
            ClientData client = mClientData.get(clientIDFromPlayerID((byte) id));
            if (client != null && !client.lobbyBenched) return analyticsLocked(client);
        }
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member member = roster == null ? null : roster.seat(id);
        return member == null || !member.active ? null : mRoundAnalytics.get(member.identity);
    }

    private boolean opponentsLocked(RoundAnalytics victim, RoundAnalytics attacker) {
        return victim != null && attacker != null && victim != attacker
                && (Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                || Globals.getInstance().calcNetworkTeam((byte) victim.playerID)
                != Globals.getInstance().calcNetworkTeam((byte) attacker.playerID));
    }

    private void freezeRoundReports() {
        synchronized (mServerStateLock) {
            long endedAt = mAnalyticsEndAt >= 0 ? mAnalyticsEndAt : SystemClock.elapsedRealtime();
            if (!isValidRoundToken(mRoundToken) || mScheduledStart < 0
                    || endedAt < mScheduledStart) return;
            if (!mIsDedicated) localAnalyticsLocked();
            if (mClientData != null) for (ClientData client : mClientData.values()) {
                analyticsLocked(client);
                if (!client.lobbyBenched && client.mPlayerID > 0
                        && (client.clientSocket == null || client.out == null || client.connectionFailed))
                    mAnalyticsComplete = false;
            }
            // A second end request must not change the first frozen result.
            if (!mCompletedRoundReports.isEmpty()
                    && mRoundToken.equals(mCompletedRoundReports.values().iterator().next().roundToken)) return;
            mCompletedRoundReports.clear();
            long duration = Math.min(7L * 24 * 60 * 60 * 1000,
                    Math.max(0, endedAt - mScheduledStart));
            boolean allCapable = true;
            for (RoundAnalytics stats : mRoundAnalytics.values()) allCapable &= stats.capable;
            for (RoundAnalytics stats : mRoundAnalytics.values()) {
                int before = com.simplecoil.protocol.RoundStatistics.skillIndex(stats.priorKills, stats.priorDeaths);
                int after = com.simplecoil.protocol.RoundStatistics.skillIndex(
                        Math.min(PlayerHistory.MAX_TOTAL, stats.priorKills + stats.kills),
                        Math.min(PlayerHistory.MAX_TOTAL, stats.priorDeaths + stats.deaths));
                mCompletedRoundReports.put(stats.identity, new RoundReport(mRoundToken, stats.playerID,
                        stats.kills, stats.deaths, stats.shots, stats.hits,
                        stats.bestKillStreak, stats.bestDeathStreak, before, after, duration,
                        stats.complete && mAnalyticsComplete && allCapable));
            }
        }
    }

    public RoundReport getCompletedRoundReport(String token) {
        synchronized (mServerStateLock) {
            RoundReport report = mCompletedRoundReports.get(LiveJoin.identity(this));
            return report != null && report.roundToken.equals(token) ? report : null;
        }
    }

    /** Freeze before the local activity clears the active round and its token. */
    public RoundReport freezeCompletedRoundReport(String token) {
        synchronized (mServerStateLock) {
            if (token == null || !token.equals(mRoundToken)) return getCompletedRoundReport(token);
            freezeRoundReports();
            return getCompletedRoundReport(token);
        }
    }

    private boolean processScopedTelemetryLocked(JSONObject frame, ClientData client) throws JSONException {
        if (!frame.has(JSON_ROUND_TOKEN) && !frame.has(JSON_TELEMETRY_GENERATION)
                && !frame.has(JSON_TELEMETRY_LIFE) && !frame.has(JSON_TELEMETRY_SEQUENCE)
                && !frame.has(JSON_TELEMETRY_TOTAL)) return false;
        Object token = frame.get(JSON_ROUND_TOKEN);
        Object rawEvent = frame.get(JSON_TELEMETRY);
        int generation = TcpJson.getInt(frame, JSON_TELEMETRY_GENERATION);
        int life = TcpJson.getInt(frame, JSON_TELEMETRY_LIFE);
        long sequence = TcpJson.getLong(frame, JSON_TELEMETRY_SEQUENCE);
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member member = roster == null ? null : roster.seat(client.mPlayerID);
        if (!(token instanceof String) || !(rawEvent instanceof String)
                || !analyticsRoundRunningLocked() || !mRoundToken.equals(token)
                || member == null || !member.active || !member.identity.equals(client.playerIdentity)
                || member.generation != generation || life < 0 || sequence < 1) return true;
        RoundAnalytics reporter = analyticsLocked(client);
        if (reporter == null || sequence <= reporter.lastSequence) return true;
        String event = (String) rawEvent;
        if (JSON_TELEMETRY_SHOT.equals(event)) {
            int total = TcpJson.getInt(frame, JSON_TELEMETRY_TOTAL);
            int count = TcpJson.getInt(frame, JSON_TELEMETRY_COUNT);
            if (total < 0 || total > Globals.MAX_SCOREBOARD_VALUE
                    || count < 1 || count > Globals.MAX_RELOAD_COUNT
                    || life > reporter.deaths) return true;
            acceptTelemetrySequenceLocked(reporter, sequence);
            reporter.shots = Math.max(reporter.shots, total);
            client.shots = reporter.shots;
        } else if (JSON_TELEMETRY_HIT.equals(event)
                || JSON_TELEMETRY_ELIMINATION.equals(event)) {
            int attackerID = TcpJson.getInt(frame, JSON_TELEMETRY_ATTACKER);
            if (life != reporter.deaths || client.awaitingRespawn
                    || attackerID < 0 || !Globals.isValidPlayerID(attackerID)) return true;
            int attackerGeneration = attackerID == 0 ? -1
                    : TcpJson.getInt(frame, JSON_TELEMETRY_ATTACKER_GENERATION);
            if (attackerID > 0 && (attackerGeneration < 0 || attackerGeneration > 255)) return true;
            RoundRoster.Member source = roster.seat(attackerID);
            RoundAnalytics attacker = findAnalyticsLocked(attackerID);
            if (attackerID > 0 && (source == null || !source.active
                    || source.generation != attackerGeneration || attacker == null
                    || !source.identity.equals(attacker.identity))) {
                acceptTelemetrySequenceLocked(reporter, sequence);
                mAnalyticsComplete = false;
                if (JSON_TELEMETRY_ELIMINATION.equals(event) && recordClientEliminationLocked(client, 0))
                    sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                return true;
            }
            if (!opponentsLocked(reporter, attacker)
                    && !(attackerID == 0 && JSON_TELEMETRY_ELIMINATION.equals(event))) return true;
            acceptTelemetrySequenceLocked(reporter, sequence);
            if (JSON_TELEMETRY_ELIMINATION.equals(event)) {
                recordClientEliminationLocked(client, attackerID);
            } else {
                attacker.hits = Math.min(Globals.MAX_SCOREBOARD_VALUE, attacker.hits + 1);
                ClientData shooter = mClientData.get(clientIDFromPlayerID((byte) attackerID));
                if (shooter != null) shooter.hits = attacker.hits;
                grantEnemyGPSRevealLocked((byte) attackerID, client.mPlayerID);
            }
        } else if (JSON_TELEMETRY_GRENADE_HIT.equals(event)) {
            int grenadeID = TcpJson.getInt(frame, JSON_TELEMETRY_GRENADE_ID);
            if (life != reporter.deaths || client.awaitingRespawn
                    || grenadeID < 1 || !Globals.isValidGrenadeID(grenadeID)) return true;
            // Grenade damage belongs in combat history, not gun accuracy.
            acceptTelemetrySequenceLocked(reporter, sequence);
        } else return true;
        // Ammo decrements can arrive many times per second from both guns.
        // Post-round bookkeeping must not rebuild the host UI per bullet.
        if (!JSON_TELEMETRY_SHOT.equals(event))
            sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
        return true;
    }

    private void acceptTelemetrySequenceLocked(RoundAnalytics reporter, long sequence) {
        if (sequence != reporter.lastSequence + 1) mAnalyticsComplete = false;
        reporter.capable = true;
        reporter.lastSequence = sequence;
    }

    private boolean recordClientEliminationLocked(ClientData victim, int attackerID) {
        if (victim.awaitingRespawn) return false;
        RoundAnalytics victimStats = analyticsLocked(victim);
        RoundAnalytics attackerStats = findAnalyticsLocked(attackerID);
        ClientData scoringPlayer = mClientData.get(clientIDFromPlayerID((byte) attackerID));
        if (attackerID != 0 && (attackerID == victim.mPlayerID || attackerID < 1
                || !Globals.isValidPlayerID(attackerID)
                || scoringPlayer == null && (mIsDedicated || attackerID != Globals.getInstance().mPlayerID)
                || scoringPlayer != null && scoringPlayer.lobbyBenched
                || Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA
                && Globals.getInstance().calcNetworkTeam((byte) attackerID) == victim.getNetworkTeam())) return false;
        if (mIsDedicated) victim.awaitingRespawn = true;
        victim.eliminated = Math.min(Globals.MAX_SCOREBOARD_VALUE, victim.eliminated + 1);
        if (scoringPlayer != null) scoringPlayer.points = Math.min(Globals.MAX_SCOREBOARD_VALUE, scoringPlayer.points + 1);
        if (victimStats != null) {
            victimStats.died();
            if (attackerStats != null) attackerStats.killed();
        }
        clearEnemyGPSRevealsForPlayerLocked(victim.mPlayerID);
        clearEnemyGPSRevealsForPlayerLocked((byte) attackerID);
        RoundRoster roster = Globals.getInstance().mRoundRoster;
        RoundRoster.Member member = roster == null ? null : roster.seat(victim.mPlayerID);
        if (member != null && roster.token.equals(mRoundToken)) {
            int life = Math.max(member.deaths, victim.eliminated);
            roster.update(member.id, member.generation, member.kills, life, member.captures, member.infected);
            RoundRoster.Member attacker = roster.seat(attackerID);
            if (attacker != null && attackerStats != null)
                roster.update(attacker.id, attacker.generation, attackerStats.kills, attacker.deaths,
                        attacker.captures, attacker.infected);
            Globals.getInstance().recordPowerupRuntime(roster.token, member.id,
                    member.generation, life, Globals.GAME_STATE_ELIMINATED, 0, false);
            if (Globals.getInstance().mPowerupQrRequired >= Powerups.MIN_REQUIRED) publishPowerupStateLocked(null);
        }
        // Peer UDP already delivers its own OUT/team confirmations.
        if (mIsDedicated && attackerID > 0) {
            sendTCPMessageID(TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_ELIMINATED + victim.mPlayerID,
                    (byte) attackerID, true);
            if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA)
                sendTCPMessageTeam(TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_TEAMELIMINATED,
                        (byte) attackerID, false, true);
        }
        if (scoringPlayer != null && hasReachedScoreLimit(scoringPlayer)) endGame();
        return true;
    }

    private class ClientData {
        private volatile String playerIdentity = java.util.UUID.randomUUID().toString();
        private volatile Socket clientSocket = null;
        private int clientID = -1;
        private volatile byte mPlayerID = 0;
        private int noReadCount = 0;
        private InputStream is = null;
        private OutputStream os = null;
        private DataInputStream in = null;
        private TcpMessageReader messageReader = new TcpMessageReader();
        private volatile DataOutputStream out = null;
        private volatile boolean connectionFailed;
        private volatile boolean clockSynchronized;
        private boolean initialGameInfoSent;
        private volatile boolean lobbyReady = true;
        private volatile boolean lobbyBenched;
        private InetAddress lobbyAddress;
        // A ready acknowledgement needs the full initial calibration, or a
        // fresh probe confirming a retained offset for this clock epoch.
        private int clockSamples;
        private long lastClockRequestAt = -1;
        private long idleTick;
        private Queue<String> messageQueue;
        private volatile int points = 0;
        private volatile int eliminated = 0;
        private volatile int shots = 0;
        private volatile int hits = 0;
        private volatile int priorKills;
        private volatile int priorDeaths;
        private String historyRoundApplied;
        // Dedicated-host state: only a server-observed death may be revived.
        private volatile boolean awaitingRespawn;
        private volatile boolean analyticsCapable;
        private final GpsDelta.Delivery gpsDelivery = new GpsDelta.Delivery();

        private int getNetworkTeam() {
            // The host can change the game mode after players have joined the lobby.
            return Globals.getInstance().calcNetworkTeam(mPlayerID);
        }

        public synchronized boolean initialize(Socket s, int cID) {
            connectionGeneration++;
            connectionFailed = false;
            closeAfterWrites = false;
            clientSocket = s;
            mClientSockets.add(s);
            clientID = cID;
            noReadCount = 0;
            clockSynchronized = false;
            initialGameInfoSent = false;
            clockSamples = 0;
            lastClockRequestAt = -1;
            idleTick = 0;
            messageReader = new TcpMessageReader();
            if (messageQueue == null)
                messageQueue = new LinkedList<>();
            try {
                // Gameplay frames are short and latency-sensitive.  Buffer the UTF framing into
                // one write while disabling Nagle's delay for immediate per-player delivery.
                clientSocket.setTcpNoDelay(true);
                is = clientSocket.getInputStream();
                in = new DataInputStream(is);
                os = clientSocket.getOutputStream();
                out = new DataOutputStream(new BufferedOutputStream(os));
                return true;
            } catch (IOException e) {
                e.printStackTrace();
                close();
                connectionFailed = true;
                return false;
            }
        }

        // Reconnect can have up to 128 retained frames. Reuse their tokens
        // one at a time rather than loading the entire history into the
        // byte-limited queue for new writes.
        private final Queue<String> replay = new LinkedList<>();
        private final Queue<OutboundMessage> outbound = new LinkedList<>();

        private boolean hasPendingWritesLocked() {
            return !replay.isEmpty() || !outbound.isEmpty();
        }

        private int outboundBytes;
        private Thread writeWorker;
        private boolean writing;
        private boolean closeAfterWrites;
        private long connectionGeneration;

        private final class OutboundMessage {
            final String message;
            final String reliableToken;
            final boolean clockReply;
            final boolean terminal;
            final StartDelivery startDelivery;
            final AtomicInteger completed = new AtomicInteger();
            final int bytes;
            final Socket socket;
            final DataOutputStream output;
            final long generation;
            final byte playerID;
            final String identity;

            OutboundMessage(String message, String reliableToken, boolean clockReply,
                            boolean terminal, int bytes, StartDelivery startDelivery) {
                this.message = message;
                this.reliableToken = reliableToken;
                this.clockReply = clockReply;
                this.terminal = terminal;
                this.startDelivery = startDelivery;
                this.bytes = bytes;
                socket = clientSocket;
                output = out;
                generation = connectionGeneration;
                playerID = mPlayerID;
                identity = playerIdentity;
            }

            void finish(boolean success, boolean defer) {
                if (startDelivery == null || !completed.compareAndSet(0, 1)) return;
                if (defer) mShutdownHandler.post(() -> startDelivery.complete(success));
                else startDelivery.complete(success);
            }
        }

        private void sendStartMessage(String message, StartDelivery delivery) {
            if (!enqueue(message, false, false, false, delivery))
                mShutdownHandler.post(() -> delivery.complete(false));
        }

        public boolean sendTCPMessage(final String message) { return sendTCPMessage(message, false); }

        private boolean sendClockReply(JSONObject reply) {
            return enqueue(reply.toString(), false, true, false, null);
        }

        public boolean sendTCPMessage(final String message, boolean queueFailed) {
            return enqueue(message, queueFailed, false, false, null);
        }

        private void sendTCPMessageAndClose(String message) {
            enqueue(message, false, false, true, null);
        }

        /** Only enqueue under shared roster locks; native writes belong to this client's worker. */
        private boolean enqueue(String message, boolean reliable, boolean clockReply,
                                boolean terminal, StartDelivery startDelivery) {
            Socket retired = null;
            boolean accepted = false;
            synchronized (this) {
                String token = reliable ? queueMessage(message) : null;
                if (out == null || clientSocket == null || closeAfterWrites || !keepListening)
                    return false;
                int bytes = modifiedUtfBytes(message);
                if (clockReply && bytes >= 0) bytes += 128; // Writer adds the epoch and current timestamp.
                if (bytes < 0 || replay.size() + outbound.size() >= MAX_PENDING_CLIENT_WRITES
                        || bytes > MAX_PENDING_CLIENT_WRITE_BYTES - outboundBytes) {
                    Log.w(TAG, "Retiring slow TCP client with a full outbound queue: " + clientID);
                    retired = detachLocked(true);
                } else {
                    OutboundMessage pending = new OutboundMessage(message, token, clockReply, terminal, bytes, startDelivery);
                    outbound.offer(pending);
                    outboundBytes += bytes;
                    closeAfterWrites = terminal;
                    if (writeWorker != null || startWriterLocked()) {
                        accepted = true;
                        notifyAll();
                    } else {
                        retired = detachLocked(true);
                        // The queued frame owns completion even though no worker could start.
                        accepted = startDelivery != null;
                    }
                }
            }
            closeSocket(retired);
            return accepted;
        }

        private boolean startWriterLocked() {
            if (!mClientWriterSlots.tryAcquire()) return false;
            Thread worker = new Thread(this::writeMessages, "SimpleCoil TCP writer " + clientID);
            worker.setDaemon(true);
            writeWorker = worker;
            mClientWriters.add(worker);
            try {
                worker.start();
                return true;
            } catch (RuntimeException failure) {
                writeWorker = null;
                mClientWriters.remove(worker);
                mClientWriterSlots.release();
                Log.w(TAG, "Could not start TCP client writer", failure);
                return false;
            }
        }

        private boolean isCurrentLocked(OutboundMessage message) {
            Map<Integer, ClientData> clients = mClientData;
            return keepListening && clientSocket == message.socket && out == message.output
                    && connectionGeneration == message.generation
                    && (message.playerID == 0 || mPlayerID == message.playerID
                    && playerIdentity.equals(message.identity))
                    && (closeAfterWrites || clients != null && clients.get(clientID) == this);
        }

        private void writeMessages() {
            try {
                while (true) {
                    OutboundMessage pending;
                    synchronized (this) {
                        if (!hasPendingWritesLocked() && clientSocket != null && keepListening) {
                            writing = false;
                            notifyAll();
                            wait(CLIENT_WRITER_IDLE_MS);
                        }
                        String retained = replay.poll();
                        if (retained != null) {
                            pending = new OutboundMessage(retained, retained, false, false, 0, null);
                        } else {
                            pending = outbound.poll();
                            if (pending == null) return;
                            outboundBytes -= pending.bytes;
                        }
                        if (!isCurrentLocked(pending)) {
                            pending.finish(false, true);
                            continue;
                        }
                        writing = true;
                    }
                    String message = pending.message;
                    SocketWriteDeadline deadline = new SocketWriteDeadline(pending.socket);
                    ScheduledFuture<?> timeout = null;
                    try {
                        if (pending.clockReply) {
                            JSONObject reply = new JSONObject(message)
                                    .put(JSON_CLOCK_SEND, SystemClock.elapsedRealtime())
                                    .put(JSON_CLOCK_EPOCH, mClockEpoch);
                            message = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + reply;
                        }
                        timeout = mWriteWatchdog.schedule(deadline, CLIENT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        // Never hold a client monitor, roster semaphore, or host-state lock here.
                        pending.output.writeUTF(message);
                        pending.output.flush();
                        if (!deadline.complete()) throw new SocketTimeoutException("TCP client write exceeded its deadline");
                        Socket retired = null;
                        boolean delivered;
                        synchronized (this) {
                            delivered = isCurrentLocked(pending);
                            if (delivered) {
                                if (pending.reliableToken != null) removeQueuedMessage(pending.reliableToken);
                                if (pending.terminal) retired = detachLocked(true);
                            }
                            writing = false;
                            notifyAll();
                        }
                        closeSocket(retired);
                        pending.finish(delivered, false);
                        if (BuildConfig.DEBUG && !message.equals(TCP_SERVER_PING))
                            Log.i(TAG, "sent(" + clientID + "): " + message);
                    } catch (IOException | JSONException | RuntimeException failure) {
                        Socket retired = null;
                        synchronized (this) {
                            // An old stream failing after rejoin must never retire its replacement.
                            if (clientSocket == pending.socket && connectionGeneration == pending.generation)
                                retired = detachLocked(true);
                            writing = false;
                            notifyAll();
                        }
                        closeSocket(retired);
                        pending.finish(false, false);
                        Log.w(TAG, "TCP client write failed: " + clientID, failure);
                    } finally {
                        deadline.complete();
                        if (timeout != null) timeout.cancel(false);
                    }
                }
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } finally {
                mClientWriters.remove(Thread.currentThread());
                mClientWriterSlots.release();
                Socket retired = null;
                synchronized (this) {
                    if (writeWorker == Thread.currentThread()) {
                        writeWorker = null;
                        writing = false;
                        // Enqueue can race the idle worker's exit. Transfer its pending work.
                        if (hasPendingWritesLocked() && clientSocket != null && keepListening
                                && !startWriterLocked()) retired = detachLocked(true);
                        notifyAll();
                    }
                }
                closeSocket(retired);
            }
        }

        private String queueMessage(String message) {
            if (messageQueue == null) messageQueue = new LinkedList<>();
            while (messageQueue.size() >= MAX_QUEUED_CLIENT_EVENTS) messageQueue.poll();
            // Identity distinguishes repeated equal events when old bounded entries were evicted.
            String token = new String(message);
            messageQueue.offer(token);
            return token;
        }

        private void removeQueuedMessage(String token) {
            if (messageQueue == null) return;
            Iterator<String> events = messageQueue.iterator();
            while (events.hasNext()) {
                if (events.next() == token) { events.remove();return; }
            }
        }

        private Socket detachLocked(boolean failed) {
            Socket socket = clientSocket;
            if (socket != null) mClientSockets.remove(socket);
            connectionGeneration++;
            clientSocket = null;
            in = null;
            is = null;
            out = null;
            os = null;
            for (OutboundMessage pending : outbound) pending.finish(false, true);
            replay.clear();
            outbound.clear();
            outboundBytes = 0;
            closeAfterWrites = false;
            connectionFailed = failed;
            notifyAll();
            return socket;
        }

        public void close() {
            Socket retired;
            synchronized (this) { retired = detachLocked(false); }
            // Closing the native socket cancels an in-flight write. Closing its
            // BufferedOutputStream would flush under the caller's roster lock.
            closeSocket(retired);
        }

        public void rejoin(Socket socket) {
            close();
            Socket retired = null;
            synchronized (this) {
                if (!initialize(socket, clientID) || !keepListening || messageQueue.isEmpty()) return;
                replay.addAll(messageQueue);
                if (writeWorker == null && !startWriterLocked()) retired = detachLocked(true);
                else notifyAll();
            }
            closeSocket(retired);
        }
    }

    private class ClientThread implements Runnable {
        public void run() {
            try {
                runSession();
            } catch (RuntimeException e) {
                if (keepListening)
                    Log.e(TAG, "TCP client handler failed", e);
                stopTcpServer();
            } finally {
                if (mClientData != null) {
                    for (ClientData client : mClientData.values())
                        client.close();
                }
                synchronized (mServerStateLock) {
                    if (mClientThread == Thread.currentThread())
                        mClientThread = null;
                }
            }
        }

        private void runSession() {
            Log.i(TAG, "Running TCP listening server for clients");
            if (Globals.getInstance().mUseGPS) {
                sendGPSData();
            }
            //receive a message
            while (keepListening) {
                try {
                    mClientDataSemaphore.acquire();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    stopTcpServer();
                    return;
                }
                long startTime = SystemClock.elapsedRealtime();
                try {
                    if (!keepListening)
                        return;
                    for (Map.Entry<Integer, ClientData> entry : mClientData.entrySet()) {
                        if (!isClientTaskActive())
                            break;
                        try {
                            if (entry.getValue().connectionFailed) {
                                // Writes happen on sender threads. Let this loop update
                                // lobby membership (or preserve the player for rejoin)
                                // under the same lock used for read-side disconnects.
                                removeClient(entry.getValue(), entry.getKey(), false);
                                break;
                            }
                            String message = entry.getValue().in == null ? null
                                    : entry.getValue().messageReader.poll(entry.getValue().in);
                            if (message != null) {
                                entry.getValue().noReadCount = 0;
                                entry.getValue().idleTick = SystemClock.elapsedRealtime();
                                if (!message.equals(TcpClient.TCP_CLIENT_PONG)) {
                                    if (BuildConfig.DEBUG)
                                        Log.i(TAG, "received: '" + message + "' from "
                                                + entry.getValue().clientID);
                                    if (message.startsWith(TCPMESSAGE_PREFIX)) {
                                        if (message.startsWith(TCPPREFIX_JSON, TCPMESSAGE_PREFIX.length())) {
                                            // Handle JSON Data
                                            message = message.substring(TCPMESSAGE_PREFIX.length() + TCPPREFIX_JSON.length());
                                            parsePlayerInfo(message, entry.getValue());
                                            // Service every client once per pass. A busy early
                                            // client must not starve later players' clock sync,
                                            // GPS updates, or heartbeats in a large lobby.
                                            continue;
                                        } else if (message.startsWith(TCPPREFIX_MESG, TCPMESSAGE_PREFIX.length())) {
                                            // Handle messages
                                            message = message.substring(TCPMESSAGE_PREFIX.length() + TCPPREFIX_MESG.length());
                                            if (entry.getValue().mPlayerID <= 0
                                                    || !Globals.isValidPlayerID(entry.getValue().mPlayerID)) {
                                                // A socket is not a player until registration succeeds.
                                                // Its departure must not end an existing players' round.
                                                if (message.equals(NetMsg.NETMSG_LEAVE)
                                                        || message.equals(NetMsg.NETMSG_QUIT))
                                                    removeClient(entry.getValue(), entry.getKey(), true);
                                                Log.w(TAG, "Ignoring game control from an unregistered connection");
                                                continue;
                                            }
                                            if (message.equals(NetMsg.NETMSG_LEAVE)
                                                    || message.equals(NetMsg.NETMSG_QUIT)) {
                                                // Tournament clients can exit, but never use a
                                                // departure packet to end the host's round.
                                                boolean endsRoundWhenLastPlayer = message.equals(NetMsg.NETMSG_LEAVE)
                                                        && !entry.getValue().lobbyBenched
                                                        && !Globals.getInstance().mTournamentMode;
                                                removeClient(entry.getValue(), entry.getKey(), true,
                                                        endsRoundWhenLastPlayer ? NetMsg.NETMSG_LEAVE : NetMsg.NETMSG_QUIT);
                                                if (endsRoundWhenLastPlayer && mClientData.size() <= 1
                                                        && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                                                    endGame();
                                                break;
                                            } else if (entry.getValue().lobbyBenched) {
                                                continue;
                                            } else if (message.startsWith(NetMsg.NETMSG_ELIMINATED)) {
                                                if (entry.getValue().analyticsCapable) {
                                                    Log.w(TAG, "Ignoring unscoped elimination from an analytics-capable phone");
                                                    continue;
                                                }
                                                if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                                                        || !hasRoundStarted()
                                                        || entry.getValue().mPlayerID <= 0
                                                        || !Globals.isValidPlayerID(entry.getValue().mPlayerID)) {
                                                    Log.w(TAG, "Ignoring elimination outside an active, registered game");
                                                    continue;
                                                }
                                                // A player was eliminated
                                                message = message.substring(NetMsg.NETMSG_ELIMINATED.length());
                                                final int rawPlayerID;
                                                try {
                                                    rawPlayerID = Integer.parseInt(message);
                                                } catch (NumberFormatException e) {
                                                    Log.w(TAG, "Ignoring malformed elimination player ID");
                                                    continue;
                                                }
                                                if (!Globals.isValidPlayerID(rawPlayerID) || rawPlayerID <= 0) {
                                                    Log.w(TAG, "Ignoring elimination with invalid player ID " + rawPlayerID);
                                                    continue;
                                                }
                                                byte id = (byte) rawPlayerID;
                                                ClientData scoringPlayer = mClientData.get(clientIDFromPlayerID(id));
                                                if (scoringPlayer == null || scoringPlayer.lobbyBenched
                                                        || id == entry.getValue().mPlayerID
                                                        || (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA
                                                        && scoringPlayer.getNetworkTeam() == entry.getValue().getNetworkTeam())) {
                                                    Log.w(TAG, "Ignoring invalid elimination report from player " + entry.getValue().mPlayerID);
                                                    continue;
                                                }
                                                if (mIsDedicated) {
                                                    synchronized (entry.getValue()) {
                                                        // A TCP reconnect or replay must not grant another
                                                        // kill while this player is still dead.
                                                        if (entry.getValue().awaitingRespawn) {
                                                            Log.w(TAG, "Ignoring duplicate elimination report from player "
                                                                    + entry.getValue().mPlayerID);
                                                            continue;
                                                        }
                                                        entry.getValue().awaitingRespawn = true;
                                                    }
                                                }
                                                // Keep server-created scoreboards within the same
                                                // range clients accept. A bad or repeated event must
                                                // not wrap an int negative and disconnect every peer.
                                                entry.getValue().eliminated = Math.min(Globals.MAX_SCOREBOARD_VALUE,
                                                        entry.getValue().eliminated + 1);
                                                scoringPlayer.points = Math.min(Globals.MAX_SCOREBOARD_VALUE,
                                                        scoringPlayer.points + 1);
                                                synchronized (mServerStateLock) {
                                                    RoundAnalytics victimStats = analyticsLocked(entry.getValue());
                                                    RoundAnalytics killerStats = analyticsLocked(scoringPlayer);
                                                    if (victimStats != null && killerStats != null) {
                                                        victimStats.died();
                                                        killerStats.killed();
                                                    }
                                                    // Do not leak an opponent's last location into a
                                                    // respawn: a death ends every reveal involving either
                                                    // player without waiting for the normal 10-second expiry.
                                                    clearEnemyGPSRevealsForPlayerLocked(entry.getValue().mPlayerID);
                                                    clearEnemyGPSRevealsForPlayerLocked(id);
                                                    RoundRoster roster = Globals.getInstance().mRoundRoster;
                                                    RoundRoster.Member member = roster == null ? null
                                                            : roster.seat(entry.getValue().mPlayerID);
                                                    if (member != null && roster.token.equals(mRoundToken)) {
                                                        int life = Math.max(member.deaths, entry.getValue().eliminated);
                                                        roster.update(member.id, member.generation, member.kills, life,
                                                                member.captures, member.infected);
                                                        Globals.getInstance().recordPowerupRuntime(roster.token, member.id,
                                                                member.generation, life, Globals.GAME_STATE_ELIMINATED, 0, false);
                                                        if (Globals.getInstance().mPowerupQrRequired >= Powerups.MIN_REQUIRED)
                                                            publishPowerupStateLocked(null);
                                                    }
                                                }
                                                sendTCPMessageID(TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_ELIMINATED + entry.getValue().mPlayerID, id, true);
                                                if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
                                                    // Send a message to all teammates about the score increase
                                                    sendTCPMessageTeam(TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_TEAMELIMINATED, id, false, true);
                                                }
                                                sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                                                if (hasReachedScoreLimit(scoringPlayer))
                                                    endGame();
                                            } else if (message.equals(NetMsg.NETMSG_RESPAWNREQUEST)) {
                                                // A QR checkpoint is a team-game convenience. The server
                                                // still verifies that this exact registered player is dead.
                                                if (!mIsDedicated || !Globals.getInstance().mRespawnQrEnabled
                                                        || Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                                                        || !isDedicatedRespawnRoundRunning()) {
                                                    Log.w(TAG, "Ignoring respawn request outside a dedicated team round");
                                                    continue;
                                                }
                                                if (clearAwaitingRespawn(entry.getValue())) {
                                                    if (sendTCPMessageID(TCPMESSAGE_PREFIX + TCPPREFIX_MESG
                                                            + NetMsg.NETMSG_RESPAWNGRANTED,
                                                            entry.getValue().mPlayerID, true)) {
                                                        sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                                                    } else {
                                                        synchronized (entry.getValue()) {
                                                            entry.getValue().awaitingRespawn = true;
                                                        }
                                                        Log.w(TAG, "Unable to queue respawn grant for player "
                                                                + entry.getValue().mPlayerID);
                                                    }
                                                } else {
                                                    Log.w(TAG, "Ignoring respawn request from a player who is not waiting");
                                                }
                                            } else if (message.equals(NetMsg.NETMSG_RESPAWNCOMPLETE)) {
                                                // The local three-minute fallback has already revived the
                                                // player; clear only the matching pending death on the host.
                                                if (mIsDedicated && isDedicatedRespawnRoundRunning()
                                                        && clearAwaitingRespawn(entry.getValue()))
                                                    sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                                            } else if (message.equals(NetMsg.NETMSG_PLAYERDATAREQUEST)) {
                                                sendPlayerData(entry.getValue().mPlayerID);
                                            } else if (message.equals(NetMsg.NETMSG_STARTGAME)) {
                                                if (Globals.getInstance().mOnlyServerSettings
                                                        || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                                                    Log.w(TAG, "Ignoring disallowed or duplicate game-start request");
                                                } else {
                                                    if (!startGame() && !arePlayerClocksSynchronized())
                                                        entry.getValue().sendTCPMessage(TCPMESSAGE_PREFIX + TCPPREFIX_MESG
                                                                + NetMsg.NETMSG_CLOCKSYNCWAITING);
                                                }
                                            } else if (message.equals(NetMsg.NETMSG_ENDGAME)) {
                                                // Manual requests must carry this round's nonce and
                                                // pass the two-distinct-player vote path. Timers and
                                                // scoring are ended by the host's own rules.
                                                Log.w(TAG, "Ignoring unscoped player ENDGAME request");
                                            }
                                        } else {
                                            Log.d(TAG, "unknown tcp message received");
                                        }
                                    } else if (message.startsWith(NetMsg.MESSAGE_PREFIX)) {
                                        entry.getValue().sendTCPMessageAndClose(NetMsg.NETMSG_VERSIONERROR);
                                        break;
                                    }
                                }
                            } else {
                                // Faster clock sampling must not speed up ping/disconnect timeouts.
                                long now = SystemClock.elapsedRealtime();
                                int readWait = mIsDedicated ? TCP_DEDICATED_READ_WAIT_MS : TCP_READ_WAIT_MS;
                                if (now - entry.getValue().idleTick < readWait)
                                    continue;
                                entry.getValue().idleTick = now;
                                entry.getValue().noReadCount++;
                                if (entry.getValue().out != null && entry.getValue().noReadCount >= 35) {
                                    Log.d(TAG, "no reply so dropping client " + entry.getValue().clientID);
                                    removeClient(entry.getValue(), entry.getKey(), false);
                                    break;
                                } else if (entry.getValue().noReadCount == 10 || entry.getValue().noReadCount == 20) {
                                    entry.getValue().sendTCPMessage(TCP_SERVER_PING);
                                }
                            }
                        } catch (IOException e) {
                            e.printStackTrace();
                            removeClient(entry.getValue(), entry.getKey(), false);
                            break;
                        } catch (RuntimeException e) {
                            if (Thread.currentThread().isInterrupted())
                                throw e;
                            Log.e(TAG, "Invalid TCP data from client " + entry.getValue().clientID, e);
                            removeClient(entry.getValue(), entry.getKey(), false);
                            break;
                        }
                    }
                } finally {
                    mClientDataSemaphore.release();
                }
                int readWait = mIsDedicated ? TCP_DEDICATED_READ_WAIT_MS : TCP_READ_WAIT_MS;
                if (SystemClock.elapsedRealtime() < mClockSamplingUntil)
                    readWait = CLOCK_READ_WAIT_MS;
                long sleepTime = readWait - (SystemClock.elapsedRealtime() - startTime);
                sleep(sleepTime);
            }
        }

        private void sendGrenadePairings(boolean getSemaphore) {
            if (getSemaphore)
                Globals.getmGrenadePairingsSemaphore();
            try {
                JSONArray grenadePairings = new JSONArray();
                for (int index = 1; index < Globals.MAX_GRENADE_IDS; index++) {
                    if (Globals.getInstance().mGrenadePairings[index] != Globals.INVALID_PLAYER_ID) {
                        JSONObject grenadePairing = new JSONObject();
                        grenadePairing.put(JSON_PLAYERID, Globals.getInstance().mGrenadePairings[index]);
                        grenadePairing.put(JSON_PAIRED_GRENADE_ID, index);
                        grenadePairings.put(grenadePairing);
                    }
                }
                if (getSemaphore)
                    Globals.getInstance().mGrenadePairingsSemaphore.release();
                getSemaphore = false; // don't release the semaphore in the exception clause if we fail after this point
                // Send empty updates too.  Otherwise a client can keep a pairing from a
                // previous round after the server has cleared it.
                JSONObject data = new JSONObject();
                data.put(JSON_GRENADE_PAIRINGS, grenadePairings);
                String message = TCPMESSAGE_PREFIX + TCPPREFIX_JSON + data.toString();
                sendTCPMessageAll(message);
            } catch (JSONException e) {
                if (getSemaphore)
                    Globals.getInstance().mGrenadePairingsSemaphore.release();
                e.printStackTrace();
            }
        }

        private void parsePlayerInfo(String message, ClientData client) {
            final long receivedAt = SystemClock.elapsedRealtime();
            JSONObject player;
            try {
                player = TcpJson.parseObject(message);
            } catch (JSONException e) {
                e.printStackTrace();
                return;
            }
            if (player.has(JSON_POWERUP_SCAN)) {
                try {
                    Object token = player.get(JSON_ROUND_TOKEN);
                    if (!(token instanceof String)) return;
                    requestPowerupLocked(client, TcpJson.getInt(player, JSON_POWERUP_SCAN),
                            TcpJson.getInt(player, JSON_POWERUP_LIFE), (String) token);
                } catch (JSONException e) { Log.w(TAG, "Ignoring invalid power-up request", e); }
                return;
            }
            if (player.has(JSON_END_VOTE)) {
                Object approve = player.opt(JSON_END_VOTE);
                Object token = player.opt(JSON_ROUND_TOKEN);
                if (approve instanceof Boolean && token instanceof String)
                    updateEndGameVote(client, (String) token, (Boolean) approve);
                return;
            }
            if (player.has(JSON_LOBBY_READY) && !player.has(JSON_PLAYERNAME)) {
                relayCapabilities(client, player);
                if (player.has(com.simplecoil.protocol.RelayConfig.NODE)) sendAllGameInfo(SEND_ALL);
                if (client.mPlayerID > 0 && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                        && !mStartingGame && !mStartAnnounced) {
                    Object value = player.opt(JSON_LOBBY_READY);
                    if (value instanceof Boolean) {
                        client.lobbyReady = (Boolean) value;
                        sendAllGameInfo(SEND_ALL);
                    }
                }
                return;
            }
            if (player.has(JSON_CLOCK_REQUEST) || player.has(JSON_CLOCK_READY)) {
                if (client.mPlayerID <= 0 || !Globals.isValidPlayerID(client.mPlayerID)
                        || client.clientSocket == null)
                    return;
                try {
                    if (player.has(JSON_CLOCK_REQUEST)) {
                        long sentAt = TcpJson.getLong(player, JSON_CLOCK_REQUEST);
                        if (!GameClock.validTimestamp(sentAt))
                            return;
                        if (player.has(JSON_GPSLONGITUDE)) {
                            storeClientGps(client, player.getDouble(JSON_GPSLATITUDE),
                                    player.getDouble(JSON_GPSLONGITUDE), player.has(JSON_GPS_FIX_AGE)
                                            ? TcpJson.getLong(player, JSON_GPS_FIX_AGE) : 0);
                        }
                        if (player.has(JSON_GPS_CLOCK)) {
                            long gpsTime = TcpJson.getLong(player, JSON_GPS_CLOCK);
                            Globals.getInstance().mGpsGameTime.recordNetworkGpsTime(gpsTime, receivedAt);
                        }
                        // Sending 12 replies does not mean the phone accepted 12
                        // low-delay samples. Keep polling quickly until its ACK.
                        // Closely spaced requests also identify refresh batches;
                        // single countdown probes, spaced a second apart, do not.
                        boolean sampling = !client.clockSynchronized
                                || client.lastClockRequestAt >= 0
                                && receivedAt - client.lastClockRequestAt < CLOCK_SYNC_BURST_WINDOW_MS / 2;
                        client.lastClockRequestAt = receivedAt;
                        if (sampling)
                            mClockSamplingUntil = Math.max(mClockSamplingUntil,
                                    receivedAt + CLOCK_SYNC_BURST_WINDOW_MS);
                        JSONObject reply = new JSONObject().put(JSON_CLOCK_REQUEST, sentAt)
                                .put(JSON_CLOCK_RECEIVE, receivedAt)
                                .put(JSON_CLOCK_SEND, SystemClock.elapsedRealtime());
                        GpsWire.putOrigin(reply, Globals.getInstance().mGpsOffset);
                        long gpsTime = Globals.getInstance().mGpsGameTime.utcTimeAtElapsed(
                                SystemClock.elapsedRealtime(), SystemClock.elapsedRealtime());
                        if (GpsGameTime.isValidUtcTime(gpsTime))
                            reply.put(JSON_GPS_CLOCK, gpsTime);
                        if (client.sendClockReply(reply))
                            client.clockSamples = Math.min(GameClock.SAMPLES_PER_SYNC,
                                    client.clockSamples + 1);
                    } else if (Boolean.TRUE.equals(player.get(JSON_CLOCK_READY))) {
                        boolean retainedOffset = client.clockSamples > 0
                                && mClockEpoch.equals(player.opt(JSON_CLOCK_EPOCH));
                        if (client.clockSamples >= GameClock.SAMPLES_PER_SYNC || retainedOffset) {
                            boolean changed = !client.clockSynchronized;
                            client.clockSynchronized = true;
                            if (changed && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
                                scheduleClockRosterUpdate();
                        } else
                            Log.w(TAG, "Ignoring clock-ready acknowledgement before sampling completed");
                    }
                } catch (JSONException e) {
                    Log.w(TAG, "Ignoring invalid clock synchronization request", e);
                }
                return;
            }
            if (player.opt(GpsDelta.CAPABILITY) instanceof Boolean && !player.has(JSON_PLAYERNAME)) {
                synchronized (mServerStateLock) {
                    if (client.mPlayerID > 0 && !client.lobbyBenched && mRoundToken != null
                            && mRoundToken.equals(player.optString(JSON_ROUND_TOKEN))) {
                        client.gpsDelivery.select(mRoundToken, player.optBoolean(GpsDelta.CAPABILITY));
                        mGPSVisibilityRefreshPlayers.add(client.mPlayerID);
                    }
                }
                return;
            }
            if (player.has(JSON_TELEMETRY)) {
                if (client.lobbyBenched) return;
                // Scoped telemetry feeds the post-round ledger; only the
                // victim's validated elimination can award a kill. A playing
                // phone host's own respawn is not a pause of the shared round.
                if (client.mPlayerID <= 0 || !Globals.isValidPlayerID(client.mPlayerID)
                        || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                        || mIsDedicated && Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                        || !hasRoundStarted()) {
                    return;
                }
                try {
                    synchronized (mServerStateLock) {
                        if (processScopedTelemetryLocked(player, client)) return;
                    }
                    if (client.analyticsCapable) return;
                    Object eventValue = player.get(JSON_TELEMETRY);
                    if (!(eventValue instanceof String))
                        return;
                    String event = (String) eventValue;
                    if (JSON_TELEMETRY_SHOT.equals(event)) {
                        int count = TcpJson.getInt(player, JSON_TELEMETRY_COUNT);
                        // The blaster reports at most one magazine's worth of
                        // decrements in a telemetry frame. Bound the value so a
                        // forged JSON frame cannot overflow a leaderboard.
                        if (count < 1 || count > Globals.MAX_RELOAD_COUNT)
                            return;
                        client.shots = Math.min(Globals.MAX_SCOREBOARD_VALUE, client.shots + count);
                        synchronized (mServerStateLock) {
                            RoundAnalytics stats = analyticsLocked(client);
                            if (stats != null) stats.shots = client.shots;
                        }
                        sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                    } else if (JSON_TELEMETRY_HIT.equals(event)) {
                        int rawAttackerID = TcpJson.getInt(player, JSON_TELEMETRY_ATTACKER);
                        if (!Globals.isValidPlayerID(rawAttackerID) || rawAttackerID <= 0)
                            return;
                        byte attackerID = (byte) rawAttackerID;
                        ClientData attacker = mClientData.get(clientIDFromPlayerID(attackerID));
                        if (attacker == null || attacker == client
                                || (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA
                                && attacker.getNetworkTeam() == client.getNetworkTeam())) {
                            return;
                        }
                        attacker.hits = Math.min(Globals.MAX_SCOREBOARD_VALUE, attacker.hits + 1);
                        synchronized (mServerStateLock) {
                            RoundAnalytics stats = analyticsLocked(attacker);
                            if (stats != null) stats.hits = attacker.hits;
                            grantEnemyGPSRevealLocked(attackerID, client.mPlayerID);
                        }
                        sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                    } else if (JSON_TELEMETRY_GRENADE_HIT.equals(event)) {
                        int grenadeID = TcpJson.getInt(player, JSON_TELEMETRY_GRENADE_ID);
                        if (!Globals.isValidGrenadeID(grenadeID) || grenadeID == 0)
                            return;
                        int ownerID;
                        Globals.getmGrenadePairingsSemaphore();
                        try {
                            ownerID = Globals.getInstance().mGrenadePairings[grenadeID];
                        } finally {
                            Globals.getInstance().mGrenadePairingsSemaphore.release();
                        }
                        ClientData owner = ownerID > 0 && Globals.isValidPlayerID(ownerID)
                                ? mClientData.get(clientIDFromPlayerID((byte) ownerID)) : null;
                        if (owner != null && owner != client
                                && (Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                                || owner.getNetworkTeam() != client.getNetworkTeam())) {
                            // Grenade hits are not gun hits and cannot improve accuracy.
                            sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                        }
                    }
                } catch (JSONException e) {
                    Log.w(TAG, "Ignoring malformed hosted-game telemetry", e);
                }
                return;
            }
            if (player.has(JSON_PAIRED_GRENADE_ID)) {
                final int grenadeID;
                final int playerID;
                try {
                    grenadeID = TcpJson.getInt(player, JSON_PAIRED_GRENADE_ID);
                    playerID = TcpJson.getInt(player, JSON_PLAYERID);
                } catch (JSONException e) {
                    e.printStackTrace();
                    return;
                }
                if (!Globals.isValidGrenadeID(grenadeID)
                        || client.mPlayerID <= 0
                        || playerID != client.mPlayerID) {
                    Log.w(TAG, "Ignoring invalid grenade pairing ID " + grenadeID);
                    return;
                }
                Globals.getmGrenadePairingsSemaphore();
                try {
                    int[] pairings = Globals.getInstance().mGrenadePairings;
                    // A player can have only one paired grenade. ID zero means
                    // unpaired, not a grenade that can be assigned an owner.
                    for (int index = 0; index < pairings.length; index++) {
                        if (pairings[index] == playerID)
                            pairings[index] = Globals.INVALID_PLAYER_ID;
                    }
                    if (grenadeID != 0)
                        pairings[grenadeID] = playerID;
                    sendGrenadePairings(false);
                } finally {
                    Globals.getInstance().mGrenadePairingsSemaphore.release();
                }
                return;
            }
            if (player.has(JSON_GPSLONGITUDE) || player.has(GpsWire.NORTH) || player.has(GpsWire.EAST)) {
                if (client.lobbyBenched) return;
                if (client.mPlayerID <= 0 || !Globals.isValidPlayerID(client.mPlayerID)) {
                    Log.w(TAG, "Ignoring GPS data from an unregistered client");
                    return;
                }
                try {
                    GpsOffset origin = Globals.getInstance().mGpsOffset;
                    if ((player.has(GpsWire.NORTH) || player.has(GpsWire.EAST))
                            && (origin == null || !origin.sameOrigin(GpsWire.readOrigin(player))))
                        throw new JSONException("GPS origin does not match the lobby");
                    double[] position = GpsWire.readPosition(player, origin);
                    storeClientGps(client, position[0], position[1], player.has(JSON_GPS_FIX_AGE)
                            ? TcpJson.getLong(player, JSON_GPS_FIX_AGE) : 0);
                } catch (JSONException e) {
                    Log.w(TAG, "Ignoring invalid GPS report", e);
                }
                return;
            }
            if (player.has(JSON_PLAYERSETTINGS)) {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE || mStartAnnounced || mStartingGame
                        || Globals.getInstance().mTournamentMode || !Globals.getInstance().mAllowPlayerSettings || Globals.getInstance().mOnlyServerSettings
                        || client.mPlayerID <= 0 || !Globals.isValidPlayerID(client.mPlayerID)) {
                    Log.e(TAG, "Player " + client.mPlayerID + "not allowed to send player settings");
                    sendPlayerSettingsUpdate(SEND_ALL, false);
                    return;
                }
                boolean applied = false;
                try {
                    int playerID = TcpJson.getInt(player, JSON_PLAYERID);
                    int health = TcpJson.getInt(player, JSON_HEALTH);
                    int reloadShots = TcpJson.getInt(player, JSON_RELOAD_SHOTS);
                    long reloadTime = TcpJson.getLong(player, JSON_RELOAD_TIME);
                    boolean reloadOnEmpty = player.getBoolean(JSON_RELOAD_ON_EMPTY);
                    long spawnTime = TcpJson.getLong(player, JSON_SPAWN_TIME);
                    int damage = TcpJson.getInt(player, JSON_DAMAGE);
                    boolean overrideLives = player.has(JSON_LIVESLIMIT);
                    int lives = overrideLives ? TcpJson.getInt(player, JSON_LIVESLIMIT) : 0;
                    boolean allowAuto = player.getBoolean(JSON_SHOT_MODE_AUTO);
                    boolean allowBurst = player.getBoolean(JSON_SHOT_MODE_BURST3);
                    boolean allowSingle = player.getBoolean(JSON_SHOT_MODE_SINGLE);
                    int firingMode = TcpJson.getInt(player, JSON_FIRING_MODE);
                    if (playerID != client.mPlayerID || !Globals.isValidPlayerSettings(health, reloadShots,
                            reloadTime, spawnTime, damage, lives, allowSingle, allowBurst, allowAuto, firingMode)) {
                        Log.w(TAG, "Ignoring invalid player settings from " + client.mPlayerID);
                        sendPlayerSettingsUpdate(SEND_ALL, false);
                        return;
                    }
                    Globals.getmPlayerSettingsSemaphore();
                    try {
                        // The host can revoke permission while this request waits for the lock.
                        if (Globals.getInstance().mTournamentMode || !Globals.getInstance().mAllowPlayerSettings || Globals.getInstance().mOnlyServerSettings
                                || mStartingGame || mStartAnnounced
                                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                                || playerID != client.mPlayerID) {
                            Log.w(TAG, "Ignoring player settings after permission or identity changed");
                        } else {
                            Globals.PlayerSettings settings = Globals.getInstance().mPlayerSettings.get(client.mPlayerID);
                            if (settings == null) {
                                settings = new Globals.PlayerSettings();
                                Globals.getInstance().mPlayerSettings.put(client.mPlayerID, settings);
                            }
                            settings.health = health;
                            settings.shots = (byte) reloadShots;
                            settings.reloadTime = reloadTime;
                            settings.reloadOnEmpty = reloadOnEmpty;
                            settings.spawnTime = spawnTime;
                            settings.damage = damage;
                            settings.overrideLives = overrideLives;
                            settings.lives = lives;
                            settings.allowShotModeAuto = allowAuto;
                            settings.allowShotModeBurst3 = allowBurst;
                            settings.allowShotModeSingle = allowSingle;
                            settings.firingMode = firingMode;
                            applied = true;
                        }
                    } finally {
                        Globals.getInstance().mPlayerSettingsSemaphore.release();
                    }
                } catch (JSONException e) {
                    Log.w(TAG, "Ignoring malformed player settings from " + client.mPlayerID, e);
                    return;
                }
                sendPlayerSettingsUpdate(SEND_ALL, false);
                if (applied)
                    sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                return;
            }
            if (player.has(JSON_PLAYERNAMECHANGE)) {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE || mStartAnnounced || mStartingGame)
                    return;
                int id;
                String playerName;
                try {
                    id = TcpJson.getInt(player, JSON_PLAYERID);
                    playerName = TcpJson.getPlayerName(player, JSON_PLAYERNAMECHANGE);
                } catch (JSONException e) {
                    e.printStackTrace();
                    return;
                }
                if (client.mPlayerID <= 0 || id != client.mPlayerID) {
                    Log.w(TAG, "Ignoring player-name change with an invalid player ID");
                    return;
                }
                Globals.getmTeamPlayerNameSemaphore();
                Globals.getInstance().mTeamPlayerNameMap.put(client.mPlayerID, playerName);
                Globals.getInstance().mTeamPlayerNameSemaphore.release();

                sendAllGameInfo(SEND_ALL);
                sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
                return;
            }
            if (player.has(JSON_BALANCED_CHECKIN)) {
                if (Boolean.TRUE.equals(player.opt(JSON_BALANCED_CHECKIN))
                        && client.mPlayerID > 0)
                    confirmBalancedCheckIn(client.mPlayerID);
                return;
            }
            boolean rejoin;
            byte id;
            String playerName;
            int priorKills;
            int priorDeaths;
            boolean analyticsCapable;
            try {
                // Presence alone is not a reconnect request. In particular, a
                // normal second player can send {"rejoin":false}; treating that
                // as true lets it replace an already connected player's socket.
                Object rejoinValue = player.has(JSON_REJOIN) ? player.get(JSON_REJOIN) : null;
                if (rejoinValue != null && !(rejoinValue instanceof Boolean)) {
                    Log.w(TAG, "Ignoring registration with an invalid rejoin flag");
                    return;
                }
                rejoin = Boolean.TRUE.equals(rejoinValue);
                int rawPlayerID = TcpJson.getInt(player, JSON_PLAYERID);
                if (!Globals.isValidPlayerID(rawPlayerID) || rawPlayerID <= 0) {
                    Log.w(TAG, "Ignoring client with invalid player ID " + rawPlayerID);
                    return;
                }
                id = (byte) rawPlayerID;
                playerName = TcpJson.getPlayerName(player, JSON_PLAYERNAME);
                priorKills = player.has(JSON_PRIOR_KILLS) ? TcpJson.getInt(player, JSON_PRIOR_KILLS) : 0;
                priorDeaths = player.has(JSON_PRIOR_DEATHS) ? TcpJson.getInt(player, JSON_PRIOR_DEATHS) : 0;
                analyticsCapable = player.has(JSON_ROUND_ANALYTICS)
                        && TcpJson.getBoolean(player, JSON_ROUND_ANALYTICS);
                if (player.has(JSON_HISTORY_ROUND_TOKEN) || player.has(JSON_HISTORY_BASELINE_KILLS)
                        || player.has(JSON_HISTORY_BASELINE_DEATHS)) {
                    Object historyToken = player.get(JSON_HISTORY_ROUND_TOKEN);
                    int baselineKills = TcpJson.getInt(player, JSON_HISTORY_BASELINE_KILLS);
                    int baselineDeaths = TcpJson.getInt(player, JSON_HISTORY_BASELINE_DEATHS);
                    if (!(historyToken instanceof String) || !isValidRoundToken((String) historyToken)
                            || baselineKills < 0 || baselineKills > PlayerHistory.MAX_TOTAL
                            || baselineDeaths < 0 || baselineDeaths > PlayerHistory.MAX_TOTAL) return;
                    if ((mStartAnnounced || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                            && historyToken.equals(mRoundToken)) {
                        priorKills = baselineKills;
                        priorDeaths = baselineDeaths;
                    }
                }
                if (priorKills < 0 || priorKills > PlayerHistory.MAX_TOTAL
                        || priorDeaths < 0 || priorDeaths > PlayerHistory.MAX_TOTAL)
                    return;
            } catch (JSONException e) {
                e.printStackTrace();
                return;
            }
            if (client.clientSocket == null)
                return;
            synchronized (mServerStateLock) {
                if (mStartingGame && !mStartAnnounced) {
                    // New sockets retry once the frozen START has committed.
                    // Transferring an existing player's socket here would lose
                    // its non-replayable START frame on the retired generation.
                    if (client.mPlayerID == 0) {
                        client.close();
                        mClientData.remove(client.clientID);
                    }
                    return;
                }
            }
            String identity = player.optString(LiveJoin.IDENTITY, client.playerIdentity);
            if (!RoundRoster.validIdentity(identity)) return;
            int requestedTeam = player.optInt(LiveJoin.TEAM, 0);
            Globals globals = Globals.getInstance();
            RoundRoster roster = globals.mRoundRoster;
            boolean playing = mStartAnnounced || globals.mGameState != Globals.GAME_STATE_NONE;
            if (client.mPlayerID != 0 && !client.playerIdentity.equals(identity)) {
                Log.w(TAG, "Ignoring a registered connection's identity change");
                return;
            }
            if (playing && client.mPlayerID == 0) {
                RoundRoster.Member member = roster == null ? null : roster.person(identity);
                if (requestedTeam != 0 && roster != null && roster.token.equals(mRoundToken)) {
                    member = roster.join(identity, requestedTeam,
                            globals.mGameMode == Globals.GAME_MODE_FFA ? 0 : globals.mGameMode,
                            globals.mBossMode, globals.mInfectionMode,
                            (globals.mGameLimit & Globals.GAME_LIMIT_LIVES) != 0 ? globals.mLivesLimit : 0,
                            globals.mBalancedRandom, true);
                    if (member != null) {
                        id = (byte) member.id;
                        client.points = member.kills;
                        client.eliminated = member.deaths;
                        client.lobbyBenched = false;
                        if (globals.mBalancedRandom) {
                            Map<Byte, Integer> teams = new HashMap<>(globals.mBalancedTeams);
                            teams.put(id, member.team);
                            Set<Byte> checked = new HashSet<>(globals.mBalancedCheckedIn);
                            checked.add(id);
                            globals.setBalancedAssignments(teams, checked);
                            Map<String, Integer> retained = new HashMap<>(globals.mRetainedBalancedTeams);
                            retained.put(identity, member.team);
                            globals.setRetainedBalancedTeams(retained);
                        }
                        globals.replaceInfectionSeat(id, member.infected);
                        try { client.sendTCPMessage(TCPMESSAGE_PREFIX + TCPPREFIX_JSON
                                + new JSONObject().put(LiveJoin.ASSIGNED, id)
                                .put(JSON_ROUND_TOKEN, roster.token)); }
                        catch (JSONException e) { return; }
                    }
                } else if (member == null || !member.active || member.id != id) {
                    member = null;
                }
                if (member == null) {
                    client.sendTCPMessageAndClose(TCPMESSAGE_PREFIX + TCPPREFIX_JSON
                            + "{\"" + LiveJoin.REJECTED + "\":true}");
                    mClientData.remove(client.clientID);
                    return;
                }
            } else if (requestedTeam != 0) {
                client.sendTCPMessageAndClose(TCPMESSAGE_PREFIX + TCPPREFIX_JSON
                        + "{\"" + LiveJoin.REJECTED + "\":true}");
                mClientData.remove(client.clientID);
                return;
            }
            if (client.mPlayerID != 0 && client.mPlayerID != id) {
                Log.w(TAG, "Ignoring an attempt to change a registered connection's player ID");
                return;
            }
            client.playerIdentity = identity;
            for (Map.Entry<Integer, ClientData> entry : mClientData.entrySet()) {
                if (entry.getValue() != client && entry.getValue().mPlayerID == id) {
                    if (requestedTeam != 0) {
                        // Its validated UDP departure can precede its final TCP QUIT.
                        entry.getValue().close();
                        mClientData.remove(entry.getKey());
                        break;
                    }
                    // An explicit reconnect may replace a dead link that has not
                    // reached its heartbeat timeout yet. A normal registration
                    // with a duplicate ID must leave the connected player alone.
                    if ((!rejoin || !entry.getValue().playerIdentity.equals(identity))
                            && entry.getValue().clientSocket != null) {
                        Log.w(TAG, "Ignoring duplicate registration for connected player " + id);
                        client.close();
                        mClientData.remove(client.clientID);
                        return;
                    }
                    if (!entry.getValue().playerIdentity.equals(identity)) {
                        // A failed native write can retire this socket before
                        // the read loop removes its old lobby entry. Reusing
                        // that seat does not transfer the former person's
                        // identity, score, or reliable event queue.
                        entry.getValue().close();
                        mClientData.remove(entry.getKey(), entry.getValue());
                        break;
                    }
                    Log.d(TAG, "rejoining " + client.clientID + " to " + entry.getValue().clientID);
                    synchronized (mServerStateLock) {
                        Socket replacement;
                        synchronized (client) {
                            // An unregistered connection may already be writing a ping.
                            // Its old watchdog must never own a transferred socket.
                            if (client.writing || client.clientSocket == null || !keepListening) {
                                client.close();
                                mClientData.remove(client.clientID);
                                return;
                            }
                            replacement = client.clientSocket;
                            client.detachLocked(false);
                        }
                        entry.getValue().rejoin(replacement);
                    }
                    mClientData.remove(client.clientID);
                    client = entry.getValue();
                    break;
                }
            }
            if (client.clientSocket == null)
                return; // A replacement socket can fail while its streams are opened.
            // Until an actual START flush commits this round, the frozen roster
            // is final in every mode. A fresh ID cannot join an apparent idle
            // lobby after the START frames have already been queued.
            if (requestedTeam == 0 && client.mPlayerID == 0
                    && mStartingGame && !mStartAnnounced) {
                client.close();
                mClientData.remove(client.clientID);
                return;
            }
            InetAddress inetAddress = client.clientSocket.getInetAddress();
            if (inetAddress == null) {
                Log.w(TAG, "Ignoring registration without a peer address");
                client.close();
                mClientData.remove(client.clientID);
                return;
            }
            // UDP gameplay messages are attributed by source address. One
            // address therefore cannot safely represent two live player IDs:
            // accepting that registration overwrites the reverse map while
            // leaving the old player mapped to the same endpoint.
            Byte endpointPlayerID;
            Globals.getmIPTeamMapSemaphore();
            try {
                endpointPlayerID = Globals.getInstance().mIPTeamMap.get(inetAddress);
            } finally {
                Globals.getInstance().mIPTeamMapSemaphore.release();
            }
            if (endpointPlayerID != null && endpointPlayerID.byteValue() != id) {
                Log.w(TAG, "Ignoring registration from an endpoint already owned by player "
                        + endpointPlayerID);
                client.close();
                mClientData.remove(client.clientID);
                return;
            }
            boolean newRegistration = client.mPlayerID == 0;
            if (rejoin && newRegistration)
                Log.d(TAG, "rejoined client " + client.clientID + " not present so adding as a new player");
            client.mPlayerID = id;
            relayCapabilities(client, player);
            client.lobbyReady = player.optBoolean(JSON_LOBBY_READY, true);
            if (newRegistration && requestedTeam == 0)
                client.lobbyBenched = player.optBoolean(JSON_LOBBY_BENCHED, false);
            client.lobbyAddress = inetAddress;
            client.priorKills = priorKills;
            client.priorDeaths = priorDeaths;
            client.analyticsCapable = analyticsCapable;
            synchronized (mServerStateLock) {
                if (playing) {
                    RoundAnalytics stats = analyticsLocked(client);
                    if (stats != null) {
                        client.shots = stats.shots;
                        client.hits = stats.hits;
                    }
                }
            }
            if (newRegistration && Globals.getInstance().mBalancedRandom && !playing) {
                updateRetainedBalancedLobby(getClientRecipients());
                sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
            }
            requestFullGPSUpdate(); // Send all GPS info because of the accepted client
            ScoreData departed = mDepartedScores.remove(id);
            if (newRegistration && departed != null && requestedTeam == 0
                    && identity.equals(departed.playerIdentity)) {
                client.points = departed.points;
                client.eliminated = departed.eliminated;
                client.shots = departed.shots;
                client.hits = departed.hits;
            }
            Log.d(TAG, "network team is " + client.getNetworkTeam());
            Log.d(TAG, "client " + client.clientID + " player '" + playerName + "' (" + client.mPlayerID + ") found at " + inetAddress.toString());
            updatePlayerEndpoint(client.mPlayerID, inetAddress);
            updatePlayerName(client.mPlayerID, playerName);

            sendAllGameInfo(id);
            // Synchronize a joining client even when no grenade is currently paired.
            sendGrenadePairings(true);
            sendBroadcast(new Intent(newRegistration ? NetMsg.NETMSG_JOIN : NetMsg.NETMSG_PLAYERDATAUPDATE));
        }

        private void removeClient(ClientData client, Integer clientID, boolean alwaysRemove) {
            removeClient(client, clientID, alwaysRemove, NetMsg.NETMSG_LEAVE);
        }

        private void removeClient(ClientData client, Integer clientID, boolean alwaysRemove,
                                  String departureAction) {
            if (mClientData.get(clientID) != client)
                return;
            synchronized (mServerStateLock) {
                if (client.mPlayerID > 0 && !mEndingGame && mStartAnnounced && hasRoundStarted()
                        && isValidRoundToken(mRoundToken)
                        && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                    // A close can lose its trailing reports while peer UDP
                    // continues. Keep observed totals, but do not claim full
                    // round coverage after a participant's transport is lost.
                    mAnalyticsComplete = false;
                    RoundAnalytics stats = analyticsLocked(client);
                    if (stats != null) stats.complete = false;
                }
                mEndVotes &= ~EndGameVotes.playerBit(client.mPlayerID);
                Globals.getInstance().mEndGameVotes = mEndVotes;
            }
            if (client.mPlayerID != 0) {
                if (alwaysRemove && Globals.getInstance().mRoundRoster != null)
                    Globals.getInstance().mRoundRoster.leave(client.mPlayerID);
                synchronized (mServerStateLock) {
                    clearEnemyGPSRevealsForPlayerLocked(client.mPlayerID);
                }
                if (alwaysRemove || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) {
                    if (mIsDedicated && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                        ScoreData score = getScore(client.mPlayerID);
                        if (score != null) {
                            score.isConnected = false;
                            score.playerName = Globals.getInstance().getPlayerName(client.mPlayerID);
                            mDepartedScores.put(client.mPlayerID, score);
                        }
                    } else {
                        mDepartedScores.remove(client.mPlayerID);
                    }
                    Globals.getmTeamPlayerNameSemaphore();
                    try {
                        Globals.getInstance().mTeamPlayerNameMap.remove(client.mPlayerID);
                    } finally {
                        Globals.getInstance().mTeamPlayerNameSemaphore.release();
                    }
                    Globals.getmIPTeamMapSemaphore();
                    try {
                        // A disconnected client no longer has a socket. Remove endpoints
                        // by player ID, without dereferencing that socket or another player's IP.
                        Iterator<Map.Entry<InetAddress, Byte>> endpoints = Globals.getInstance().mIPTeamMap.entrySet().iterator();
                        while (endpoints.hasNext()) {
                            Byte playerID = endpoints.next().getValue();
                            if (playerID != null && playerID.byteValue() == client.mPlayerID)
                                endpoints.remove();
                        }
                    } finally {
                        Globals.getInstance().mIPTeamMapSemaphore.release();
                    }
                    Globals.getmTeamIPMapSemaphore();
                    try {
                        Globals.getInstance().mTeamIPMap.remove(client.mPlayerID);
                    } finally {
                        Globals.getInstance().mTeamIPMapSemaphore.release();
                    }
                    Globals.getmGPSDataSemaphore();
                    try {
                        Globals.getInstance().mGPSData.remove(client.mPlayerID);
                    } finally {
                        Globals.getInstance().mGPSDataSemaphore.release();
                    }
                    // The periodic publisher takes the server-state lock before the GPS lock.
                    // Do not invert that order while removing a player, or a disconnect that
                    // races a GPS tick can leave both workers waiting forever.
                    requestFullGPSUpdate(); // Force a full GPS update when someone leaves
                    client.close();
                    mClientData.remove(clientID);
                    synchronized (mServerStateLock) {
                        mGPSVisibilityRefreshPlayers.remove(client.mPlayerID);
                    }
                    if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                            && !mStartAnnounced
                            && Globals.getInstance().mBalancedRandom) {
                        updateRetainedBalancedLobby(getClientRecipients());
                        sendBroadcast(new Intent(NetMsg.NETMSG_BALANCEDLOBBY));
                    }
                    sendAllGameInfo(SEND_ALL);
                    sendBroadcast(new Intent(departureAction));
                } else {
                    client.close(); // We'll keep this client around in case they rejoin later since the game was underway
                }
            } else {
                client.close();
                mClientData.remove(clientID);
            }
            if (Globals.getInstance().mEndGameVoteRequested) publishEndGameVotes();
            sendBroadcast(new Intent(NetMsg.NETMSG_PLAYERDATAUPDATE));
        }
    }

    public void cancelServer() { cancelServer(false); }

    /** Ordinary round teardown retains team membership for the replacement lobby. */
    public void cancelServer(boolean preserveBalancedTeams) {
        synchronized (mServerStateLock) {
            if (mCancellationThread != null)
                return;
            mPreserveBalancedTeamsOnCancellation = preserveBalancedTeams;
            Globals.getInstance().mBalancedGamePrepared = false;
            mBalancedPreparationGeneration++;
            // Also retire a peer host's start retained after its listener stopped.
            mStartAnnounced = false;
            mScheduledStart = -1;
            mScheduledDuration = 0;
            mRoundToken = null;
            mBossHunterCount = -1;
            Globals.getInstance().mBossHunterCount = -1;
            if (!keepListening || mDestroyed) {
                stopTcpServer();
                return;
            }
            runClientTask(() -> {
                String message = TCPMESSAGE_PREFIX + TCPPREFIX_MESG + NetMsg.NETMSG_SERVERCANCEL;
                // Snapshot only after acquiring the client lock: a registration
                // or rejoin already in progress also needs the terminal notice.
                for (ClientRecipient recipient : getClientRecipients()) {
                    if (!isClientTaskActive())
                        return;
                    if (recipient.isCurrent())
                        recipient.client.sendTCPMessage(message);
                }
            }, RoundTask.CANCEL);
        }
    }

    public void stopTcpServer() { stopTcpServer(null); }

    private void stopTcpServer(Thread cancellationOwner) {
        final ServerSocket listener;
        final Thread worker;
        final Thread clients;
        final Thread[] tasks;
        final List<Socket> sockets = new ArrayList<>();
        synchronized (mServerStateLock) {
            if (cancellationOwner != null && mCancellationThread != cancellationOwner)
                return;
            keepListening = false;
            mPendingStartDelivery = null;
            mStartingGame = false;
            mStartingGameTask = null;
            mTcpServerReady = false;
            cancelBalancedCheckInTimeoutLocked();
            if (mClockRosterUpdate != null) {
                mShutdownHandler.removeCallbacks(mClockRosterUpdate);
                mClockRosterUpdate = null;
            }
            if (mCancellationTimeout != null) {
                mShutdownHandler.removeCallbacks(mCancellationTimeout);
                mCancellationTimeout = null;
            }
            stopGPSDataLocked();
            listener = mListenSocket;
            worker = mServerThread;
            clients = mClientThread;
            List<Thread> pendingTasks = new ArrayList<>(mClientTasks);
            pendingTasks.addAll(mClientWriters);
            tasks = pendingTasks.toArray(new Thread[0]);
            sockets.addAll(mClientSockets);
            if (mClientData != null) {
                for (ClientData client : mClientData.values())
                    sockets.add(client.clientSocket);
            }
        }
        closeListener(listener);
        // Socket writes need not respond to interruption. Close only this
        // session's sockets, without taking a blocked writer's client monitor.
        for (Socket socket : sockets)
            closeSocket(socket);
        for (Thread task : tasks) {
            if (task != Thread.currentThread())
                task.interrupt();
        }
        // Closing wakes accept(); interruption also cancels startup/registration
        // while it is waiting for a shared-state lock.
        if (worker != null && worker != Thread.currentThread())
            worker.interrupt();
        // The client loop may be waiting on registration or GPS state instead
        // of its next socket read. Cancelling the listener alone cannot wake it.
        if (clients != null && clients != Thread.currentThread())
            clients.interrupt();
    }

    private static int modifiedUtfBytes(String message) {
        if (message == null) return -1;
        int bytes = 2;
        for (int i = 0; i < message.length(); i++) {
            char value = message.charAt(i);
            bytes += value >= 1 && value <= 127 ? 1 : value <= 2047 ? 2 : 3;
            if (bytes - 2 > 65535) return -1;
        }
        return bytes;
    }

    private static void closeListener(ServerSocket socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private static void closeSocket(Socket socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private void sleep(long millis) {
        if (millis <= 0)
            return;
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stopTcpServer();
        }
    }

    public void setDedicated(boolean dedicated) { mIsDedicated = dedicated; }

    void setLobbyHostRole(boolean manual, long startedAt) {
        mManualPhoneHost = manual;
        mLobbyHostStartedAt = startedAt;
    }
}
