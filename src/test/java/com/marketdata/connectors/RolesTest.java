package com.marketdata.connectors;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;

class RolesTest {

    @Test
    void returnsOnlyRolesWithoutPrefix() {
        var user = new TestingAuthenticationToken("user", "", "ROLE_PUBLISHER", "ROLE_SUBSCRIBER", "FACTOR_PASSWORD");

        assertThat(Roles.of(user)).containsExactlyInAnyOrder("PUBLISHER", "SUBSCRIBER");
    }

    @Test
    void returnsNoneWhenNotLoggedIn() {
        assertThat(Roles.of(null)).isEmpty();
    }
}
