package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Schema 分片接收器（首字节 {@code 0x31}）。
 *
 * <p>只负责把分片交给组装器；序号的连续性与长度限制由 {@link SchemaStreamAssembler} 判定，
 * 收尾与校验发生在 {@code device.schema.end} 事件里——两者必须成对，否则半截 Schema
 * 会被误当成可信能力。</p>
 *
 * <p>没有 {@code device.schema.begin} 就到达的分片不建立隐式流，直接丢弃并记录：
 * Schema 分片不是通用文件传输能力（指南 §3.2）。</p>
 */
@Slf4j
@Component
public class CapabilitySchemaBinarySink implements V2Contexts.BinarySink {

    private final SchemaStreamAssembler assembler;

    public CapabilitySchemaBinarySink(SchemaStreamAssembler assembler) {
        this.assembler = assembler;
    }

    @Override
    public BinaryDataType dataType() {
        return BinaryDataType.SCHEMA_CHUNK;
    }

    @Override
    public boolean onData(V2Contexts.BinaryContext context) {
        try {
            return assembler.append(context.deviceId(), context.payload());
        } catch (ProtocolException e) {
            log.warn("Schema 分片被拒绝: device={}, error={}", context.deviceId(), e.code());
            return false;
        }
    }
}
