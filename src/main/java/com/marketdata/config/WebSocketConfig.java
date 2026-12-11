package com.marketdata.config;

import com.marketdata.connectors.WSPricePublishHandler;
import com.marketdata.connectors.WSPriceSubscribeHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Who may connect to each endpoint is decided by {@link SecurityConfig}. */
@Configuration
@EnableWebSocket
class WebSocketConfig implements WebSocketConfigurer {

    private final WSPricePublishHandler publishHandler;
    private final WSPriceSubscribeHandler subscribeHandler;

    WebSocketConfig(WSPricePublishHandler publishHandler, WSPriceSubscribeHandler subscribeHandler) {
        this.publishHandler = publishHandler;
        this.subscribeHandler = subscribeHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(publishHandler, "/ws/publish")
                .addHandler(subscribeHandler, "/ws/subscribe");
    }
}
