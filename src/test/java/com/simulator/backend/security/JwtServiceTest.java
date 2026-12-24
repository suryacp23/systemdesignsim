package com.simulator.backend.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Base64;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String VALID_SECRET = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes()
    );

    @Test
    void rejectsBlankSecret() {
        assertThatThrownBy(() -> new JwtService("   ", 3600_000L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void rejectsShortSecret() {
        String shortSecret = Base64.getEncoder().encodeToString("too-short".getBytes());
        assertThatThrownBy(() -> new JwtService(shortSecret, 3600_000L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("256 bits");
    }

    @Test
    void generatesAndValidatesToken() {
        JwtService jwtService = new JwtService(VALID_SECRET, 3600_000L);
        UserDetails user = new User("alice@example.com", "hashed", Collections.emptyList());

        String token = jwtService.generateToken(user);

        assertThat(jwtService.extractUsername(token)).isEqualTo("alice@example.com");
        assertThat(jwtService.isTokenValid(token, user)).isTrue();
    }

    @Test
    void rejectsTokenForDifferentUser() {
        JwtService jwtService = new JwtService(VALID_SECRET, 3600_000L);
        UserDetails alice = new User("alice@example.com", "hashed", Collections.emptyList());
        UserDetails bob = new User("bob@example.com", "hashed", Collections.emptyList());

        String token = jwtService.generateToken(alice);

        assertThat(jwtService.isTokenValid(token, bob)).isFalse();
    }
}
