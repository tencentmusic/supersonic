package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import io.modelcontextprotocol.server.transport.HttpServletSseServerTransportProvider;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Wires the MCP transports (Streamable HTTP and HTTP+SSE) into the Headless BI web server. */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "s2.mcp", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class McpServerConfiguration {

    @Bean
    public McpTransportContextExtractor<HttpServletRequest> mcpTransportContextExtractor() {
        return request -> {
            Object context = request.getAttribute(McpAuthFilter.CONTEXT_ATTRIBUTE);
            if (context instanceof McpTokenContext) {
                return McpTransportContext
                        .create(Collections.singletonMap(McpAuthFilter.CONTEXT_ATTRIBUTE, context));
            }
            return McpTransportContext.EMPTY;
        };
    }

    @Bean
    public FilterRegistrationBean<McpAuthFilter> mcpAuthFilterRegistration(
            McpTokenService mcpTokenService, McpServerProperties properties) {
        FilterRegistrationBean<McpAuthFilter> registration =
                new FilterRegistrationBean<>(new McpAuthFilter(mcpTokenService));
        registration.setName("mcpAuthFilter");
        List<String> patterns = new ArrayList<>();
        if (properties.getStreamable().isEnabled()) {
            patterns.add(properties.getStreamable().getEndpoint());
        }
        if (properties.getSse().isEnabled()) {
            patterns.add(properties.getSse().getEndpoint());
            patterns.add(properties.getSse().getMessageEndpoint());
        }
        if (patterns.isEmpty()) {
            registration.setEnabled(false);
            return registration;
        }
        registration.setUrlPatterns(patterns);
        return registration;
    }

    @Bean
    @ConditionalOnProperty(prefix = "s2.mcp.streamable", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public HttpServletStreamableServerTransportProvider mcpStreamableTransportProvider(
            McpServerProperties properties,
            McpTransportContextExtractor<HttpServletRequest> contextExtractor) {
        return HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(properties.getStreamable().getEndpoint())
                .contextExtractor(contextExtractor).build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "s2.mcp.streamable", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpStreamableServlet(
            HttpServletStreamableServerTransportProvider transportProvider,
            McpServerProperties properties) {
        ServletRegistrationBean<HttpServletStreamableServerTransportProvider> registration =
                new ServletRegistrationBean<>(transportProvider,
                        properties.getStreamable().getEndpoint());
        registration.setName("mcpStreamableServlet");
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean
    @ConditionalOnProperty(prefix = "s2.mcp.sse", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public HttpServletSseServerTransportProvider mcpSseTransportProvider(
            McpServerProperties properties,
            McpTransportContextExtractor<HttpServletRequest> contextExtractor) {
        return HttpServletSseServerTransportProvider.builder()
                .sseEndpoint(properties.getSse().getEndpoint())
                .messageEndpoint(properties.getSse().getMessageEndpoint())
                .contextExtractor(contextExtractor).build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "s2.mcp.sse", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public ServletRegistrationBean<HttpServletSseServerTransportProvider> mcpSseServlet(
            HttpServletSseServerTransportProvider transportProvider,
            McpServerProperties properties) {
        ServletRegistrationBean<HttpServletSseServerTransportProvider> registration =
                new ServletRegistrationBean<>(transportProvider, properties.getSse().getEndpoint(),
                        properties.getSse().getMessageEndpoint());
        registration.setName("mcpSseServlet");
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean(destroyMethod = "closeGracefully")
    @ConditionalOnProperty(prefix = "s2.mcp.streamable", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public McpSyncServer mcpStreamableServer(
            HttpServletStreamableServerTransportProvider transportProvider,
            McpServerProperties properties, McpToolRegistry toolRegistry) {
        log.info("registering MCP streamable http endpoint at {}",
                properties.getStreamable().getEndpoint());
        return McpServer.sync(transportProvider)
                .serverInfo(properties.getServerName(), properties.getServerVersion())
                .instructions(properties.getInstructions())
                .capabilities(ServerCapabilities.builder().tools(false).build())
                .tools(toolRegistry.toolSpecifications()).build();
    }

    @Bean(destroyMethod = "closeGracefully")
    @ConditionalOnProperty(prefix = "s2.mcp.sse", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public McpSyncServer mcpSseServer(HttpServletSseServerTransportProvider transportProvider,
            McpServerProperties properties, McpToolRegistry toolRegistry) {
        log.info("registering MCP sse endpoint at {} (message endpoint {})",
                properties.getSse().getEndpoint(), properties.getSse().getMessageEndpoint());
        return McpServer.sync(transportProvider)
                .serverInfo(properties.getServerName(), properties.getServerVersion())
                .instructions(properties.getInstructions())
                .capabilities(ServerCapabilities.builder().tools(false).build())
                .tools(toolRegistry.toolSpecifications()).build();
    }
}
