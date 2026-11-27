package com.zwbd.agentnexus.sdui.capability.contract;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/** Content-addressed storage for opaque device capability documents. */
public interface CapabilitySnapshotPort {

    Optional<Snapshot> find(String kind, String hash);

    void save(Snapshot snapshot);

    record Snapshot(String kind, String hash, byte[] raw) {
        public Snapshot {
            raw = raw == null ? null : raw.clone();
        }

        @Override
        public byte[] raw() {
            return raw == null ? null : raw.clone();
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Snapshot snapshot)) return false;
            return Objects.equals(kind, snapshot.kind)
                    && Objects.equals(hash, snapshot.hash)
                    && Arrays.equals(raw, snapshot.raw);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(kind, hash);
            return 31 * result + Arrays.hashCode(raw);
        }
    }
}
