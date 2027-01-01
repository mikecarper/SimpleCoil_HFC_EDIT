package com.simplecoil.protocol;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Round-scoped fast map updates. The normal one-second state format is unchanged. */
public final class GpsDelta {
    public static final String CAPABILITY = "udpgps";
    public static final String REVEALS = "gpsreveals";
    public static final int PERIOD_MS = 250, REFRESH_MS = 3000;
    private static final int MAGIC = 0x53475031; // SGP1
    private static final int HEADER = 37, RECORD = 12;
    public final UUID round;
    public final GpsOffset origin;
    public final int sender; // Zero is a host batch. Phones send only their own position.
    public final List<Fix> fixes;

    private GpsDelta(UUID round, GpsOffset origin, int sender, List<Fix> fixes) {
        this.round = round;
        this.origin = origin;
        this.sender = sender;
        this.fixes = fixes;
    }

    public static final class Fix {
        public final int id, generation, north, east;
        public final long sequence, measuredAt;

        public Fix(int id, int generation, long sequence, int north, int east, long measuredAt) {
            this.id = id;
            this.generation = generation;
            this.sequence = sequence;
            this.north = north;
            this.east = east;
            this.measuredAt = measuredAt;
        }
    }

    public static boolean matches(byte[] data, int offset, int size) {
        return data != null && offset >= 0 && size >= 4 && offset <= data.length - size
                && ByteBuffer.wrap(data, offset, 4).getInt() == MAGIC;
    }

    // A newer queued movement batch can replace an older one only when
    // every seat and generation is covered by both (host batches are sorted).
    static boolean sameSeats(byte[] first, byte[] second) {
        if (first.length != second.length || first.length < HEADER + RECORD
                || (first.length - HEADER) % RECORD != 0 || !matches(first, 0, first.length)
                || !matches(second, 0, second.length)) return false;
        for (int i = HEADER; i < first.length; i += RECORD)
            if (first[i] != second[i] || first[i + 1] != second[i + 1]) return false;
        return true;
    }

    public static GpsDelta decode(byte[] data, int offset, int size, long now) {
        if (!matches(data, offset, size) || size < HEADER + RECORD || size > HEADER + 32 * RECORD
                || (size - HEADER) % RECORD != 0) return null;
        ByteBuffer in = ByteBuffer.wrap(data, offset, size);
        in.getInt();
        UUID token = new UUID(in.getLong(), in.getLong());
        GpsOffset origin = GpsOffset.create(in.getDouble(), in.getDouble());
        int sender = in.get() & 255;
        if (origin == null || sender > 32 || sender != 0 && in.remaining() != RECORD) return null;
        List<Fix> rows = new ArrayList<>();
        long seen = 0;
        while (in.hasRemaining()) {
            int id = in.get() & 255, generation = in.get() & 255;
            long sequence = in.getInt() & 0xffffffffL;
            int north = in.getShort(), east = in.getShort(), age = in.getShort() & 65535;
            if (id < 1 || id > 32 || sender != 0 && sender != id || (seen & (1L << id)) != 0
                    || sequence == 0 || age > 30000 || origin.decode(north, east) == null) return null;
            seen |= 1L << id;
            rows.add(new Fix(id, generation, sequence, north, east, now - age));
        }
        return new GpsDelta(token, origin, sender, rows);
    }

    public static byte[] encode(UUID token, GpsOffset origin, int sender, List<Fix> fixes, long now) {
        if (token == null || origin == null || fixes.isEmpty() || fixes.size() > 32) return null;
        ByteBuffer out = ByteBuffer.allocate(HEADER + RECORD * fixes.size());
        out.putInt(MAGIC).putLong(token.getMostSignificantBits()).putLong(token.getLeastSignificantBits());
        out.putDouble(origin.latitude).putDouble(origin.longitude).put((byte) sender);
        for (Fix f : fixes) {
            long age = now - f.measuredAt;
            if (age < 0 || age > 30000) return null;
            out.put((byte) f.id).put((byte) f.generation).putInt((int) f.sequence);
            out.putShort((short) f.north).putShort((short) f.east).putShort((short) age);
        }
        return out.array();
    }

    /** Sample the latest fix, coalescing callbacks from both Android location providers. */
    public static final class Motion {
        private Fix sent;
        private long last;
        public boolean due(Fix next, long now) {
            if (sent != null && next.id == sent.id && next.generation == sent.generation) {
                if (now - last < PERIOD_MS || next.measuredAt < sent.measuredAt) return false;
                long dn = next.north - sent.north, de = next.east - sent.east;
                // Twenty 25 mm steps match the map's half-meter movement threshold.
                if (dn * dn + de * de < 400 && now - last < REFRESH_MS) return false;
            }
            sent = next;
            last = now;
            return true;
        }
    }

    /** The host queues at most one current fix per seat between broadcasts. */
    public static final class Batch {
        private final Fix[] pending = new Fix[33];
        private long last = -PERIOD_MS;
        public void add(Fix fix) { pending[fix.id] = fix; }
        public void remove(int id) { pending[id] = null; }
        public List<Fix> drain(long now) {
            List<Fix> fixes = new ArrayList<>();
            if (now - last < PERIOD_MS) return fixes;
            for (int i = 1; i <= 32; i++) {
                Fix f = pending[i];
                pending[i] = null;
                if (f != null && now >= f.measuredAt && now - f.measuredAt <= 30000) fixes.add(f);
            }
            if (!fixes.isEmpty()) last = now;
            return fixes;
        }
    }

    /** TCP remains the default until this connection confirms reception of host UDP. */
    public static final class Delivery {
        private volatile String round;
        private boolean enabled;
        private long lastReveals;
        public void select(String token, boolean udp) {
            round = token;
            enabled = udp;
            lastReveals = -1;
        }
        public boolean negotiated(String token) { return token != null && token.equals(round); }
        public boolean usesUdp(String token) { return enabled && negotiated(token); }
        public boolean changed(long mask) {
            if (lastReveals == mask) return false;
            lastReveals = mask;
            return true;
        }
    }
}
