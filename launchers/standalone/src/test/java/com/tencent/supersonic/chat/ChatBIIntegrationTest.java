package com.tencent.supersonic.chat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import com.tencent.supersonic.chat.server.persistence.dataobject.ChatQueryDO;
import com.tencent.supersonic.chat.server.persistence.mapper.ChatQueryDOMapper;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.common.config.EmbeddingConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.service.EmbeddingService;
import com.tencent.supersonic.demo.S2VisitsDemo;
import com.tencent.supersonic.headless.api.pojo.Dimension;
import com.tencent.supersonic.headless.api.pojo.request.DatabaseReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DimensionResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.service.DataSetService;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DimensionService;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import com.tencent.supersonic.headless.server.service.ModelService;
import com.tencent.supersonic.util.DataUtils;
import dev.langchain4j.store.embedding.RetrieveQuery;
import dev.langchain4j.store.embedding.RetrieveQueryResult;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * issue #39 ChatBI 验证沉淀：把 2026-12-22 多轮人工验证过的 ChatBI 后端链路场景固化为可回归的集成测试。
 *
 * <p>
 * 覆盖五个场景（均为测试 profile 的 H2 + demo 数据，不依赖外网 LLM，可进 CI）：
 * <ul>
 * <li>① 登录 → parse（单候选直执行 / 多候选返回候选集）→ execute → 结果断言，全链路 REST；</li>
 * <li>② GROUP BY time 维度按天截断（issue #25 TimeGranularityCorrector 在 H2 方言下的回归锚点）；</li>
 * <li>③ queryShowCase 方言中立分页（issue #33，LIMIT x OFFSET y 在 H2 通过）；</li>
 * <li>④ 维度双表示一致性：update_dimension / update_model 交替改维度名后 行 / 内嵌 modelDetail / REST 列表三处表示一致 +
 * embedding 索引自动刷新生效（issue #32）；</li>
 * <li>⑤ 数据集 includesAll 语义现状断言：新建模型不会自动纳入数据集（并留 TODO）。</li>
 * </ul>
 * 复用 McpServerTest 的 Spring 上下文与 REST/MCP 构造方式、ShowCaseQueryTest 的造数模式。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class ChatBIIntegrationTest extends BaseApplication {

    private static final String DEMO_AGENT_NAME = S2VisitsDemo.AGENT_NAME;
    private static final String VISITS_DATASET_NAME = "超音数数据集";
    private static final String SINGER_DATASET_NAME = "歌手数据集";

    private static final Pattern DAY_FORMAT_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern TIMESTAMP_PATTERN =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}");

    @LocalServerPort
    private int port;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ChatQueryDOMapper chatQueryDOMapper;

    @Autowired
    private AgentService agentService;

    @Autowired
    private McpTokenService mcpTokenService;

    @Autowired
    private DatasourceMetadataService datasourceMetadataService;

    @Autowired
    private DatabaseService databaseService;

    @Autowired
    private DataSetService dataSetService;

    @Autowired
    private ModelService modelService;

    @Autowired
    private DimensionService dimensionService;

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private EmbeddingConfig embeddingConfig;

    @Autowired
    private DataSourceProperties dataSourceProperties;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final List<Runnable> cleanups = new ArrayList<>();

    @AfterEach
    public void cleanup() {
        for (int i = cleanups.size() - 1; i >= 0; i--) {
            try {
                cleanups.get(i).run();
            } catch (Exception ignored) {
                // best effort cleanup
            }
        }
        cleanups.clear();
    }

    private String adminJwt() {
        UserWithPassword admin = UserWithPassword.get(1L, "admin", "admin", "admin@email", "", 1);
        return tokenService.generateToken(UserWithPassword.convert(admin), 3600_000L);
    }

    // ---------------- REST helpers ----------------

    private Map<String, Object> apiPost(String jwt, String path, Object body) throws Exception {
        return objectMapper.readValue(rawApiPost(jwt, path, body),
                new TypeReference<Map<String, Object>>() {});
    }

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

    private Map<String, Object> apiGet(String jwt, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + jwt).GET().build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return objectMapper.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
    }

    private List<Map<String, Object>> apiGetList(String jwt, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + jwt).GET().build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        Map<String, Object> resp = objectMapper.readValue(response.body(),
                new TypeReference<Map<String, Object>>() {});
        assertEquals(200, resp.get("code"), String.valueOf(resp));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) resp.get("data");
        return data;
    }

    /** 免鉴权 auth 端点（register/login 在 authentication.exclude 里），返回原始响应体。 */
    private String rawPost(String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    /** REST 登录：注册专属用户并换取 JWT（响应经 ResultData 包装，token 在 data 里）。 */
    private String registerAndLogin() throws Exception {
        String userName = "chatbi_it_" + System.currentTimeMillis();
        String password = "chatbi@Test123";
        rawPost("/api/auth/user/register",
                Map.of("name", userName, "password", password, "newPassword", password));
        Map<String, Object> loginResp = objectMapper.readValue(
                rawPost("/api/auth/user/login", Map.of("name", userName, "password", password)),
                new TypeReference<Map<String, Object>>() {});
        assertEquals(200, loginResp.get("code"), String.valueOf(loginResp));
        String jwt = String.valueOf(loginResp.get("data"));
        assertFalse(jwt.isBlank(), "login 应返回 token: " + loginResp);
        assertEquals(2, jwt.chars().filter(ch -> ch == '.').count(),
                "login 应返回 JWT 形态 token: " + jwt);
        return jwt;
    }

    private Long newChat(String jwt, String name, Integer agentId) throws Exception {
        Map<String, Object> resp = objectMapper.readValue(rawApiPost(jwt,
                "/api/chat/manage/save?chatName=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                        + "&agentId=" + agentId,
                Map.of()), new TypeReference<Map<String, Object>>() {});
        assertEquals(200, resp.get("code"), String.valueOf(resp));
        assertNotNull(resp.get("data"), "save 应返回会话 id: " + resp);
        return ((Number) resp.get("data")).longValue();
    }

    /** 前端同款 parse 调用（disableLLM=true 走规则解析，不依赖外网 LLM），解包 ResultData.data。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> restParse(String jwt, Integer agentId, Long chatId,
            String queryText) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("queryText", queryText);
        request.put("chatId", chatId);
        request.put("agentId", agentId);
        request.put("disableLLM", true);
        Map<String, Object> resp = apiPost(jwt, "/api/chat/query/parse", request);
        assertEquals(200, resp.get("code"), String.valueOf(resp));
        return (Map<String, Object>) resp.get("data");
    }

    /** 前端单候选直执行 / 用户选中候选（parseId 从 1 开始）后的 execute 调用，解包 ResultData.data。 */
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
        assertEquals(200, resp.get("code"), String.valueOf(resp));
        return (Map<String, Object>) resp.get("data");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> selectedParses(Map<String, Object> parseResp) {
        return (List<Map<String, Object>>) parseResp.get("selectedParses");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> resultRows(Map<String, Object> executeResp) {
        return (List<Map<String, Object>>) executeResp.get("queryResults");
    }

    private Integer demoAgentId() throws Exception {
        Map<String, Object> resp = apiGet(adminJwt(), "/api/chat/agent/getAgentList");
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        List<Map<String, Object>> agents = (List<Map<String, Object>>) resp.get("data");
        return agents.stream().filter(agent -> DEMO_AGENT_NAME.equals(agent.get("name")))
                .map(agent -> ((Number) agent.get("id")).intValue()).findFirst()
                .orElseThrow(() -> new IllegalStateException("demo agent not found"));
    }

    /** 从 MCP list_datasets 结果里按名称取数据集 id。 */
    private Long mcpDatasetIdByName(CallToolResult listedDatasets, String name) {
        return parseList(textOf(listedDatasets)).stream()
                .filter(dataset -> name.equals(dataset.get("name")))
                .map(dataset -> ((Number) dataset.get("id")).longValue()).findFirst()
                .orElseThrow(() -> new IllegalStateException("dataset not found: " + name));
    }

    private List<Map<String, Object>> parseList(String text) {
        try {
            return objectMapper.readValue(text, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------- MCP helpers（复用 McpServerTest 构造方式）----------------

    private String createToken(String name, List<Long> databaseIds) throws Exception {
        Map<String, Object> resp = apiPost(adminJwt(), "/api/semantic/mcpToken/create",
                Map.of("name", name, "databaseIds", databaseIds));
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        String token = (String) ((Map<String, Object>) resp.get("data")).get("token");
        Long tokenId = mcpTokenService.resolveContext(token).getTokenId();
        cleanups.add(() -> mcpTokenService.deleteToken(tokenId, DataUtils.getUser()));
        return token;
    }

    private McpSyncClient streamableClient(String token) {
        return McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/mcp")
                .customizeRequest(builder -> builder.header("Authorization", "Bearer " + token))
                .build()).requestTimeout(Duration.ofSeconds(30)).build();
    }

    private CallToolResult callTool(McpSyncClient client, String name, Map<String, Object> args) {
        return client.callTool(new CallToolRequest(name, args));
    }

    private String textOf(CallToolResult result) {
        return result.content().stream().filter(content -> content instanceof TextContent)
                .map(content -> ((TextContent) content).text()).collect(Collectors.joining("\n"));
    }

    private boolean isError(CallToolResult result) {
        return Boolean.TRUE.equals(result.isError());
    }

    private Map<String, Object> parseObject(String text) {
        try {
            return objectMapper.readValue(text, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Long createdId(CallToolResult result) {
        return ((Number) parseObject(textOf(result)).get("id")).longValue();
    }

    private DatabaseResp createTestDatabase() {
        User admin = DataUtils.getUser();
        DatabaseReq req = new DatabaseReq();
        req.setName("chatbi-it-db-" + System.currentTimeMillis());
        req.setType("H2");
        req.setUrl(dataSourceProperties.getUrl());
        req.setUsername(dataSourceProperties.getUsername());
        req.setPassword(dataSourceProperties.getPassword());
        req.setDescription("chatbi integration test database");
        DatabaseResp database = databaseService.createOrUpdateDatabase(req, admin);
        cleanups.add(() -> databaseService.deleteDatabase(database.getId(), admin));
        return database;
    }

    /** 测试用快速建模：sql 单模型路径，自动登记模型清理（同 McpServerTest.createModelForTest）。 */
    private ModelResp createModelForTest(DatabaseResp database, String name, String bizName)
            throws Exception {
        User admin = DataUtils.getUser();
        ModelResp model =
                datasourceMetadataService
                        .createModel(database.getId(),
                                Map.of("name", name, "bizName", bizName, "sql",
                                        "select user_name, page, 1 as pv from s2_pv_uv_statis"),
                                admin);
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), model.getId(),
                admin));
        return model;
    }

    // ---------------- 场景① 全链路 REST：登录 → parse → execute ----------------

    /**
     * REST 登录拿 token（前端同款鉴权链路）→ 建会话 → parse 返回单候选 → 按候选 parseId 执行 → 断言结果与最终 SQL。
     */
    @Test
    public void testLoginParseExecuteFullChainRest() throws Exception {
        // ① REST 注册 + 登录
        String loginBody = registerAndLogin();

        Integer agentId = demoAgentId();
        Long chatId = newChat(loginBody, "chatbi-it-单候选-" + System.currentTimeMillis(), agentId);

        // ② parse：demo 单数据集 → 单候选返回
        Map<String, Object> parseResp = restParse(loginBody, agentId, chatId, "超音数访问次数");
        assertNotEquals("FAILED", parseResp.get("state"), String.valueOf(parseResp));
        assertNull(parseResp.get("errorMsg"));
        List<Map<String, Object>> parses = selectedParses(parseResp);
        assertEquals(1, parses.size(), "单数据集问题应只返回 1 个候选: " + parses);
        Map<String, Object> topParse = parses.get(0);
        assertEquals(1, ((Number) topParse.get("id")).intValue(), "候选 parseId 应从 1 开始编号");
        assertNotNull(topParse.get("dataSetId"));
        assertNotNull(topParse.get("queryMode"));

        // ③ execute：单候选直执行（前端 parseInfos.length==1 即 onExecute 的服务端契约）
        Map<String, Object> result = restExecute(loginBody, agentId, chatId, "超音数访问次数",
                ((Number) parseResp.get("queryId")).longValue());
        assertEquals("SUCCESS", result.get("queryState"), String.valueOf(result));
        assertNotNull(result.get("querySql"));
        assertTrue(String.valueOf(result.get("querySql")).contains("s2_pv_uv_statis"),
                "最终 SQL 应落到 PVUV 统计模型: " + result.get("querySql"));
        List<Map<String, Object>> rows = resultRows(result);
        assertNotNull(rows);
        assertFalse(rows.isEmpty(), "demo 数据应能查出访问次数: " + rows);
    }

    /**
     * 多候选场景：助理绑定两个数据集（超音数 + 歌手），问题同时命中两个数据集时 parse 返回候选集 （每个数据集一个候选、parseId 从 1
     * 开始连续编号供用户选择，而不是静默丢弃——#27 的服务端契约）； 随后按选中候选执行可正常出数。
     */
    @Test
    public void testMultiCandidateParseReturnsCandidateSet() throws Exception {
        DatabaseResp database = createTestDatabase();
        String token =
                createToken("chatbi-multi-candidate", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            // list_datasets 是全局资源视图（不按 token 范围过滤），可拿到 demo 的两个数据集
            CallToolResult listedDatasets = callTool(client, "list_datasets", Map.of());
            assertFalse(isError(listedDatasets), textOf(listedDatasets));
            Long visitsDatasetId = mcpDatasetIdByName(listedDatasets, VISITS_DATASET_NAME);
            Long singerDatasetId = mcpDatasetIdByName(listedDatasets, SINGER_DATASET_NAME);

            CallToolResult createdAgent = callTool(client, "create_agent",
                    Map.of("name", "chatbi-it-多候选-" + System.currentTimeMillis(), "datasetIds",
                            List.of(visitsDatasetId, singerDatasetId)));
            assertFalse(isError(createdAgent), textOf(createdAgent));
            Integer agentId = ((Number) parseObject(textOf(createdAgent)).get("id")).intValue();
            cleanups.add(() -> agentService.deleteAgent(agentId));

            String jwt = adminJwt();
            Long chatId = newChat(jwt, "chatbi-it-多候选-" + System.currentTimeMillis(), agentId);
            String queryText = "超音数的访问次数和歌手的播放量分别是多少";
            Map<String, Object> parseResp = restParse(jwt, agentId, chatId, queryText);
            assertNotEquals("FAILED", parseResp.get("state"), String.valueOf(parseResp));
            assertNull(parseResp.get("errorMsg"));
            List<Map<String, Object>> parses = selectedParses(parseResp);
            assertTrue(parses.size() >= 2, "双数据集问题应返回多候选: " + parses);

            // 候选集契约：parseId 从 1 开始连续编号，候选分属不同数据集
            for (int i = 0; i < parses.size(); i++) {
                assertEquals(i + 1, ((Number) parses.get(i).get("id")).intValue(),
                        "候选应按 parseId 连续编号供用户选择: " + parses);
            }
            long distinctDatasets = parses.stream()
                    .map(parse -> ((Number) parse.get("dataSetId")).longValue()).distinct().count();
            assertEquals(parses.size(), distinctDatasets, "每个候选应分属不同数据集: " + parses);

            // 用户选中 top1 候选执行：parse 阶段不执行，execute 才出数
            Map<String, Object> result = restExecute(jwt, agentId, chatId, queryText,
                    ((Number) parseResp.get("queryId")).longValue());
            assertEquals("SUCCESS", result.get("queryState"), String.valueOf(result));
            assertNotNull(result.get("querySql"));
        }
    }

    // ---------------- 场景② GROUP BY time 维度按天截断回归锚点 ----------------

    /**
     * issue #25 回归锚点：S2SQL 对 time 维度（dateFormat=yyyy-MM-dd）GROUP BY 时， TimeGranularityCorrector
     * 必须按方言（H2）包裹成 FORMATDATETIME(..., 'yyyy-MM-dd')， 最终执行 SQL 在 H2 上可执行且结果按天粒度分组（而不是按原始时间戳/原始日期值）。
     */
    @Test
    public void testGroupByTimeDimensionTruncatedToDay() throws Exception {
        Integer agentId = demoAgentId();
        String jwt = adminJwt();
        Long chatId = newChat(jwt, "chatbi-it-按天-" + System.currentTimeMillis(), agentId);

        String queryText = "近7天按数据日期统计超音数的访问次数";
        Map<String, Object> parseResp = restParse(jwt, agentId, chatId, queryText);
        assertNotEquals("FAILED", parseResp.get("state"), String.valueOf(parseResp));
        assertNull(parseResp.get("errorMsg"));
        assertFalse(selectedParses(parseResp).isEmpty(), "按天聚合问题应能解析: " + parseResp);

        Map<String, Object> result = restExecute(jwt, agentId, chatId, queryText,
                ((Number) parseResp.get("queryId")).longValue());
        assertEquals("SUCCESS", result.get("queryState"), String.valueOf(result));
        String querySql = String.valueOf(result.get("querySql"));
        assertTrue(querySql.contains("FORMATDATETIME"),
                "H2 方言下 time 维度 GROUP BY 应被截断到天（FORMATDATETIME）: " + querySql);
        assertTrue(querySql.toUpperCase().contains("GROUP BY"), "按天聚合应保留 GROUP BY: " + querySql);

        List<Map<String, Object>> rows = resultRows(result);
        assertNotNull(rows);
        assertFalse(rows.isEmpty(), "按天聚合应出数, sql=" + result.get("querySql") + ", columns="
                + result.get("queryColumns") + ", errorMsg=" + result.get("errorMsg"));
        for (Map<String, Object> row : rows) {
            boolean hasDayValue = row.values().stream().map(String::valueOf)
                    .anyMatch(value -> DAY_FORMAT_PATTERN.matcher(value).matches());
            assertTrue(hasDayValue, "结果应含按天截断（yyyy-MM-dd）的时间列: " + row);
            boolean hasTimestamp = row.values().stream().map(String::valueOf)
                    .anyMatch(value -> TIMESTAMP_PATTERN.matcher(value).find());
            assertFalse(hasTimestamp, "按天截断后不应再出现原始时间戳: " + row);
        }
    }

    // ---------------- 场景③ queryShowCase 方言中立分页 ----------------

    /**
     * issue #33 回归：/api/chat/manage/queryShowCase 走方言中立 LIMIT x OFFSET y， 在 H2（同样适用于
     * MySQL/PG）上分页正确。造数同 ShowCaseQueryTest 模式，但走 REST 入口。
     */
    @Test
    public void testQueryShowCaseRestPaginationDialectNeutral() throws Exception {
        int agentId = 999777;
        String userName = "chatbiShowcaseUser";
        List<Long> insertedIds = new ArrayList<>();
        long chatIdBase = 70001L;
        for (int i = 0; i < 3; i++) {
            ChatQueryDO chatQueryDO = new ChatQueryDO();
            chatQueryDO.setAgentId(agentId);
            chatQueryDO.setChatId(chatIdBase + i);
            chatQueryDO.setUserName(userName);
            chatQueryDO.setQueryState(1);
            chatQueryDO.setScore(5);
            chatQueryDO.setQueryText("showcase rest 分页测试" + i);
            chatQueryDO.setQueryResult("{\"queryResults\":[{\"x\":\"1\"}],\"queryColumns\":"
                    + "[{\"nameEn\":\"x\",\"bizName\":\"x\",\"name\":\"x\",\"type\":\"VARCHAR\"}]}");
            chatQueryDO.setCreateTime(new java.util.Date());
            chatQueryDOMapper.insert(chatQueryDO);
            insertedIds.add(chatQueryDO.getQuestionId());
        }
        cleanups.add(() -> insertedIds.forEach(id -> chatQueryDOMapper.deleteById(id)));

        Map<String, Object> page1 =
                apiPost(adminJwt(), "/api/chat/manage/queryShowCase?agentId=" + agentId,
                        Map.of("current", 1, "pageSize", 2));
        Map<String, Object> showCaseMap1 = showcaseMap(page1);
        assertEquals(2, showCaseMap1.size(), "第 1 页应返回 2 个会话的 showcase: " + page1);

        Map<String, Object> page2 =
                apiPost(adminJwt(), "/api/chat/manage/queryShowCase?agentId=" + agentId,
                        Map.of("current", 2, "pageSize", 2));
        Map<String, Object> showCaseMap2 = showcaseMap(page2);
        assertEquals(1, showCaseMap2.size(), "第 2 页应返回剩余 1 个会话的 showcase: " + page2);

        // 两页无重叠且合并覆盖全部 3 个会话（OFFSET 分页语义）
        assertNotEquals(showCaseMap1.keySet(), showCaseMap2.keySet());
        Map<String, Object> all =
                showcaseMap(apiPost(adminJwt(), "/api/chat/manage/queryShowCase?agentId=" + agentId,
                        Map.of("current", 1, "pageSize", 10)));
        assertEquals(3, all.size(), "全量应覆盖 3 个会话: " + all);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> showcaseMap(Map<String, Object> showCaseResp) {
        Map<String, Object> data = (Map<String, Object>) showCaseResp.get("data");
        assertNotNull(data, "showCase 响应应含 data: " + showCaseResp);
        Map<String, Object> map = (Map<String, Object>) data.get("showCaseMap");
        assertNotNull(map, "showCaseMap 不应缺失: " + showCaseResp);
        return map;
    }

    // ---------------- 场景④ 维度双表示一致性 + embedding 刷新触发 ----------------

    /**
     * issue #32 回归：update_dimension 与 update_model 交替改维度名后， s2_dimension 行 / 模型内嵌 modelDetail /
     * REST 维度列表三处表示必须一致 （不残留旧名条目、不被 update_model 回写旧名）；元数据写工具成功后语义检索索引 （embedding）自动刷新，新名无需手工
     * reload 即可召回、旧名不再召回。
     */
    @Test
    public void testDimensionRenameConsistencyAcrossAlternatingUpdates() throws Exception {
        DatabaseResp database = createTestDatabase();
        long suffix = System.currentTimeMillis();
        ModelResp model = createModelForTest(database, "chatbi维度一致性模型" + suffix,
                "chatbi_dim_consistency_" + suffix);
        String token =
                createToken("chatbi-dim-consistency", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            Map<String, Object> createPayload = new LinkedHashMap<>();
            createPayload.put("name", "初始维度" + suffix);
            createPayload.put("bizName", "chatbi_dim_" + suffix);
            createPayload.put("expr", "user_name");
            createPayload.put("type", "categorical");
            CallToolResult created = callTool(client, "create_dimension", Map.of("databaseId",
                    database.getId(), "modelId", model.getId(), "payload", createPayload));
            assertFalse(isError(created), textOf(created));
            Long dimensionId = createdId(created);
            cleanups.add(() -> dimensionService.deleteDimension(dimensionId, DataUtils.getUser()));

            String name0 = "初始维度" + suffix;
            String name1 = "一次改名" + suffix;
            String name2 = "二次改名" + suffix;
            String name3 = "三次改名" + suffix;
            String bizName = "chatbi_dim_" + suffix;

            // ① MCP update_dimension 改名 D0 → D1：三处表示一致
            CallToolResult rename1 =
                    callTool(client, "update_dimension", Map.of("databaseId", database.getId(),
                            "dimensionId", dimensionId, "changes", Map.of("name", name1)));
            assertFalse(isError(rename1), textOf(rename1));
            assertThreeRepresentations(model.getId(), dimensionId, bizName, name1);

            // ② MCP update_model（改模型级字段，触发内嵌 modelDetail 重写）：不得把旧名回写
            CallToolResult updateModel = callTool(client, "update_model",
                    Map.of("databaseId", database.getId(), "modelId", model.getId(), "changes",
                            Map.of("description", "更新后的模型描述" + suffix)));
            assertFalse(isError(updateModel), textOf(updateModel));
            assertThreeRepresentations(model.getId(), dimensionId, bizName, name1);
            assertEquals("更新后的模型描述" + suffix, modelService.getModel(model.getId()).getDescription(),
                    "update_model 应生效");

            // ③ REST updateDimension（网页端同款入口，与 MCP 工具共用 DimensionServiceImpl）：
            // 改名 D1 → D2，三处表示一致
            Map<String, Object> dimReq = new LinkedHashMap<>();
            dimReq.put("id", dimensionId);
            dimReq.put("modelId", model.getId());
            dimReq.put("name", name2);
            // 网页端同款完整载荷：bizName/expr/type 随请求带上（服务端按载荷原位同步内嵌条目）
            dimReq.put("bizName", bizName);
            dimReq.put("expr", "user_name");
            dimReq.put("type", "categorical");
            Object updateData = objectMapper.readValue(
                    rawApiPost(adminJwt(), "/api/semantic/dimension/updateDimension", dimReq),
                    new TypeReference<Map<String, Object>>() {}).get("data");
            assertEquals("true", String.valueOf(updateData), "updateDimension 应返回 true");
            assertThreeRepresentations(model.getId(), dimensionId, bizName, name2);

            // ④ MCP update_dimension 再改 D2 → D3：三处表示一致，并触发 embedding 刷新
            CallToolResult rename3 =
                    callTool(client, "update_dimension", Map.of("databaseId", database.getId(),
                            "dimensionId", dimensionId, "changes", Map.of("name", name3)));
            assertFalse(isError(rename3), textOf(rename3));
            assertThreeRepresentations(model.getId(), dimensionId, bizName, name3);

            // ⑤ embedding 刷新触发断言：新名被召回、旧名不再召回（无需手工 reload）
            assertTrue(waitUntilRecalled(name3, dimensionId, 90_000L),
                    "改名后新维度名应无需手工 reload 即被语义检索召回: " + name3);
            assertTrue(waitUntilNotRecalled(name0, dimensionId, 60_000L), "最初维度名不应继续被召回: " + name0);
            assertTrue(waitUntilNotRecalled(name2, dimensionId, 60_000L),
                    "上一版维度名不应继续被召回: " + name2);
        }
    }

    /** 三处表示一致断言：s2_dimension 行 / 内嵌 modelDetail / REST 维度列表。 */
    private void assertThreeRepresentations(Long modelId, Long dimensionId, String bizName,
            String expectedName) {
        // ① s2_dimension 行
        DimensionResp row = dimensionService.getDimension(dimensionId);
        assertEquals(expectedName, row.getName(), "s2_dimension 行应立即生效");
        assertEquals(bizName, row.getBizName(), "s2_dimension 行 bizName 不应被改名破坏");

        // ② 模型内嵌 modelDetail：按 bizName 定位，恰有一条且名字一致
        ModelResp modelResp = modelService.getModel(modelId);
        List<Dimension> embedded = modelResp.getModelDetail().getDimensions().stream()
                .filter(dimension -> bizName.equals(dimension.getBizName()))
                .collect(Collectors.toList());
        assertEquals(1, embedded.size(),
                "内嵌 modelDetail 不应残留重复条目: " + modelResp.getModelDetail().getDimensions());
        assertEquals(expectedName, embedded.get(0).getName(), "内嵌 modelDetail 应原位同步新名");

        // ③ REST 维度列表（网页端读取入口，直接返回 List<DimensionResp>）
        try {
            List<Map<String, Object>> restList =
                    apiGetList(adminJwt(), "/api/semantic/dimension/getDimensionList/" + modelId);
            List<Map<String, Object>> hits =
                    restList.stream().filter(item -> bizName.equals(item.get("bizName")))
                            .collect(Collectors.toList());
            assertEquals(1, hits.size(), "REST 列表不应出现重复维度: " + restList);
            assertEquals(expectedName, hits.get(0).get("name"), "REST 列表应读到新名");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean waitUntilRecalled(String name, Long dimensionId, long timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (recallHits(name, dimensionId)) {
                return true;
            }
            Thread.sleep(1000L);
        }
        return recallHits(name, dimensionId);
    }

    private boolean waitUntilNotRecalled(String name, Long dimensionId, long timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!recallHits(name, dimensionId)) {
                return true;
            }
            Thread.sleep(1000L);
        }
        return !recallHits(name, dimensionId);
    }

    private boolean recallHits(String name, Long dimensionId) {
        try {
            RetrieveQuery retrieveQuery =
                    RetrieveQuery.builder().queryTextsList(List.of(name)).build();
            List<RetrieveQueryResult> results = embeddingService
                    .retrieveQuery(embeddingConfig.getMetaCollectionName(), retrieveQuery, 20);
            String expectedQueryId = dimensionId + "_dimension";
            return results.stream().flatMap(result -> result.getRetrieval().stream())
                    .anyMatch(retrieval -> expectedQueryId.equals(retrieval.getId())
                            && name.equals(retrieval.getQuery()));
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- 场景⑤ 数据集 includesAll 现状断言 ----------------

    /**
     * 数据集 includesAll 语义现状断言：includesAll=true 只固化创建数据集时已有模型的成员， 之后在同库新建的模型【不会】被自动纳入数据集。 TODO(#39
     * 遗留语义决策): 若产品决定"新建模型自动纳入 includesAll 数据集"， 请把下方"不自动纳入"的断言反转为"自动纳入"，并同步更新本注释与
     * scripts/e2e/e2e-spec.md。
     */
    @Test
    public void testDatasetIncludesAllDoesNotAutoIncludeNewModel() throws Exception {
        DatabaseResp database = createTestDatabase();
        long suffix = System.currentTimeMillis();
        String token =
                createToken("chatbi-includes-all", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // 模型 A：先建
            CallToolResult createdA = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload",
                            Map.of("name", "chatbi覆盖模型A" + suffix, "bizName",
                                    "chatbi_inc_a_" + suffix, "sql",
                                    "select user_name, page, 1 as pv from s2_pv_uv_statis")));
            assertFalse(isError(createdA), textOf(createdA));
            Long modelAId = createdId(createdA);
            cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelAId,
                    DataUtils.getUser()));

            // 数据集：includesAll=true 覆盖模型 A
            CallToolResult createdDataset = callTool(client, "create_dataset",
                    Map.of("name", "chatbi全量数据集" + suffix, "bizName", "chatbi_inc_ds_" + suffix,
                            "domainId", 1, "dataSetModelConfigs",
                            List.of(Map.of("id", modelAId, "includesAll", true))));
            assertFalse(isError(createdDataset), textOf(createdDataset));
            Long datasetId = createdId(createdDataset);
            cleanups.add(() -> dataSetService.delete(datasetId, DataUtils.getUser()));
            assertEquals(List.of(modelAId), modelIdsOf(datasetId), "创建时应只覆盖模型 A");

            // 之后新建模型 B：现状是不自动纳入数据集
            CallToolResult createdB = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload",
                            Map.of("name", "chatbi后建模型B" + suffix, "bizName",
                                    "chatbi_inc_b_" + suffix, "sql",
                                    "select user_name, page, 1 as pv from s2_pv_uv_statis")));
            assertFalse(isError(createdB), textOf(createdB));
            Long modelBId = createdId(createdB);
            cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelBId,
                    DataUtils.getUser()));

            // 断言现状：数据集不自动纳入新建模型 B（若未来语义反转，见方法上的 TODO）
            List<Long> modelIds = modelIdsOf(datasetId);
            assertFalse(modelIds.contains(modelBId),
                    "现状断言：新建模型不应自动纳入 includesAll 数据集: " + modelIds);
            assertEquals(List.of(modelAId), modelIds);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Long> modelIdsOf(Long datasetId) {
        try {
            Map<String, Object> resp = apiGet(adminJwt(), "/api/semantic/dataSet/" + datasetId);
            assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
            Map<String, Object> dataset = (Map<String, Object>) resp.get("data");
            Map<String, Object> detail = (Map<String, Object>) dataset.get("dataSetDetail");
            List<Map<String, Object>> configs =
                    (List<Map<String, Object>>) detail.get("dataSetModelConfigs");
            return configs.stream().map(config -> ((Number) config.get("id")).longValue())
                    .collect(Collectors.toList());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
