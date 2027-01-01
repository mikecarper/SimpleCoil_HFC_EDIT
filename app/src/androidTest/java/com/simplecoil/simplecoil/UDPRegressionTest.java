package com.simplecoil.simplecoil;

import com.simplecoil.protocol.GpsDelta;
import android.content.Intent;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.CountDownTimer;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Tests the real UDP parser and discovery callbacks, plus real listener lifetime. */
@RunWith(AndroidJUnit4.class)
public class UDPRegressionTest {
    private static final String PEER_ROUND_TOKEN = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private RecordingService service;
    private InetAddress teammate;
    private InetAddress enemy;
    private InetAddress stranger;
    private int originalGameState;
    private int originalGameMode;
    private byte originalPlayerID;
    private InetAddress originalServer;
    private boolean originalTournamentMode;
    private long originalEndVotes;
    private boolean originalEndVoteRequested;
    private com.simplecoil.protocol.RoundRoster originalRoundRoster;
    private com.simplecoil.protocol.GpsOffset originalGpsOffset;
    private Globals.LocalGpsFix originalLocalGpsFix;
    private boolean originalUseGps;
    private Map<Byte, Globals.GPSData> originalLocations;

    @Before
    public void setUp() throws Exception {
        service = new RecordingService();
        teammate = InetAddress.getByName("127.0.0.2");
        enemy = InetAddress.getByName("127.0.0.3");
        stranger = InetAddress.getByName("127.0.0.4");
        set(service, "mMyIP", InetAddress.getByName("127.0.0.1"));
        Globals globals = Globals.getInstance();
        originalRoundRoster = globals.mRoundRoster;
        originalGpsOffset = globals.mGpsOffset;
        originalLocalGpsFix = globals.mLocalGpsFix;
        originalUseGps = globals.mUseGPS;
        Globals.getmGPSDataSemaphore();
        try {
            originalLocations = new HashMap<>(globals.mGPSData);
            globals.mGPSData.clear();
        } finally { globals.mGPSDataSemaphore.release(); }
        globals.mGpsOffset = null;
        globals.mLocalGpsFix = null;
        globals.mRoundRoster = null;
        originalGameState = globals.mGameState;
        originalGameMode = globals.mGameMode;
        originalPlayerID = globals.mPlayerID;
        originalServer = globals.mServerIP;
        originalTournamentMode = globals.mTournamentMode;
        originalEndVotes = globals.mEndGameVotes;
        originalEndVoteRequested = globals.mEndGameVoteRequested;
        globals.mEndGameVotes = 0;
        globals.mEndGameVoteRequested = false;
        globals.mGameState = Globals.GAME_STATE_RUNNING;
        globals.mGameMode = Globals.GAME_MODE_2TEAMS;
        globals.mPlayerID = 1;
        globals.mServerIP = null;
        globals.mTournamentMode = false;
        clearPlayers();
    }

    @After
    public void tearDown() throws Exception {
        destroy(service);
        Thread worker = (Thread) get(service, "mUDPMessageThread");
        if (worker != null) {
            worker.join(3000);
            assertFalse("UDP listener did not stop", worker.isAlive());
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Globals globals = Globals.getInstance();
        globals.mRoundRoster = originalRoundRoster;
        globals.mGpsOffset = originalGpsOffset;
        globals.mLocalGpsFix = originalLocalGpsFix;
        globals.mUseGPS = originalUseGps;
        Globals.getmGPSDataSemaphore();
        try {
            globals.mGPSData.clear();
            globals.mGPSData.putAll(originalLocations);
        } finally { globals.mGPSDataSemaphore.release(); }
        globals.mGameState = originalGameState;
        globals.mGameMode = originalGameMode;
        globals.mPlayerID = originalPlayerID;
        globals.mServerIP = originalServer;
        globals.mTournamentMode = originalTournamentMode;
        globals.mEndGameVotes = originalEndVotes;
        globals.mEndGameVoteRequested = originalEndVoteRequested;
        clearPlayers();
    }

    @Test
    public void gpsMotionAcceptsOnlyThisHostAndNewerStateCannotBeUndone() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        globals.mServerIP = enemy;
        com.simplecoil.protocol.GpsOffset origin = com.simplecoil.protocol.GpsOffset.create(47.6, -122.1);
        globals.mGpsOffset = origin;
        service.startGame(false, PEER_ROUND_TOKEN);
        long now = SystemClock.elapsedRealtime();
        GpsDelta.Fix fix = new GpsDelta.Fix(2, 0, 5, 100, 10, now - 100);
        byte[] data = GpsDelta.encode(java.util.UUID.fromString(PEER_ROUND_TOKEN), origin, 0,
                Collections.singletonList(fix), now);
        service.processGpsDelta(stranger, data, 0, data.length);
        assertNull(globals.mGPSData.get((byte) 2));
        service.processGpsDelta(enemy, data, 0, data.length);
        Globals.GPSData saved = globals.mGPSData.get((byte) 2);
        assertNotNull(saved);
        assertEquals(origin.decode(100, 10)[0], saved.latitude, 0);
        assertEquals(5, saved.ownerSequence);
        long measuredAt = saved.fixElapsedMs;
        service.processGpsDelta(enemy, data, 0, data.length);
        assertEquals(measuredAt, saved.fixElapsedMs);
        receiveState(enemy, gpsPacket(0, 1, gpsRow(2, 4, 0, 0, origin), origin));
        assertEquals(origin.decode(100, 10)[0], globals.mGPSData.get((byte) 2).latitude, 0);
        receiveState(enemy, gpsPacket(0, 2, gpsRow(2, 6, 0, 0, origin), origin));
        service.processGpsDelta(enemy, data, 0, data.length);
        assertEquals(origin.latitude, globals.mGPSData.get((byte) 2).latitude, 0);
    }

    @Test
    public void conflictingPacketOriginKeepsScoresButCannotMoveMarkers() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        globals.mServerIP = enemy;
        com.simplecoil.protocol.GpsOffset origin = com.simplecoil.protocol.GpsOffset.create(47.6, -122.1);
        globals.mGpsOffset = origin;
        service.startGame(false, PEER_ROUND_TOKEN);
        receiveState(enemy, gpsPacket(0, 1, gpsRow(2, 1, 0, 0, origin), origin));
        Globals.GPSData saved = globals.mGPSData.get((byte) 2);
        assertNotNull(saved);
        com.simplecoil.protocol.GpsOffset wrong = com.simplecoil.protocol.GpsOffset.create(48.6, -122.1);
        receiveState(enemy, gpsPacket(0, 2, gpsRow(2, 2, 7, 0, wrong), wrong));
        assertSame(origin, globals.mGpsOffset);
        assertSame(saved, globals.mGPSData.get((byte) 2));
        assertEquals(origin.latitude, saved.latitude, 0);
        PeerStatePacket.PlayerState[] applied = (PeerStatePacket.PlayerState[]) get(service, "mAppliedPeerStates");
        assertEquals(7, applied[2].score);
    }

    @Test
    public void onlyHostAuthorityTickCanBootstrapTheOrigin() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        globals.mServerIP = enemy;
        com.simplecoil.protocol.GpsOffset origin = com.simplecoil.protocol.GpsOffset.create(47.6, -122.1);
        service.startGame(false, PEER_ROUND_TOKEN);
        receiveState(teammate, gpsPacket(2, 1, gpsRow(2, 1, 0, 0, origin), origin));
        assertNull(globals.mGpsOffset);
        receiveState(enemy, gpsPacket(0, 1, gpsRow(2, 2, 0, 0, origin), origin));
        assertTrue(origin.sameOrigin(globals.mGpsOffset));
        assertNotNull(globals.mGPSData.get((byte) 2));
    }

    @Test
    public void unchangedOwnerSequenceStillExpiresItsGpsMarker() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        globals.mServerIP = enemy;
        com.simplecoil.protocol.GpsOffset origin = com.simplecoil.protocol.GpsOffset.create(47.6, -122.1);
        globals.mGpsOffset = origin;
        service.startGame(false, PEER_ROUND_TOKEN);
        receiveState(enemy, gpsPacket(0, 1, gpsRow(2, 1, 0, 0, origin), origin));
        assertNotNull(globals.mGPSData.get((byte) 2));
        receiveState(enemy, gpsPacket(0, 2, gpsRow(2, 1, 0, 31, origin), origin));
        assertNull(globals.mGPSData.get((byte) 2));
    }

    @Test
    public void noCompactGpsDoesNotEraseTheFullPrecisionTcpFallback() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        globals.mServerIP = enemy;
        com.simplecoil.protocol.GpsOffset origin = com.simplecoil.protocol.GpsOffset.create(47.6, -122.1);
        globals.mGpsOffset = origin;
        Globals.GPSData fallback = new Globals.GPSData();
        fallback.latitude = 47.7;
        fallback.longitude = -122.2;
        globals.mGPSData.put((byte) 2, fallback);
        service.startGame(false, PEER_ROUND_TOKEN);
        PeerStatePacket.PlayerState row = gpsRow(2, 1, 0, 31, origin);
        // Moving outside the compact square clears GPS_VALID on encoding.
        row = new PeerStatePacket.PlayerState(2, row.flags, 1, 0, 0, 0,
                Globals.GAME_STATE_RUNNING, 0, 0, 0, 5, 10, 30, 31, 47.7, -122.2);
        receiveState(enemy, gpsPacket(0, 1, row, origin));
        assertSame(fallback, globals.mGPSData.get((byte) 2));
    }

    @Test
    public void stationaryFreshFixRefreshesTheLocalRow() throws Exception {
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        service.startGame(true, PEER_ROUND_TOKEN);
        service.updatePeerRuntimeState(0, 0, 5, 10, 30, Globals.GAME_STATE_RUNNING);
        globals.mLocalGpsFix = new Globals.LocalGpsFix(47.6, -122.1, SystemClock.elapsedRealtime());
        Method local = UDPListenerService.class.getDeclaredMethod("localPeerStateLocked", int.class);
        local.setAccessible(true);
        PeerStatePacket.PlayerState refreshed = (PeerStatePacket.PlayerState) local.invoke(service, 1);
        assertTrue((refreshed.flags & PeerStatePacket.FLAG_GPS_VALID) != 0);
        assertEquals(47.6, refreshed.latitude, 0);
    }

    @Test
    public void cachedGossipGpsAgesWhileItsOwnerIsOffline() throws Exception {
        register(teammate, 2);
        Globals globals = Globals.getInstance();
        globals.mUseGPS = true;
        com.simplecoil.protocol.GpsOffset origin = com.simplecoil.protocol.GpsOffset.create(47.6, -122.1);
        globals.mGpsOffset = origin;
        service.startGame(true, PEER_ROUND_TOKEN, true);
        receiveState(teammate, gpsPacket(2, 1, gpsRow(2, 1, 0, 0, origin), origin));
        ((long[]) get(service, "mPeerStateReceivedAt"))[2] = SystemClock.elapsedRealtime() - 31_000;
        Method snapshot = UDPListenerService.class.getDeclaredMethod("peerSnapshotLocked");
        snapshot.setAccessible(true);
        PeerStatePacket.PlayerState[] rows = (PeerStatePacket.PlayerState[]) snapshot.invoke(service);
        assertTrue(rows[2].gpsAgeSeconds >= 31);
    }

    private static PeerStatePacket.PlayerState gpsRow(int id, long sequence, int score,
            int age, com.simplecoil.protocol.GpsOffset origin) {
        return new PeerStatePacket.PlayerState(id,
                PeerStatePacket.FLAG_PRESENT | PeerStatePacket.FLAG_GPS_VALID,
                sequence, 0, PeerStatePacket.EVENT_NONE, 0, Globals.GAME_STATE_RUNNING,
                0, score, 0, 5, 10, 30, age, origin.latitude, origin.longitude);
    }

    private static byte[] gpsPacket(int senderID, long sequence, PeerStatePacket.PlayerState row,
            com.simplecoil.protocol.GpsOffset origin) {
        PeerStatePacket.PlayerState[] rows = new PeerStatePacket.PlayerState[33];
        rows[row.playerID] = row;
        return PeerStatePacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), sequence, senderID,
                Globals.GAME_MODE_2TEAMS, rows, origin);
    }

    @Test
    public void reusedSeatDropsOldCombatAndLeaveButAcceptsNewSequenceOne() throws Exception {
        register(enemy, 17);
        com.simplecoil.protocol.RoundRoster roster = new com.simplecoil.protocol.RoundRoster(PEER_ROUND_TOKEN);
        roster.restore(new com.simplecoil.protocol.RoundRoster.Member(java.util.UUID.randomUUID().toString(), 1, 1, 0));
        roster.restore(new com.simplecoil.protocol.RoundRoster.Member(java.util.UUID.randomUUID().toString(), 17, 2, 0));
        Globals.getInstance().mRoundRoster = roster;
        startPeerGame();
        byte[] oldHit = CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_EVENT,
                PeerStatePacket.EVENT_HIT, 17, 1, 999, 0, 0);
        receiveCombat(enemy, oldHit);
        roster.leave(17);
        assertNotNull(roster.join(java.util.UUID.randomUUID().toString(), 2, 2, false, false, 0));
        service.events.clear();
        receiveCombat(enemy, oldHit);
        receiveState(enemy, votePacket(17, 1000,
                new PeerStatePacket.PlayerState(17, 3, 1000, 1000, PeerStatePacket.EVENT_QUIT,
                        0, Globals.GAME_STATE_RUNNING, 0, 20, 1, 5, 10, 30, 0, 0, 0)));
        assertTrue(service.events.isEmpty());
        assertEquals(enemy, Globals.getInstance().mTeamIPMap.get((byte) 17));
        receiveCombat(enemy, CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_EVENT,
                PeerStatePacket.EVENT_HIT, 17, 1, 1, 1, 0));
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_HIT, service.events.get(0).getAction());
        // A queued hit addressed to a former occupant must not hit the new one.
        roster.leave(1);
        roster.join(java.util.UUID.randomUUID().toString(), 1, 2, false, false, 0);
        service.events.clear();
        receiveCombat(enemy, CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_EVENT,
                PeerStatePacket.EVENT_HIT, 17, 1, 2, 1, 0));
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void endVotesNeedTwoDifferentCurrentPlayersAndCanBeWithdrawn() throws Exception {
        register(enemy, 17);
        startPeerGame();
        assertFalse(service.voteToEndGame("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", true));
        assertTrue(service.voteToEndGame(PEER_ROUND_TOKEN, true));
        assertTrue(service.voteToEndGame(PEER_ROUND_TOKEN, true));
        assertEquals(1L, Globals.getInstance().mEndGameVotes);
        assertFalse(flag("mPeerVoteEndCommitted"));
        assertTrue(service.voteToEndGame(PEER_ROUND_TOKEN, false));
        assertEquals(0L, Globals.getInstance().mEndGameVotes);
        assertTrue(service.voteToEndGame(PEER_ROUND_TOKEN, true));
        receiveState(stranger, votePacket(17, 1, voteRow(17, 2, true)));
        assertFalse(flag("mPeerVoteEndCommitted"));
        receiveState(enemy, votePacket(17, 1, voteRow(17, 2, true)));
        assertTrue(flag("mPeerVoteEndCommitted"));
        assertEquals(0x10001L, Globals.getInstance().mEndGameVotes);
        Thread.sleep(180);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        int endings = 0;
        for (Intent event : service.events)
            if (NetMsg.NETMSG_ENDGAME.equals(event.getAction())) endings++;
        assertEquals(1, endings);
    }

    @Test
    public void phoneHostCanRecoverTwoApprovalsFromAnotherPlayersSnapshot() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals.getInstance().mServerIP = InetAddress.getByName("127.0.0.1");
        service.startGame(true, PEER_ROUND_TOKEN, true);
        receiveState(teammate, votePacket(2, 1, voteRow(2, 5, true), voteRow(17, 4, true)));
        assertTrue(flag("mPeerVoteEndCommitted"));
        assertEquals(0x10002L, Globals.getInstance().mEndGameVotes);
        assertFalse(service.peerStatePackets.isEmpty());
        byte[] packet = service.peerStatePackets.get(service.peerStatePackets.size() - 1);
        PeerStatePacket.Decoded decoded = PeerStatePacket.decode(packet, 0, packet.length);
        assertNotNull(decoded);
        assertNotNull(decoded.players[17]);
        assertTrue((decoded.players[17].flags & PeerStatePacket.FLAG_END_VOTE) != 0);
    }

    @Test
    public void committedEndRetriesAfterLobbySocketGenerationChangesUntilAcknowledged() throws Exception {
        register(enemy, 17);
        // Round start refreshes the local address after capturing the roster.
        service.networkAddress = InetAddress.getByName("127.0.0.9");
        startPeerGame();
        service.voteToEndGame(PEER_ROUND_TOKEN, true);
        receiveState(enemy, votePacket(17, 1, voteRow(17, 2, true)));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertFalse(service.roundControls.isEmpty());
        service.stopListen();
        set(service, "mSendGeneration", 1000L);
        service.roundControls.clear();
        Thread.sleep(220);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertFalse("Returning to the lobby lost the end retry", service.roundControls.isEmpty());
        receive(enemy, RoundEndSync.ack(PEER_ROUND_TOKEN));
        RoundEndSync receipts = (RoundEndSync) get(service, "mRoundEnds");
        assertFalse(receipts.retrying(android.os.SystemClock.elapsedRealtime()));
    }

    @Test
    public void endReceiptValidatesQuorumAndAcknowledgesDuplicatesAfterRoundStops() throws Exception {
        register(enemy, 17);
        Globals.getInstance().mTournamentMode = true;
        Globals.getInstance().mServerIP = teammate;
        startPeerGame();
        String message = RoundEndSync.END + NetMsg.NETWORK_VERSION + ":" + PEER_ROUND_TOKEN + ":10001";
        receive(stranger, message);
        assertFalse(service.isRoundComplete(PEER_ROUND_TOKEN));
        receive(enemy, RoundEndSync.END + NetMsg.NETWORK_VERSION + ":" + PEER_ROUND_TOKEN + ":1");
        assertFalse(service.isRoundComplete(PEER_ROUND_TOKEN));
        receive(enemy, message);
        assertTrue(service.isRoundComplete(PEER_ROUND_TOKEN));
        Intent pending = service.consumePendingRoundComplete();
        assertNotNull(pending);
        assertEquals(NetMsg.NETMSG_ROUNDCOMPLETE, pending.getAction());
        assertNull(service.consumePendingRoundComplete());
        service.stopListen();
        service.roundControls.clear();
        receive(enemy, message);
        assertEquals(Collections.singletonList(RoundEndSync.ack(PEER_ROUND_TOKEN)), service.roundControls);
        service.startGame(true, PEER_ROUND_TOKEN);
        assertFalse("A delayed start revived a completed round", flag("mPeerGame"));
    }

    @Test
    public void newRoundCannotBeEndedByAnOldReceiptAndRepairsAnOldPlayersState() throws Exception {
        register(enemy, 17);
        startPeerGame();
        String end = RoundEndSync.END + NetMsg.NETWORK_VERSION + ":" + PEER_ROUND_TOKEN + ":10001";
        receive(enemy, end);
        service.stopListen();
        String next = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
        service.startGame(true, next);
        service.events.clear();
        receive(enemy, end);
        assertTrue(service.events.isEmpty());
        assertTrue(flag("mPeerGame"));
        service.roundControls.clear();
        Globals.getInstance().mGameMode = Globals.GAME_MODE_FFA;
        receiveState(enemy, votePacket(17, 3, voteRow(17, 3, false)));
        assertTrue("Returning old-round player did not get the retained end", service.roundControls.contains(end));
    }

    @Test
    public void endReceiptReleasesAPlayerWhoAlreadyLeftTheRound() throws Exception {
        register(enemy, 17);
        startPeerGame();
        service.stopListen();
        String oldToken = Globals.getInstance().mSittingOutRoundToken;
        try {
            Globals.getInstance().mSittingOutRoundToken = PEER_ROUND_TOKEN;
            receive(enemy, RoundEndSync.END + NetMsg.NETWORK_VERSION + ":" + PEER_ROUND_TOKEN + ":10001");
            assertNotNull(service.consumePendingRoundComplete());
            assertTrue(service.isRoundComplete(PEER_ROUND_TOKEN));
        } finally { Globals.getInstance().mSittingOutRoundToken = oldToken; }
    }

    @Test
    public void dedicatedEndReceiptRequiresTheCurrentHost() throws Exception {
        register(enemy, 17);
        Globals.getInstance().mServerIP = teammate;
        service.startGame(false, PEER_ROUND_TOKEN);
        String end = RoundEndSync.END + NetMsg.NETWORK_VERSION + ":" + PEER_ROUND_TOKEN + ":0";
        receive(enemy, end);
        assertFalse(service.isRoundComplete(PEER_ROUND_TOKEN));
        receive(teammate, end);
        assertTrue(service.isRoundComplete(PEER_ROUND_TOKEN));
        assertNotNull(service.consumePendingRoundComplete());
        assertEquals(Collections.singletonList(RoundEndSync.ack(PEER_ROUND_TOKEN)), service.roundControls);
    }

    @Test
    public void dedicatedHostRetainsLateJoinersForEndAfterRosterCleanup() throws Exception {
        Globals.getInstance().mPlayerID = 0;
        Globals.getInstance().mServerIP = InetAddress.getByName("127.0.0.1");
        service.startAuthoritativeStateTicks(PEER_ROUND_TOKEN);
        register(enemy, 17);
        receiveState(enemy, votePacket(17, 1, voteRow(17, 1, false)));
        clearPlayers();
        service.finishAuthoritativeStateTicks();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertTrue(service.isRoundComplete(PEER_ROUND_TOKEN));
        assertTrue(service.roundControlRecipients.contains(enemy));
    }

    @Test
    public void voluntaryHostExitTransfersAuthorityWithoutEndingTheRound() throws Exception {
        Globals.getInstance().mPlayerID = 17;
        Globals.getInstance().mServerIP = enemy;
        service.networkAddress = InetAddress.getByName("127.0.0.9");
        register(enemy, 1);
        register(teammate, 2);
        startPeerGame();
        receiveState(enemy, votePacket(1, 1, quitRow(1)));
        assertEquals(teammate, Globals.getInstance().mServerIP);
        assertFalse(service.isPeerStateAuthority());
        receiveState(teammate, votePacket(2, 1, quitRow(2)));
        assertEquals(service.networkAddress, Globals.getInstance().mServerIP);
        assertTrue(service.isPeerStateAuthority());
        int departures = 0;
        for (Intent event : service.events) {
            assertFalse("Voluntary leave ended the round", NetMsg.NETMSG_ENDGAME.equals(event.getAction()));
            if (NetMsg.NETMSG_QUIT.equals(event.getAction())) departures++;
        }
        assertEquals(2, departures);
    }

    private static PeerStatePacket.PlayerState voteRow(int id, long sequence, boolean approve) {
        return new PeerStatePacket.PlayerState(id, PeerStatePacket.FLAG_PRESENT
                | (approve ? PeerStatePacket.FLAG_END_VOTE : 0), sequence, 0,
                PeerStatePacket.EVENT_NONE, 0, Globals.GAME_STATE_RUNNING,
                0, 0, 0, 5, 10, 30, 0, 0, 0);
    }

    private static PeerStatePacket.PlayerState quitRow(int id) {
        return new PeerStatePacket.PlayerState(id,
                PeerStatePacket.FLAG_PRESENT | PeerStatePacket.FLAG_LEFT, 2, 1,
                PeerStatePacket.EVENT_QUIT, 0, Globals.GAME_STATE_RUNNING,
                0, 0, 0, 5, 10, 30, 0, 0, 0);
    }

    private static byte[] votePacket(int source, long sequence, PeerStatePacket.PlayerState... rows) {
        PeerStatePacket.PlayerState[] players = new PeerStatePacket.PlayerState[33];
        for (PeerStatePacket.PlayerState row : rows) players[row.playerID] = row;
        return PeerStatePacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), sequence, source,
                Globals.GAME_MODE_2TEAMS, players);
    }

    @Test
    public void unknownSenderCannotEndGameOrReportTeamPointsAndShots() throws Exception {
        receive(stranger, NetMsg.NETMSG_ENDGAME);
        receive(stranger, NetMsg.NETMSG_TEAMELIMINATED);
        receive(stranger, NetMsg.NETMSG_SHOTFIRED);
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void opponentCannotAwardPointsToOurTeam() throws Exception {
        register(enemy, 17);
        receive(enemy, NetMsg.NETMSG_TEAMELIMINATED);
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void teammateStillAwardsTeamPoints() throws Exception {
        register(teammate, 2);
        receive(teammate, NetMsg.NETMSG_TEAMELIMINATED);
        assertEquals(NetMsg.NETMSG_TEAMELIMINATED, service.events.get(0).getAction());
    }

    @Test
    public void teamMembershipUsesCurrentGameMode() throws Exception {
        register(teammate, 9);
        Globals.getInstance().mGameMode = Globals.GAME_MODE_4TEAMS;
        receive(teammate, NetMsg.NETMSG_TEAMELIMINATED);
        assertTrue(service.events.isEmpty());
        Globals.getInstance().mGameMode = Globals.GAME_MODE_2TEAMS;
        receive(teammate, NetMsg.NETMSG_TEAMELIMINATED);
        assertEquals(1, service.events.size());
    }

    @Test
    public void freeForAllIgnoresTeamScorePackets() throws Exception {
        register(teammate, 2);
        Globals.getInstance().mGameMode = Globals.GAME_MODE_FFA;
        receive(teammate, NetMsg.NETMSG_TEAMELIMINATED);
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void knownPeerAndCurrentServerCanStillEndGame() throws Exception {
        register(enemy, 17);
        receive(enemy, NetMsg.NETMSG_ENDGAME);
        Globals.getInstance().mServerIP = stranger;
        receive(stranger, NetMsg.NETMSG_ENDGAME);
        assertEquals(2, service.events.size());
        assertEquals(NetMsg.NETMSG_ENDGAME, service.events.get(0).getAction());
        assertEquals(NetMsg.NETMSG_ENDGAME, service.events.get(1).getAction());
    }

    @Test
    public void tournamentRejectsBareUdpEndGameFromAKnownPlayer() throws Exception {
        Globals.getInstance().mTournamentMode = true;
        register(enemy, 17);

        receive(enemy, NetMsg.NETMSG_ENDGAME);

        assertTrue("A tournament player ended the host through UDP", service.events.isEmpty());
    }

    @Test
    public void peerEndGameIsBoundToTheCurrentRoundToken() throws Exception {
        final String firstRound = "11111111-1111-1111-1111-111111111111";
        final String secondRound = "22222222-2222-2222-2222-222222222222";
        register(enemy, 17);
        service.startGame(true, secondRound);

        receive(enemy, NetMsg.NETMSG_ENDGAME);
        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + firstRound);
        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + secondRound + "x");
        assertTrue("A bare, stale, or malformed peer ENDGAME ended the round", service.events.isEmpty());

        service.endGame();
        PeerStatePacket.Decoded sentEnd = service.peerPacket(0);
        assertEquals(PeerStatePacket.EVENT_END_GAME, sentEnd.players[1].eventType);
        assertEquals(3, (int) service.peerRepeatCounts.get(0));

        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + secondRound);
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_ENDGAME, service.events.get(0).getAction());
        assertEquals(secondRound, service.events.get(0).getStringExtra(NetMsg.INTENT_ROUND_TOKEN));

        service.events.clear();
        service.startGame(true, firstRound);
        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + secondRound);
        assertTrue("A previous round's ENDGAME ended the replacement round", service.events.isEmpty());
        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + firstRound);
        assertEquals(NetMsg.NETMSG_ENDGAME, service.events.get(0).getAction());
    }

    @Test
    public void tournamentPeerEndGameMustComeFromTheHostEndpoint() throws Exception {
        Globals.getInstance().mTournamentMode = true;
        Globals.getInstance().mServerIP = teammate;
        register(teammate, 2);
        register(enemy, 17);
        service.startGame(true, PEER_ROUND_TOKEN);

        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + PEER_ROUND_TOKEN);
        assertTrue("A tournament peer ended the host's round", service.events.isEmpty());

        receive(teammate, NetMsg.NETMSG_PEER_ENDGAME + PEER_ROUND_TOKEN);
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_ENDGAME, service.events.get(0).getAction());
    }

    @Test
    public void peerEndGameIsRetainedUntilTheActivityCanConsumeIt() throws Exception {
        final String replacementRound = "77777777-7777-7777-7777-777777777777";
        register(enemy, 17);
        service.startGame(true, PEER_ROUND_TOKEN);

        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + PEER_ROUND_TOKEN);
        Intent pendingEvent = service.consumePendingPeerEndGame();
        assertNotNull("A paused activity lost the authenticated peer ENDGAME", pendingEvent);
        assertEquals(NetMsg.NETMSG_ENDGAME, pendingEvent.getAction());
        assertEquals(PEER_ROUND_TOKEN, pendingEvent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
        assertNull("A retained peer ENDGAME was delivered more than once",
                service.consumePendingPeerEndGame());

        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + PEER_ROUND_TOKEN);
        service.startGame(true, replacementRound);
        assertNull("A previous round's retained ENDGAME crossed into its replacement",
                service.consumePendingPeerEndGame());
    }

    @Test
    public void peerEndDuringPausedStartIsRetainedUntilTheRoundBecomesActive() throws Exception {
        register(enemy, 17);

        // TcpClient broadcasts starts asynchronously. Exercise an ENDGAME that
        // arrives before UDPListenerService has handled that start broadcast.
        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + PEER_ROUND_TOKEN);
        assertTrue("A pre-start peer ENDGAME was delivered as a live event", service.events.isEmpty());
        assertNull("A pre-start peer ENDGAME was consumable before its round was active",
                service.consumePendingPeerEndGame());

        service.startGame(true, PEER_ROUND_TOKEN);
        Intent pendingEvent = service.consumePendingPeerEndGame();
        assertNotNull("A matching peer ENDGAME was lost while the activity was paused", pendingEvent);
        assertEquals(PEER_ROUND_TOKEN,
                pendingEvent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
    }

    @Test
    public void candidatePeerEndCannotCrossThroughADedicatedStart() throws Exception {
        register(enemy, 17);
        receive(enemy, NetMsg.NETMSG_PEER_ENDGAME + PEER_ROUND_TOKEN);

        service.startGame(false, null);
        service.startGame(true, PEER_ROUND_TOKEN);
        assertNull("A tokened peer ENDGAME crossed through a dedicated round",
                service.consumePendingPeerEndGame());
    }

    @Test
    public void stalePeerScoreAndLeaveCannotCrossIntoANewRound() throws Exception {
        final String oldRound = "33333333-3333-3333-3333-333333333333";
        final String currentRound = "44444444-4444-4444-4444-444444444444";
        register(teammate, 2);
        register(enemy, 17);
        service.startGame(true, currentRound);

        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + oldRound + ":1");
        receive(teammate, NetMsg.NETMSG_PEER_TEAMELIMINATED + oldRound + ":17:1");
        receive(enemy, NetMsg.NETMSG_PEER_LEAVE + oldRound);
        assertTrue("A prior-round peer packet changed the current round", service.events.isEmpty());
        assertEquals(Byte.valueOf((byte) 17), Globals.getInstance().mIPTeamMap.get(enemy));

        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + currentRound + ":1");
        assertEquals(NetMsg.NETMSG_ELIMINATED, service.events.get(0).getAction());
        assertEquals(currentRound, service.events.get(0).getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
        receive(enemy, NetMsg.NETMSG_PEER_LEAVE + currentRound);
        assertEquals(NetMsg.NETMSG_LEAVE, service.events.get(1).getAction());
        assertEquals(currentRound, service.events.get(1).getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
    }

    @Test
    public void fixedCommandsRejectTrailingGarbageWithoutRemovingPlayer() throws Exception {
        register(teammate, 2);
        String[] commands = {NetMsg.NETMSG_SHOTFIRED, NetMsg.NETMSG_HIT, NetMsg.NETMSG_OUT,
                NetMsg.NETMSG_ALREADYDEAD,
                NetMsg.NETMSG_ELIMINATED, NetMsg.NETMSG_LEAVE, NetMsg.NETMSG_ENDGAME,
                NetMsg.NETMSG_TEAMELIMINATED, NetMsg.NETMSG_SAMETEAM, NetMsg.NETMSG_ERROR};
        for (String command : commands) receive(teammate, command + "garbage");
        assertTrue(service.events.isEmpty());
        assertEquals(Byte.valueOf((byte) 2), Globals.getInstance().mIPTeamMap.get(teammate));
    }

    @Test
    public void udpDiscoveryDoesNotCreateARosterEntryBeforeTcpRegistration() throws Exception {
        set(service, "mIsListService", true);
        receive(teammate, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "2");

        assertTrue("UDP discovery created an unauthenticated player entry",
                Globals.getInstance().mIPTeamMap.isEmpty());
        assertTrue("UDP discovery created an unauthenticated endpoint entry",
                Globals.getInstance().mTeamIPMap.isEmpty());
    }

    @Test
    public void automaticJoinBalancesAndReservesAllThirtyTwoSlots() throws Exception {
        set(service, "mIsListService", true);
        Globals globals = Globals.getInstance();
        boolean boss = globals.mBossMode, infection = globals.mInfectionMode;
        boolean balanced = globals.mBalancedRandom;
        try {
            globals.mBossMode = false;
            globals.mInfectionMode = false;
            globals.mBalancedRandom = false;
            java.util.Set<Integer> slots = new java.util.HashSet<>();
            slots.add(1); // This phone is the host.
            for (int i = 2; i <= 32; i++) {
                InetAddress address = InetAddress.getByName("127.0.1." + i);
                receive(address, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "0");
                String response = service.endpointMessages.get(service.endpointMessages.size() - 1);
                int slot = Integer.parseInt(response.substring(response.lastIndexOf(':') + 1));
                assertTrue("Duplicate automatic ID " + slot, slots.add(slot));
                if (i == 2) assertEquals("First guest balances the host's team", 17, slot);
                receive(address, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "0");
                assertEquals("Retry changed a reserved ID", response,
                        service.endpointMessages.get(service.endpointMessages.size() - 1));
            }
            assertEquals(32, slots.size());
            receive(InetAddress.getByName("127.0.1.33"),
                    NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "0");
            assertEquals(NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_SAMETEAM,
                    service.endpointMessages.get(service.endpointMessages.size() - 1));
        } finally {
            globals.mBossMode = boss;
            globals.mInfectionMode = infection;
            globals.mBalancedRandom = balanced;
        }
    }

    @Test
    public void sharedLobbyBeaconsReachAnAlreadyHostingPhone() throws Exception {
        set(service, "mIsListService", true);
        receive(teammate, SharedLobby.announcement(true, false));
        assertEquals(1, service.events.size());
        Intent event = service.events.get(0);
        assertEquals(NetMsg.NETMSG_SHAREDLOBBY, event.getAction());
        assertTrue(event.getBooleanExtra(NetMsg.INTENT_LOBBY_DEDICATED, false));
        assertEquals(teammate.getHostAddress(), event.getStringExtra(UDPListenerService.INTENT_SERVERIP));
    }

    @Test
    public void playingPeerHostStillAnswersLobbyDiscoveryForSittingOutPhones() throws Exception {
        set(service, "mIsListService", false);
        set(service, "mGameRunning", true);
        set(service, "mStateAuthority", true);
        receive(teammate, SharedLobby.QUERY + NetMsg.NETWORK_VERSION);
        assertTrue(service.endpointMessages.get(service.endpointMessages.size() - 1)
                .contains(SharedLobby.announcement(false, true)));
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void conflictingDiscoveryAssignsFirstFreeSlotOnTheSameTeam() throws Exception {
        set(service, "mIsListService", true);
        // The host is player 1, and player 2 already occupies the first other
        // slot on team 1. A joining player that requested 1 must receive 3,
        // not a slot from the opposing team.
        register(enemy, 2);

        receive(teammate, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "1");

        assertEquals(1, service.endpointMessages.size());
        assertEquals(NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_SERVERREPLY + ":3",
                service.endpointMessages.get(0));
        assertEquals(teammate, service.endpointRecipients.get(0));
        assertEquals(Globals.getInstance().calcNetworkTeam((byte) 1),
                Globals.getInstance().calcNetworkTeam((byte) 3));
        assertEquals("UDP discovery must not create an unauthenticated roster entry", 1,
                Globals.getInstance().mTeamIPMap.size());
    }

    @Test
    public void simultaneousConflictingDiscoveriesReceiveDistinctReservedSlots() throws Exception {
        set(service, "mIsListService", true);

        receive(teammate, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "1");
        receive(enemy, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "1");

        assertEquals(NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_SERVERREPLY + ":2",
                service.endpointMessages.get(0));
        assertEquals(NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_SERVERREPLY + ":3",
                service.endpointMessages.get(1));
        assertEquals("Discovery reservations must not become roster entries", 0,
                Globals.getInstance().mTeamIPMap.size());
    }

    @Test
    public void assignedServerReplyCarriesReplacementIdIntoTheTcpJoin() throws Exception {
        beginJoin(teammate);

        receive(teammate, NetMsg.NETMSG_SERVERREPLY_ASSIGNMENT_PREFIX + "3");

        assertEquals(1, service.events.size());
        Intent reply = service.events.get(0);
        assertEquals(NetMsg.NETMSG_SERVERREPLY, reply.getAction());
        assertEquals(3, reply.getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte) 0));
        assertEquals(teammate, Globals.getInstance().mServerIP);
        assertFalse(flag("mScanRunning"));
    }

    @Test
    public void passiveListenerForwardsOnlyAValidGameInvitation() throws Exception {
        set(service, "mPassiveInviteListener", true);
        receive(teammate, NetMsg.NETMSG_GAMEINVITE_PREFIX + NetMsg.NETWORK_VERSION + ":"
                + PEER_ROUND_TOKEN);

        assertEquals(1, service.events.size());
        Intent invite = service.events.get(0);
        assertEquals(NetMsg.NETMSG_GAMEINVITE, invite.getAction());
        assertEquals(teammate.getHostAddress(),
                invite.getStringExtra(UDPListenerService.INTENT_SERVERIP));
        assertEquals(PEER_ROUND_TOKEN,
                invite.getStringExtra(UDPListenerService.INTENT_GAME_INVITE_TOKEN));

        service.events.clear();
        receive(enemy, NetMsg.NETMSG_GAMEINVITE_PREFIX + "99:" + PEER_ROUND_TOKEN);
        receive(enemy, NetMsg.NETMSG_GAMEINVITE_PREFIX + NetMsg.NETWORK_VERSION + ":not-a-token");
        assertTrue("Malformed or incompatible invitations reached the UI", service.events.isEmpty());
    }

    @Test
    public void activeNetworkSessionIgnoresGameInvitations() throws Exception {
        receive(teammate, NetMsg.NETMSG_GAMEINVITE_PREFIX + NetMsg.NETWORK_VERSION + ":"
                + PEER_ROUND_TOKEN);
        assertTrue("A lobby or game session was replaced by an unsolicited invite", service.events.isEmpty());
    }

    @Test
    public void passiveListenerForwardsOnlyACompatibleLobbyInvitation() throws Exception {
        set(service, "mPassiveInviteListener", true);
        receive(teammate, NetMsg.NETMSG_LOBBYINVITE_PREFIX + NetMsg.NETWORK_VERSION);

        assertEquals(1, service.events.size());
        Intent invite = service.events.get(0);
        assertEquals(NetMsg.NETMSG_LOBBYINVITE, invite.getAction());
        assertEquals(teammate.getHostAddress(),
                invite.getStringExtra(UDPListenerService.INTENT_SERVERIP));

        service.events.clear();
        receive(enemy, NetMsg.NETMSG_LOBBYINVITE_PREFIX + "99");
        assertTrue("An incompatible lobby invitation reached the UI", service.events.isEmpty());
    }

    @Test
    public void idleLobbyForwardsTakeoverButPeerRoundDoesNot() throws Exception {
        set(service, "keepListening", true);
        receive(teammate, NetMsg.NETMSG_HOSTTAKEOVER_PREFIX + NetMsg.NETWORK_VERSION);

        assertEquals(1, service.events.size());
        Intent takeover = service.events.get(0);
        assertEquals(NetMsg.NETMSG_HOSTTAKEOVER, takeover.getAction());
        assertEquals(teammate.getHostAddress(),
                takeover.getStringExtra(UDPListenerService.INTENT_SERVERIP));

        service.events.clear();
        set(service, "mPeerGame", true);
        receive(enemy, NetMsg.NETMSG_HOSTTAKEOVER_PREFIX + NetMsg.NETWORK_VERSION);
        assertTrue("A takeover packet affected a running peer game", service.events.isEmpty());
    }

    @Test
    public void invitedJoinReusesThePassiveListenerInsteadOfReportingFailure() throws Exception {
        WifiManager manager = (WifiManager) service.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        service.multicastLock = manager.createMulticastLock("Lobby reuse regression");
        service.multicastLock.setReferenceCounted(false);
        service.multicastLock.acquire();
        set(service, "mPassiveInviteListener", true);
        set(service, "doneListening", false);
        set(service, "keepListening", true);
        set(service, "mReadyToScan", 1);

        assertTrue(service.joinGameInvite(teammate));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertTrue(flag("mScanRunning"));
        assertFalse(flag("mPassiveInviteListener"));
        assertEquals("Promoting a passive listener must retain its bound-socket readiness", 1,
                ((Integer) get(service, "mReadyToScan")).intValue());
        assertEquals(1, service.listenerStarts);
        assertTrue("Accepting an invite emitted a spurious join failure", service.events.isEmpty());
        assertTrue("Reusing the lobby listener disabled Wi-Fi host discovery",
                service.multicastLock.isHeld());
        service.stopListen();
        assertFalse("Stopping the lobby leaked its multicast lock", service.multicastLock.isHeld());
    }

    @Test
    public void returningDedicatedHostKeepsLobbyDiscoveryButReleasesGameplayWifi() throws Exception {
        Globals.getInstance().mPlayerID = 0;
        Globals.getInstance().mServerIP = InetAddress.getByName("127.0.0.1");
        service.startAuthoritativeStateTicks(PEER_ROUND_TOKEN);
        assertTrue(service.multicastLock.isHeld());
        assertTrue(service.wifiLock.isHeld());

        service.finishAuthoritativeStateTicks();

        assertTrue("Returning to the lobby disabled host discovery", service.multicastLock.isHeld());
        assertFalse("Lobby kept the gameplay Wi-Fi power mode", service.wifiLock.isHeld());
        service.stopListen();
        assertFalse(service.multicastLock.isHeld());
    }

    @Test
    public void hostInvitationTemporarilyAllowsLateDiscovery() throws Exception {
        set(service, "keepListening", true);
        set(service, "mBroadcastAddress", teammate);
        set(service, "mIsListService", false);

        assertTrue(service.inviteNearbyPlayers(PEER_ROUND_TOKEN));
        assertTrue(flag("mIsListService"));
        assertTrue(flag("mInviteTemporarilyAllowsJoin"));

        service.allowJoin(true);
        assertTrue(flag("mIsListService"));
        assertFalse("An explicit host policy must supersede the invitation timer",
                flag("mInviteTemporarilyAllowsJoin"));
    }

    @Test
    public void conflictingDiscoveryDoesNotDeadlockWithLobbyReplacement() throws Exception {
        Globals globals = Globals.getInstance();
        Semaphore originalTeams = globals.mTeamIPMapSemaphore;
        PausingFirstAcquireSemaphore teams = new PausingFirstAcquireSemaphore();
        Thread discovery = null;
        Thread replacement = null;
        Throwable[] failures = new Throwable[2];
        globals.mTeamIPMapSemaphore = teams;
        try {
            set(service, "mIsListService", true);
            discovery = new Thread(() -> {
                try {
                    receive(teammate, NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION + "1");
                } catch (Throwable error) {
                    failures[0] = error;
                }
            }, "SimpleCoil duplicate discovery");
            discovery.start();
            assertTrue("Duplicate discovery did not acquire the team map",
                    teams.awaitFirstAcquire(2000));

            replacement = new Thread(() -> {
                try {
                    service.joinServer(enemy, 17509);
                } catch (Throwable error) {
                    failures[1] = error;
                }
            }, "SimpleCoil replace UDP lobby");
            replacement.start();
            assertTrue("Lobby replacement did not reach the team map",
                    awaitQueued(teams, 2000));

            teams.resumeFirstAcquire();
            discovery.join(2000);
            replacement.join(2000);
            assertFalse("Duplicate discovery deadlocked with lobby replacement", discovery.isAlive());
            assertFalse("Lobby replacement deadlocked with duplicate discovery", replacement.isAlive());
            assertNull("Duplicate discovery failed", failures[0]);
            assertNull("Lobby replacement failed", failures[1]);
            assertEquals(1, service.listenerStarts);
        } finally {
            teams.resumeFirstAcquire();
            if (replacement != null && replacement.isAlive())
                replacement.interrupt();
            if (discovery != null && discovery.isAlive())
                discovery.interrupt();
            if (replacement != null)
                replacement.join(2000);
            if (discovery != null)
                discovery.join(2000);
            globals.mTeamIPMapSemaphore = originalTeams;
        }
    }

    @Test
    public void udpLeaveCannotRemoveALiveTcpRosterEntry() throws Exception {
        register(teammate, 2);
        receive(teammate, NetMsg.NETMSG_LEAVE);

        assertEquals(Byte.valueOf((byte) 2), Globals.getInstance().mIPTeamMap.get(teammate));
        assertEquals(teammate, Globals.getInstance().mTeamIPMap.get((byte) 2));
        assertTrue("UDP leave bypassed TCP roster lifecycle", service.events.isEmpty());
    }

    @Test
    public void peerLeaveRemovesPeerRosterAndNotifiesRemainingPlayers() throws Exception {
        register(teammate, 2);
        startPeerGame();

        receive(teammate, NetMsg.NETMSG_PEER_LEAVE + PEER_ROUND_TOKEN);

        assertTrue(Globals.getInstance().mIPTeamMap.isEmpty());
        assertTrue(Globals.getInstance().mTeamIPMap.isEmpty());
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_LEAVE, service.events.get(0).getAction());
        assertEquals(2, service.events.get(0).getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte) 0));
    }

    @Test
    public void peerLeaveCannotOvertakeASequencedFinalScoreEvent() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        startPeerGame();

        receive(enemy, NetMsg.NETMSG_PEER_LEAVE + PEER_ROUND_TOKEN);
        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":1");
        assertEquals(2, service.events.size());
        assertEquals(NetMsg.NETMSG_ELIMINATED, service.events.get(1).getAction());
        assertEquals(17, service.events.get(1).getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte) 0));

        receive(teammate, NetMsg.NETMSG_PEER_LEAVE + PEER_ROUND_TOKEN);
        receive(teammate, NetMsg.NETMSG_PEER_TEAMELIMINATED + PEER_ROUND_TOKEN + ":17:1");
        assertEquals(4, service.events.size());
        assertEquals(NetMsg.NETMSG_TEAMELIMINATED, service.events.get(3).getAction());
    }

    @Test
    public void peerGrenadePairingTracksKnownPlayerAndRejectsStaleOrUnknownUpdates() throws Exception {
        register(teammate, 2);
        Globals globals = Globals.getInstance();
        int[] originalPairings;
        Globals.getmGrenadePairingsSemaphore();
        try {
            originalPairings = globals.mGrenadePairings.clone();
            for (int index = 0; index < globals.mGrenadePairings.length; index++)
                globals.mGrenadePairings[index] = Globals.INVALID_PLAYER_ID;
            globals.mGrenadePairings[4] = 2;
        } finally {
            globals.mGrenadePairingsSemaphore.release();
        }
        try {
            startPeerGame();
            receive(teammate, NetMsg.NETMSG_GRENADEPAIR
                    + "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb:1:5");
            assertEquals("A prior-round pairing changed the current round", Globals.INVALID_PLAYER_ID,
                    globals.mGrenadePairings[5]);
            receive(teammate, NetMsg.NETMSG_GRENADEPAIR + PEER_ROUND_TOKEN + ":1:3");
            assertEquals(2, globals.mGrenadePairings[3]);
            assertEquals("A new pairing retained the player's old grenade", Globals.INVALID_PLAYER_ID,
                    globals.mGrenadePairings[4]);

            receive(teammate, NetMsg.NETMSG_GRENADEPAIR + PEER_ROUND_TOKEN + ":2:0");
            assertEquals("A peer disarm did not clear its prior pairing", Globals.INVALID_PLAYER_ID,
                    globals.mGrenadePairings[3]);
            receive(teammate, NetMsg.NETMSG_GRENADEPAIR + PEER_ROUND_TOKEN + ":1:4");
            assertEquals("A delayed pairing revived after a newer disarm", Globals.INVALID_PLAYER_ID,
                    globals.mGrenadePairings[4]);

            receive(stranger, NetMsg.NETMSG_GRENADEPAIR + PEER_ROUND_TOKEN + ":3:5");
            assertEquals("An unregistered sender claimed a grenade", Globals.INVALID_PLAYER_ID,
                    globals.mGrenadePairings[5]);
        } finally {
            Globals.getmGrenadePairingsSemaphore();
            try {
                System.arraycopy(originalPairings, 0, globals.mGrenadePairings, 0,
                        globals.mGrenadePairings.length);
            } finally {
                globals.mGrenadePairingsSemaphore.release();
            }
        }
    }

    @Test
    public void peerGrenadePublisherUpdatesLocalStateAndRepeatsTheLatestSnapshot() throws Exception {
        register(teammate, 2);
        Globals globals = Globals.getInstance();
        byte originalPairedGrenade = globals.mPairedGrenadeID;
        int[] originalPairings;
        Globals.getmGrenadePairingsSemaphore();
        try {
            originalPairings = globals.mGrenadePairings.clone();
            for (int index = 0; index < globals.mGrenadePairings.length; index++)
                globals.mGrenadePairings[index] = Globals.INVALID_PLAYER_ID;
        } finally {
            globals.mGrenadePairingsSemaphore.release();
        }
        try {
            startPeerGame();
            globals.mPairedGrenadeID = 3;
            service.publishPeerGrenadePairing();
            assertEquals(1, globals.mGrenadePairings[3]);
            assertEquals(3, service.peerPacket(0).players[1].grenadeID);
            assertEquals(3, (int) service.peerRepeatCounts.get(0));

            globals.mPairedGrenadeID = 0;
            service.publishPeerGrenadePairing();
            assertEquals(Globals.INVALID_PLAYER_ID, globals.mGrenadePairings[3]);
            assertEquals(0, service.peerPacket(1).players[1].grenadeID);
            assertEquals(3, (int) service.peerRepeatCounts.get(1));

            service.startGame(false);
            globals.mPairedGrenadeID = 4;
            service.publishPeerGrenadePairing();
            assertEquals("Dedicated games must retain TCP-authoritative pairings", 2,
                    service.peerStatePackets.size());
            assertEquals(Globals.INVALID_PLAYER_ID, globals.mGrenadePairings[4]);
        } finally {
            globals.mPairedGrenadeID = originalPairedGrenade;
            Globals.getmGrenadePairingsSemaphore();
            try {
                System.arraycopy(originalPairings, 0, globals.mGrenadePairings, 0,
                        globals.mGrenadePairings.length);
            } finally {
                globals.mGrenadePairingsSemaphore.release();
            }
        }
    }

    @Test
    public void peerEliminationEventsAreSequencedAndCannotAwardDuplicatePoints() throws Exception {
        register(enemy, 17);
        register(teammate, 2);
        startPeerGame();

        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":1");
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_ELIMINATED, service.events.get(0).getAction());
        assertEquals(17, service.events.get(0).getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte) 0));
        assertEquals(1L, service.events.get(0).getLongExtra(NetMsg.INTENT_EVENT_SEQUENCE, 0));

        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":1");
        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":0");
        receive(teammate, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":2");
        receive(stranger, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":2");
        assertEquals("Duplicate, invalid, teammate, or unknown score events changed the score", 1,
                service.events.size());

        receive(enemy, NetMsg.NETMSG_PEER_ELIMINATED + PEER_ROUND_TOKEN + ":2");
        assertEquals(2, service.events.size());
        assertEquals(2L, service.events.get(1).getLongExtra(NetMsg.INTENT_EVENT_SEQUENCE, 0));
    }

    @Test
    public void peerTeamEliminationEventsAreSequencedAndValidateBothTeams() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        startPeerGame();

        receive(teammate, NetMsg.NETMSG_PEER_TEAMELIMINATED + PEER_ROUND_TOKEN + ":17:1");
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_TEAMELIMINATED, service.events.get(0).getAction());

        receive(teammate, NetMsg.NETMSG_PEER_TEAMELIMINATED + PEER_ROUND_TOKEN + ":17:1");
        receive(teammate, NetMsg.NETMSG_PEER_TEAMELIMINATED + PEER_ROUND_TOKEN + ":2:2");
        receive(enemy, NetMsg.NETMSG_PEER_TEAMELIMINATED + PEER_ROUND_TOKEN + ":2:1");
        assertEquals("Repeated or invalid team score relays changed the team score", 1,
                service.events.size());

        receive(teammate, NetMsg.NETMSG_PEER_TEAMELIMINATED + PEER_ROUND_TOKEN + ":17:2");
        assertEquals(2, service.events.size());
    }

    @Test
    public void peerPublisherBroadcastsSequencedStateAndLeaves() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        startPeerGame();

        service.publishPeerElimination((byte) 17);
        assertEquals(1, service.combatPackets.size());
        CombatPacket.Decoded elimination = service.combatPacket(0);
        assertEquals(CombatPacket.KIND_EVENT, elimination.kind);
        assertEquals(PeerStatePacket.EVENT_ELIMINATED, elimination.eventType);
        assertEquals(1, elimination.senderID);
        assertEquals(17, elimination.targetID);

        // A target ACK prevents this test's delayed retry callbacks from
        // obscuring the packet-type assertions below.
        receiveCombat(enemy, CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_ACK,
                PeerStatePacket.EVENT_ELIMINATED, 17, 1, elimination.eventSequence));

        service.publishPeerTeamElimination((byte) 17, 1, (byte) 2);
        assertEquals(0, service.peerStatePackets.size());

        service.announcePeerLeave();
        assertEquals(PeerStatePacket.EVENT_LEAVE, service.peerPacket(0).players[1].eventType);
        assertEquals(3, (int) service.peerRepeatCounts.get(0));

        service.peerStatePackets.clear();
        service.peerRepeatCounts.clear();
        service.combatPackets.clear();
        service.startGame(false);
        service.publishPeerElimination((byte) 17);
        service.publishPeerTeamElimination((byte) 17, 2, (byte) 2);
        service.announcePeerLeave();
        assertEquals(0, service.peerStatePackets.size());
        assertEquals(0, service.combatPackets.size());
    }

    @Test
    public void compactCombatIsAckedImmediatelyAndDuplicateEventsAreIgnored()
            throws Exception {
        register(enemy, 17);
        service.startGame(false, PEER_ROUND_TOKEN);
        byte[] hit = CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_EVENT,
                PeerStatePacket.EVENT_HIT, 17, 1, 42);

        receiveCombat(enemy, hit);
        receiveCombat(enemy, hit);

        assertEquals("A retried hit was applied twice", 1, service.events.size());
        assertEquals(NetMsg.NETMSG_HIT, service.events.get(0).getAction());
        assertEquals("Every received copy must be ACKed in case the first ACK was lost",
                2, service.combatAcknowledgements.size());
        CombatPacket.Decoded ack = CombatPacket.decode(
                service.combatAcknowledgements.get(0), 0, CombatPacket.PACKET_BYTES);
        assertNotNull(ack);
        assertEquals(CombatPacket.KIND_ACK, ack.kind);
        assertEquals(1, ack.senderID);
        assertEquals(17, ack.targetID);
        assertEquals(42, ack.eventSequence);
        assertEquals(enemy, service.combatAckRecipients.get(0));
    }

    @Test
    public void nonTargetOverhearsCombatWithoutActingOrAcking() throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        service.startGame(false, PEER_ROUND_TOKEN);
        byte[] hitPlayerTwo = CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_EVENT,
                PeerStatePacket.EVENT_HIT, 17, 2, 43);

        receiveCombat(enemy, hitPlayerTwo);

        assertTrue(service.events.isEmpty());
        assertTrue(service.combatAcknowledgements.isEmpty());
        long[] seen = (long[]) get(service, "mCombatHighestSequences");
        assertEquals("The observer did not record the overheard event", 43, seen[17]);
    }

    @Test
    public void targetAckCancelsFastRetries() throws Exception {
        register(enemy, 17);
        startPeerGame();
        service.publishPeerElimination((byte) 17);
        CombatPacket.Decoded event = service.combatPacket(0);
        byte[] ack = CombatPacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), CombatPacket.KIND_ACK,
                event.eventType, 17, 1, event.eventSequence);

        receiveCombat(enemy, ack);
        int packetsAtAcknowledgement = service.combatPackets.size();
        Object[] pending = (Object[]) get(service, "mPendingCombatEvents");
        assertNull("The acknowledged combat event remained queued",
                pending[(int) (event.eventSequence % pending.length)]);
        Thread.sleep(90);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        assertEquals("An ACKed combat event was retried after acknowledgement",
                packetsAtAcknowledgement, service.combatPackets.size());
    }

    @Test
    public void missingAckGetsOnlyTwoFastRetries() throws Exception {
        register(enemy, 17);
        startPeerGame();
        service.publishPeerElimination((byte) 17);

        long deadline = SystemClock.elapsedRealtime() + 500;
        while (service.combatPackets.size() < 3
                && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(5);
        assertEquals("Combat did not use the initial/20 ms/60 ms send schedule",
                3, service.combatPackets.size());
        assertEquals(Collections.singletonList(enemy), service.combatRecipients.get(1));
        assertEquals(Collections.singletonList(enemy), service.combatRecipients.get(2));
        Thread.sleep(80);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertEquals("Combat retries exceeded the three-attempt ceiling",
                3, service.combatPackets.size());
    }

    @Test
    public void missingAuthorityTickRebuildsOnlyNewerStateFromOverheardGossip()
            throws Exception {
        register(teammate, 2);
        register(enemy, 17);
        Globals.getInstance().mServerIP = enemy;
        service.startGame(false, PEER_ROUND_TOKEN);

        PeerStatePacket.PlayerState[] gossipRows = new PeerStatePacket.PlayerState[33];
        gossipRows[2] = new PeerStatePacket.PlayerState(2, PeerStatePacket.FLAG_PRESENT,
                41, 0, PeerStatePacket.EVENT_NONE, 0, Globals.GAME_STATE_RUNNING,
                0, 7, 0, 5, 10, 29, 0, 0, 0);
        byte[] gossip = PeerStatePacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), 1, 2,
                Globals.GAME_MODE_2TEAMS, gossipRows);
        receiveState(teammate, gossip);

        Method recover = UDPListenerService.class.getDeclaredMethod(
                "recoverStateFromGossip", String.class);
        recover.setAccessible(true);
        recover.invoke(service, PEER_ROUND_TOKEN);
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_TEAMSCORESTATE, service.events.get(0).getAction());
        assertEquals(7, service.events.get(0).getIntExtra(NetMsg.INTENT_TEAMSCORE, -1));

        // A late host tick carrying an older copy of that row must not roll
        // back the state reconstructed during the 20% grace-window fallback.
        PeerStatePacket.PlayerState[] staleRows = new PeerStatePacket.PlayerState[33];
        staleRows[2] = new PeerStatePacket.PlayerState(2, PeerStatePacket.FLAG_PRESENT,
                40, 0, PeerStatePacket.EVENT_NONE, 0, Globals.GAME_STATE_RUNNING,
                0, 1, 0, 5, 10, 30, 0, 0, 0);
        byte[] authority = PeerStatePacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), 1, 0,
                Globals.GAME_MODE_2TEAMS, staleRows);
        receiveState(enemy, authority);

        PeerStatePacket.PlayerState[] applied =
                (PeerStatePacket.PlayerState[]) get(service, "mAppliedPeerStates");
        assertEquals(41, applied[2].ownerSequence);
        assertEquals(7, applied[2].score);
        assertEquals("Stale authority data emitted a rollback update", 1, service.events.size());
        assertEquals(UDPListenerService.GAME_TICK_INTERVAL_MS / 5,
                UDPListenerService.GAME_TICK_DRIFT_GRACE_MS);
    }

    @Test
    public void peerPhoneHostStillAppliesEventsWhilePublishingAuthorityTicks()
            throws Exception {
        register(enemy, 17);
        service.startGame(true, PEER_ROUND_TOKEN, true);
        PeerStatePacket.PlayerState[] rows = new PeerStatePacket.PlayerState[33];
        rows[17] = new PeerStatePacket.PlayerState(17, PeerStatePacket.FLAG_PRESENT,
                2, 1, PeerStatePacket.EVENT_HIT, 1, Globals.GAME_STATE_RUNNING,
                0, 0, 0, 5, 10, 29, 0, 0, 0);
        byte[] gossip = PeerStatePacket.encode(NetMsg.NETWORK_VERSION_NUMBER,
                java.util.UUID.fromString(PEER_ROUND_TOKEN), 1, 17,
                Globals.GAME_MODE_2TEAMS, rows);

        receiveState(enemy, gossip);

        boolean hitDelivered = false;
        for (Intent event : service.events) {
            if (NetMsg.NETMSG_HIT.equals(event.getAction())) {
                hitDelivered = true;
                assertEquals(17, event.getByteExtra(
                        UDPListenerService.INTENT_PLAYERID, (byte) 0));
            }
        }
        assertTrue("The phone hosting peer authority lost its own hit event", hitDelivered);
    }

    @Test
    public void validCombatFeedbackEventsKeepTheirPlayerIds() throws Exception {
        register(enemy, 17);
        String[] commands = {NetMsg.NETMSG_HIT, NetMsg.NETMSG_OUT, NetMsg.NETMSG_ALREADYDEAD,
                NetMsg.NETMSG_ELIMINATED};
        for (String command : commands) receive(enemy, command);
        assertEquals(commands.length, service.events.size());
        for (int index = 0; index < commands.length; index++) {
            assertEquals(commands[index], service.events.get(index).getAction());
            assertEquals(17, service.events.get(index).getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte) 0));
        }
    }

    @Test
    public void lateIdConflictCannotKickPlayerOutOfActiveGame() throws Exception {
        receive(teammate, NetMsg.NETMSG_SAMETEAM);
        receive(teammate, NetMsg.NETMSG_VERSIONERROR);
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void manualJoinIgnoresRepliesAndRejectionsFromAnotherHost() throws Exception {
        beginJoin(teammate);
        receive(stranger, NetMsg.NETMSG_SERVERREPLY);
        receive(stranger, NetMsg.NETMSG_SAMETEAM);
        receiveRaw(stranger, NetMsg.NETMSG_VERSIONERROR);
        receive(teammate, NetMsg.NETMSG_SERVERREPLY + "garbage");
        assertTrue(service.events.isEmpty());
        assertTrue(flag("mScanRunning"));
        assertNull(Globals.getInstance().mServerIP);
    }

    @Test
    public void successfulReplyCancelsTimeoutAndKeepsListenerRunning() throws Exception {
        CountDownTimer pending = beginJoin(teammate);
        receive(teammate, NetMsg.NETMSG_SERVERREPLY);
        runOnMain(pending::onFinish);
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_SERVERREPLY, service.events.get(0).getAction());
        assertEquals(teammate, Globals.getInstance().mServerIP);
        assertFalse(flag("mScanRunning"));
        assertTrue(flag("keepListening"));
        assertNull(get(service, "mJoinTimer"));
    }

    @Test
    public void broadcastDiscoveryAcceptsAReplyFromTheDiscoveredHost() throws Exception {
        InetAddress broadcast = InetAddress.getByName("127.255.255.255");
        set(service, "mBroadcastAddress", broadcast);
        beginJoin(broadcast);
        receive(teammate, NetMsg.NETMSG_SERVERREPLY);
        assertEquals(teammate, Globals.getInstance().mServerIP);
        assertEquals(NetMsg.NETMSG_SERVERREPLY, service.events.get(0).getAction());
    }

    @Test
    public void versionRejectionIsRecognizedWithAndWithoutPrefix() throws Exception {
        beginJoin(teammate);
        receiveRaw(teammate, NetMsg.NETMSG_VERSIONERROR);
        assertEquals(NetMsg.NETMSG_VERSIONERROR, service.events.get(0).getAction());
        assertFalse(flag("mScanRunning"));
        assertFalse(flag("keepListening"));
        beginJoin(teammate);
        receive(teammate, NetMsg.NETMSG_VERSIONERROR);
        assertEquals(2, service.events.size());
        assertEquals(NetMsg.NETMSG_VERSIONERROR, service.events.get(1).getAction());
    }

    @Test
    public void duplicateIdRejectionStopsRetriesWithoutAFollowupTimeout() throws Exception {
        CountDownTimer pending = beginJoin(teammate);
        receive(teammate, NetMsg.NETMSG_SAMETEAM);
        runOnMain(pending::onFinish);
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_SAMETEAM, service.events.get(0).getAction());
        assertFalse(flag("mScanRunning"));
        assertFalse(flag("keepListening"));
    }

    @Test
    public void oldTimeoutCannotCancelTheNextJoinAttempt() throws Exception {
        CountDownTimer old = beginJoin(teammate);
        service.stopListen();
        CountDownTimer current = beginJoin(enemy);
        runOnMain(old::onFinish);
        assertTrue(flag("mScanRunning"));
        assertSame(current, get(service, "mJoinTimer"));
        assertTrue(service.events.isEmpty());
        receive(enemy, NetMsg.NETMSG_SERVERREPLY);
        assertEquals(enemy, Globals.getInstance().mServerIP);
    }

    @Test
    public void currentTimeoutStillFailsExactlyOnce() throws Exception {
        CountDownTimer current = beginJoin(teammate);
        runOnMain(current::onFinish);
        runOnMain(current::onFinish);
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_FAILEDTOJOIN, service.events.get(0).getAction());
        assertFalse(flag("keepListening"));
    }

    @Test
    public void stoppingBeforeTimerIsPostedDoesNotStartNewRetries() throws Exception {
        runOnMain(() -> {
            service.joinServer(teammate, 17509);
            service.stopListen();
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        assertNull(get(service, "mJoinTimer"));
        assertFalse(flag("mScanRunning"));
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void destroyedServiceCannotRestartDiscoveryOrListener() throws Exception {
        beginJoin(teammate);
        destroy(service);
        service.realListener = true;
        service.joinServer(teammate, 17509);
        service.startListenForUDPMessage();
        assertFalse(flag("keepListening"));
        assertFalse(flag("mScanRunning"));
        assertNull(get(service, "mJoinTimer"));
        assertNull(get(service, "mUDPMessageThread"));
    }

    @Test
    public void invalidEndpointsFailWithoutStartingNetworkWork() throws Exception {
        service.joinServer((InetAddress) null, 17509);
        service.joinServer(teammate, null);
        service.joinServer(teammate, 0);
        service.joinServer(teammate, 65536);
        assertEquals(4, service.events.size());
        assertEquals(0, service.listenerStarts);
        assertFalse(flag("mScanRunning"));
        assertNull(get(service, "mJoinTimer"));
    }

    @Test
    public void missingDhcpLeaseDoesNotCreateAGlobalBroadcastAddress() throws Exception {
        assertNull(UDPListenerService.broadcastAddressForDhcp(0, 0));
        assertNull(UDPListenerService.broadcastAddressForDhcp(0, 0x00FFFFFF));
        assertEquals("192.168.1.255", UDPListenerService.broadcastAddressForDhcp(
                0x0101A8C0, 0x00FFFFFF).getHostAddress());
    }

    @Test
    public void phoneHotspotBroadcastCanBeDerivedWithoutADhcpLease() throws Exception {
        assertEquals("192.168.43.255", UDPListenerService.broadcastAddressForPrefix(
                InetAddress.getByName("192.168.43.1"), (short) 24).getHostAddress());
        assertEquals("172.20.15.255", UDPListenerService.broadcastAddressForPrefix(
                InetAddress.getByName("172.20.8.1"), (short) 21).getHostAddress());
        assertNull(UDPListenerService.broadcastAddressForPrefix(
                InetAddress.getByName("192.168.43.1"), (short) 33));
    }

    @Test
    public void failedHostCreationCancelsAnOlderJoinBeforeItCanSucceed() throws Exception {
        // A user can select Create Server while a previous discovery request is
        // still shutting down. Reporting that failure alone leaves the old scan
        // able to accept a late SERVERREPLY and join a server the user abandoned.
        set(service, "doneListening", false);
        set(service, "keepListening", true);
        set(service, "mScanRunning", true);
        set(service, "mJoinAddress", teammate);
        set(service, "mBroadcastScan", false);

        service.createServer();

        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_FAILEDTOJOIN, service.events.get(0).getAction());
        assertFalse(flag("keepListening"));
        assertFalse(flag("mScanRunning"));

        receive(teammate, NetMsg.NETMSG_SERVERREPLY);
        assertEquals("A late discovery reply restarted the abandoned join", 1, service.events.size());
        assertNull(Globals.getInstance().mServerIP);
    }

    @Test
    public void failedReplacementJoinCancelsAnOlderJoinBeforeItCanSucceed() throws Exception {
        // A second Join can race an existing discovery listener while it is
        // shutting down. Reporting that failure alone leaves the earlier scan
        // able to accept a late SERVERREPLY for a host the player replaced.
        set(service, "doneListening", false);
        set(service, "keepListening", true);
        set(service, "mScanRunning", true);
        set(service, "mJoinAddress", teammate);
        set(service, "mBroadcastScan", false);

        service.joinServer(enemy, 17509);

        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_FAILEDTOJOIN, service.events.get(0).getAction());
        assertFalse(flag("keepListening"));
        assertFalse(flag("mScanRunning"));

        receive(teammate, NetMsg.NETMSG_SERVERREPLY);
        assertEquals("A late discovery reply restarted the abandoned join", 1, service.events.size());
        assertNull(Globals.getInstance().mServerIP);
    }

    @Test
    public void failedBroadcastJoinCancelsAnOlderJoinBeforeDhcpLookup() throws Exception {
        // The normal Join button must retire an active scan before checking the
        // current Wi-Fi lease. A lost lease used to report failure but leave the
        // old scan able to accept a late SERVERREPLY.
        set(service, "doneListening", false);
        set(service, "keepListening", true);
        set(service, "mScanRunning", true);
        set(service, "mJoinAddress", teammate);
        set(service, "mBroadcastScan", false);

        service.joinServer();

        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_FAILEDTOJOIN, service.events.get(0).getAction());
        assertFalse(flag("keepListening"));
        assertFalse(flag("mScanRunning"));

        receive(teammate, NetMsg.NETMSG_SERVERREPLY);
        assertEquals("A late discovery reply restarted the abandoned join", 1, service.events.size());
        assertNull(Globals.getInstance().mServerIP);
    }

    @Test
    public void emptyNormalizedAddressDoesNotJoinLocalhost() throws Exception {
        service.joinServer("/ ");
        assertEquals(1, service.events.size());
        assertEquals(NetMsg.NETMSG_FAILEDTOJOIN, service.events.get(0).getAction());
        assertEquals(0, service.listenerStarts);
    }

    @Test
    public void cancelledLookupCannotRestartDiscovery() throws Exception {
        synchronized (get(service, "mListenerStateLock")) {
            service.joinServer(teammate.getHostAddress());
            service.endScanning();
        }
        awaitLookups();
        assertEquals(0, service.listenerStarts);
        assertFalse(flag("mScanRunning"));
        assertTrue(service.events.isEmpty());
    }

    @Test
    public void newerJoinSupersedesPendingLookup() throws Exception {
        synchronized (get(service, "mListenerStateLock")) {
            service.joinServer(teammate.getHostAddress());
            service.joinServer(enemy, 17509);
        }
        awaitLookups();
        assertEquals(1, service.listenerStarts);
        receive(teammate, NetMsg.NETMSG_SERVERREPLY);
        assertTrue(service.events.isEmpty());
        receive(enemy, NetMsg.NETMSG_SERVERREPLY);
        assertEquals(enemy, Globals.getInstance().mServerIP);
    }

    @Test
    public void rapidManualJoinsUseOneBoundedLatestLookupQueue() throws Exception {
        service.blockFirstLookup = true;
        service.joinServer(teammate.getHostAddress());
        assertTrue("First lookup did not start", service.lookupStarted.await(2000, TimeUnit.MILLISECONDS));

        for (int count = 0; count < 64; count++)
            service.joinServer(enemy.getHostAddress());

        ThreadPoolExecutor executor = (ThreadPoolExecutor) get(service, "mLookupExecutor");
        assertEquals(1, executor.getPoolSize());
        assertTrue(executor.getQueue().size() <= UDPListenerService.MAX_PENDING_SERVER_LOOKUPS);

        service.releaseLookup.countDown();
        awaitLookups();
        assertEquals(1, service.listenerStarts);
    }

    @Test
    public void serviceRestartCommandCannotUndoAnExplicitStop() throws Exception {
        service.stopListen();
        service.onStartCommand(null, 0, 1);
        assertFalse(flag("keepListening"));
    }

    @Test
    public void actualUdpJoinAndReplyStillWork() throws Exception {
        service.realListener = true;
        try (DatagramSocket host = new DatagramSocket(new InetSocketAddress(teammate, 0))) {
            host.setSoTimeout(3000);
            service.joinServer(teammate, host.getLocalPort());
            DatagramPacket request = new DatagramPacket(new byte[100], 100);
            host.receive(request);
            assertEquals(NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_JOIN + NetMsg.NETWORK_VERSION
                            + (Globals.getInstance().mLobbyAutoAssign ? "0" : "1"),
                    new String(request.getData(), request.getOffset(), request.getLength(), StandardCharsets.UTF_8));
            long deadline = SystemClock.elapsedRealtime() + 2000;
            while (get(service, "mSocket") == null && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(10);
            assertNotNull(get(service, "mSocket"));
            byte[] reply = (NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_SERVERREPLY).getBytes(StandardCharsets.UTF_8);
            host.send(new DatagramPacket(reply, reply.length, InetAddress.getByName("127.0.0.1"), 17500));
            deadline = SystemClock.elapsedRealtime() + 2000;
            while (service.events.isEmpty() && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(10);
            assertEquals(NetMsg.NETMSG_SERVERREPLY, service.events.get(0).getAction());
            assertEquals(teammate, Globals.getInstance().mServerIP);
            assertFalse(flag("mScanRunning"));
        }
    }

    @Test
    public void closedListenerDoesNotLeaveStaleHostReadiness() throws Exception {
        set(service, "keepListening", true);
        Method method = UDPListenerService.class.getDeclaredMethod("listenForMessage",
                InetAddress.class, Integer.class, Integer.class);
        method.setAccessible(true);
        Thread listener = new Thread(() -> {
            try {
                method.invoke(service, InetAddress.getLoopbackAddress(), 0, 5000);
            } catch (Exception ignored) {
                // Closing the socket below intentionally ends this direct listener.
            }
        }, "UDP readiness regression");
        listener.start();

        long deadline = SystemClock.elapsedRealtime() + 2000;
        while (get(service, "mSocket") == null && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(10);
        DatagramSocket socket = (DatagramSocket) get(service, "mSocket");
        assertNotNull("Listener did not bind", socket);
        assertEquals(1, ((Integer) get(service, "mReadyToScan")).intValue());

        socket.close();
        listener.join(2000);
        assertFalse("Closed UDP listener did not exit", listener.isAlive());
        assertNull("Closed listener remained published", get(service, "mSocket"));
        assertEquals("Closed listener remained ready", 0,
                ((Integer) get(service, "mReadyToScan")).intValue());
    }

    @Test
    public void stoppingOldInstanceDoesNotStopCurrentUdpListener() throws Exception {
        service.realListener = true;
        register(teammate, 2);
        service.startListenForUDPMessage();
        long deadline = SystemClock.elapsedRealtime() + 2000;
        while (get(service, "mSocket") == null && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(10);
        assertNotNull(get(service, "mSocket"));
        RecordingService old = new RecordingService();
        try {
            destroy(old);
            assertTrue(flag("keepListening"));
            try (DatagramSocket sender = new DatagramSocket(new InetSocketAddress(teammate, 0))) {
                byte[] bytes = (NetMsg.MESSAGE_PREFIX + NetMsg.NETMSG_SHOTFIRED).getBytes(StandardCharsets.UTF_8);
                sender.send(new DatagramPacket(bytes, bytes.length, InetAddress.getByName("127.0.0.1"), 17500));
            }
            deadline = SystemClock.elapsedRealtime() + 2000;
            while (service.events.isEmpty() && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(10);
            assertEquals(NetMsg.NETMSG_SHOTFIRED, service.events.get(0).getAction());
        } finally {
            destroy(old);
        }
    }

    private CountDownTimer beginJoin(InetAddress address) throws Exception {
        service.joinServer(address, 17509);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        CountDownTimer timer = (CountDownTimer) get(service, "mJoinTimer");
        assertNotNull(timer);
        return timer;
    }

    private void receive(InetAddress sender, String message) throws Exception {
        receiveRaw(sender, NetMsg.MESSAGE_PREFIX + message);
    }

    private void startPeerGame() {
        service.startGame(true, PEER_ROUND_TOKEN);
    }

    private void receiveRaw(InetAddress sender, String message) throws Exception {
        Method method = UDPListenerService.class.getDeclaredMethod("processMessage", InetAddress.class, String.class);
        method.setAccessible(true);
        method.invoke(service, sender, message);
    }

    private void receiveState(InetAddress sender, byte[] payload) throws Exception {
        Method method = UDPListenerService.class.getDeclaredMethod("processPeerStatePacket",
                InetAddress.class, byte[].class, int.class, int.class, boolean.class);
        method.setAccessible(true);
        method.invoke(service, sender, payload, 0, payload.length, true);
    }

    private void receiveCombat(InetAddress sender, byte[] payload) throws Exception {
        Method method = UDPListenerService.class.getDeclaredMethod("processCombatPacket",
                InetAddress.class, byte[].class, int.class, int.class);
        method.setAccessible(true);
        method.invoke(service, sender, payload, 0, payload.length);
    }

    private boolean flag(String name) throws Exception { return (boolean) get(service, name); }

    private static void register(InetAddress address, int id) {
        Globals.getmIPTeamMapSemaphore();
        try { Globals.getInstance().mIPTeamMap.put(address, (byte) id); }
        finally { Globals.getInstance().mIPTeamMapSemaphore.release(); }
        Globals.getmTeamIPMapSemaphore();
        try { Globals.getInstance().mTeamIPMap.put((byte) id, address); }
        finally { Globals.getInstance().mTeamIPMapSemaphore.release(); }
    }

    private static void clearPlayers() {
        Globals.getmIPTeamMapSemaphore();
        try { Globals.getInstance().mIPTeamMap.clear(); }
        finally { Globals.getInstance().mIPTeamMapSemaphore.release(); }
        Globals.getmTeamIPMapSemaphore();
        try { Globals.getInstance().mTeamIPMap.clear(); }
        finally { Globals.getInstance().mTeamIPMapSemaphore.release(); }
    }

    private static boolean awaitQueued(Semaphore semaphore, long timeout) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (!semaphore.hasQueuedThreads() && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(10);
        return semaphore.hasQueuedThreads();
    }

    private static Object get(Object object, String name) throws Exception {
        Field field = UDPListenerService.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = UDPListenerService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    private static void runOnMain(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private void awaitLookups() throws Exception {
        // Only this service's lookup worker matters. It retires after 100 ms idle.
        ThreadPoolExecutor executor = (ThreadPoolExecutor) get(service, "mLookupExecutor");
        long deadline = SystemClock.elapsedRealtime() + 2000;
        while (executor.getPoolSize() > 0 && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(10);
        assertEquals("Numeric-address lookup did not finish", 0, executor.getPoolSize());
        assertTrue(executor.getQueue().isEmpty());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static void destroy(UDPListenerService target) { runOnMain(target::onDestroy); }

    /** Pauses exactly one successful acquisition so a lock-order race can be reproduced. */
    private static final class PausingFirstAcquireSemaphore extends Semaphore {
        private final CountDownLatch firstAcquire = new CountDownLatch(1);
        private final CountDownLatch resumeFirstAcquire = new CountDownLatch(1);
        private boolean pauseNextAcquire = true;

        PausingFirstAcquireSemaphore() {
            super(1);
        }

        @Override
        public void acquire() throws InterruptedException {
            super.acquire();
            boolean pause;
            synchronized (this) {
                pause = pauseNextAcquire;
                pauseNextAcquire = false;
            }
            if (pause) {
                firstAcquire.countDown();
                resumeFirstAcquire.await();
            }
        }

        boolean awaitFirstAcquire(long timeout) throws InterruptedException {
            return firstAcquire.await(timeout, TimeUnit.MILLISECONDS);
        }

        void resumeFirstAcquire() {
            resumeFirstAcquire.countDown();
        }
    }

    private static final class RecordingService extends UDPListenerService {
        final List<Intent> events = new CopyOnWriteArrayList<>();
        final List<String> sentMessages = new CopyOnWriteArrayList<>();
        final List<Integer> repeatCounts = new CopyOnWriteArrayList<>();
        final List<String> directMessages = new CopyOnWriteArrayList<>();
        final List<Byte> directRecipients = new CopyOnWriteArrayList<>();
        final List<Integer> directRepeatCounts = new CopyOnWriteArrayList<>();
        final List<String> endpointMessages = new CopyOnWriteArrayList<>();
        final List<InetAddress> endpointRecipients = new CopyOnWriteArrayList<>();
        final List<byte[]> peerStatePackets = new CopyOnWriteArrayList<>();
        final List<Integer> peerRepeatCounts = new CopyOnWriteArrayList<>();
        final List<byte[]> combatPackets = new CopyOnWriteArrayList<>();
        final List<List<InetAddress>> combatRecipients = new CopyOnWriteArrayList<>();
        final List<byte[]> combatAcknowledgements = new CopyOnWriteArrayList<>();
        final List<InetAddress> combatAckRecipients = new CopyOnWriteArrayList<>();
        final List<String> roundControls = new CopyOnWriteArrayList<>();
        final List<InetAddress> roundControlRecipients = new CopyOnWriteArrayList<>();
        boolean realListener;
        InetAddress networkAddress;
        int listenerStarts;
        boolean blockFirstLookup;
        final CountDownLatch lookupStarted = new CountDownLatch(1);
        final CountDownLatch releaseLookup = new CountDownLatch(1);

        RecordingService() {
            // These parser tests construct the service directly. Give that
            // test double the same application context Android gives a real
            // bound service, including after a join clears its cached IP.
            attachBaseContext(InstrumentationRegistry.getInstrumentation().getTargetContext());
        }

        @Override public void sendBroadcast(Intent intent) { events.add(new Intent(intent)); }
        @Override InetAddress currentNetworkAddress() {
            return networkAddress == null ? super.currentNetworkAddress() : networkAddress;
        }
        @Override void sendRoundEndControl(String message, InetAddress destination) {
            roundControls.add(message);
            roundControlRecipients.add(destination);
            if (realListener) super.sendRoundEndControl(message, destination);
        }
        @Override public void sendUDPMessageAllRepeat(String message, int repeatCount) {
            sentMessages.add(message);
            repeatCounts.add(repeatCount);
        }
        @Override public void sendUDPMessageRepeat(String message, Byte playerID, int repeatCount) {
            directMessages.add(message);
            directRecipients.add(playerID);
            directRepeatCounts.add(repeatCount);
        }
        @Override void sendUDPMessage(String message, InetAddress address, Integer port) {
            endpointMessages.add(message);
            endpointRecipients.add(address);
            if (realListener)
                super.sendUDPMessage(message, address, port);
        }
        @Override void sendDatagrams(byte[] payload, List<InetAddress> recipients, int port,
                                     int repeatCount, long generation) {
            if (realListener) {
                super.sendDatagrams(payload, recipients, port, repeatCount, generation);
                return;
            }
            if (CombatPacket.looksLikeCombat(payload, 0, payload.length)) {
                combatPackets.add(payload.clone());
            } else {
                peerStatePackets.add(payload.clone());
                peerRepeatCounts.add(repeatCount);
            }
        }
        @Override void sendCombatDatagrams(byte[] payload, List<InetAddress> recipients,
                                           long generation) {
            combatPackets.add(payload.clone());
            combatRecipients.add(new java.util.ArrayList<>(recipients));
        }
        @Override void sendCombatAcknowledgement(byte[] acknowledgement,
                                                  InetAddress destination) {
            combatAcknowledgements.add(acknowledgement.clone());
            combatAckRecipients.add(destination);
        }
        PeerStatePacket.Decoded peerPacket(int index) {
            byte[] payload = peerStatePackets.get(index);
            PeerStatePacket.Decoded decoded = PeerStatePacket.decode(payload, 0, payload.length);
            assertNotNull(decoded);
            return decoded;
        }
        CombatPacket.Decoded combatPacket(int index) {
            byte[] payload = combatPackets.get(index);
            CombatPacket.Decoded decoded = CombatPacket.decode(payload, 0, payload.length);
            assertNotNull(decoded);
            return decoded;
        }
        @Override public void startListenForUDPMessage() {
            if (realListener) super.startListenForUDPMessage();
            else listenerStarts++;
        }
        @Override InetAddress resolveServerAddress(String address) throws java.net.UnknownHostException {
            if (blockFirstLookup) {
                blockFirstLookup = false;
                lookupStarted.countDown();
                try {
                    releaseLookup.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.net.UnknownHostException("Lookup interrupted");
                }
            }
            return super.resolveServerAddress(address);
        }
    }
}
