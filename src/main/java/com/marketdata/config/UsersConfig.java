package com.marketdata.config;

import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** @param users who can log in, keyed by username */
@ConfigurationProperties("marketdata.security")
record UsersConfig(@DefaultValue Map<String, User> users) {

    /**
     * @param password plain text, or encoded with a prefix such as <code>{bcrypt}</code>; if blank, a
     *                 random one is generated
     * @param roles    without the {@code ROLE_} prefix
     */
    record User(@DefaultValue("") String password, @DefaultValue List<String> roles) {
    }
}
