package com.tencent.supersonic.chat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import com.sun.net.httpserver.HttpServer;
import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.agent.AgentToolType;
import com.tencent.supersonic.chat.server.agent.DatasetTool;
import com.tencent.supersonic.chat.server.agent.ToolConfig;
import com.tencent.supersonic.chat.server.persistence.dataobject.ChatQueryDO;
import com.tencent.supersonic.chat.server.persistence.mapper.ChatQueryDOMapper;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.chat.server.service.ChatManageService;
import com.tencent.supersonic.common.config.ChatModel;
import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.AppModule;
import com.tencent.supersonic.common.pojo.enums.Text2SQLType;
import com.tencent.supersonic.common.service.ChatModelService;
import com.tencent.supersonic.common.util.AESEncryptionUtil;
import com.tencent.supersonic.common.util.ChatAppManager;
import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.api.pojo.enums.MapModeEnum;
import com.tencent.supersonic.headless.api.pojo.request.QueryNLReq;
import com.tencent.supersonic.headless.api.pojo.response.DataSetResp;
import com.tencent.supersonic.headless.api.pojo.response.ParseResp;
import com.tencent.supersonic.headless.server.facade.service.ChatLayerService;
import com.tencent.supersonic.headless.server.service.DataSetService;
import com.tencent.supersonic.util.DataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #53：大模型超时后意图解析必须在有限时间内返回 FAILED + 真实原因（不再被泛化文案覆盖、不再级联重试到十几分钟）， 并把解析终态持久化到
 * s2_chat_query.parse_state / parse_error_msg。
 *
 * <p>
 * 全程离线：用一个本地假 OpenAI 服务（com.sun.net.httpserver）模拟「大模型挂起不响应」， 配套模型
 * timeOut=1s、maxRetries=1，统计命中次数来断言重试级联已被截断。
 * </p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class ChatParseLlmTimeoutTest extends BaseApplication {

    private static final AtomicLong SUFFIX = new AtomicLong(System.currentTimeMillis());
    private static final String MODEL_NAME = "slow-model-for-test";

    @LocalServerPort
    private int port;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ChatModelService chatModelService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ChatManageService chatManageService;

    @Autowired
    private ChatQueryDOMapper chatQueryDOMapper;

    @Autowired
    private ChatLayerService chatLayerService;

    @Autowired
    private DataSetService dataSetService;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Runnable> cleanups = new ArrayList<>();
    private final AtomicInteger llmCalls = new AtomicInteger();

    /** 假 OpenAI 服务：收到请求后挂起 delayMillis 才响应，模拟大模型超时 */
    private HttpServer llmServer;
    private volatile int delayMillis = 3000;
    private String llmBaseUrl;

    @BeforeEach
    public void setUp() throws IOException {
        llmCalls.set(0);
        llmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        llmServer.createContext("/v1/chat/completions", exchange -> {
            llmCalls.incrementAndGet();
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            // 挂起超过客户端超时后客户端早已放弃，响应内容不影响断言
            byte[] body = ("{\"id\":\"1\",\"choices\":[{\"message\":{\"role\":\"assistant\","
                    + "\"content\":\"{}\"}}]}").getBytes(StandardCharsets.UTF_8);
            try {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (IOException ignored) {
                // 客户端已断开
            } finally {
                exchange.close();
            }
        });
        llmServer.start();
        llmBaseUrl = "http://127.0.0.1:" + llmServer.getAddress().getPort() + "/v1";
    }

    @AfterEach
    public void tearDown() {
        for (int i = cleanups.size() - 1; i >= 0; i--) {
            try {
                cleanups.get(i).run();
            } catch (Exception ignored) {
                // best effort cleanup
            }
        }
        cleanups.clear();
        llmServer.stop(0);
    }

    private String adminJwt() {
        UserWithPassword admin = UserWithPassword.get(1L, "admin", "admin", "admin@email", "", 1);
        return tokenService.generateToken(UserWithPassword.convert(admin), 3600_000L);
    }

    /** 创建指向假 OpenAI 服务的大模型实例：单次超时 1s、HTTP 重试 1 次，便于统计重试级联是否被截断 */
    private ChatModel createSlowChatModel() {
        ChatModelConfig config = ChatModelConfig.builder().provider("OPEN_AI").baseUrl(llmBaseUrl)
                .apiKey(AESEncryptionUtil.aesEncryptECB("test-key")).modelName(MODEL_NAME)
                .temperature(0.0d).timeOut(1L).maxRetries(1).build();
        ChatModel chatModel = new ChatModel();
        chatModel.setName("timeout-test-model-" + SUFFIX.incrementAndGet());
        chatModel.setDescription("issue #53 timeout test model");
        chatModel.setConfig(config);
        ChatModel created = chatModelService.createChatModel(chatModel, DataUtils.getUser());
        cleanups.add(() -> chatModelService.deleteChatModel(created.getId(), DataUtils.getUser()));
        return created;
    }

    /** 与 S2VisitsDemo.addAgent 同款：所有 CHAT 应用绑定指定模型；按需强制开启某个应用 */
    private Agent createAgentWithSlowModel(ChatModel chatModel, boolean enableMultiTurn) {
        Map<String, ChatApp> chatAppConfig =
                Maps.newHashMap(ChatAppManager.getAllApps(AppModule.CHAT));
        chatAppConfig.values().forEach(app -> app.setChatModelId(chatModel.getId()));
        if (enableMultiTurn) {
            chatAppConfig.get("REWRITE_MULTI_TURN").setEnable(true);
        }
        Agent agent = new Agent();
        agent.setName("timeout-test-agent-" + SUFFIX.incrementAndGet());
        agent.setDescription("issue #53 timeout test agent");
        agent.setStatus(1);
        agent.setEnableSearch(1);
        DatasetTool datasetTool = new DatasetTool();
        datasetTool.setId("1");
        datasetTool.setType(AgentToolType.DATASET);
        datasetTool.setDataSetIds(Lists.newArrayList(getVisitsDataSetId()));
        ToolConfig toolConfig = new ToolConfig();
        toolConfig.getTools().add(datasetTool);
        agent.setToolConfig(com.alibaba.fastjson.JSONObject.toJSONString(toolConfig));
        agent.setChatAppConfig(chatAppConfig);
        Agent created = agentService.createAgent(agent, DataUtils.getUser());
        cleanups.add(() -> agentService.deleteAgent(created.getId()));
        return created;
    }

    private Long getVisitsDataSetId() {
        return dataSetService
                .getDataSetList(
                        com.tencent.supersonic.headless.api.pojo.MetaFilter.builder().build())
                .stream().filter(dataSet -> "超音数数据集".equals(dataSet.getName()))
                .map(DataSetResp::getId).findFirst()
                .orElseThrow(() -> new IllegalStateException("demo visits dataset not found"));
    }

    // ---------------- 场景 A：headless 解析层，LLM 挂起 → 有限时间 FAILED + 真实原因 ----------------

    /**
     * selectedParseInfo 带空 elementMatches（规则解析器无法兜底）时，LLM 挂起必须让解析在有限时间返回 FAILED + 「大模型调用超时 + 模型名 +
     * 超时配置」的真实原因，且只调 1 次大模型 （修复前：recallMaxRetries=3 轮 × maxRetries，每次都挂满超时）。
     */
    @Test
    public void headlessParseWithHangingLlmReturnsFailedWithRealReason() {
        ChatModel chatModel = createSlowChatModel();
        QueryNLReq queryNLReq = new QueryNLReq();
        queryNLReq.setQueryText("超音数访问次数");
        queryNLReq.setDataSetIds(Sets.newHashSet(getVisitsDataSetId()));
        queryNLReq.setText2SQLType(Text2SQLType.LLM_OR_RULE);
        queryNLReq.setMapModeEnum(MapModeEnum.STRICT);
        queryNLReq.setUser(User.getDefaultUser());
        Map<String, ChatApp> chatAppConfig =
                Maps.newHashMap(ChatAppManager.getAllApps(AppModule.CHAT));
        chatAppConfig.values().forEach(app -> {
            app.setChatModelId(chatModel.getId());
            // headless 层直调不走 AgentServiceImpl 的装配，需要手动带上模型配置
            app.setChatModelConfig(chatModel.getConfig());
        });
        queryNLReq.setChatAppConfig(chatAppConfig);
        // 规则解析器无法兜底的空匹配：让解析只能以 FAILED 收场
        SemanticParseInfo selectedParse = new SemanticParseInfo();
        // SemanticParseInfo.getDataSetId() 取 dataSet.dataSetId（不是 id），必须都带上才会以空匹配起步
        selectedParse.setDataSet(SchemaElement.builder().id(getVisitsDataSetId())
                .dataSetId(getVisitsDataSetId()).name("超音数数据集").bizName("s2").build());
        selectedParse.setElementMatches(new ArrayList<>());
        queryNLReq.setSelectedParseInfo(selectedParse);

        long start = System.currentTimeMillis();
        ParseResp parseResp = chatLayerService.parse(queryNLReq);
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(ParseResp.ParseState.FAILED, parseResp.getState(), String.valueOf(parseResp));
        assertNotNull(parseResp.getErrorMsg(), "FAILED 必须带真实原因");
        assertTrue(parseResp.getErrorMsg().contains("大模型调用超时"),
                "应标识为超时而不是泛化文案: " + parseResp.getErrorMsg());
        assertTrue(parseResp.getErrorMsg().contains(MODEL_NAME),
                "应带上模型名: " + parseResp.getErrorMsg());
        assertTrue(parseResp.getErrorMsg().contains("单次超时 1s"),
                "应带上单次超时配置: " + parseResp.getErrorMsg());
        assertEquals(ParseResp.ErrorType.LLM_CALL_FAILED, parseResp.getErrorType());
        assertEquals(1, llmCalls.get(), "LLM 调用失败不应消耗召回轮数（maxRetries=1 时只应调 1 次）");
        assertTrue(elapsed < 10_000,
                "解析应在有限时间返回（实际 " + elapsed + "ms）: " + parseResp.getErrorMsg());
    }

    // ---------------- 场景 B：REST 全链路，规则兜底成功时终态仍落库、重试仍被截断 ----------------

    /**
     * LLM 挂起但规则解析可以兜底：解析返回 COMPLETED（有候选），大模型只被调 1 次（修复前会按 s2.recall.max.retries=3 轮重试挂满 3 次超时），且
     * s2_chat_query 落 COMPLETED 终态、不残留失败原因。
     */
    @Test
    public void chatParseWithHangingLlmPersistsTerminalState() throws Exception {
        ChatModel chatModel = createSlowChatModel();
        Agent agent = createAgentWithSlowModel(chatModel, false);
        Long chatId = chatManageService.addChat(User.getDefaultUser(),
                "timeout-test-chat-" + SUFFIX.incrementAndGet(), agent.getId());

        long start = System.currentTimeMillis();
        Map<String, Object> parseResp = restParse(adminJwt(), agent.getId(), chatId, "超音数访问次数");
        long elapsed = System.currentTimeMillis() - start;

        assertNotEquals("PENDING", parseResp.get("state"), "解析必须有终态: " + parseResp);
        assertEquals(1, llmCalls.get(), "规则兜底路径也不应做召回轮数重试（maxRetries=1 时只应调 1 次）");
        assertTrue(elapsed < 15_000, "解析应在有限时间返回（实际 " + elapsed + "ms）: " + parseResp);

        Long queryId = ((Number) parseResp.get("queryId")).longValue();
        ChatQueryDO chatQueryDO = chatQueryDOMapper.selectById(queryId);
        assertNotNull(chatQueryDO);
        assertEquals(parseResp.get("state"), chatQueryDO.getParseState(),
                "解析终态应持久化: " + chatQueryDO);
        if ("FAILED".equals(parseResp.get("state"))) {
            assertNotNull(chatQueryDO.getParseErrorMsg(), "FAILED 必须落失败原因");
            assertEquals(parseResp.get("errorMsg"), chatQueryDO.getParseErrorMsg());
        } else {
            assertNull(chatQueryDO.getParseErrorMsg(), "COMPLETED 不应残留失败原因");
        }

        // 历史记录接口带回解析终态：前端据此展示失败原因而不是误报"数据库繁忙"（issue #53）
        Map<String, Object> history =
                apiPost(adminJwt(), "/api/chat/manage/pageQueryInfo?chatId=" + chatId,
                        Map.of("current", 1, "pageSize", 10));
        List<Map<String, Object>> items = historyList(history);
        Map<String, Object> item = items.stream()
                .filter(row -> queryId.equals(((Number) row.get("questionId")).longValue()))
                .findFirst().orElseThrow(() -> new AssertionError("历史记录缺少本次问题: " + history));
        assertEquals(chatQueryDO.getParseState(), item.get("parseState"), String.valueOf(item));
        if (chatQueryDO.getParseErrorMsg() != null) {
            assertEquals(chatQueryDO.getParseErrorMsg(), item.get("parseErrorMsg"),
                    String.valueOf(item));
        }
    }

    // ---------------- 场景 C：REST 全链路，多轮改写的大模型挂起 → 500 变 FAILED 终态 ----------------

    /**
     * 开启多轮对话改写（REWRITE_MULTI_TURN）后改写调用的大模型挂起：修复前异常直接穿到 Controller 变 HTTP 500 且库里不留痕；修复后返回 HTTP 200
     * + FAILED + 真实原因，并把终态落库。
     */
    @Test
    public void multiTurnRewriteTimeoutBecomesFailedTerminalState() throws Exception {
        ChatModel chatModel = createSlowChatModel();
        Agent agent = createAgentWithSlowModel(chatModel, true);
        Long chatId = chatManageService.addChat(User.getDefaultUser(),
                "timeout-test-chat-" + SUFFIX.incrementAndGet(), agent.getId());

        // 先用规则解析（不依赖大模型）造一条成功问答，作为多轮改写的历史上下文
        Map<String, Object> firstResp =
                restParse(adminJwt(), agent.getId(), chatId, "超音数访问次数", true);
        assertNotEquals("FAILED", firstResp.get("state"), "规则解析（disableLLM）应能解析出候选: " + firstResp);
        assertNotNull(firstResp.get("queryId"), String.valueOf(firstResp));
        Map<String, Object> firstExecute = restExecute(adminJwt(), agent.getId(), chatId, "超音数访问次数",
                ((Number) firstResp.get("queryId")).longValue());
        assertEquals("SUCCESS", firstExecute.get("queryState"), String.valueOf(firstExecute));

        long start = System.currentTimeMillis();
        Map<String, Object> parseResp = restParse(adminJwt(), agent.getId(), chatId, "超音数访问次数");
        long elapsed = System.currentTimeMillis() - start;

        assertEquals("FAILED", parseResp.get("state"), "多轮改写的大模型挂起应返回 FAILED: " + parseResp);
        assertNotNull(parseResp.get("errorMsg"), "FAILED 必须带真实原因");
        assertTrue(String.valueOf(parseResp.get("errorMsg")).contains("timeout"),
                "应包含真实异常: " + parseResp.get("errorMsg"));
        assertTrue(elapsed < 15_000, "解析应在有限时间返回（实际 " + elapsed + "ms）: " + parseResp);

        Long queryId = ((Number) parseResp.get("queryId")).longValue();
        ChatQueryDO chatQueryDO = chatQueryDOMapper.selectById(queryId);
        assertNotNull(chatQueryDO);
        assertEquals("FAILED", chatQueryDO.getParseState(), String.valueOf(chatQueryDO));
        assertNotNull(chatQueryDO.getParseErrorMsg());
        assertEquals(parseResp.get("errorMsg"), chatQueryDO.getParseErrorMsg());
    }

    // ---------------- REST helpers ----------------

    private String rawApiPost(String jwt, String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + jwt).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private Map<String, Object> apiPost(String jwt, String path, Object body) throws Exception {
        Map<String, Object> resp = objectMapper.readValue(rawApiPost(jwt, path, body),
                new TypeReference<Map<String, Object>>() {});
        assertEquals(200, resp.get("code"), String.valueOf(resp));
        return resp;
    }

    /** 前端同款 parse 调用（可控制 disableLLM），解包 ResultData.data */
    @SuppressWarnings("unchecked")
    private Map<String, Object> restParse(String jwt, Integer agentId, Long chatId,
            String queryText) throws Exception {
        return restParse(jwt, agentId, chatId, queryText, false);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> restParse(String jwt, Integer agentId, Long chatId,
            String queryText, boolean disableLLM) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("queryText", queryText);
        request.put("chatId", chatId);
        request.put("agentId", agentId);
        request.put("disableLLM", disableLLM);
        Map<String, Object> resp = apiPost(jwt, "/api/chat/query/parse", request);
        return (Map<String, Object>) resp.get("data");
    }

    /** 前端单候选直执行调用，解包 ResultData.data */
    @SuppressWarnings("unchecked")
    private Map<String, Object> restExecute(String jwt, Integer agentId, Long chatId,
            String queryText, Long queryId) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("queryText", queryText);
        request.put("chatId", chatId);
        request.put("agentId", agentId);
        request.put("queryId", queryId);
        request.put("parseId", 1);
        request.put("saveAnswer", false);
        Map<String, Object> resp = apiPost(jwt, "/api/chat/query/execute", request);
        return (Map<String, Object>) resp.get("data");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> historyList(Map<String, Object> pageResp) {
        Map<String, Object> data = (Map<String, Object>) pageResp.get("data");
        assertNotNull(data, String.valueOf(pageResp));
        return (List<Map<String, Object>>) data.get("list");
    }
}
