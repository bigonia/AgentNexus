package com.zwbd.agentnexus.sdui;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.transport.SduiV2WebSocketHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import jakarta.websocket.server.ServerContainer;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.server.support.WebSocketHandlerMapping;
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

    @Bean
    public ServletContextInitializer websocketMessageLimits(V2ProtocolProperties properties) {
        return servletContext -> {
            Object candidate = servletContext.getAttribute(ServerContainer.class.getName());
            if (candidate instanceof ServerContainer container) {
                container.setDefaultMaxTextMessageBufferSize(properties.getMaxMessageBytes());
                container.setDefaultMaxBinaryMessageBufferSize(properties.getMaxMessageBytes());
            }
        };
    }

    /** Root WebSocket mapping must not capture ordinary HTTP or preflight requests. */
    @Bean
    public static BeanPostProcessor websocketUpgradeMatching() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof WebSocketHandlerMapping mapping) {
                    mapping.setWebSocketUpgradeMatch(true);
                }
                return bean;
            }
        };
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // 标准域名根路径供设备使用；具名路径供调试工具与验收脚本使用。
        registry.addHandler(sduiV2WebSocketHandler, "/")
                .setAllowedOrigins("*");
        registry.addHandler(sduiV2WebSocketHandler, "/ws/sdui/v2")
                .setAllowedOrigins("*");
    }
}
