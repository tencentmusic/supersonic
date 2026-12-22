package com.tencent.supersonic.headless.server.mcp;

import com.tencent.supersonic.headless.server.mcp.McpToolCatalog.ToolDef;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/** Contributes the built-in semantic modeling tools from {@link McpToolCatalog}. */
@Component
@Order(0)
public class SemanticModelingToolContributor implements McpToolContributor {

    public static final String GROUP = "语义建模";

    @Override
    public String group() {
        return GROUP;
    }

    @Override
    public List<ToolDef> tools() {
        return McpToolCatalog.tools();
    }
}
