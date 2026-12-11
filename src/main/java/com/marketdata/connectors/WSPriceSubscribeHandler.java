package com.marketdata.connectors;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.marketdata.connectors.models.SubscriptionRequest;
import com.marketdata.prices.PriceSource;
import com.marketdata.prices.SubscriptionRegistry;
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
 * Outbound connector: clients send {@link SubscriptionRequest}s and receive prices for those symbols and vendors.
 * Open to unauthenticated clients, so it can read prices from the {@link PriceSource} and choose topics
 * in the {@link SubscriptionRegistry}, but has no way to publish.
 */
@Component
public class WSPriceSubscribeHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(WSPriceSubscribeHandler.class);
    private static final String INVALID = "message is not a valid subscription request";

    private final SubscriptionRegistry registry;
    private final PriceSource source;
    private final JsonMapper jsonMapper;
    private final Map<String, PriceSubscriber> subscribers = new ConcurrentHashMap<>();

    public WSPriceSubscribeHandler(SubscriptionRegistry registry, PriceSource source, JsonMapper jsonMapper) {
        this.registry = registry;
        this.source = source;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("Price subscriber connected: {}, roles {}", session.getId(), Roles.of(session.getPrincipal()));
        subscribers.put(session.getId(), new PriceSubscriber(registry, session, source, jsonMapper));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        PriceSubscriber subscriber = subscribers.get(session.getId());
        if (subscriber == null) {
            return; // closed while this message was being delivered
        }
        try {
            SubscriptionRequest request = parse(message.getPayload());
            switch (request.action()) {
                case SUBSCRIBE -> subscriber.subscribe(request.topics());
                case UNSUBSCRIBE -> subscriber.unsubscribe(request.topics());
            }
        } catch (IllegalArgumentException e) {
            subscriber.sendError(e.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("Price subscriber disconnected: {} ({})", session.getId(), status);
        PriceSubscriber subscriber = subscribers.remove(session.getId());
        if (subscriber != null) {
            subscriber.close();
        }
    }

    private SubscriptionRequest parse(String payload) {
        SubscriptionRequest request;
        try {
            request = jsonMapper.readValue(payload, SubscriptionRequest.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(PriceErrors.describe(e, INVALID), e);
        }
        if (request == null) {
            throw new IllegalArgumentException(INVALID);
        }
        return request;
    }
}
