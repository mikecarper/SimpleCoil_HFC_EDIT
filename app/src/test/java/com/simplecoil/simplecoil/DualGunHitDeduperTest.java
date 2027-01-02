package com.simplecoil.simplecoil;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DualGunHitDeduperTest {
    @Test public void onlyCompareEventNumbersFromTheSameReceiver() {
        DualGunHitDeduper deduper = new DualGunHitDeduper();
        assertTrue(deduper.accept(0, 17, 3, 0x22, 1000));
        assertFalse(deduper.accept(1, 17, 3, 0x4f, 1050));
        assertFalse(deduper.accept(1, 17, 3, 0x1f, 1100));
        assertTrue(deduper.accept(1, 17, 3, 0x20, 1500));
        assertFalse(deduper.accept(0, 17, 3, 0x44, 1510));
        assertFalse(deduper.accept(0, 17, 3, 0x84, 1520));
        assertTrue(deduper.accept(0, 17, 3, 0x42, 2000));
    }

    @Test public void sameShotSeenByBothBossGunsCountsOnce() {
        DualGunHitDeduper deduper = new DualGunHitDeduper();
        assertTrue(deduper.accept(0, 17, 3, 0, 1000));
        assertFalse(deduper.accept(1, 17, 3, 0, 1100));
        assertTrue(deduper.accept(1, 17, 4, 0, 1100));
        assertTrue(deduper.accept(1, 18, 3, 0, 1100));
        assertTrue(deduper.accept(1, 17, 3, 0, 2000));
    }

    @Test public void resetClearsRecentHitHistory() {
        DualGunHitDeduper deduper = new DualGunHitDeduper();
        assertTrue(deduper.accept(0, 2, 1, 0, 1000));
        deduper.reset();
        assertTrue(deduper.accept(1, 2, 1, 0, 1100));
    }

    @Test public void grenadeCommandUsesItsFullIdAcrossBothSensors() {
        DualGunHitDeduper deduper = new DualGunHitDeduper();
        assertTrue(deduper.accept(0, 33, 0x91, 0, 1000));
        assertFalse(deduper.accept(1, 33, 0x91, 0, 1100));
        assertTrue(deduper.accept(1, 33, 0x11, 0, 1100));
    }
}
