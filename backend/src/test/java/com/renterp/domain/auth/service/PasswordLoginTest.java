package com.renterp.domain.auth.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.ratelimit.RateLimiter;
import com.renterp.domain.auth.dto.PasswordLoginRequest;
import com.renterp.domain.auth.dto.RegisterRequest;
import com.renterp.domain.auth.entity.User;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.lang.reflect.Constructor;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Password login with the email or the phone number used at sign-up. */
class PasswordLoginTest {

    private final UUID userId = UUID.randomUUID();

    private UserRepository users;
    private PasswordEncoder encoder;
    private AuthTokenService tokens;
    private LoginAttemptService attempts;
    private RateLimiter limiter;
    private AuthService service;
    private User user;

    @BeforeEach
    void setUp() throws Exception {
        users = mock(UserRepository.class);
        encoder = mock(PasswordEncoder.class);
        tokens = mock(AuthTokenService.class);
        attempts = mock(LoginAttemptService.class);
        limiter = mock(RateLimiter.class);
        when(encoder.encode(anyString())).thenAnswer(i -> "hash:" + i.getArgument(0));
        when(encoder.matches(anyString(), anyString()))
                .thenAnswer(i -> ("hash:" + i.getArgument(0)).equals(i.getArgument(1)));

        // Built from its constructor's parameter types, so the test is the
        // same on branches whose AuthService takes different collaborators.
        Map<Class<?>, Object> known = new HashMap<>();
        known.put(UserRepository.class, users);
        known.put(PasswordEncoder.class, encoder);
        known.put(AuthTokenService.class, tokens);
        known.put(LoginAttemptService.class, attempts);
        known.put(RateLimiter.class, limiter);
        Constructor<?> c = AuthService.class.getConstructors()[0];
        Object[] args = new Object[c.getParameterCount()];
        for (int i = 0; i < args.length; i++) {
            Class<?> type = c.getParameterTypes()[i];
            args[i] = known.containsKey(type) ? known.get(type) : mock(type);
        }
        service = (AuthService) c.newInstance(args);

        user = User.builder().id(userId).phone("9812345678").email("sita@example.com")
                .role(UserRole.TENANT).passwordHash("hash:secret123").build();
        when(users.findByEmailIgnoreCase("sita@example.com")).thenReturn(Optional.of(user));
        when(users.findByPhoneAndActiveTrue("9812345678")).thenReturn(Optional.of(user));
    }

    private static PasswordLoginRequest login(String identifier, String password) {
        PasswordLoginRequest r = new PasswordLoginRequest();
        r.setIdentifier(identifier);
        r.setPassword(password);
        return r;
    }

    @Test
    void theEmailLogsIn() {
        service.loginWithPassword(login("Sita@Example.com", "secret123"), "ua");
        verify(tokens).openSession(user, "ua");
        verify(attempts).recordSuccess(userId);
    }

    @Test
    void theSignupPhoneLogsInWithTheSamePasswordHoweverItIsTyped() {
        service.loginWithPassword(login("+977 981-234-5678", "secret123"), "ua");
        verify(tokens).openSession(user, "ua");
        verify(users).findByPhoneAndActiveTrue("9812345678");
    }

    @Test
    void olderAppsSendingEmailStillWork() {
        PasswordLoginRequest r = new PasswordLoginRequest();
        r.setEmail("sita@example.com");
        r.setPassword("secret123");
        service.loginWithPassword(r, "ua");
        verify(tokens).openSession(user, "ua");
    }

    @Test
    void aWrongPasswordOnThePhoneIsCountedAndRefused() {
        assertThatThrownBy(() -> service.loginWithPassword(login("9812345678", "nope"), "ua"))
                .isInstanceOf(ApiException.class)
                .hasMessage("Incorrect phone number or password.")
                .extracting("code").isEqualTo("INVALID_CREDENTIALS");
        verify(attempts).recordFailure(userId);
        verify(tokens, never()).openSession(any(), any());
    }

    @Test
    void anUnregisteredPhoneSaysSo() {
        assertThatThrownBy(() -> service.loginWithPassword(login("9800000000", "secret123"), "ua"))
                .extracting("code").isEqualTo("PHONE_NOT_REGISTERED");
        verify(tokens, never()).openSession(any(), any());
    }

    @Test
    void anUnknownEmailLooksLikeAWrongPassword() {
        assertThatThrownBy(() -> service.loginWithPassword(login("nobody@example.com", "secret123"), "ua"))
                .hasMessage("Incorrect email or password.")
                .extracting("code").isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void anInvalidIdentifierIsRefusedBeforeAnyLookup() {
        assertThatThrownBy(() -> service.loginWithPassword(login("12345", "secret123"), "ua"))
                .extracting("code").isEqualTo("INVALID_PHONE");
        verify(users, never()).findByPhoneAndActiveTrue(anyString());
    }

    @Test
    void attemptsAreRateLimitedPerAddressAndPerPhone() {
        service.loginWithPassword(login("+9779812345678", "secret123"), "ua");
        verify(limiter).hit(eq("login-phone:9812345678"), eq(15), eq(Duration.ofMinutes(15)),
                eq("LOGIN_RATE_LIMITED"), anyString());
        verify(limiter).hit(eq("login-ip:no-request"), eq(30), eq(Duration.ofMinutes(15)),
                eq("LOGIN_RATE_LIMITED"), anyString());
    }

    @Test
    void aDisabledAccountCannotLogInByEmail() {
        user.setActive(false);
        assertThatThrownBy(() -> service.loginWithPassword(login("sita@example.com", "secret123"), "ua"))
                .extracting("code").isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void signUpStoresThePhoneInOneForm() {
        RegisterRequest r = new RegisterRequest();
        r.setPhone("+977 981-234-5678");
        assertThat(r.getPhone()).isEqualTo("9812345678");
        r.setPhone("12345");
        assertThat(r.getPhone()).isEqualTo("12345");
    }
}
