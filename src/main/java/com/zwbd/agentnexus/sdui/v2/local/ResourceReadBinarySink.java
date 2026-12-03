package com.zwbd.agentnexus.sdui.v2.local;

import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** One awaited block per device; websocket callbacks only validate/copy, never fsync. */
@Component
public class ResourceReadBinarySink implements V2Contexts.BinarySink {
    private record Wait(long generation, String transfer, long offset, int length, CompletableFuture<byte[]> future) {}
    private final ConcurrentHashMap<String, Wait> pending = new ConcurrentHashMap<>();
    @Override
    public BinaryDataType dataType() {
        return BinaryDataType.SD_RESOURCE_READ_BLOCK;
    }
    public CompletableFuture<byte[]> await(String device, long generation, String transfer, long offset, int length) {
        var future = new CompletableFuture<byte[]>();
        var wait = new Wait(generation, transfer, offset, length, future);
        if (pending.putIfAbsent(device, wait) != null)
            throw new IllegalStateException("read_block_busy");
        future.orTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((v, e) -> pending.remove(device, wait));
        return future;
    }
    @Override
    public boolean onData(V2Contexts.BinaryContext c) {
        Wait wait = pending.get(c.deviceId());
        byte[] p = c.payload();
        if (wait == null || wait.generation != c.generation() || p.length < 23)
            return false;
        var b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
        String transfer = HexFormat.of().formatHex(p, 0, 16);
        long offset = Integer.toUnsignedLong(b.getInt(16));
        int length = Short.toUnsignedInt(b.getShort(20));
        if (!wait.transfer.equals(transfer) || offset != wait.offset || length != wait.length || length > 4096
                || p.length != 22 + length)
            return false;
        return wait.future.complete(Arrays.copyOfRange(p, 22, p.length));
    }
}
