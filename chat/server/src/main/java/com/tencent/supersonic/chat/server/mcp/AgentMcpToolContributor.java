package com.tencent.supersonic.chat.server.mcp;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.agent.AgentToolType;
import com.tencent.supersonic.chat.server.agent.DatasetTool;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.common.config.ChatModel;
import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.AuthType;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.service.ChatModelService;
import com.tencent.supersonic.headless.server.mcp.McpToolCatalog.ToolDef;
import com.tencent.supersonic.headless.server.mcp.McpToolContributor;
import com.tencent.supersonic.headless.server.mcp.McpToolHandler;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import io.modelcontextprotocol.spec.McpSchema.JsonSchema;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Contributes the assistant management tool group (助理管理) to the MCP server. Tool implementations
 * call the same {@link AgentService} used by the REST endpoints, so MCP and the web console share
 * one service path (including async example-to-memory on create/update).
 */
@Slf4j
@Component
@Order(100)
public class AgentMcpToolContributor implements McpToolContributor, McpToolHandler {

    public static final String GROUP = "助理管理";

    private static final int STATUS_ONLINE = 1;
    private static final int STATUS_OFFLINE = 0;

    private final AgentService agentService;
    private final ChatModelService chatModelService;
    private final ObjectMapper objectMapper;

    public AgentMcpToolContributor(AgentService agentService, ChatModelService chatModelService,
            ObjectMapper objectMapper) {
        this.agentService = agentService;
        this.chatModelService = chatModelService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String group() {
        return GROUP;
    }

    @Override
    public List<ToolDef> tools() {
        List<ToolDef> tools = new ArrayList<>();
        tools.add(new ToolDef("list_agents",
                "【助理管理】列出 Chat BI 助理（id、名称、描述、状态、数据集绑定、管理员/可见范围），" + "keyword 对名称与描述做大小写不敏感子串匹配，"
                        + "view=VIEWER/ADMIN 选择可见性视角（默认 VIEWER）",
                schema(mapOf("keyword", Map.of("type", "string", "description", "可选，按名称或描述模糊过滤"),
                        "view",
                        Map.of("type", "string", "description", "可选，可见性视角：VIEWER（默认）或 ADMIN")),
                        List.of())));
        tools.add(new ToolDef("create_agent",
                "【助理管理】创建 Chat BI 助理：name 必填；可选 description、examples（示例问题数组）、"
                        + "datasetIds（Text2SQL 数据集绑定 ID 数组；必须是数据集 id（s2_data_set.id），"
                        + "模型 id 不能直接当数据集用；建模后需先 create_dataset 建数据集才能在 chat 使用）、"
                        + "chatAppConfig（提示词配置对象，"
                        + "key 为 app 标识）、admins/viewers/adminOrgs/viewOrgs（用户名/组织 ID 数组）、"
                        + "isOpen/enableSearch/enableFeedback（0/1）；"
                        + "与网页端 REST 走同一服务路径，返回创建后的助理（含 id）",
                schema(mapOf("name", Map.of("type", "string", "description", "助理名称"), "description",
                        STRING_PROP, "examples",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，示例问题列表"),
                        "datasetIds",
                        Map.of("type", "array", "items", Map.of("type", "integer"), "description",
                                "可选，绑定的数据集 ID 列表"),
                        "chatAppConfig",
                        Map.of("type", "object", "description",
                                "可选，提示词配置对象：{app标识: {name?, prompt?, enable?, chatModelId?}}；"
                                        + "chatModelId 取值用 list_chat_models 查询",
                                "additionalProperties", true),
                        "admins",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，管理员用户名列表"),
                        "viewers",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，可见用户名列表"),
                        "adminOrgs",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，管理员组织 ID 列表"),
                        "viewOrgs",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，可见组织 ID 列表"),
                        "isOpen", Map.of("type", "integer", "description", "可选，是否对所有人开放：0/1"),
                        "enableSearch", Map.of("type", "integer", "description", "可选，是否开启搜索：0/1"),
                        "enableFeedback",
                        Map.of("type", "integer", "description", "可选，是否开启反馈：0/1")),
                        List.of("name"))));
        tools.add(new ToolDef("update_agent",
                "【助理管理】按 agentId 部分更新助理：只更新传入的 name/description/examples/"
                        + "datasetIds/chatAppConfig/admins/viewers/adminOrgs/viewOrgs/isOpen/"
                        + "enableSearch/enableFeedback，未传字段保持原值（chatAppConfig 按 app key 合并）；"
                        + "返回更新后的助理",
                schema(mapOf("agentId", AGENT_ID_PROP, "name",
                        Map.of("type", "string", "description", "可选，助理名称"), "description",
                        STRING_PROP, "examples",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，示例问题列表"),
                        "datasetIds",
                        Map.of("type", "array", "items", Map.of("type", "integer"), "description",
                                "可选，绑定的数据集 ID 列表"),
                        "chatAppConfig",
                        Map.of("type", "object", "description",
                                "可选，提示词配置对象，按 app key 合并；chatModelId 取值用 list_chat_models 查询",
                                "additionalProperties", true),
                        "admins",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，管理员用户名列表"),
                        "viewers",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，可见用户名列表"),
                        "adminOrgs",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，管理员组织 ID 列表"),
                        "viewOrgs",
                        Map.of("type", "array", "items", Map.of("type", "string"), "description",
                                "可选，可见组织 ID 列表"),
                        "isOpen", Map.of("type", "integer", "description", "可选，是否对所有人开放：0/1"),
                        "enableSearch", Map.of("type", "integer", "description", "可选，是否开启搜索：0/1"),
                        "enableFeedback",
                        Map.of("type", "integer", "description", "可选，是否开启反馈：0/1")),
                        List.of("agentId"))));
        tools.add(
                new ToolDef("update_agent_status", "【助理管理】助理上线/下线：status 仅支持 1（上线）或 0（下线）；返回更新后的助理",
                        schema(mapOf("agentId", AGENT_ID_PROP, "status",
                                Map.of("type", "integer", "description", "1 上线 / 0 下线")),
                                List.of("agentId", "status"))));
        tools.add(
                new ToolDef("bind_agent_datasets",
                        "【助理管理】单独更新助理的数据集绑定（toolConfig 中 DATASET 工具的 dataSetIds）："
                                + "datasetIds 为数据集 ID 数组，空数组表示解绑全部数据集；"
                                + "datasetIds 必须是数据集 id（s2_data_set.id），模型 id 不能直接当数据集用；"
                                + "建模后需先 create_dataset 建数据集才能在 chat 使用；返回更新后的助理",
                        schema(mapOf("agentId", AGENT_ID_PROP, "datasetIds",
                                Map.of("type", "array", "items", Map.of("type", "integer"),
                                        "description", "数据集 ID 列表，空数组表示解绑")),
                                List.of("agentId", "datasetIds"))));
        tools.add(new ToolDef("list_chat_models",
                "【助理管理】列出大模型（id、名称、描述、provider、modelName、isOpen），"
                        + "用于 create_agent/update_agent 的 chatAppConfig 里填 chatModelId；"
                        + "keyword 对名称与描述做大小写不敏感子串匹配；" + "只回非敏感字段，不含 apiKey 等秘钥配置",
                schema(mapOf("keyword", Map.of("type", "string", "description", "可选，按名称或描述模糊过滤")),
                        List.of())));
        tools.add(new ToolDef("delete_agent", "【助理管理】删除助理（删除后不可恢复）",
                schema(mapOf("agentId", AGENT_ID_PROP), List.of("agentId"))));
        return tools;
    }

    /** 声明本贡献者工具的执行逻辑（由 McpToolRegistry 路由）。 */
    @Override
    public Object call(String name, Map<String, Object> args, McpTokenContext context) {
        Map<String, Object> safeArgs = args == null ? new LinkedHashMap<>() : args;
        switch (name) {
            case "list_agents":
                return listAgents(safeArgs, context);
            case "list_chat_models":
                return listChatModels(safeArgs, context);
            case "create_agent":
                return createAgent(safeArgs, context);
            case "update_agent":
                return updateAgent(safeArgs, context);
            case "update_agent_status":
                return updateAgentStatus(safeArgs, context);
            case "bind_agent_datasets":
                return bindAgentDatasets(safeArgs, context);
            case "delete_agent":
                return deleteAgent(safeArgs, context);
            default:
                throw new InvalidArgumentException("未知工具: " + name);
        }
    }

    private Object listAgents(Map<String, Object> args, McpTokenContext context) {
        AuthType authType = AuthType.VIEWER;
        String view = stringValue(args.get("view"));
        if (StringUtils.isNotBlank(view)) {
            try {
                authType = AuthType.valueOf(view.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new InvalidArgumentException("view 仅支持: VIEWER, ADMIN");
            }
        }
        String keyword = stringValue(args.get("keyword"));
        String needle =
                StringUtils.isBlank(keyword) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<Agent> agents = new ArrayList<>(agentService.getAgents(mcpUser(context), authType));
        agents.sort(Comparator.comparingInt(agent -> agent.getId() == null ? 0 : agent.getId()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Agent agent : agents) {
            if (needle != null && !agentMatches(agent, needle)) {
                continue;
            }
            result.add(agentListItem(agent));
        }
        return result;
    }

    private Object listChatModels(Map<String, Object> args, McpTokenContext context) {
        String keyword = stringValue(args.get("keyword"));
        String needle =
                StringUtils.isBlank(keyword) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<ChatModel> models = new ArrayList<>(chatModelService.getChatModels(mcpUser(context)));
        models.sort(Comparator.comparingLong(model -> model.getId() == null ? 0L : model.getId()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatModel model : models) {
            if (needle != null && !chatModelMatches(model, needle)) {
                continue;
            }
            result.add(chatModelListItem(model));
        }
        return result;
    }

    /** 列表项白名单：id/name/description/provider/modelName/isOpen，绝不携带 config/apiKey。 */
    private Map<String, Object> chatModelListItem(ChatModel model) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", model.getId());
        item.put("name", model.getName());
        item.put("description", model.getDescription());
        ChatModelConfig config = model.getConfig();
        item.put("provider", config == null ? null : config.getProvider());
        item.put("modelName", config == null ? null : config.getModelName());
        item.put("isOpen", model.getIsOpen());
        return item;
    }

    private boolean chatModelMatches(ChatModel model, String lowerKeyword) {
        for (String field : List.of(StringUtils.defaultString(model.getName()),
                StringUtils.defaultString(model.getDescription()))) {
            if (field.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true;
            }
        }
        return false;
    }

    private Object createAgent(Map<String, Object> args, McpTokenContext context) {
        String name = requireText(args.get("name"), "name");
        Agent agent = new Agent();
        agent.setName(name);
        applyOptionalFields(agent, args);
        Agent created = agentService.createAgent(agent, mcpUser(context));
        return agentEcho(agentService.getAgent(created.getId()));
    }

    private Object updateAgent(Map<String, Object> args, McpTokenContext context) {
        Integer agentId = requireAgentId(args);
        Agent existing = requireAgent(agentId);
        if (args.get("name") != null) {
            existing.setName(requireText(args.get("name"), "name"));
        }
        // 以已加载的完整配置为基础，仅覆盖传入字段，未传字段保持原值
        applyOptionalFields(existing, args);
        agentService.updateAgent(existing, mcpUser(context));
        return agentEcho(agentService.getAgent(agentId));
    }

    private Object updateAgentStatus(Map<String, Object> args, McpTokenContext context) {
        Integer agentId = requireAgentId(args);
        Agent existing = requireAgent(agentId);
        existing.setStatus(binaryFlag(args.get("status"), "status"));
        agentService.updateAgent(existing, mcpUser(context));
        return agentEcho(agentService.getAgent(agentId));
    }

    private Object bindAgentDatasets(Map<String, Object> args, McpTokenContext context) {
        Integer agentId = requireAgentId(args);
        Agent existing = requireAgent(agentId);
        if (args.get("datasetIds") == null) {
            throw new InvalidArgumentException("缺少参数 datasetIds");
        }
        existing.setToolConfig(
                toolConfigWithDatasets(existing.getToolConfig(), longList(args.get("datasetIds"))));
        agentService.updateAgent(existing, mcpUser(context));
        return agentEcho(agentService.getAgent(agentId));
    }

    private Object deleteAgent(Map<String, Object> args, McpTokenContext context) {
        Integer agentId = requireAgentId(args);
        requireAgent(agentId);
        agentService.deleteAgent(agentId);
        return true;
    }

    /** 只覆盖 args 中出现的可选字段；用于 create 全量赋值与 update 部分合并。 */
    private void applyOptionalFields(Agent agent, Map<String, Object> args) {
        if (args.get("description") != null) {
            agent.setDescription(stringValue(args.get("description")));
        }
        if (args.get("examples") != null) {
            agent.setExamples(stringList(args.get("examples")));
        }
        if (args.get("datasetIds") != null) {
            agent.setToolConfig(toolConfigWithDatasets(agent.getToolConfig(),
                    longList(args.get("datasetIds"))));
        }
        if (args.get("chatAppConfig") != null) {
            Map<String, ChatApp> merged = new LinkedHashMap<>();
            if (agent.getChatAppConfig() != null) {
                merged.putAll(agent.getChatAppConfig());
            }
            merged.putAll(parseChatAppConfig(args.get("chatAppConfig")));
            agent.setChatAppConfig(merged);
        }
        if (args.get("admins") != null) {
            agent.setAdmins(stringList(args.get("admins")));
        }
        if (args.get("viewers") != null) {
            agent.setViewers(stringList(args.get("viewers")));
        }
        if (args.get("adminOrgs") != null) {
            agent.setAdminOrgs(stringList(args.get("adminOrgs")));
        }
        if (args.get("viewOrgs") != null) {
            agent.setViewOrgs(stringList(args.get("viewOrgs")));
        }
        if (args.get("isOpen") != null) {
            agent.setIsOpen(binaryFlag(args.get("isOpen"), "isOpen"));
        }
        if (args.get("enableSearch") != null) {
            agent.setEnableSearch(binaryFlag(args.get("enableSearch"), "enableSearch"));
        }
        if (args.get("enableFeedback") != null) {
            agent.setEnableFeedback(binaryFlag(args.get("enableFeedback"), "enableFeedback"));
        }
    }

    /**
     * 重建 toolConfig 中的 DATASET 工具绑定：移除既有 DATASET 工具后按 datasetIds 写入一个新工具， 非 DATASET
     * 工具原样保留；datasetIds 为空表示解绑（无 DATASET 工具）。
     */
    private String toolConfigWithDatasets(String existingConfig, List<Long> datasetIds) {
        JSONObject config = StringUtils.isBlank(existingConfig) ? new JSONObject()
                : JSONObject.parseObject(existingConfig);
        JSONArray tools = config.getJSONArray("tools");
        if (tools == null) {
            tools = new JSONArray();
            config.put("tools", tools);
        }
        tools.removeIf(tool -> tool instanceof JSONObject jsonTool
                && AgentToolType.DATASET.name().equals(jsonTool.getString("type")));
        if (!datasetIds.isEmpty()) {
            DatasetTool datasetTool = new DatasetTool();
            datasetTool.setId("mcp_dataset");
            datasetTool.setType(AgentToolType.DATASET);
            datasetTool.setDataSetIds(datasetIds);
            tools.add(JSONObject.parseObject(JSONObject.toJSONString(datasetTool)));
        }
        // updateById 忽略 NULL 字段：解绑后必须落 "{}" 而不是 null，否则旧绑定残留
        if (tools.isEmpty()) {
            return "{}";
        }
        return config.toJSONString();
    }

    private Map<String, ChatApp> parseChatAppConfig(Object value) {
        if (!(value instanceof Map)) {
            throw new InvalidArgumentException("chatAppConfig 必须为 JSON 对象");
        }
        Map<String, ChatApp> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : ((Map<String, Object>) value).entrySet()) {
            try {
                ChatApp app = objectMapper.convertValue(entry.getValue(), ChatApp.class);
                if (StringUtils.isBlank(app.getName())) {
                    app.setName(entry.getKey());
                }
                result.put(entry.getKey(), app);
            } catch (IllegalArgumentException e) {
                throw new InvalidArgumentException("chatAppConfig." + entry.getKey() + " 格式不正确");
            }
        }
        return result;
    }

    private boolean agentMatches(Agent agent, String lowerKeyword) {
        for (String field : List.of(StringUtils.defaultString(agent.getName()),
                StringUtils.defaultString(agent.getDescription()))) {
            if (field.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true;
            }
        }
        return false;
    }

    /** 列表项：按 issue 口径暴露 id、名称、描述、状态、数据集绑定、管理员/可见范围。 */
    private Map<String, Object> agentListItem(Agent agent) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", agent.getId());
        item.put("name", agent.getName());
        item.put("description", agent.getDescription());
        item.put("status", agent.getStatus());
        // 数据集绑定排序后回显，保证输出稳定（内部为 Set）
        item.put("dataSetIds", agent.getDataSetIds().stream().sorted()
                .collect(java.util.stream.Collectors.toList()));
        item.put("admins", copyOf(agent.getAdmins()));
        item.put("viewers", copyOf(agent.getViewers()));
        item.put("adminOrgs", copyOf(agent.getAdminOrgs()));
        item.put("viewOrgs", copyOf(agent.getViewOrgs()));
        item.put("isOpen", agent.getIsOpen());
        return item;
    }

    /** 写操作回显：id + 关键字段 + 配置回显，对齐 domain 工具的对象回显风格。 */
    private Map<String, Object> agentEcho(Agent agent) {
        Map<String, Object> item = agentListItem(agent);
        item.put("examples", agent.getExamples() == null ? List.of() : agent.getExamples());
        item.put("enableSearch", agent.getEnableSearch());
        item.put("enableFeedback", agent.getEnableFeedback());
        item.put("chatAppConfig", agent.getChatAppConfig());
        return item;
    }

    private List<Object> copyOf(java.util.Collection<?> values) {
        return values == null ? List.of() : new ArrayList<>(values);
    }

    private Agent requireAgent(Integer agentId) {
        Agent agent = agentService.getAgent(agentId);
        if (agent == null) {
            throw new InvalidArgumentException("助理不存在: " + agentId);
        }
        return agent;
    }

    private Integer requireAgentId(Map<String, Object> args) {
        Integer agentId = intValue(args.get("agentId"));
        if (agentId == null) {
            throw new InvalidArgumentException("缺少参数 agentId");
        }
        return agentId;
    }

    private String requireText(Object value, String paramName) {
        String text = stringValue(value);
        if (StringUtils.isBlank(text)) {
            throw new InvalidArgumentException("缺少参数 " + paramName);
        }
        return text.trim();
    }

    /** 仅接受 0/1（数字或字符串），供 status/isOpen/enableSearch/enableFeedback 使用。 */
    private Integer binaryFlag(Object value, String paramName) {
        if (value == null) {
            throw new InvalidArgumentException("缺少参数 " + paramName);
        }
        Integer flag = intValue(value);
        if (flag == null || (flag != STATUS_ONLINE && flag != STATUS_OFFLINE)) {
            throw new InvalidArgumentException(paramName + " 仅支持 0 或 1: " + value);
        }
        return flag;
    }

    private User mcpUser(McpTokenContext context) {
        String name = StringUtils.isBlank(context.getUser()) ? "admin" : context.getUser();
        return User.get(1L, name, name, name + "@mcp", 1);
    }

    private Integer intValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new InvalidArgumentException("参数必须为整数: " + value);
        }
    }

    private List<Long> longList(Object value) {
        List<Long> result = new ArrayList<>();
        if (!(value instanceof List<?> list)) {
            throw new InvalidArgumentException("参数必须为整数数组: " + value);
        }
        for (Object item : list) {
            if (item == null) {
                continue;
            }
            if (item instanceof Number number) {
                result.add(number.longValue());
                continue;
            }
            try {
                result.add(Long.parseLong(String.valueOf(item).trim()));
            } catch (NumberFormatException e) {
                throw new InvalidArgumentException("参数必须为整数: " + item);
            }
        }
        return result;
    }

    private List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (!(value instanceof List<?> list)) {
            throw new InvalidArgumentException("参数必须为字符串数组: " + value);
        }
        for (Object item : list) {
            if (item != null && StringUtils.isNotBlank(String.valueOf(item))) {
                result.add(String.valueOf(item).trim());
            }
        }
        return result;
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static final Map<String, Object> STRING_PROP =
            Map.of("type", "string", "description", "可选，描述");

    private static final Map<String, Object> AGENT_ID_PROP =
            Map.of("type", "integer", "description", "助理 ID");

    private JsonSchema schema(Map<String, Object> properties, List<String> required) {
        return new JsonSchema("object", properties, required, true, null, null);
    }

    private Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
