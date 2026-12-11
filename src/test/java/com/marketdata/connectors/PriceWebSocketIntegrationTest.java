package com.marketdata.connectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.apache.tomcat.websocket.AuthenticationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext // adds a symbol to the cache, which other tests would otherwise see
class PriceWebSocketIntegrationTest {

    private static final Instant NOW = Instant.now();

    @Autowired
    RestTestClient client;

    @LocalServerPort
    int port;

    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

    @Test
    void publishedPriceIsAvailableOverRest() throws Exception {
        try (WebSocketSession publisher = connect("/ws/publish", credentials("publisher"))) {
            publisher.sendMessage(new TextMessage("""
                    {"symbol":"IBM","bid":99.5,"ask":100.5,"last":100.25,"timestamp":"%s"}""".formatted(NOW)));
            // Messages are handled in order, so this error reply means the price has been processed.
            publisher.sendMessage(new TextMessage("not json"));
            assertThat(nextMessage()).contains("error");
        }

        client.get().uri("/api/market-data/IBM")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.last").isEqualTo(100.25);
    }

    @Test
    void anyoneCanSubscribeToSeveralSymbolsOnOneConnection() throws Exception {
        try (WebSocketSession subscriber = connect("/ws/subscribe", new WebSocketHttpHeaders());
                WebSocketSession publisher = connect("/ws/publish", credentials("publisher"))) {
            publisher.sendMessage(new TextMessage("""
                    {"symbol":"AAPL","bid":1,"ask":3,"last":2,"timestamp":"%s"}""".formatted(NOW.minusSeconds(60))));
            publisher.sendMessage(new TextMessage("""
                    {"symbol":"MSFT","bid":1,"ask":3,"last":2,"timestamp":"%s"}""".formatted(NOW.minusSeconds(60))));
            // Messages are handled in order, so this error reply means both prices have been processed.
            publisher.sendMessage(new TextMessage("not json"));
            assertThat(nextMessage()).contains("error");

            subscriber.sendMessage(new TextMessage("""
                    {"action":"subscribe","symbols":["AAPL","MSFT"]}"""));
            assertThat(List.of(nextMessage(), nextMessage()))
                    .anyMatch(price -> price.contains("AAPL"))
                    .anyMatch(price -> price.contains("MSFT"));

            publisher.sendMessage(new TextMessage("""
                    {"symbol":"GOOGL","bid":1,"ask":3,"last":2,"timestamp":"%s"}""".formatted(NOW)));
            publisher.sendMessage(new TextMessage("""
                    {"symbol":"MSFT","bid":410,"ask":412,"last":411,"timestamp":"%s"}""".formatted(NOW)));
            assertThat(nextMessage()).contains("\"symbol\":\"MSFT\"", "\"last\":411");
        }
    }

    @Test
    void canSubscribeToOneVendor() throws Exception {
        try (WebSocketSession subscriber = connect("/ws/subscribe", new WebSocketHttpHeaders());
                WebSocketSession other = connect("/ws/publish", credentials("publisher"));
                WebSocketSession publisher = connect("/ws/publish", credentials("publisher2"))) {
            subscriber.sendMessage(new TextMessage("""
                    {"action":"subscribe","symbols":["TSLA"],"vendors":["publisher2"]}"""));
            subscriber.sendMessage(new TextMessage("not json"));
            assertThat(nextMessage()).contains("error"); // so the subscription has been processed

            other.sendMessage(new TextMessage("""
                    {"symbol":"TSLA","bid":1,"ask":3,"last":2,"timestamp":"%s"}""".formatted(NOW)));
            other.sendMessage(new TextMessage("not json"));
            assertThat(nextMessage()).contains("error");
            publisher.sendMessage(new TextMessage("""
                    {"symbol":"TSLA","bid":4,"ask":6,"last":5,"timestamp":"%s"}""".formatted(NOW.minusSeconds(30))));
            assertThat(nextMessage()).contains("\"vendor\":\"publisher2\"", "\"last\":5");
        }
    }

    @Test
    void subscribersCannotPublish() throws Exception {
        try (WebSocketSession subscriber = connect("/ws/subscribe", new WebSocketHttpHeaders())) {
            subscriber.sendMessage(new TextMessage("""
                    {"symbol":"NOAUTH","bid":1,"ask":3,"last":2,"timestamp":"%s"}""".formatted(NOW)));
            assertThat(nextMessage()).contains("error");
        }

        client.get().uri("/api/market-data/NOAUTH")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void refusesPublisherWithoutCredentials() {
        assertThatThrownBy(() -> connect("/ws/publish", new WebSocketHttpHeaders()))
                .hasRootCauseInstanceOf(AuthenticationException.class);
    }

    @Test
    void refusesPublisherWithoutPublisherRole() {
        assertThatThrownBy(() -> connect("/ws/publish", credentials("subscriber")))
                .hasStackTraceContaining("403");
    }

    @Test
    void rolesAreAvailableFromWebSocketSession(CapturedOutput output) throws Exception {
        try (WebSocketSession subscriber = connect("/ws/subscribe", credentials("subscriber"))) {
            // The reply means the server has finished handling the connection.
            subscriber.sendMessage(new TextMessage("not json"));
            assertThat(nextMessage()).contains("error");
        }

        assertThat(output).containsPattern("Price subscriber connected: .*, roles \\[SUBSCRIBER]");
    }

    private WebSocketSession connect(String path, WebSocketHttpHeaders headers) throws Exception {
        var handler = new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                received.add(message.getPayload());
            }
        };
        return new StandardWebSocketClient()
                .execute(handler, headers, URI.create("ws://localhost:" + port + path))
                .get(5, TimeUnit.SECONDS);
    }

    private String nextMessage() throws InterruptedException {
        String message = received.poll(5, TimeUnit.SECONDS);
        assertThat(message).as("message received within 5 seconds").isNotNull();
        return message;
    }

    private static WebSocketHttpHeaders credentials(String username) {
        var headers = new WebSocketHttpHeaders();
        headers.setBasicAuth(username, "test-password");
        return headers;
    }
}
