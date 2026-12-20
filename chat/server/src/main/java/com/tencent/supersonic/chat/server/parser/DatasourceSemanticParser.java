package com.tencent.supersonic.chat.server.parser;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.tencent.supersonic.chat.api.pojo.enums.ChatMode;
import com.tencent.supersonic.chat.api.pojo.request.ChatParseReq;
import com.tencent.supersonic.chat.api.pojo.request.DatasourceSemanticIntent;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.pojo.ParseContext;
import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.AppModule;
import com.tencent.supersonic.common.util.ChatAppManager;
import com.tencent.supersonic.common.util.ContextUtils;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.api.pojo.response.ParseResp;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.PromptTemplate;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.provider.ModelProvider;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
public class DatasourceSemanticParser implements ChatQueryParser {

    public static final String APP_KEY = "DATASOURCE_SEMANTIC";

    private static final String INSTRUCTION = ""
            + "#Role: You are a semantic metadata assistant working on one datasource.\n"
            + "#Task: Classify the user request into a strict JSON command.\n"
            + "#Rules: Respond with JSON only, no markdown. Shape: "
            + "{\"action\":\"READ|CREATE|UPDATE|DELETE|STATUS\","
            + "\"entity\":\"MODEL|METRIC|DIMENSION|MODEL_RELA|SCHEMA_BUILD\"," + "\"payload\":{}}\n"
            + "Use READ for listing or inspecting metadata. Put entity ids, names, bizNames and "
            + "field changes inside payload. Never invent ids.\n" + "#User Request: {{query}}\n"
            + "#JSON: ";

    private static final Set<String> ACTIONS =
            new java.util.HashSet<>(Arrays.asList(DatasourceSemanticIntent.ACTION_READ,
                    DatasourceSemanticIntent.ACTION_CREATE, DatasourceSemanticIntent.ACTION_UPDATE,
                    DatasourceSemanticIntent.ACTION_DELETE,
                    DatasourceSemanticIntent.ACTION_STATUS));

    private static final Set<String> ENTITIES = new java.util.HashSet<>(Arrays.asList(
            DatasourceSemanticIntent.ENTITY_MODEL, DatasourceSemanticIntent.ENTITY_METRIC,
            DatasourceSemanticIntent.ENTITY_DIMENSION, DatasourceSemanticIntent.ENTITY_MODEL_RELA,
            DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD));

    private static final Pattern QUOTED_PATTERN =
            Pattern.compile("[\"'“”「」]([^\"'“”「」]+)[\"'“”「」]");
    private static final Pattern NAMED_PATTERN =
            Pattern.compile("(?:叫|名为|named|called)\\s*([\\w\\u4e00-\\u9fa5.-]+)");

    public DatasourceSemanticParser() {
        ChatAppManager.register(APP_KEY, ChatApp.builder().prompt(INSTRUCTION).name("数据源语义意图识别")
                .appModule(AppModule.CHAT).description("在数据源语义模式中识别读取与维护意图").enable(false).build());
    }

    @Override
    public boolean accept(ParseContext parseContext) {
        Agent agent = parseContext.getAgent();
        ChatParseReq request = parseContext.getRequest();
        if (request != null && StringUtils.isNotBlank(request.getChatMode())) {
            if (ChatMode.DATASOURCE.name().equalsIgnoreCase(request.getChatMode().trim())) {
                return true;
            }
            // explicit non-datasource mode keeps existing behaviour
            if (!ChatMode.DEFAULT.name().equalsIgnoreCase(request.getChatMode().trim())) {
                return false;
            }
        }
        return agent != null && agent.containsDatasourceTool() && agent.hasOnlyDatasourceTool();
    }

    @Override
    public void parse(ParseContext parseContext) {
        Agent agent = parseContext.getAgent();
        if (agent == null || !agent.containsDatasourceTool()) {
            fail(parseContext, "该智能体未配置数据源语义工具");
            return;
        }
        ChatParseReq request = parseContext.getRequest();
        Long databaseId = resolveDatabaseId(agent, request, parseContext);
        if (databaseId == null) {
            return;
        }
        User user = request.getUser() == null ? User.getDefaultUser() : request.getUser();
        try {
            DatasourceMetadataService metadataService =
                    ContextUtils.getBean(DatasourceMetadataService.class);
            metadataService.getMetadata(databaseId, user);
        } catch (Exception e) {
            fail(parseContext, e.getMessage());
            return;
        }
        DatasourceSemanticIntent intent = extractIntent(agent, request.getQueryText());
        if (intent == null) {
            fail(parseContext, "无法识别数据源语义请求，请使用明确的结构化指令或启用大模型");
            return;
        }
        validateIntent(intent, parseContext);
        if (parseContext.getResponse().getState() == ParseResp.ParseState.FAILED) {
            return;
        }
        SemanticParseInfo parseInfo = new SemanticParseInfo();
        parseInfo.setQueryMode(DatasourceSemanticIntent.QUERY_MODE);
        parseInfo.setId(1);
        parseInfo.getProperties().put("DATASOURCE_INTENT", intent);
        parseInfo.getProperties().put("DATABASE_ID", databaseId);
        parseInfo.getProperties().put("TOOL_ALLOW_MAINTAIN", agent.allowMaintain(databaseId));
        parseContext.getResponse().getSelectedParses().add(parseInfo);
        parseContext.getResponse().setState(ParseResp.ParseState.COMPLETED);
    }

    private Long resolveDatabaseId(Agent agent, ChatParseReq request, ParseContext parseContext) {
        Set<Long> configured = agent.getDatabaseIds();
        Long databaseId = request.getDatabaseId();
        if (databaseId == null) {
            if (configured.size() == 1) {
                return configured.iterator().next();
            }
            fail(parseContext, "请选择要操作的数据源");
            return null;
        }
        if (!configured.contains(databaseId)) {
            fail(parseContext, "所选数据源未配置在该智能体的数据源语义工具中");
            return null;
        }
        return databaseId;
    }

    private void validateIntent(DatasourceSemanticIntent intent, ParseContext parseContext) {
        String action = intent.normalizedAction();
        String entity = intent.normalizedEntity();
        if (!ACTIONS.contains(action)) {
            fail(parseContext, "不支持的语义操作类型: " + intent.getAction());
            return;
        }
        if (!ENTITIES.contains(entity)) {
            fail(parseContext, "不支持的语义对象类型: " + intent.getEntity());
        }
    }

    private void fail(ParseContext parseContext, String message) {
        parseContext.getResponse().setState(ParseResp.ParseState.FAILED);
        parseContext.getResponse().setErrorMsg(message);
    }

    private DatasourceSemanticIntent extractIntent(Agent agent, String queryText) {
        if (StringUtils.isBlank(queryText)) {
            return null;
        }
        DatasourceSemanticIntent structured = parseStructured(queryText);
        if (structured != null) {
            return structured;
        }
        String trimmed = queryText.trim();
        boolean hasWriteVerb = containsAny(trimmed, "创建", "新建", "新增", "添加", "删除", "删掉", "修改", "更新",
                "编辑", "上线", "下线", "发布", "停用", "启用", "create", "insert", "delete", "remove",
                "update", "edit", "publish", "offline", "online");
        if (!hasWriteVerb) {
            DatasourceSemanticIntent simpleRead = parseSimpleRead(trimmed);
            if (simpleRead != null) {
                return simpleRead;
            }
            if (containsAny(trimmed, "读取", "查看", "列出", "列表", "有哪些", "哪些", "详情", "list", "show",
                    "read", "get", "关系", "相关")) {
                DatasourceSemanticIntent entityRead = parseReadByEntity(trimmed);
                if (entityRead != null) {
                    return entityRead;
                }
            }
        }
        return extractByLLM(agent, queryText);
    }

    private DatasourceSemanticIntent parseStructured(String queryText) {
        String trimmed = queryText.trim();
        if (!trimmed.startsWith("{")) {
            return null;
        }
        try {
            JSONObject json = JSON.parseObject(trimmed);
            if (json == null || !json.containsKey("action") || !json.containsKey("entity")) {
                return null;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            Object rawPayload = json.get("payload");
            if (rawPayload instanceof Map) {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) rawPayload).entrySet()) {
                    payload.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            } else if (rawPayload != null) {
                JSONObject payloadJson = JSON.parseObject(String.valueOf(rawPayload));
                payload.putAll(payloadJson);
            }
            return DatasourceSemanticIntent.builder().action(json.getString("action"))
                    .entity(json.getString("entity")).payload(payload).build();
        } catch (Exception e) {
            log.debug("Not a structured datasource command: {}", queryText);
            return null;
        }
    }

    private DatasourceSemanticIntent parseSimpleRead(String queryText) {
        DatasourceSemanticIntent entityRead = parseReadByEntity(queryText);
        if (entityRead != null) {
            return entityRead;
        }
        return null;
    }

    private DatasourceSemanticIntent parseReadByEntity(String queryText) {
        String lower = queryText.toLowerCase();
        String entity = null;
        if (lower.contains("关系") || lower.contains("关联") || lower.contains("relation")) {
            entity = DatasourceSemanticIntent.ENTITY_MODEL_RELA;
        } else if ((lower.contains("生成") || lower.contains("自动"))
                && (lower.contains("模型") || lower.contains("schema"))) {
            entity = DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD;
        } else if (lower.contains("指标") || lower.contains("metric")) {
            entity = DatasourceSemanticIntent.ENTITY_METRIC;
        } else if (lower.contains("维度") || lower.contains("dimension")) {
            entity = DatasourceSemanticIntent.ENTITY_DIMENSION;
        } else if (lower.contains("模型") || lower.contains("model") || lower.contains("数据源")) {
            entity = DatasourceSemanticIntent.ENTITY_MODEL;
        }
        if (entity == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        String name = extractName(queryText);
        if (StringUtils.isNotBlank(name)) {
            payload.put("name", name);
        }
        return DatasourceSemanticIntent.builder().action(DatasourceSemanticIntent.ACTION_READ)
                .entity(entity).payload(payload).build();
    }

    private String extractName(String queryText) {
        Matcher quoted = QUOTED_PATTERN.matcher(queryText);
        if (quoted.find()) {
            return quoted.group(1).trim();
        }
        Matcher named = NAMED_PATTERN.matcher(queryText);
        if (named.find()) {
            return named.group(1).trim();
        }
        return null;
    }

    private boolean containsAny(String text, String... keywords) {
        String lower = text.toLowerCase();
        for (String keyword : keywords) {
            if (lower.contains(keyword.toLowerCase())) {
                return true;
            }
        }
        return false;
    }

    private DatasourceSemanticIntent extractByLLM(Agent agent, String queryText) {
        ChatApp chatApp = resolveChatApp(agent);
        if (chatApp == null || chatApp.getChatModelConfig() == null) {
            return null;
        }
        try {
            String promptText =
                    StringUtils.isNotBlank(chatApp.getPrompt()) ? chatApp.getPrompt() : INSTRUCTION;
            Map<String, Object> variables = new HashMap<>();
            variables.put("query", queryText);
            Prompt prompt = PromptTemplate.from(promptText).apply(variables);
            ChatLanguageModel chatModel = ModelProvider.getChatModel(chatApp.getChatModelConfig());
            Response<AiMessage> response = chatModel.generate(prompt.toUserMessage());
            String text = response.content().text();
            if (StringUtils.isBlank(text)) {
                return null;
            }
            int start = text.indexOf('{');
            int end = text.lastIndexOf('}');
            if (start < 0 || end <= start) {
                return null;
            }
            return parseStructured(text.substring(start, end + 1));
        } catch (Exception e) {
            log.warn("Failed to extract datasource intent via LLM, query:{}", queryText, e);
            return null;
        }
    }

    private ChatApp resolveChatApp(Agent agent) {
        if (agent.getChatAppConfig() == null) {
            return null;
        }
        ChatApp app = agent.getChatAppConfig().get(APP_KEY);
        if (app != null && app.isEnable() && app.getChatModelConfig() != null) {
            return app;
        }
        return agent.getChatAppConfig().values().stream().filter(Objects::nonNull)
                .filter(ChatApp::isEnable).filter(c -> c.getChatModelConfig() != null).findFirst()
                .map(c -> {
                    ChatApp copy = new ChatApp();
                    copy.setPrompt(INSTRUCTION);
                    copy.setEnable(true);
                    copy.setChatModelConfig(c.getChatModelConfig());
                    return copy;
                }).orElse(null);
    }
}
