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
import java.util.stream.Collectors;

/** Builds the MCP tool specifications shared by every transport. */
@Slf4j
@Component
public class McpToolRegistry {

    private final McpToolExecutor executor;
    private final ObjectMapper objectMapper;
    private final McpServerProperties properties;
    private final List<McpToolContributor> contributors;
    private final Map<String, McpToolContributor> contributorByTool = new LinkedHashMap<>();

    public McpToolRegistry(McpToolExecutor executor, ObjectMapper objectMapper,
            McpServerProperties properties, List<McpToolContributor> contributors) {
        this.executor = executor;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.contributors = contributors == null ? List.of() : contributors;
        indexContributors();
        // 两个 McpSyncServer bean 原样读取 properties.instructions；在此把贡献者分组清单并入，
        // 使 instructions 与实际注册的工具组保持一致（headless-only 部署只出现语义建模组）
        properties.setInstructions(withGroupListing(properties.getInstructions()));
    }

    private void indexContributors() {
        for (McpToolContributor contributor : contributors) {
            for (ToolDef def : contributor.tools()) {
                McpToolContributor previous =
                        contributorByTool.putIfAbsent(def.name(), contributor);
                if (previous != null) {
                    throw new IllegalStateException("重复注册的 MCP 工具: " + def.name());
                }
            }
        }
    }

    private String withGroupListing(String instructions) {
        String listing = contributors.stream().map(
                contributor -> contributor.group() + "（" + contributor.tools().size() + " 个工具）")
                .collect(Collectors.joining("、"));
        return instructions + "工具分组清单：" + listing + "。";
    }

    public List<SyncToolSpecification> toolSpecifications() {
        List<SyncToolSpecification> specifications = new ArrayList<>();
        for (McpToolContributor contributor : contributors) {
            for (ToolDef def : contributor.tools()) {
                Tool tool = Tool.builder().name(def.name()).description(def.description())
                        .inputSchema(def.inputSchema()).build();
                specifications.add(SyncToolSpecification.builder().tool(tool)
                        .callHandler((exchange, request) -> invoke(def.name(), exchange, request))
                        .build());
            }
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
            Object value = callTool(toolName, arguments, context);
            return textResult(value, false);
        } catch (Exception e) {
            log.warn("[{}] mcp tool call failed: {}", toolName, e.getMessage());
            return textResult(e.getMessage() == null ? e.toString() : e.getMessage(), true);
        }
    }

    /** 贡献者声明了执行能力的工具由贡献者处理，其余走内置语义建模执行器。 */
    private Object callTool(String toolName, Map<String, Object> arguments,
            McpTokenContext context) {
        McpToolContributor contributor = contributorByTool.get(toolName);
        if (contributor instanceof McpToolHandler handler) {
            return handler.call(toolName, arguments, context);
        }
        return executor.call(toolName, arguments, context);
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
