package com.marketdata.connectors;

import java.security.Principal;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

/** Reads the roles of a connected client, from a controller's principal or a WebSocket session's. */
final class Roles {

    private static final String PREFIX = "ROLE_";

    private Roles() {
    }

    /** Returns role names without the {@code ROLE_} prefix, or none if the client is not logged in. */
    static Set<String> of(Principal principal) {
        if (!(principal instanceof Authentication authentication)) {
            return Set.of();
        }
        // There can be authorities that aren't roles, such as how the client logged in.
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority != null && authority.startsWith(PREFIX))
                .map(authority -> authority.substring(PREFIX.length()))
                .collect(Collectors.toUnmodifiableSet());
    }
}
