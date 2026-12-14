package com.thanh.backend.auth.security;

import com.github.benmanes.caffeine.cache.Ticker;
import com.thanh.backend.auth.entity.User;
import com.thanh.backend.auth.enums.UserRole;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthenticatedUserCacheTest {

    private final CustomUserDetailsService backing = mock(CustomUserDetailsService.class);
    private final AtomicLong nanos = new AtomicLong();
    private final Ticker ticker = nanos::get;
    private AuthenticatedUserCache cache;

    private static User databaseUser() {
        User user = User.builder().email("a@example.com").demoAlias("A").passwordHash("$2a$secret-hash")
                .fullName("Alice").phone("0900000001").role(UserRole.ROLE_USER).build();
        ReflectionTestUtils.setField(user, "id", 42L);
        ReflectionTestUtils.setField(user, "createdAt", OffsetDateTime.parse("2026-01-01T00:00:00Z"));
        return user;
    }

    @BeforeEach
    void setUp() {
        cache = new AuthenticatedUserCache(backing, new SimpleMeterRegistry(), 30, 100, ticker);
        when(backing.loadUserByUsername("a@example.com")).thenAnswer(i -> new UserPrincipal(databaseUser()));
    }

    private static User userOf(UserDetails details) {
        return ((UserPrincipal) details).getUser();
    }

    @Test
    void secondLookupIsServedFromTheCache() {
        cache.load("a@example.com");
        cache.load("a@example.com");

        verify(backing, times(1)).loadUserByUsername("a@example.com");
    }

    @Test
    void everyCallerGetsItsOwnDetachedUserWithTheSameState() {
        UserDetails first = cache.load("a@example.com");
        UserDetails second = cache.load("a@example.com");
        UserDetails third = cache.load("a@example.com");

        assertNotSame(userOf(second), userOf(third), "no entity instance may be shared between requests");
        assertNotSame(userOf(first), userOf(second));
        for (UserDetails details : new UserDetails[]{first, second, third}) {
            User user = userOf(details);
            assertEquals(42L, user.getId());
            assertEquals("a@example.com", user.getEmail());
            assertEquals("A", user.getDemoAlias());
            assertEquals(UserRole.ROLE_USER, user.getRole());
            assertEquals("Alice", user.getFullName());
            assertEquals("0900000001", user.getPhone());
            assertEquals(OffsetDateTime.parse("2026-01-01T00:00:00Z"), user.getCreatedAt());
        }
    }

    @Test
    void firstRequestAndLaterOnesLookTheSameAndNeverCarryThePasswordHash() {
        // A miss must not behave differently from a hit, or code reading the hash would work for 30 s and then fail.
        assertNull(userOf(cache.load("a@example.com")).getPasswordHash());
        assertNull(userOf(cache.load("a@example.com")).getPasswordHash());
    }

    @Test
    void entriesExpireAfterTheTtlAndAreReloaded() {
        cache.load("a@example.com");
        nanos.addAndGet(java.util.concurrent.TimeUnit.SECONDS.toNanos(29));
        cache.load("a@example.com");
        verify(backing, times(1)).loadUserByUsername("a@example.com");

        nanos.addAndGet(java.util.concurrent.TimeUnit.SECONDS.toNanos(2));
        cache.load("a@example.com");

        verify(backing, times(2)).loadUserByUsername("a@example.com");
    }

    @Test
    void unknownUsersAreNeverCached() {
        when(backing.loadUserByUsername("ghost@example.com")).thenThrow(new UsernameNotFoundException("no such user"));

        assertThrows(UsernameNotFoundException.class, () -> cache.load("ghost@example.com"));
        assertThrows(UsernameNotFoundException.class, () -> cache.load("ghost@example.com"));

        verify(backing, times(2)).loadUserByUsername("ghost@example.com");
    }

    @Test
    void evictForcesAReload() {
        cache.load("a@example.com");
        cache.evict("a@example.com");
        cache.load("a@example.com");

        verify(backing, times(2)).loadUserByUsername("a@example.com");
    }

    @Test
    void aTtlOfZeroDisablesTheCache() {
        AuthenticatedUserCache disabled = new AuthenticatedUserCache(backing, new SimpleMeterRegistry(), 0, 100, ticker);

        disabled.load("a@example.com");
        UserDetails second = disabled.load("a@example.com");

        verify(backing, times(2)).loadUserByUsername("a@example.com");
        assertNotNull(second);
    }

    @Test
    void principalsThatAreNotOurOwnPassThroughUncached() {
        UserDetails foreign = org.springframework.security.core.userdetails.User.withUsername("b@example.com")
                .password("x").roles("USER").build();
        when(backing.loadUserByUsername("b@example.com")).thenReturn(foreign);

        assertSame(foreign, cache.load("b@example.com"));
        assertSame(foreign, cache.load("b@example.com"));
        verify(backing, times(2)).loadUserByUsername("b@example.com");
    }
}
