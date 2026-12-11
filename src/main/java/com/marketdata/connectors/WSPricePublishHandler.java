package com.marketdata.connectors;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;
import com.marketdata.prices.PricePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Inbound connector: each text message is one {@link MarketData} JSON object, which is stored in
 * the cache. Invalid messages are answered with an error and leave the connection open.
 */
@Component
public class WSPricePublishHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(WSPricePublishHandler.class);

    private final PricePublisher publisher;
    private final JsonMapper jsonMapper;

    public WSPricePublishHandler(PricePublisher publisher, JsonMapper jsonMapper) {
        this.publisher = publisher;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("Price publisher connected: {}, roles {}", session.getId(), Roles.of(session.getPrincipal()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        Instant receivedAt = Instant.now();
        try {
            MarketData price = parse(message.getPayload());
            // Never null, as SecurityConfig only lets publishers connect.
            String vendor = session.getPrincipal().getName();
            publisher.publish(new PublishedMarketData(price, vendor, receivedAt));
        } catch (IllegalArgumentException e) {
            log.warn("Rejected price from {}: {}", session.getId(), e.getMessage());
            session.sendMessage(new TextMessage(jsonMapper.writeValueAsString(Map.of("error", e.getMessage()))));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("Price publisher disconnected: {} ({})", session.getId(), status);
    }

    private MarketData parse(String payload) {
        MarketData data;
        try {
            data = jsonMapper.readValue(payload, MarketData.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(PriceErrors.describe(e, "message is not a valid price"), e);
        }
        if (data == null) {
            throw new IllegalArgumentException("message is not a valid price");
        }
        return data;
    }
}
