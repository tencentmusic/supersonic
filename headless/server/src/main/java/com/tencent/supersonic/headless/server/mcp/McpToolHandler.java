package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.pojo.McpTokenContext;

import java.util.Map;

/**
 * Execution hook for tools contributed via {@link McpToolContributor}. The registry routes a call
 * to the contributing handler when the contributor implements this interface, and to the built-in
 * {@link McpToolExecutor} otherwise.
 */
public interface McpToolHandler {

    /** Handles a call to one of this contributor's tools. */
    Object call(String name, Map<String, Object> args, McpTokenContext context);
}
