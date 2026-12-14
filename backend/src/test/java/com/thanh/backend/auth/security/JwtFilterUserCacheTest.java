package com.thanh.backend.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thanh.backend.auth.entity.User;
import com.thanh.backend.auth.enums.UserRole;
import com.thanh.backend.auth.service.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The cache only replaces the user lookup: token validation (including the Redis blacklist) runs on every request. */
class JwtFilterUserCacheTest {

    private final JwtService jwtService = mock(JwtService.class);
    private final CustomUserDetailsService backing = mock(CustomUserDetailsService.class);
    private JwtFilter filter;

    @BeforeEach
    void setUp() {
        User user = User.builder().email("a@example.com").passwordHash("h").fullName("A").phone("0900000001")
                .role(UserRole.ROLE_USER).build();
        ReflectionTestUtils.setField(user, "id", 7L);
        when(backing.loadUserByUsername("a@example.com")).thenAnswer(i -> new UserPrincipal(user));
        Claims claims = Jwts.claims().subject("a@example.com").build();
        when(jwtService.validateAccessToken("good")).thenReturn(claims);

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        AuthenticatedUserCache cache = new AuthenticatedUserCache(backing, meters, 30, 100, () -> 0L);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        filter = new JwtFilter(jwtService, cache, new JwtAuthenticationEntryPoint(mapper), mapper, meters);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletResponse call(String token) throws Exception {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/bookings/my");
        request.setServletPath("/api/v1/bookings/my");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void theTokenIsValidatedOnEveryRequestEvenWhenTheUserComesFromTheCache() throws Exception {
        call("good");
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        call("good");
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());

        verify(jwtService, times(2)).validateAccessToken("good");
        verify(backing, times(1)).loadUserByUsername("a@example.com");
    }

    @Test
    void aTokenRevokedAfterTheUserWasCachedIsStillRejected() throws Exception {
        call("good");
        when(jwtService.validateAccessToken("good")).thenThrow(new JwtException("Token has been revoked"));

        MockHttpServletResponse response = call("good");

        assertEquals(401, response.getStatus());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void aRedisOutageOnACachedUserIsStill503() throws Exception {
        call("good");
        when(jwtService.validateAccessToken("good")).thenThrow(new RedisConnectionFailureException("down"));

        MockHttpServletResponse response = call("good");

        assertEquals(503, response.getStatus());
        assertEquals("5", response.getHeader("Retry-After"));
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void theAuthenticatedRequestSeesTheCachedUsersIdentity() throws Exception {
        call("good");
        call("good");

        UserPrincipal principal = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        assertEquals(7L, principal.getUser().getId());
        assertEquals(UserRole.ROLE_USER, principal.getUser().getRole());
    }
}
