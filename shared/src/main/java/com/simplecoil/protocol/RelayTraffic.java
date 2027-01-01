package com.simplecoil.protocol;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Per-round evidence of native UDP reception, independent in each direction. */
final class RelayTraffic {
    static final UUID NONE = new UUID(0, 0);
    private static final long FRESH_MS = 2300;
    private static final long HOST_REPORT = 1L << 32;
    private static final int STATE_MAGIC = 0x53434f49, COMBAT_MAGIC = 0x53434f43;

    // Only routine state and movement use adaptive delivery. Event-triggered
    // snapshots, votes, exits, combat and discovery retain their original path.
    static final class Update {
        final UUID round;
        final int owner;
        final long tick;

        Update(UUID round, int owner, long tick) {
            this.round = round;
            this.owner = owner;
            this.tick = tick;
        }

        static Update read(byte[] bytes) {
            ByteBuffer in = ByteBuffer.wrap(bytes);
            if (bytes.length == 1264 && in.getInt(0) == STATE_MAGIC && bytes[4] == 4)
                return new Update(new UUID(in.getLong(16), in.getLong(24)), bytes[6] & 255, in.getLong(8));
            if (bytes.length >= 49 && GpsDelta.matches(bytes, 0, bytes.length))
                return new Update(new UUID(in.getLong(4), in.getLong(12)), bytes[36] & 255, 0);
            return null;
        }
    }

    static boolean combat(byte[] bytes) {
        return bytes.length == 32 && ByteBuffer.wrap(bytes).getInt() == COMBAT_MAGIC && bytes[4] == 2;
    }

    // PING already has unused stream and offset fields. Old peers ignore them
    // and send zeros, which never count as evidence of native reception.
    static final class Report {
        final UUID round;
        final long value, time;
        Report(UUID round, long value, long time) {
            this.round = round;
            this.value = value;
            this.time = time;
        }
    }

    private static final class Observation {
        long latest, nativeSequence, receivedAt, nativeAt;
        void observe(long sequence, boolean nativeUdp, long now) {
            if (sequence > latest) {
                latest = sequence;
                receivedAt = now;
            }
            // The relay may win the race with the native copy. Count each
            // sequence once per transport, even in that order.
            if (nativeUdp && sequence > nativeSequence) {
                nativeSequence = sequence;
                nativeAt = now;
            }
        }
    }

    private UUID round = NONE;
    private long hostTick;
    private final Observation[] observations = new Observation[33];
    private final Map<InetAddress, Report> reports = new HashMap<>();

    synchronized void reset() {
        round = NONE;
        reports.clear();
        hostTick = 0;
        java.util.Arrays.fill(observations, null);
    }

    // Called only after the game parser checks the source, seat and round.
    synchronized void observe(UUID token, int owner, long sequence, boolean nativeUdp, long now) {
        if (owner < 0 || owner > 32 || sequence <= 0) return;
        if (!token.equals(round)) {
            reset();
            round = token;
        }
        if (observations[owner] == null) observations[owner] = new Observation();
        observations[owner].observe(sequence, nativeUdp, now);
    }

    synchronized Report heartbeat(boolean host, long now) {
        long value = 0;
        if (host) {
            value = HOST_REPORT;
            for (int id = 1; id <= 32; id++) {
                Observation seen = observations[id];
                if (seen != null && seen.nativeSequence > 0 && now - seen.nativeAt < FRESH_MS)
                    value |= 1L << (id - 1);
            }
        } else {
            Observation authority = observations[0];
            if (authority != null && now - authority.nativeAt < FRESH_MS) value = authority.nativeSequence;
        }
        return new Report(round, value, now);
    }

    synchronized void report(InetAddress source, UUID token, long value, long now) {
        reports.put(source, new Report(token, value, now));
    }

    synchronized boolean hasHost(UUID token, long now) {
        return token.equals(round) && observations[0] != null && now - observations[0].receivedAt < FRESH_MS;
    }

    synchronized boolean nativeUplink(Update update, InetAddress host, long now) {
        Report report = reports.get(host);
        return report != null && update.round.equals(report.round) && now - report.time < FRESH_MS
                && (report.value & HOST_REPORT) != 0 && (report.value & (1L << (update.owner - 1))) != 0;
    }

    synchronized void publishing(Update update) {
        if (!update.round.equals(round)) {
            reset();
            round = update.round;
        }
        hostTick = Math.max(hostTick, update.tick);
    }

    synchronized boolean nativeDownlink(InetAddress destination, long now) {
        Report report = reports.get(destination);
        return report != null && report.round.equals(round) && now - report.time < FRESH_MS
                && report.value > 0 && report.value <= hostTick && hostTick - report.value <= 2;
    }
}
