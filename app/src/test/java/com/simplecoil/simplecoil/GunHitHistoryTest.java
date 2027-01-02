// SPDX-License-Identifier: Apache-2.0
package com.simplecoil.simplecoil;

import org.junit.Test;

import static com.simplecoil.simplecoil.GunHitHistory.REPEAT_FIRST;
import static com.simplecoil.simplecoil.GunHitHistory.REPEAT_SECOND;
import static org.junit.Assert.assertEquals;

public class GunHitHistoryTest {
    private final GunHitHistory history = new GunHitHistory();

    private int hit(int header, int counter, long now) {
        return history.observe(header, 68, 2, 0x20 | counter, 0, 0, 0, now, false);
    }

    private void idle(int header, long now) {
        assertEquals(0, history.observe(header, 0, 0, 0, 0, 0, 0, now, false));
    }

    @Test public void everyChangedCounterIsFreshRegardlessOfPacketLossOrWrap() {
        for (int event = 0; event < 16; event++) {
            for (int skip = 1; skip < 16; skip++) {
                for (int packetDelta = 0; packetDelta < 16; packetDelta++) {
                    history.reset();
                    int next = (event + skip) & 15;
                    int header = (15 + packetDelta) & 15;
                    assertEquals(0, hit(0xff, event, 0));
                    history.onRespawnRefill(0, 1);
                    assertEquals(0, hit(0xf0 | header, next, 100));
                    assertEquals(REPEAT_FIRST, hit(header, next, 150));
                }
            }
        }
    }

    @Test public void identicalCounterDoesNotHideAnotherShotOrPlayer() {
        assertEquals(0, hit(0x77, 0, 0));
        assertEquals(0, history.observe(0x77, 68, 3, 0x40, 72, 2, 0x10, 50, false));
        assertEquals(REPEAT_FIRST | REPEAT_SECOND,
                history.observe(0x78, 72, 2, 0x80, 68, 3, 0x20, 100, false));
    }

    @Test public void cachedSlotAlongsideReusedShotIdOnlyFiltersTheOldEvent() {
        assertEquals(0, hit(0xff, 15, 0));
        history.onRespawnRefill(0, 5);
        idle(0xf0, 50);
        assertEquals(REPEAT_FIRST, history.observe(0xf1, 68, 2, 0x4f, 68, 2, 0x10, 100, false));
        assertEquals(REPEAT_SECOND, history.observe(0x02, 68, 2, 0x4d, 68, 2, 0x20, 150, false));
    }

    @Test public void oldEchoAfterNewEchoCannotReplayOrEvictLiveHit() {
        assertEquals(0, hit(0xef, 14, 0));
        history.onRespawnRefill(0xf0, 5);
        assertEquals(0, hit(0xf3, 2, 50));
        assertEquals(REPEAT_FIRST, hit(0xe0, 14, 100));
        assertEquals(REPEAT_FIRST, hit(0xf4, 2, 150));
    }

    @Test public void lateHitRemainsARepeatIfItPersistsIntoRefillEcho() {
        assertEquals(0, hit(0x81, 0, 0));
        idle(0x82, 50);
        history.onRespawnRefill(0x90, 55);
        idle(0x83, 100);
        assertEquals(REPEAT_FIRST, hit(0x84, 0, 150));
        assertEquals(REPEAT_FIRST, hit(0x95, 0, 200));
    }

    @Test public void previousLifeCallbackBeforeFirstLivePacketCanPrimeTheOldEcho() {
        history.onRespawnRefill(0xf0, 0);
        history.observe(0xef, 0, 0, 0, 68, 2, 0x40, 50, true);
        idle(0xe0, 100);
        assertEquals(REPEAT_FIRST, hit(0xe1, 0, 150));
        assertEquals(0, hit(0xe2, 1, 200));
    }

    @Test public void noEchoOrSupersedingCommandCannotLeaveStaleHistoryArmed() {
        assertEquals(0, hit(0x21, 1, 0));
        history.onRespawnRefill(0x30, 1);
        idle(0x22, 50);
        assertEquals(0, hit(0x2c, 1, 600));
        history.onRespawnRefill(0x30, 601);
        idle(0x44, 650);
        assertEquals(0, hit(0x25, 1, 700));
    }

    @Test public void sameCommandIdOrStaleBaselineCannotProveAnOldHit() {
        assertEquals(0, hit(0x51, 5, 0));
        history.onRespawnRefill(0x50, 5);
        idle(0x52, 50);
        assertEquals(0, hit(0x53, 5, 100));
        history.onRespawnRefill(0x60, 1000);
        idle(0x54, 1050);
        assertEquals(0, hit(0x55, 5, 1100));
    }

    @Test public void failureAndReconnectForgetOldEchoAndReconnectAlsoClearsSlots() {
        hit(0x51, 5, 0);
        history.onRespawnRefill(0x60, 5);
        idle(0x52, 10);
        history.cancelRefill();
        assertEquals(0, hit(0x53, 5, 50));
        history.onRespawnRefill(0x60, 55);
        history.reset();
        assertEquals(0, hit(0x54, 5, 100));
    }

    @Test public void legacyZeroSensorIsOnlyRememberedWhileAdjacent() {
        assertEquals(0, history.observe(1, 68, 2, 0, 0, 0, 0, 0, false));
        history.onRespawnRefill(0x10, 1);
        assertEquals(REPEAT_FIRST, history.observe(2, 68, 2, 0, 0, 0, 0, 50, false));
        idle(3, 100);
        assertEquals(0, history.observe(4, 68, 2, 0, 0, 0, 0, 150, false));
    }

    @Test public void longOutageCanHideAnEntireCycleButContinuousCopiesCountOnce() {
        assertEquals(0, hit(0, 0, 0));
        for (int i = 1; i <= 64; i++)
            assertEquals(REPEAT_FIRST, hit(i & 15, 0, i * 50));
        assertEquals(0, hit(0, 0, 4200));
    }
}
