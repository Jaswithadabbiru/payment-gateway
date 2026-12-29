package com.jaswitha.payment_gateway.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.jaswitha.payment_gateway.controller.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Per-instance fixed windows, evaluated after authentication but before controller work. */
@Configuration
public class RequestLimits implements WebMvcConfigurer, HandlerInterceptor {
    private final Cache<String, Window> windows = Caffeine.newBuilder().maximumSize(50_000)
            .expireAfterAccess(Duration.ofMinutes(2)).build();
    private final int credentials;
    private final int writes;
    private final int reads;

    public RequestLimits(@Value("${payments.limits.credentials}") int credentials,
                         @Value("${payments.limits.writes}") int writes,
                         @Value("${payments.limits.reads}") int reads) {
        if (Math.min(credentials, Math.min(writes, reads)) < 1) throw new IllegalArgumentException();
        this.credentials = credentials;
        this.writes = writes;
        this.reads = reads;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws java.io.IOException {
        if (!(handler instanceof HandlerMethod method)) return true;
        String key;
        int limit;
        if (method.getBeanType() == AuthController.class) {
            if (method.getMethod().getName().equals("logout")) return true;
            // Trust the direct peer only. Do not accept arbitrary forwarded headers.
            key = "credentials:" + request.getRemoteAddr();
            limit = credentials;
        } else {
            if (request.getUserPrincipal() == null) return true;
            boolean read = "GET".equals(request.getMethod());
            key = (read ? "read:" : "write:") + request.getUserPrincipal().getName();
            limit = read ? reads : writes;
        }
        int wait = windows.get(key, ignored -> new Window()).acquire(limit, System.nanoTime());
        if (wait == 0) return true;
        response.setStatus(429);
        response.setHeader("Retry-After", Integer.toString(wait));
        response.setContentType("application/json");
        response.getWriter().write("{\"errorCode\":\"RATE_LIMITED\"}");
        return false;
    }

    static final class Window {
        private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);
        private long start;
        private int used;

        synchronized int acquire(int limit, long now) {
            if (used == 0 || now - start >= MINUTE) {
                start = now;
                used = 0;
            }
            if (used >= limit) {
                return (int) Math.ceilDiv(MINUTE - (now - start), TimeUnit.SECONDS.toNanos(1));
            }
            used++;
            return 0;
        }
    }
}
