package com.zwbd.agentnexus.sdui;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import jakarta.servlet.ServletContext;
import jakarta.websocket.server.ServerContainer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.socket.server.support.WebSocketHandlerMapping;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import static org.mockito.Mockito.*;

class WebSocketConfigTest {

    @Test
    void rootMappingOnlyHandlesWebSocketUpgradeRequests() throws Exception {
        var handler = mock(com.zwbd.agentnexus.sdui.v2.transport.SduiV2WebSocketHandler.class);
        var mapping = new WebSocketHandlerMapping();
        mapping.setUrlMap(Map.of("/", new WebSocketHttpRequestHandler(handler)));
        WebSocketConfig.websocketUpgradeMatching().postProcessBeforeInitialization(mapping, "webSocketHandlerMapping");
        mapping.setApplicationContext(new org.springframework.context.support.StaticApplicationContext());

        assertNull(mapping.getHandler(new MockHttpServletRequest("GET", "/")));
        assertNull(mapping.getHandler(new MockHttpServletRequest("OPTIONS", "/")));
        assertNull(mapping.getHandler(new MockHttpServletRequest("POST", "/api/missing")));
        var upgrade = new MockHttpServletRequest("GET", "/");
        upgrade.addHeader("Upgrade", "websocket");
        assertNotNull(mapping.getHandler(upgrade));
    }

    @Test
    void appliesMessageLimitWhenWebSocketContainerExists() throws Exception {
        V2ProtocolProperties properties = new V2ProtocolProperties();
        properties.setMaxMessageBytes(4096);
        WebSocketConfig config = new WebSocketConfig();
        ServletContextInitializer initializer = config.websocketMessageLimits(properties);
        ServletContext context = mock(ServletContext.class);
        ServerContainer container = mock(ServerContainer.class);
        when(context.getAttribute(ServerContainer.class.getName())).thenReturn(container);

        initializer.onStartup(context);

        verify(container).setDefaultMaxTextMessageBufferSize(4096);
        verify(container).setDefaultMaxBinaryMessageBufferSize(4096);
    }

    @Test
    void toleratesServletContextWithoutWebSocketContainer() throws Exception {
        ServletContext context = mock(ServletContext.class);
        new WebSocketConfig().websocketMessageLimits(new V2ProtocolProperties()).onStartup(context);
        verify(context).getAttribute(ServerContainer.class.getName());
    }

    @Test
    void registersRootAndNamedV2WebSocketEndpoints() {
        WebSocketConfig config = new WebSocketConfig();
        var handler = mock(com.zwbd.agentnexus.sdui.v2.transport.SduiV2WebSocketHandler.class);
        var registry = mock(WebSocketHandlerRegistry.class);
        var registration = mock(WebSocketHandlerRegistration.class);
        ReflectionTestUtils.setField(config, "sduiV2WebSocketHandler", handler);
        when(registry.addHandler(eq(handler), any(String[].class))).thenReturn(registration);

        config.registerWebSocketHandlers(registry);

        verify(registry).addHandler(handler, "/");
        verify(registry).addHandler(handler, "/ws/sdui/v2");
        verify(registration, times(2)).setAllowedOrigins("*");
    }
}
