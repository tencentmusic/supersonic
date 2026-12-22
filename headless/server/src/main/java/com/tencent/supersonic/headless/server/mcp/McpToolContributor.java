package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.mcp.McpToolCatalog.ToolDef;

import java.util.List;

/**
 * Contributes a group of MCP tools to {@link McpToolRegistry}. The headless server ships the
 * semantic modeling group ({@link SemanticModelingToolContributor}); other modules (e.g. the chat
 * assistant management group) provide their own contributors as Spring beans and are aggregated
 * automatically in the standalone deployment. Contributors whose tools are not executed by
 * {@link McpToolExecutor} additionally implement {@link McpToolHandler}.
 */
public interface McpToolContributor {

    /** Name of the tool group, shown in the server instructions listing. */
    String group();

    /** Tool definitions owned by this contributor. */
    List<ToolDef> tools();
}
