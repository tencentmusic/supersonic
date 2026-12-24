package com.tencent.supersonic.headless.server.mcp;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Configuration of the in-process MCP server exposed by the Headless BI service. */
@Data
@Component
@ConfigurationProperties(prefix = "s2.mcp")
public class McpServerProperties {

    private String serverName = "semantic-modeling-assistant";

    private String serverVersion = "1.0.0";

    private String instructions =
            "Headless BI 语义建模助手：查看、创建与修改全局主题域（list_domains / create_domain / update_domain），"
                    + "查看数据源下的模型、指标、维度与模型关系，预览并创建模型，"
                    + "维护指标/维度/模型关系，管理全局数据集（list_datasets / create_dataset / "
                    + "update_dataset / delete_dataset），并查看已同步的数据源表结构。"
                    + "模型/指标/维度/模型关系等数据源级操作只影响 token 绑定的数据源；" + "主题域与数据集是全局语义分组，不受数据源绑定限制。"
                    + "建模完成后必须 create_dataset 建数据集才能在 chat 使用："
                    + "助理的 datasetIds 必须绑定数据集 id（s2_data_set.id），模型 id 不能直接当数据集用。";

    private Streamable streamable = new Streamable();

    private Sse sse = new Sse();

    @Data
    public static class Streamable {

        private boolean enabled = true;

        private String endpoint = "/mcp";
    }

    @Data
    public static class Sse {

        private boolean enabled = true;

        private String endpoint = "/api/mcp/sse";

        private String messageEndpoint = "/api/mcp/message";
    }
}
