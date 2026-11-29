package cn.tongxi;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.UUID;

/** Adds a request id for logs plus the security headers the page was missing. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
final class RequestFilter extends OncePerRequestFilter {
    static final String TRACE="trace";
    private static final String CSP="default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        String trace=UUID.randomUUID().toString().substring(0,8);
        MDC.put(TRACE,trace);
        response.setHeader("X-Trace-Id",trace);
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("X-Frame-Options","DENY");
        response.setHeader("Referrer-Policy","no-referrer");
        response.setHeader("Content-Security-Policy",CSP);
        response.setHeader("Permissions-Policy","microphone=(self), camera=(), geolocation=()");
        response.setHeader("Cross-Origin-Opener-Policy","same-origin");
        response.setHeader("Cross-Origin-Resource-Policy","same-origin");
        // Only meaningful (and only legal) on a TLS connection; harmless when a proxy terminates TLS.
        if(request.isSecure()||"https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto")))
            response.setHeader("Strict-Transport-Security","max-age=31536000; includeSubDomains");
        // Conversations and reviews must not sit in a shared browser cache.
        if(request.getRequestURI().startsWith("/api/")) response.setHeader("Cache-Control","no-store");
        try {
            // The page may carry the visitor's own model key; it stays in memory for this request only.
            LlmKeys.set(LlmKeys.parse(request.getHeader(LlmKeys.HEADER_KEY), request.getHeader(LlmKeys.HEADER_BASE),
                    request.getHeader(LlmKeys.HEADER_MODEL), request.getHeader(LlmKeys.HEADER_MODE)));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            response.setStatus(e.getStatusCode().value());
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"detail\":\"" + e.getReason() + "\"}");
            MDC.remove(TRACE);
            return;
        }
        try { chain.doFilter(request,response); }
        finally { MDC.remove(TRACE); LlmKeys.clear(); }
    }
}
