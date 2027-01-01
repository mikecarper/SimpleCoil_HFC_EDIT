package com.simplecoil.simplecoil;

import com.simplecoil.protocol.GpsDelta;
import com.simplecoil.protocol.GpsOffset;
import org.junit.Test;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class GpsDeltaTest {
    private final GpsOffset origin = GpsOffset.create(47.6, -122.1);
    private final UUID round = UUID.randomUUID();

    private static GpsDelta.Fix fix(int id, int north, long at) {
        return new GpsDelta.Fix(id, 255, 0xffffffffL, north, -300, at);
    }

    @Test public void movementIsCappedAndStationaryRefreshKeepsTheMeasurementTime() {
        GpsDelta.Motion motion = new GpsDelta.Motion();
        assertTrue(motion.due(fix(1, 10, 5000), 5000));
        assertFalse(motion.due(fix(1, 50, 5249), 5249));
        assertTrue(motion.due(fix(1, 30, 5250), 5250));
        assertFalse(motion.due(fix(1, 49, 5500), 5500));
        assertFalse(motion.due(fix(1, 30, 5250), 8249));
        GpsDelta.Fix same = fix(1, 30, 5250);
        assertTrue(motion.due(same, 8250));
        byte[] data = GpsDelta.encode(round, origin, 1, Collections.singletonList(same), 8250);
        assertEquals(49, data.length);
        assertEquals(7000, GpsDelta.decode(data, 0, data.length, 10000).fixes.get(0).measuredAt);
        assertFalse(motion.due(fix(1, 500, 5000), 9000));
    }

    @Test public void movingAndStationaryPhonesStayWithinTheirPacketBudgets() {
        GpsDelta.Motion moving = new GpsDelta.Motion(), still = new GpsDelta.Motion();
        int moves = 0, refreshes = 0;
        for (int ms = 0; ms < 12000; ms += 10) {
            if (moving.due(fix(1, ms, ms), ms)) moves++;
            if (still.due(fix(1, 20, ms), ms)) refreshes++;
        }
        assertEquals(48, moves);
        assertEquals(4, refreshes);
    }

    @Test public void hostCoalescesAllSeatsAndDropsRemovedOrExpiredFixes() {
        GpsDelta.Batch batch = new GpsDelta.Batch();
        for (int id = 1; id <= 32; id++) batch.add(fix(id, 0, 2000));
        batch.add(fix(32, 42, 2050));
        List<GpsDelta.Fix> fixes = batch.drain(2100);
        byte[] data = GpsDelta.encode(round, origin, 0, fixes, 2100);
        assertEquals(421, data.length);
        GpsDelta packet = GpsDelta.decode(data, 0, data.length, 5100);
        assertEquals(round, packet.round);
        assertEquals(32, packet.fixes.size());
        assertEquals(42, packet.fixes.get(31).north);
        assertEquals(255, packet.fixes.get(31).generation);
        assertEquals(0xffffffffL, packet.fixes.get(31).sequence);
        assertEquals(5050, packet.fixes.get(31).measuredAt);
        batch.add(fix(1, 10, 2200));
        assertTrue(batch.drain(2349).isEmpty());
        assertEquals(1, batch.drain(2350).size());
        batch.add(fix(1, 20, 2600));
        batch.add(fix(2, 30, 33000));
        batch.remove(2);
        assertTrue(batch.drain(33000).isEmpty());
    }

    @Test public void malformedTruncatedOrMisattributedPacketsAreRejected() {
        List<GpsDelta.Fix> rows = new ArrayList<>();
        rows.add(fix(1, 20, 1000));
        byte[] data = GpsDelta.encode(round, origin, 1, rows, 2000);
        assertNull(GpsDelta.decode(data, 0, data.length - 1, 2000));
        data[36] = 2;
        assertNull(GpsDelta.decode(data, 0, data.length, 2000));
        data[36] = 1;
        data[47] = (byte) 255;
        assertNull(GpsDelta.decode(data, 0, data.length, 2000));
        rows.add(fix(1, 30, 1000));
        data = GpsDelta.encode(round, origin, 0, rows, 2000);
        assertNull(GpsDelta.decode(data, 0, data.length, 2000));
        assertNull(GpsDelta.encode(round, origin, 0, rows, 31001));
    }

    @Test public void deliveryIsPerRoundAndVisibilityOnlyChangesWhenNeeded() {
        GpsDelta.Delivery delivery = new GpsDelta.Delivery();
        String token = round.toString();
        assertFalse(delivery.usesUdp(token));
        delivery.select(token, true);
        assertTrue(delivery.usesUdp(token));
        assertFalse(delivery.usesUdp("another"));
        assertTrue(delivery.changed(0));
        assertTrue(delivery.changed(1L << 31));
        assertFalse(delivery.changed(1L << 31));
        assertTrue(delivery.changed(0));
        delivery.select(token, false);
        assertFalse(delivery.usesUdp(token));
        assertTrue(delivery.negotiated(token));
    }

    @Test public void tcpCoversSetupUnsupportedHostsMissingEchoLossAndOutOfRange() throws Exception {
        Globals g = new Globals();
        g.mUseGPS = true;
        g.mGpsOffset = origin;
        g.mServerIP = InetAddress.getByName("192.0.2.1");
        String token = round.toString();
        GpsWire.Link link = g.mGpsLink;
        link.tick(token, g.mServerIP, 10000, 1);
        g.mGameState = Globals.GAME_STATE_RUNNING;
        assertNull(link.active(g, 10000));
        link.supported = true;
        assertEquals(token, link.active(g, 10000));
        assertTrue(link.useUdpForFix(g, 10000, 9900, 47.6, -122.1));
        assertFalse(link.useUdpForFix(g, 10000, 9900, 48.6, -122.1));
        link.tick(token, g.mServerIP, 11000, -1);
        assertFalse(link.useUdpForFix(g, 11000, 10900, 47.6, -122.1));
        link.tick(token, g.mServerIP, 12000, 5);
        assertFalse(link.useUdpForFix(g, 12000, 11900, 47.6, -122.1));
        assertNull(link.active(g, 15001));
        link.tick(token, g.mServerIP, 16000, 1);
        assertTrue(link.useUdpForFix(g, 16000, 15900, 47.6, -122.1));
        g.mGameState = Globals.GAME_STATE_NONE;
        assertNull(link.active(g, 16000));
        g.mGameState = Globals.GAME_STATE_RUNNING;
        link.reset();
        assertNull(link.active(g, 16000));
    }
}
