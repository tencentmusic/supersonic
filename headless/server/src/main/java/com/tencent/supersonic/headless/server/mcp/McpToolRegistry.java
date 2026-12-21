package com.tencent.supersonic.headless.server.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.headless.server.mcp.McpToolCatalog.ToolDef;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds the MCP tool specifications shared by every transport. */
@Slf4j
@Component
public class McpToolRegistry {

    private final McpToolExecutor executor;
    private final ObjectMapper objectMapper;

    public McpToolRegistry(McpToolExecutor executor, ObjectMapper objectMapper) {
        this.executor = executor;
        this.objectMapper = objectMapper;
    }

    public List<SyncToolSpecification> toolSpecifications() {
        List<SyncToolSpecification> specifications = new ArrayList<>();
        for (ToolDef def : McpToolCatalog.tools()) {
            Tool tool = Tool.builder().name(def.name()).description(def.description())
                    .inputSchema(def.inputSchema()).build();
            specifications.add(SyncToolSpecification.builder().tool(tool)
                    .callHandler((exchange, request) -> invoke(def.name(), exchange, request))
                    .build());
        }
        return specifications;
    }

    private CallToolResult invoke(String toolName, McpSyncServerExchange exchange,
            io.modelcontextprotocol.spec.McpSchema.CallToolRequest request) {
        Map<String, Object> arguments =
                request == null || request.arguments() == null ? new LinkedHashMap<>()
                        : new LinkedHashMap<>(request.arguments());
        try {
            McpTokenContext context = resolveContext(exchange);
            Object value = executor.call(toolName, arguments, context);
            return textResult(value, false);
        } catch (Exception e) {
            log.warn("[{}] mcp tool call failed: {}", toolName, e.getMessage());
            return textResult(e.getMessage() == null ? e.toString() : e.getMessage(), true);
        }
    }

    private McpTokenContext resolveContext(McpSyncServerExchange exchange) {
        if (exchange != null) {
            McpTransportContext transportContext = exchange.transportContext();
            if (transportContext != null) {
                Object context = transportContext.get(McpAuthFilter.CONTEXT_ATTRIBUTE);
                if (context instanceof McpTokenContext tokenContext) {
                    return tokenContext;
                }
            }
        }
        McpTokenContext holderContext = McpTokenContextHolder.get();
        if (holderContext != null) {
            return holderContext;
        }
        throw new IllegalStateException("MCP 请求缺少有效的鉴权上下文");
    }

    private CallToolResult textResult(Object value, boolean isError) {
        String text;
        if (value == null) {
            text = "";
        } else if (value instanceof String stringValue) {
            text = stringValue;
        } else {
            try {
                text = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
            } catch (Exception e) {
                text = String.valueOf(value);
            }
        }
        CallToolResult.Builder builder =
                CallToolResult.builder().addTextContent(text).isError(isError);
        if (!isError && value instanceof Map) {
            builder.structuredContent(value);
        }
        return builder.build();
    }
}
