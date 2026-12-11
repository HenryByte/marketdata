package com.marketdata.connectors;

import java.security.Principal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.marketdata.MarketDataService;
import com.marketdata.connectors.models.PriceMessage;
import com.marketdata.domain.MarketData;
import com.marketdata.domain.PublishedMarketData;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/market-data")
class MarketDataController {

    private final MarketDataService service;

    MarketDataController(MarketDataService service) {
        this.service = service;
    }

    /** Returns the latest price for each symbol, from one vendor if given, otherwise from any. */
    @GetMapping
    List<PriceMessage> getAll(@RequestParam(required = false) String vendor) {
        return messages(vendor == null ? service.getAll() : service.getAllForVendor(vendor));
    }

    @GetMapping("/{symbol}")
    ResponseEntity<PriceMessage> get(@PathVariable String symbol) {
        return ResponseEntity.of(service.get(symbol).map(PriceMessage::of));
    }

    /** Returns the latest price from each vendor, or each of those given. Only an unknown or expired symbol is a 404. */
    @GetMapping("/{symbol}/vendors")
    ResponseEntity<List<PriceMessage>> getByVendor(
            @PathVariable String symbol, @RequestParam(name = "vendor", required = false) Set<String> vendors) {
        if (service.get(symbol).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(messages(vendors == null
                ? service.getAllForSymbol(symbol)
                : service.getAllForSymbol(symbol, vendors)));
    }

    @GetMapping("/{symbol}/vendors/{vendor}")
    ResponseEntity<PriceMessage> get(@PathVariable String symbol, @PathVariable String vendor) {
        return ResponseEntity.of(service.get(symbol, vendor).map(PriceMessage::of));
    }

    private static List<PriceMessage> messages(Collection<PublishedMarketData> prices) {
        return prices.stream().map(PriceMessage::of).toList();
    }

    /** Adds a price, unless there is a newer one for the symbol, and returns the one now stored. */
    @PostMapping
    MarketData publish(@RequestBody MarketData price, Principal principal) {

        return service.publish(new PublishedMarketData(price, principal.getName(), Instant.now()));
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> invalidPrice(HttpMessageNotReadableException e) {
        return Map.of("error", PriceErrors.describe(e.getCause(), "request body is not a valid price"));
    }

    /** A price that parsed but that the cache refused, such as one that has already expired. */
    @ExceptionHandler
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> rejectedPrice(IllegalArgumentException e) {
        return Map.of("error", e.getMessage());
    }
}
