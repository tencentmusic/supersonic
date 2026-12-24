package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.PrintWriter;

/** Authenticates MCP requests with the {@code Authorization: Bearer <token>} header. */
@Slf4j
public class McpAuthFilter implements Filter {

    public static final String CONTEXT_ATTRIBUTE = "mcpTokenContext";

    private static final String BEARER_PREFIX = "Bearer ";

    private static final String UNAUTHORIZED_BODY =
            "{\"error\":\"unauthorized\",\"message\":\"MCP token 缺失、无效或已停用\"}";

    private final McpTokenService mcpTokenService;

    public McpAuthFilter(McpTokenService mcpTokenService) {
        this.mcpTokenService = mcpTokenService;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;
        String token = extractToken(httpRequest.getHeader("Authorization"));
        McpTokenContext context = null;
        if (token != null) {
            try {
                context = mcpTokenService.resolveContext(token);
            } catch (Exception e) {
                log.warn("failed to resolve mcp token", e);
            }
        }
        if (context == null) {
            httpResponse.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            httpResponse.setContentType("application/json;charset=UTF-8");
            PrintWriter writer = httpResponse.getWriter();
            writer.write(UNAUTHORIZED_BODY);
            writer.flush();
            return;
        }
        httpRequest.setAttribute(CONTEXT_ATTRIBUTE, context);
        McpTokenContextHolder.set(context);
        try {
            chain.doFilter(request, response);
        } finally {
            McpTokenContextHolder.clear();
        }
    }

    private String extractToken(String header) {
        if (header == null) {
            return null;
        }
        String value = header.trim();
        if (!value.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        value = value.substring(BEARER_PREFIX.length()).trim();
        return value.isEmpty() ? null : value;
    }
}
