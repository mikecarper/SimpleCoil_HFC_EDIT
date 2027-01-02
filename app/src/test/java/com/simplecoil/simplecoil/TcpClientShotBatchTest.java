package com.simplecoil.simplecoil;

import android.os.Looper;
import android.os.SystemClock;
import com.simplecoil.protocol.RoundRoster;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
public class TcpClientShotBatchTest {
    private final String token = UUID.randomUUID().toString();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private TcpClient client;
    private ExecutorService sender;
    private Field singleton;
    private Object previous;

    @Before public void start() throws Exception {
        singleton = Globals.class.getDeclaredField("mInstance");
        singleton.setAccessible(true);
        previous = singleton.get(null);
        singleton.set(null, null);
        Globals globals = Globals.getInstance();
        globals.mGameState = Globals.GAME_STATE_RUNNING;
        globals.mPlayerID = 1;
        globals.mGameMode = Globals.GAME_MODE_FFA;
        globals.mRoundRoster = new RoundRoster(token);
        globals.mRoundRoster.restore(new RoundRoster.Member(UUID.randomUUID().toString(), 1, 1, 0));
        globals.mRoundRoster.restore(new RoundRoster.Member(UUID.randomUUID().toString(), 2, 2, 0));
        client = new TcpClient();
        field("mStatisticsRoundToken").set(client, token);
        field("out").set(client, new DataOutputStream(bytes));
        sender = (ExecutorService) field("sendExecutor").get(client);
    }

    @After public void close() throws Exception {
        if (client != null) client.onDestroy();
        singleton.set(null, previous);
    }

    @Test public void firstShotIsImmediateAndContinuousFireCannotPostponeTheTail() throws Exception {
        client.reportHostedShots(1);
        assertEquals(1, drain().get(0).getInt("total"));
        client.reportHostedShots(2);
        advance(120);
        client.reportHostedShots(3);
        advance(129);
        assertTrue(drain().isEmpty());
        advance(1);
        List<JSONObject> reports = drain();
        assertEquals(1, reports.size());
        assertEquals(5, reports.get(0).getInt("count"));
        assertEquals(6, reports.get(0).getInt("total"));
        assertEquals(2, reports.get(0).getLong("telemetryseq"));
        advance(1000);
        assertTrue(drain().isEmpty());
    }

    @Test public void hitGrenadeAndDeathFlushStatisticsWithoutWaitingForTheWindow() throws Exception {
        client.reportHostedShots(1);
        List<JSONObject> reports = drain();
        client.reportHostedShots(2);
        client.reportHostedHit(2);
        reports.addAll(drain());
        client.reportHostedShots(3);
        client.reportHostedGrenadeHit(3);
        reports.addAll(drain());
        client.reportHostedShots(4);
        client.reportRoundElimination(2, 0);
        reports.addAll(drain());
        String[] expected = {"shot", "shot", "hit", "shot", "grenadehit", "shot", "elimination"};
        assertEquals(expected.length, reports.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], reports.get(i).getString("telemetry"));
            assertEquals(i + 1, reports.get(i).getLong("telemetryseq"));
            assertEquals(0, reports.get(i).getInt("life"));
        }
        assertEquals(10, reports.get(5).getInt("total"));
        advance(500);
        assertTrue(drain().isEmpty());
    }

    @Test public void interleavedOfflineFireCannotCrowdOutHitsOrDeathOnRejoin() throws Exception {
        field("out").set(client, null);
        for (int i = 0; i < 40; i++) {
            client.reportHostedShots(1);
            client.reportHostedHit(2);
        }
        client.reportRoundElimination(2, 0);
        Globals.getInstance().mRoundRoster.update(1, 0, 0, 1, 0, false);
        client.reportHostedShots(3);
        field("out").set(client, new DataOutputStream(bytes));
        Method rejoin = TcpClient.class.getDeclaredMethod("sendQueuedMessages");
        rejoin.setAccessible(true);
        rejoin.invoke(client);
        List<JSONObject> reports = drain();
        assertEquals(42, reports.size());
        for (int i = 0; i < 42; i++) {
            JSONObject report = reports.get(i);
            assertEquals(i + 1, report.getLong("telemetryseq"));
            assertEquals(i == 41 ? 1 : 0, report.getInt("life"));
            assertEquals(i < 40 ? "hit" : i == 40 ? "elimination" : "shot", report.getString("telemetry"));
        }
        assertEquals(43, reports.get(41).getInt("total"));
    }

    @Test public void offlineFiringDoesNotEvictEarlierLifeEventsOrAllocateReplaySequenceGaps() throws Exception {
        field("out").set(client, null);
        client.reportHostedHit(2);
        client.reportRoundElimination(2, 0);
        Globals.getInstance().mRoundRoster.update(1, 0, 0, 1, 0, false);
        for (int i = 0; i < 100; i++) {
            client.reportHostedShots(4);
            advance(300);
        }
        field("out").set(client, new DataOutputStream(bytes));
        Method rejoin = TcpClient.class.getDeclaredMethod("sendQueuedMessages");
        rejoin.setAccessible(true);
        rejoin.invoke(client);
        List<JSONObject> reports = drain();
        assertEquals(3, reports.size());
        assertEquals("hit", reports.get(0).getString("telemetry"));
        assertEquals("elimination", reports.get(1).getString("telemetry"));
        JSONObject shots = reports.get(2);
        assertEquals(400, shots.getInt("total"));
        assertEquals(Globals.MAX_RELOAD_COUNT, shots.getInt("count"));
        assertEquals(1, shots.getInt("life"));
        assertEquals(3, shots.getLong("telemetryseq"));
    }

    @Test public void fullQueueReplaysAllEarlierEventsBeforeTheOfflineShotTotal() throws Exception {
        field("out").set(client, null);
        for (int i = 0; i < TcpClient.MAX_QUEUED_PERSISTENT_MESSAGES; i++) client.reportHostedHit(2);
        client.reportHostedShots(9);
        field("out").set(client, new DataOutputStream(bytes));
        Method rejoin = TcpClient.class.getDeclaredMethod("sendQueuedMessages");
        rejoin.setAccessible(true);
        rejoin.invoke(client);
        List<JSONObject> hits = drain();
        assertEquals(TcpClient.MAX_QUEUED_PERSISTENT_MESSAGES, hits.size());
        for (int i = 0; i < hits.size(); i++) {
            assertEquals("hit", hits.get(i).getString("telemetry"));
            assertEquals(i + 1, hits.get(i).getLong("telemetryseq"));
        }
        advance(250);
        JSONObject total = drain().get(0);
        assertEquals(9, total.getInt("total"));
        assertEquals(hits.size() + 1, total.getLong("telemetryseq"));
    }

    @Test public void timedFinishDoesNotHoldFinalShotsForTheNextWindow() throws Exception {
        field("mStatisticsEndAt").set(client, SystemClock.elapsedRealtime() + 500);
        client.reportHostedShots(2);
        client.reportHostedShots(1);
        List<JSONObject> reports = drain();
        assertEquals(2, reports.size());
        assertEquals(3, reports.get(1).getInt("total"));
    }

    @Test public void endingRoundFlushesOnceAndCancelsItsTimer() throws Exception {
        client.reportHostedShots(2);
        client.reportHostedShots(4);
        client.finishRoundToLobby(token);
        List<JSONObject> reports = drain();
        assertEquals(2, reports.size());
        assertEquals(6, reports.get(1).getInt("total"));
        client.reportHostedShots(3);
        advance(500);
        assertTrue(drain().isEmpty());
    }

    private Field field(String name) throws Exception {
        Field field = TcpClient.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void advance(long millis) {
        shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS);
    }

    private List<JSONObject> drain() throws Exception {
        sender.submit(() -> { }).get(3, TimeUnit.SECONDS);
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        bytes.reset();
        List<JSONObject> result = new ArrayList<>();
        String prefix = TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_JSON;
        while (input.available() > 0) {
            String message = input.readUTF();
            assertTrue(message.startsWith(prefix));
            JSONObject json = new JSONObject(message.substring(prefix.length()));
            assertEquals(token, json.getString("roundtoken"));
            result.add(json);
        }
        return result;
    }
}
