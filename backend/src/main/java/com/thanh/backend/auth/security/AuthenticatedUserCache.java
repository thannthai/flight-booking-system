package com.thanh.backend.auth.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.thanh.backend.auth.entity.User;
import com.thanh.backend.auth.enums.UserRole;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;

/**
 * Short-lived cache of the user row that {@link JwtFilter} loads for every authenticated request, so a polling
 * client does not cost one database round trip per request.
 *
 * <ul>
 *   <li><b>Only the JWT filter uses it.</b> Login still goes through {@link CustomUserDetailsService}, so a password
 *       check never sees cached data.</li>
 *   <li><b>The token is validated first</b> (signature, expiry, type and the Redis logout blacklist, on every
 *       request); this cache only replaces the user lookup that follows.</li>
 *   <li><b>Immutable snapshot, fresh object per request.</b> Callers get their own detached {@link User}; no entity
 *       instance is shared between concurrent requests. The password hash is not cached.</li>
 *   <li><b>Staleness is bounded by the TTL.</b> No endpoint changes a user's role or email or deletes a user today
 *       (accounts are only created). Any future endpoint that does must call {@link #evict(String)}; a change made
 *       directly in the database takes effect within the TTL. Failed lookups are never cached.</li>
 * </ul>
 */
@Component
public class AuthenticatedUserCache {

    private record Snapshot(Long id, OffsetDateTime createdAt, OffsetDateTime updatedAt, String email,
                            String demoAlias, String fullName, String phone, UserRole role) {

        static Snapshot of(User user) {
            return new Snapshot(user.getId(), user.getCreatedAt(), user.getUpdatedAt(), user.getEmail(),
                    user.getDemoAlias(), user.getFullName(), user.getPhone(), user.getRole());
        }

        User toDetachedUser() {
            return User.detached(id, createdAt, updatedAt, email, demoAlias, fullName, phone, role);
        }
    }

    private final CustomUserDetailsService userDetailsService;
    private final Cache<String, Snapshot> cache;
    private final boolean enabled;

    @Autowired
    public AuthenticatedUserCache(CustomUserDetailsService userDetailsService, MeterRegistry meters,
                                  @Value("${app.auth.user-cache-ttl-seconds:30}") long ttlSeconds,
                                  @Value("${app.auth.user-cache-max-size:10000}") long maxSize) {
        this(userDetailsService, meters, ttlSeconds, maxSize, Ticker.systemTicker());
    }

    // The ticker lets tests move time instead of sleeping.
    AuthenticatedUserCache(CustomUserDetailsService userDetailsService, MeterRegistry meters,
                           long ttlSeconds, long maxSize, Ticker ticker) {
        this.userDetailsService = userDetailsService;
        this.enabled = ttlSeconds > 0;
        this.cache = Caffeine.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(Duration.ofSeconds(Math.max(1, ttlSeconds)))
                .ticker(ticker)
                .recordStats()
                .build();
        CaffeineCacheMetrics.monitor(meters, cache, "auth.user");
    }

    /** The authenticated user for this email: from the cache when fresh, otherwise loaded and cached. */
    public UserDetails load(String email) {
        if (!enabled) {
            return userDetailsService.loadUserByUsername(email);
        }
        Snapshot cached = cache.getIfPresent(email);
        if (cached != null) {
            return new UserPrincipal(cached.toDetachedUser());
        }
        UserDetails loaded = userDetailsService.loadUserByUsername(email); // throws if unknown: never cached
        if (loaded instanceof UserPrincipal principal) {
            Snapshot snapshot = Snapshot.of(principal.getUser());
            cache.put(email, snapshot);
            // Same shape as a hit (no password hash), so behaviour cannot differ between the first request and
            // the next ones.
            return new UserPrincipal(snapshot.toDetachedUser());
        }
        return loaded;
    }

    public void evict(String email) {
        cache.invalidate(email);
    }

    public void evictAll() {
        cache.invalidateAll();
    }
}
