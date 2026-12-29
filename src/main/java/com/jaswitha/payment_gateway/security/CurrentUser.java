package com.jaswitha.payment_gateway.security;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

@Component
public class CurrentUser {
    public long id() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof BearerTokenAuthentication && auth.isAuthenticated()) {
            return Long.parseLong(auth.getName());
        }
        throw new AccessDeniedException("Authentication required");
    }
}
