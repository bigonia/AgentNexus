package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import com.zwbd.agentnexus.sdui.v2.transport.V2SessionBootstrapService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Schema 分片接收器（首字节 {@code 0x31}）。
 *
 * <p>只负责把分片交给组装器；序号的连续性与长度限制由 {@link SchemaStreamAssembler} 判定。
 * 每收一片就通知 {@link V2SessionBootstrapService}：这一窗的分片齐了就直接推进下一窗，
 * 不必等终端的窗口回执（回执可能在内存紧张的终端上丢失）。</p>
 *
 * <p>没有 {@code device.schema.begin} 就到达的分片不建立隐式流，直接丢弃并记录：
 * Schema 分片不是通用文件传输能力（指南 §3.2）。</p>
 */
@Slf4j
@Component
public class CapabilitySchemaBinarySink implements V2Contexts.BinarySink {

    private final SchemaStreamAssembler assembler;
    private final V2SessionBootstrapService bootstrap;

    public CapabilitySchemaBinarySink(SchemaStreamAssembler assembler,
                                      V2SessionBootstrapService bootstrap) {
        this.assembler = assembler;
        this.bootstrap = bootstrap;
    }

    @Override
    public BinaryDataType dataType() {
        return BinaryDataType.SCHEMA_CHUNK;
    }

    @Override
    public boolean onData(V2Contexts.BinaryContext context) {
        try {
            boolean consumed = assembler.append(context.deviceId(), context.payload());
            if (consumed) {
                SchemaKind.fromBinary(context.payload()[0] & 0xFF)
                        .ifPresent(kind -> bootstrap.onSchemaChunk(context.deviceId(), kind));
            }
            return consumed;
        } catch (ProtocolException e) {
            log.warn("Schema 分片被拒绝: device={}, error={}", context.deviceId(), e.code());
            return false;
        }
    }
}
