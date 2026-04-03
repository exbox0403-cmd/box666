package com.insightweaver.security;

import com.insightweaver.service.RedisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * Advanced rate limiting filter with multiple strategies
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    private final RedisService redisService;

    // Rate limit configurations
    private static final int DEFAULT_REQUESTS_PER_MINUTE = 100;
    private static final int BURST_MULTIPLIER = 2;
    private static final int PENALTY_DURATION_MINUTES = 15;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        String clientIdentifier = getClientIdentifier(request);
        String requestPath = request.getRequestURI();

        // Skip rate limiting for certain paths
        if (shouldSkipRateLimit(requestPath)) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            // Check if client is blocked
            if (isClientBlocked(clientIdentifier)) {
                sendRateLimitResponse(response, "Rate limit exceeded. Please try again later.");
                return;
            }

            // Apply different rate limiting strategies
            if (!allowRequest(clientIdentifier, requestPath)) {
                // Apply penalty
                applyPenalty(clientIdentifier);
                sendRateLimitResponse(response, "Rate limit exceeded for this endpoint.");
                return;
            }

            // Add rate limit headers
            addRateLimitHeaders(response, clientIdentifier, requestPath);

            filterChain.doFilter(request, response);

        } catch (Exception e) {
            log.error("Rate limiting error for client: {}", clientIdentifier, e);
            // Don't block the request on rate limiting errors
            filterChain.doFilter(request, response);
        }
    }

    private String getClientIdentifier(HttpServletRequest request) {
        // Use API key if available, otherwise use IP
        String apiKey = request.getHeader("X-API-Key");
        if (apiKey != null && !apiKey.isEmpty()) {
            return "api_key:" + apiKey;
        }

        // Use user ID if authenticated
        if (request.getUserPrincipal() != null) {
            return "user:" + request.getUserPrincipal().getName();
        }

        // Fall back to IP address
        return "ip:" + getClientIp(request);
    }

    private String getClientIp(HttpServletRequest request) {
        String xForwardedFor = request.getHeader("X-Forwarded-For");
        if (xForwardedFor != null && !xForwardedFor.isEmpty()) {
            return xForwardedFor.split(",")[0].trim();
        }
        String xRealIp = request.getHeader("X-Real-IP");
        if (xRealIp != null && !xRealIp.isEmpty()) {
            return xRealIp;
        }
        return request.getRemoteAddr();
    }

    private boolean shouldSkipRateLimit(String requestPath) {
        return requestPath.startsWith("/actuator/health") ||
               requestPath.startsWith("/actuator/info") ||
               requestPath.contains("/public/") ||
               requestPath.endsWith(".css") ||
               requestPath.endsWith(".js") ||
               requestPath.endsWith(".png") ||
               requestPath.endsWith(".jpg") ||
               requestPath.endsWith(".ico");
    }

    private boolean isClientBlocked(String clientIdentifier) {
        String blockKey = "rate_limit:block:" + clientIdentifier;
        return redisService.getValue(blockKey).isPresent();
    }

    private boolean allowRequest(String clientIdentifier, String requestPath) {
        // Apply different rate limits based on endpoint type
        RateLimitConfig config = getRateLimitConfig(requestPath);

        // Use token bucket algorithm for smooth rate limiting
        return tryConsumeToken(clientIdentifier, requestPath, config);
    }

    private boolean tryConsumeToken(String clientIdentifier, String requestPath, RateLimitConfig config) {
        String tokenKey = "rate_limit:tokens:" + clientIdentifier + ":" + sanitizePath(requestPath);
        String timestampKey = "rate_limit:timestamp:" + clientIdentifier + ":" + sanitizePath(requestPath);

        long now = Instant.now().getEpochSecond();
        long windowStart = now - 60; // 1 minute window

        // Get current state
        Integer currentTokens = (Integer) redisService.getValue(tokenKey).orElse(config.getMaxRequests());
        Long lastRefill = (Long) redisService.getValue(timestampKey).orElse(now);

        // Refill tokens based on time passed
        long timePassed = now - lastRefill;
        int tokensToAdd = (int) (timePassed * config.getMaxRequests() / 60); // Refill rate per second
        currentTokens = Math.min(config.getMaxRequests(), currentTokens + tokensToAdd);

        // Update timestamp
        redisService.setValue(timestampKey, now, 120); // 2 minute TTL

        // Consume token if available
        if (currentTokens > 0) {
            redisService.setValue(tokenKey, currentTokens - 1, 120);
            return true;
        }

        return false;
    }

    private void applyPenalty(String clientIdentifier) {
        String blockKey = "rate_limit:block:" + clientIdentifier;
        redisService.setValue(blockKey, "blocked", PENALTY_DURATION_MINUTES * 60);

        log.warn("Applied rate limit penalty to client: {} for {} minutes",
                clientIdentifier, PENALTY_DURATION_MINUTES);
    }

    private void addRateLimitHeaders(HttpServletResponse response, String clientIdentifier, String requestPath) {
        RateLimitConfig config = getRateLimitConfig(requestPath);
        String tokenKey = "rate_limit:tokens:" + clientIdentifier + ":" + sanitizePath(requestPath);

        Integer remainingTokens = (Integer) redisService.getValue(tokenKey).orElse(config.getMaxRequests());

        response.setHeader("X-RateLimit-Limit", String.valueOf(config.getMaxRequests()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, remainingTokens - 1)));
        response.setHeader("X-RateLimit-Reset", String.valueOf(60)); // Reset in 60 seconds
    }

    private void sendRateLimitResponse(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType("application/json");
        response.setHeader("Retry-After", "60");

        String jsonResponse = String.format(
                "{\"error\": \"Too Many Requests\", \"message\": \"%s\", \"status\": 429}",
                message
        );

        response.getWriter().write(jsonResponse);
    }

    private RateLimitConfig getRateLimitConfig(String requestPath) {
        // Different rate limits for different endpoint types
        if (requestPath.startsWith("/api/v1/auth")) {
            return new RateLimitConfig(10, 60); // 10 requests per minute for auth
        } else if (requestPath.startsWith("/api/v1/research")) {
            return new RateLimitConfig(30, 60); // 30 requests per minute for research
        } else if (requestPath.startsWith("/api/v1/admin")) {
            return new RateLimitConfig(20, 60); // 20 requests per minute for admin
        } else {
            return new RateLimitConfig(DEFAULT_REQUESTS_PER_MINUTE, 60);
        }
    }

    private String sanitizePath(String path) {
        // Remove dynamic parts from path for rate limiting
        return path.replaceAll("/[0-9a-fA-F\\-]+", "/:id")
                  .replaceAll("/[0-9]+", "/:number");
    }

    @Data
    @AllArgsConstructor
    private static class RateLimitConfig {
        private int maxRequests;
        private int windowSeconds;
    }
}