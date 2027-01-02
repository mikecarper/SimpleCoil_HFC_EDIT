// SPDX-License-Identifier: Apache-2.0
package com.simplecoil.simplecoil;

/** One blaster's two IR slots. Only the activity's telemetry thread updates this history. */
final class GunHitHistory {
    static final int REPEAT_FIRST = 1;
    static final int REPEAT_SECOND = 2;

    // About eight normal notifications. Bound the use of an old echo on both
    // sides of respawn. This is never a wait for a command or a hit cooldown.
    private static final long ECHO_WINDOW_MS = 400;
    // After about a full cycle of missed notifications, an identical
    // sensor report may represent two wrapped counters.
    private static final long TELEMETRY_GAP_MS = 800;

    private int lastFirst, lastSecond;
    private int lateFirst, lateSecond;
    private long lastPacketAt;
    private int oldFirst, oldSecond, oldEcho = -1;
    private long oldHitAt;
    private int refillEcho = -1;
    private long refillAt;

    void reset() {
        lastFirst = lastSecond = lateFirst = lateSecond = oldFirst = oldSecond = 0;
        oldEcho = refillEcho = -1;
    }

    void onRespawnRefill(int command, long now) {
        refillEcho = command & 0xf0;
        refillAt = now;
        if (oldEcho == refillEcho || now - oldHitAt > ECHO_WINDOW_MS)
            oldFirst = oldSecond = 0;
    }

    void cancelRefill() {
        refillEcho = -1;
        oldFirst = oldSecond = 0;
    }

    // The caller validates the source and masks the shot to three bits for
    // blasters, retaining the whole command byte for grenades. Zero is a real
    // event number. Direction and slot can both change for the same shot.
    private static int key(int source, int shot, int sensors) {
        if (source == 0) return 0;
        return (source << 12) | ((shot & 0xff) << 4) | (sensors & 0x0f);
    }

    private static boolean matches(int hit, int first, int second) {
        return hit != 0 && (hit == first || hit == second);
    }

    private boolean repeated(int hit, int sensors, long now) {
        if ((sensors & 0xf0) != 0 && now - lastPacketAt >= TELEMETRY_GAP_MS)
            return false;
        return matches(hit, lastFirst, lastSecond) || matches(hit, lateFirst, lateSecond);
    }

    /** Return a per-slot repeat mask, before any cross-blaster filtering. */
    int observe(int header, int source1, int shot1, int sensors1,
                int source2, int shot2, int sensors2, long now, boolean previousLife) {
        int echo = header & 0xf0;
        int first = key(source1, shot1, sensors1);
        int second = key(source2, shot2, sensors2);
        // Neither the packet number nor the IR counter is ordered evidence:
        // skipped notifications can cross zero or skip an entire cycle.
        if (refillEcho != -1 && (now - refillAt > ECHO_WINDOW_MS
                || (!previousLife && echo != oldEcho && echo != refillEcho)))
            cancelRefill();

        // Keep the last nonempty report briefly across idle. Only carry
        // sensor-backed records past idle, never a legacy empty sensor byte.
        if (refillEcho == -1 || previousLife) {
            if (echo != oldEcho) oldFirst = oldSecond = 0;
            oldEcho = echo;
            if (first != 0 || second != 0) {
                oldFirst = (sensors1 & 0xf0) != 0 ? first : 0;
                oldSecond = (sensors2 & 0xf0) != 0 ? second : 0;
                oldHitAt = now;
            }
        }
        boolean oldCommand = refillEcho != -1 && echo == oldEcho && echo != refillEcho;
        boolean old1 = oldCommand && matches(first, oldFirst, oldSecond);
        boolean old2 = oldCommand && matches(second, oldFirst, oldSecond);
        int repeats = 0;
        if (old1 || repeated(first, sensors1, now))
            repeats |= REPEAT_FIRST;
        if (old2 || repeated(second, sensors2, now))
            repeats |= REPEAT_SECOND;

        // Remember a delayed copy through a change in echo without letting
        // a packet of only old hits evict the last live report.
        boolean onlyOld = (old1 || old2) && (first == 0 || old1) && (second == 0 || old2);
        if (onlyOld && !previousLife) {
            lateFirst = first;
            lateSecond = second;
        } else {
            lateFirst = lateSecond = 0;
            lastFirst = first;
            lastSecond = second;
        }
        lastPacketAt = now;
        return repeats;
    }
}
