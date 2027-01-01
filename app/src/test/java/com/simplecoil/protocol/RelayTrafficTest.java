package com.simplecoil.protocol;

import org.junit.Test;

import java.net.InetAddress;
import java.util.UUID;

import static org.junit.Assert.*;

public class RelayTrafficTest {
    private static final InetAddress HOST = RelayConfig.ipv4("10.80.0.1");
    private static final InetAddress PHONE = RelayConfig.ipv4("10.80.0.2");
    private final UUID round = UUID.randomUUID();
    private final RelayTraffic host = new RelayTraffic(), phone = new RelayTraffic();
    private final RelayTraffic.Update row = new RelayTraffic.Update(round, 32, 1);

    private void pulse(long time) {
        RelayTraffic.Report fromHost = host.heartbeat(true, time);
        RelayTraffic.Report fromPhone = phone.heartbeat(false, time);
        phone.report(HOST, fromHost.round, fromHost.value, time);
        host.report(PHONE, fromPhone.round, fromPhone.value, time);
    }

    @Test public void nativeCopiesMayArriveSecondButRepeatsDoNotRenewEitherDirection() {
        host.publishing(new RelayTraffic.Update(round, 0, 10));
        host.observe(round, 32, 1, false, 100);
        phone.observe(round, 0, 10, false, 100);
        pulse(150);
        assertTrue(phone.hasHost(round, 150));
        assertFalse(phone.nativeUplink(row, HOST, 150));
        assertFalse(host.nativeDownlink(PHONE, 150));
        host.observe(round, 32, 1, true, 200);
        phone.observe(round, 0, 10, true, 200);
        pulse(250);
        assertTrue(phone.nativeUplink(row, HOST, 250));
        assertTrue(host.nativeDownlink(PHONE, 250));
        assertFalse(phone.nativeUplink(new RelayTraffic.Update(round, 31, 1), HOST, 250));
        host.observe(round, 32, 1, true, 2400);
        phone.observe(round, 0, 10, true, 2400);
        pulse(2600);
        assertFalse(phone.nativeUplink(row, HOST, 2600));
        assertFalse(host.nativeDownlink(PHONE, 2600));
        assertFalse(phone.hasHost(round, 2600));
    }

    @Test public void repairIsIndependentForUplinkAndDownlinkEvenWithWorkingTcp() {
        host.publishing(new RelayTraffic.Update(round, 0, 31));
        host.observe(round, 32, 1, true, 200);
        phone.observe(round, 0, 31, false, 200);
        pulse(300);
        assertTrue(phone.nativeUplink(row, HOST, 300));
        assertFalse(host.nativeDownlink(PHONE, 300));
        host.publishing(new RelayTraffic.Update(round, 0, 35));
        host.observe(round, 32, 2, false, 3300);
        phone.observe(round, 0, 35, true, 3300);
        pulse(3400);
        assertFalse(phone.nativeUplink(row, HOST, 3400));
        assertTrue(host.nativeDownlink(PHONE, 3400));
        host.publishing(new RelayTraffic.Update(round, 0, 38));
        assertFalse(host.nativeDownlink(PHONE, 3500));
    }

    @Test public void oldPeersStaleReportsAndChangedMembershipFailOpen() {
        host.publishing(new RelayTraffic.Update(round, 0, 50));
        host.observe(round, 32, 4, true, 100);
        phone.observe(round, 0, 50, true, 100);
        pulse(200);
        assertTrue(phone.nativeUplink(row, HOST, 200));
        assertFalse(phone.nativeUplink(new RelayTraffic.Update(UUID.randomUUID(), 32, 4), HOST, 200));
        assertFalse(phone.nativeUplink(row, HOST, 3000));
        assertFalse(host.nativeDownlink(PHONE, 3000));
        phone.report(HOST, RelayTraffic.NONE, 0, 3100);
        host.report(PHONE, RelayTraffic.NONE, 0, 3100);
        assertFalse(phone.nativeUplink(row, HOST, 3100));
        assertFalse(host.nativeDownlink(PHONE, 3100));
        phone.reset();
        assertFalse(phone.hasHost(round, 3100));
        host.publishing(new RelayTraffic.Update(UUID.randomUUID(), 0, 1));
        assertFalse(host.nativeDownlink(PHONE, 3100));
    }
}
