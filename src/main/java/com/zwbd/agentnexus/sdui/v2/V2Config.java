package com.zwbd.agentnexus.sdui.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * v2 协议内核的 Bean 装配。
 *
 * <p>刻意保持最小：编解码器是无状态的纯函数式组件，不依赖 Spring 上下文，便于单元测试直接构造。</p>
 */
@Configuration
public class V2Config {

    @Bean
    public EnvelopeCodec v2EnvelopeCodec(ObjectMapper objectMapper) {
        return new EnvelopeCodec(objectMapper);
    }

}
