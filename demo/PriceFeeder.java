import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Demo publisher: connects to the market data cache over WebSocket and sends a random walk of prices for a few
 * symbols, printing each one sent and any error the server replies with.
 *
 * <p>Needs only a JDK, run it straight from source:
 * <pre>
 * PUBLISHER_PASSWORD=secret java demo/PriceFeeder.java --user=bloomberg
 * java demo/PriceFeeder.java --user=internal --password=secret --symbols=AAPL,MSFT --interval=500 --count=20
 * </pre>
 *
 * <p>Options (all optional):
 * <ul>
 *   <li>{@code --url} WebSocket endpoint, default {@code ws://localhost:8080/ws/publish}</li>
 *   <li>{@code --user} publisher username, which becomes the vendor, default {@code bloomberg}</li>
 *   <li>{@code --password} default the {@code PUBLISHER_PASSWORD} environment variable</li>
 *   <li>{@code --symbols} comma separated, default {@code AAPL,MSFT,GOOGL,EURUSD,BTCUSD}</li>
 *   <li>{@code --interval} milliseconds between rounds of prices, default 1000</li>
 *   <li>{@code --count} rounds to send before stopping, default 0 meaning until Ctrl+C</li>
 * </ul>
 */
public class PriceFeeder {

    /** Rough starting prices, so the demo looks plausible; unknown symbols start at 100. */
    private static final Map<String, Double> START_PRICES = Map.of(
            "AAPL", 190.0, "MSFT", 420.0, "GOOGL", 170.0, "EURUSD", 1.08, "BTCUSD", 65000.0);

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseOptions(args);
        URI url = URI.create(options.getOrDefault("url", "ws://localhost:8080/ws/publish"));
        String user = options.getOrDefault("user", "bloomberg");
        String password = options.getOrDefault("password", System.getenv("PUBLISHER_PASSWORD"));
        List<String> symbols = List.of(options.getOrDefault("symbols", "AAPL,MSFT,GOOGL,EURUSD,BTCUSD").split(","));
        long interval = Long.parseLong(options.getOrDefault("interval", "1000"));
        long count = Long.parseLong(options.getOrDefault("count", "0"));

        if (password == null || password.isBlank()) {
            fail("No password: pass --password=... or set PUBLISHER_PASSWORD");
        }

        String credentials = Base64.getEncoder()
                .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        WebSocket socket;
        try {
            socket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .header("Authorization", "Basic " + credentials)
                    .connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(url, new ReplyPrinter())
                    .join();
        } catch (Exception e) {
            // A 401/403 on the handshake shows up here, as does the server not running.
            fail("Could not connect to " + url + " as " + user + ": " + rootCause(e).getMessage());
            return;
        }
        System.out.printf("Connected to %s as vendor '%s', publishing %s every %d ms%n", url, user, symbols, interval);

        Runtime.getRuntime().addShutdownHook(new Thread(() ->
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").orTimeout(2, java.util.concurrent.TimeUnit.SECONDS)
                        .exceptionally(e -> null).join()));

        Random random = new Random();
        Map<String, Double> lastPrices = new HashMap<>();
        for (long round = 1; count == 0 || round <= count; round++) {
            for (String rawSymbol : symbols) {
                String symbol = rawSymbol.trim().toUpperCase(Locale.ROOT);
                double previous = lastPrices.getOrDefault(symbol, START_PRICES.getOrDefault(symbol, 100.0));
                // Move up to 0.5% either way, with a spread of 0.02%.
                double last = previous * (1 + (random.nextDouble() - 0.5) * 0.01);
                double halfSpread = last * 0.0001;
                lastPrices.put(symbol, last);

                String json = String.format(Locale.ROOT,
                        "{\"symbol\":\"%s\",\"bid\":%s,\"ask\":%s,\"last\":%s,\"timestamp\":\"%s\"}",
                        symbol, round(last - halfSpread, last), round(last + halfSpread, last), round(last, last),
                        Instant.now());
                socket.sendText(json, true).join();
                System.out.println("sent  " + json);
            }
            if (socket.isInputClosed()) {
                fail("Server closed the connection");
            }
            Thread.sleep(interval);
        }
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
        System.out.println("Done");
    }

    /** Rounds to 5 decimal places for FX-sized prices, else 2. */
    private static String round(double value, double scale) {
        return String.format(Locale.ROOT, scale < 10 ? "%.5f" : "%.2f", value);
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (String arg : args) {
            if (!arg.startsWith("--") || !arg.contains("=")) {
                fail("Unrecognised argument '" + arg + "', expected --name=value");
            }
            int equals = arg.indexOf('=');
            options.put(arg.substring(2, equals), arg.substring(equals + 1));
        }
        return options;
    }

    private static Throwable rootCause(Throwable e) {
        while (e.getCause() != null) {
            e = e.getCause();
        }
        return e;
    }

    private static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }

    /** Accepted prices are not acknowledged, so anything the server sends back is an error. */
    private static final class ReplyPrinter implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                System.out.println("reply " + buffer);
                buffer.setLength(0);
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            System.out.println("Server closed the connection: " + status + " " + reason);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            System.err.println("WebSocket error: " + error.getMessage());
        }
    }
}
