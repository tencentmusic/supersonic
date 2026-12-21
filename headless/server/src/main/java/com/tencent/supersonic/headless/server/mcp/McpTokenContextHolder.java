package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.pojo.McpTokenContext;

/** Thread-bound fallback for resolving the MCP token scope inside a tool call. */
public final class McpTokenContextHolder {

    private static final ThreadLocal<McpTokenContext> HOLDER = new ThreadLocal<>();

    private McpTokenContextHolder() {}

    public static void set(McpTokenContext context) {
        HOLDER.set(context);
    }

    public static McpTokenContext get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
