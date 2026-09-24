package com.zwbd.agentnexus.sdui;

import com.zwbd.agentnexus.sdui.v2.transport.SduiV2WebSocketHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * @Author: wnli
 * @Date: 2026/3/12 16:04
 * @Desc: WebSocket 端点注册配置
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    @Autowired
    private SduiV2WebSocketHandler sduiV2WebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // LCD_085 只接受 v2 协议；不再注册旧 /ws/sdui 或根路径兼容入口。
        registry.addHandler(sduiV2WebSocketHandler, "/ws/sdui/v2")
                .setAllowedOrigins("*");
    }
}
