package com.marketdata.connectors;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class MarketDataControllerTest {

    private static final Instant NOW = Instant.now();

    @Autowired
    RestTestClient client;

    @Test
    @DirtiesContext // adds prices to the cache, which other tests would otherwise see
    void listsAllMarketData() {
        publishAapl("publisher", 100, NOW);
        publishAapl("publisher2", 99, NOW.minusSeconds(30)); // same symbol, so still one entry
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth("publisher", "test-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"MSFT","bid":1,"ask":3,"last":2,"timestamp":"%s"}""".formatted(NOW))
                .exchange()
                .expectStatus().isOk();

        client.get().uri("/api/market-data")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2);
    }

    @Test
    void listsNothingBeforeAnyPriceIsPublished() {
        get("/api/market-data").jsonPath("$.length()").isEqualTo(0);
    }

    @Test
    @DirtiesContext // adds a price to the cache, which other tests would otherwise see
    void returnsMarketDataForSymbol() {
        publishAapl("publisher", 100, NOW);

        client.get().uri("/api/market-data/aapl")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.symbol").isEqualTo("AAPL")
                .jsonPath("$.bid").isNumber();
    }

    @Test
    void returns404ForUnknownSymbol() {
        client.get().uri("/api/market-data/NOPE")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    @DirtiesContext // adds a symbol to the cache, which other tests would otherwise see
    void publishedPriceIsReturnedAndStored() {
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth("publisher", "test-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"ibm","bid":99.5,"ask":100.5,"last":100.25,"timestamp":"%s"}""".formatted(NOW))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.symbol").isEqualTo("IBM")
                .jsonPath("$.timestamp").isNotEmpty();

        client.get().uri("/api/market-data/IBM")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.last").isEqualTo(100.25);
    }

    @Test
    @DirtiesContext // adds prices to the cache, which other tests would otherwise see
    void looksUpPricesBySymbolAndVendor() {
        publishAapl("publisher", 100, NOW);
        publishAapl("publisher2", 99, NOW.minusSeconds(30)); // older, so not the latest overall

        get("/api/market-data/AAPL").jsonPath("$.vendor").isEqualTo("publisher");
        get("/api/market-data/aapl/vendors/publisher2")
                .jsonPath("$.symbol").isEqualTo("AAPL")
                .jsonPath("$.vendor").isEqualTo("publisher2")
                .jsonPath("$.last").isEqualTo(99)
                .jsonPath("$.receivedAt").isNotEmpty();
        get("/api/market-data/AAPL/vendors").jsonPath("$.length()").isEqualTo(2);
        get("/api/market-data/AAPL/vendors?vendor=publisher,publisher2,unknown").jsonPath("$.length()").isEqualTo(2);
        get("/api/market-data/AAPL/vendors?vendor=unknown").jsonPath("$.length()").isEqualTo(0);
        get("/api/market-data?vendor=publisher2")
                .jsonPath("$.length()").isEqualTo(1)
                .jsonPath("$[0].last").isEqualTo(99);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOPE/vendors", "NOPE/vendors/dummy", "AAPL/vendors/unknown"})
    void returns404ForUnknownSymbolOrVendor(String path) {
        client.get().uri("/api/market-data/" + path)
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void rejectsExpiredPriceAndStoresNothing() {
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth("publisher", "test-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"OLD","bid":1,"ask":3,"last":2,"timestamp":"%s"}"""
                        .formatted(NOW.minus(Duration.ofDays(31))))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.error").isEqualTo("timestamp is more than 30 days old, so the price has expired");

        for (String path : new String[] {"OLD", "OLD/vendors", "OLD/vendors/publisher"}) {
            client.get().uri("/api/market-data/" + path)
                    .exchange()
                    .expectStatus().isNotFound();
        }
        get("/api/market-data?vendor=publisher").jsonPath("$.length()").isEqualTo(0);
    }

    private RestTestClient.BodyContentSpec get(String uri) {
        return client.get().uri(uri).exchange().expectStatus().isOk().expectBody();
    }

    private void publishAapl(String username, int price, Instant timestamp) {
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth(username, "test-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"AAPL","bid":%1$d,"ask":%1$d,"last":%1$d,"timestamp":"%2$s"}"""
                        .formatted(price, timestamp))
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void rejectsPriceWithoutCredentials() {
        client.post().uri("/api/market-data")
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"NOAUTH","bid":99.5,"ask":100.5,"last":100.25,"timestamp":"%s"}""".formatted(NOW))
                .exchange()
                .expectStatus().isUnauthorized();

        client.get().uri("/api/market-data/NOAUTH")
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void rejectsPriceWithWrongPassword() {
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth("publisher", "wrong"))
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"NOAUTH","bid":99.5,"ask":100.5,"last":100.25,"timestamp":"%s"}""".formatted(NOW))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void rejectsPriceFromUserWithoutPublisherRole() {
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth("subscriber", "test-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"symbol":"NOAUTH","bid":99.5,"ask":100.5,"last":100.25,"timestamp":"%s"}""".formatted(NOW))
                .exchange()
                .expectStatus().isForbidden();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            not json                          | request body is not a valid price
            null                              | request body is not a valid price
            {"bid":1,"ask":3,"last":2}        | symbol is required
            {"symbol":"IBM","bid":1,"ask":3}  | bid, ask, last and timestamp are required
            """)
    void rejectsInvalidPrice(String body, String error) {
        client.post().uri("/api/market-data")
                .headers(headers -> headers.setBasicAuth("publisher", "test-password"))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.error").isEqualTo(error);
    }
}
