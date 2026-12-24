package com.tencent.supersonic.headless;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.common.config.EmbeddingConfig;
import com.tencent.supersonic.common.pojo.DimensionConstants;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.FilterOperatorEnum;
import com.tencent.supersonic.common.pojo.enums.StatusEnum;
import com.tencent.supersonic.common.service.ChatModelService;
import com.tencent.supersonic.common.service.EmbeddingService;
import com.tencent.supersonic.demo.S2VisitsDemo;
import com.tencent.supersonic.headless.api.pojo.Dimension;
import com.tencent.supersonic.headless.api.pojo.MetaFilter;
import com.tencent.supersonic.headless.api.pojo.enums.DimensionType;
import com.tencent.supersonic.headless.api.pojo.enums.SemanticType;
import com.tencent.supersonic.headless.api.pojo.request.DatabaseReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceRelationMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DimensionResp;
import com.tencent.supersonic.headless.api.pojo.response.MetricResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.service.DataSetService;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DimensionService;
import com.tencent.supersonic.headless.server.service.DomainService;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import com.tencent.supersonic.headless.server.service.MetricService;
import com.tencent.supersonic.headless.server.service.ModelService;
import com.tencent.supersonic.util.DataUtils;
import dev.langchain4j.store.embedding.RetrieveQuery;
import dev.langchain4j.store.embedding.RetrieveQueryResult;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class McpServerTest extends BaseApplication {

    private static final List<String> EXPECTED_TOOLS = List.of("list_datasources",
            "get_datasource_metadata", "preview_model_build", "create_model", "update_model",
            "delete_model", "create_metric", "update_metric",
            "delete_metric", "create_dimension", "update_dimension",
            "delete_dimension", "create_model_relation",
            "update_model_relation", "delete_model_relation", "list_table_schemas",
            "get_table_schema", "sync_table_schemas", "delete_table_schema", "list_domains",
            "create_domain", "update_domain", "list_datasets", "create_dataset", "update_dataset",
            "delete_dataset", "list_chat_models", "list_agents", "create_agent", "update_agent",
            "delete_agent");

    /** 方案 B（issue #61）：旧 update_*_status/bind_agent_datasets 已删除，不得再出现在 tools/list。 */
    private static final List<String> REMOVED_TOOLS = List.of("update_model_status",
            "update_metric_status", "update_dimension_status", "update_agent_status",
            "bind_agent_datasets");

    @LocalServerPort
    private int port;

    @Autowired
    private McpTokenService mcpTokenService;

    @Autowired
    private DatasourceMetadataService datasourceMetadataService;

    @Autowired
    private DatabaseService databaseService;

    @Autowired
    private DomainService domainService;

    @Autowired
    private DataSetService dataSetService;

    @Autowired
    private MetricService metricService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ModelService modelService;

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private EmbeddingConfig embeddingConfig;

    @Autowired
    private DimensionService dimensionService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ChatModelService chatModelService;

    @Autowired
    private DataSourceProperties dataSourceProperties;

    @Autowired
    private DataSource dataSource;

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

    private String jwtFor(String name, long id, int isAdmin) {
        UserWithPassword user = UserWithPassword.get(id, name, name, name + "@email", "", isAdmin);
        return tokenService.generateToken(UserWithPassword.convert(user), 3600_000L);
    }

    private String adminJwt() {
        UserWithPassword admin = UserWithPassword.get(1L, "admin", "admin", "admin@email", "", 1);
        return tokenService.generateToken(UserWithPassword.convert(admin), 3600_000L);
    }

    private Map<String, Object> createTokenData(String name, List<Long> databaseIds)
            throws Exception {
        Map<String, Object> resp = apiPost("/api/semantic/mcpToken/create",
                Map.of("name", name, "databaseIds", databaseIds));
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.get("data");
        Long id = ((Number) data.get("id")).longValue();
        User admin = DataUtils.getUser();
        cleanups.add(() -> mcpTokenService.deleteToken(id, admin));
        return data;
    }

    private String createToken(String name, List<Long> databaseIds) throws Exception {
        return (String) createTokenData(name, databaseIds).get("token");
    }

    private Long tokenIdOf(String token) {
        return mcpTokenService.resolveContext(token).getTokenId();
    }

    private Map<String, Object> apiPost(String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + adminJwt())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        return send(request);
    }

    private Map<String, Object> apiPostAs(String jwt, String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + jwt).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        return send(request);
    }

    private Map<String, Object> apiPut(String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + adminJwt())
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        return send(request);
    }

    private Map<String, Object> apiGet(String path) throws Exception {
        return apiGetAs(adminJwt(), path);
    }

    private Map<String, Object> apiGetAs(String jwt, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + jwt).GET().build();
        return send(request);
    }

    private Map<String, Object> apiDelete(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + adminJwt()).DELETE().build();
        return send(request);
    }

    private String rawGet(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + adminJwt()).GET().build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private Map<String, Object> send(HttpRequest request) throws Exception {
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        return objectMapper.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
    }

    private int rawMcpStatus(String token, String path) throws Exception {
        return rawMcpStatusWithHeader(token == null ? null : "Bearer " + token, path);
    }

    private int rawMcpStatusWithHeader(String authorization, String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                                + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1.0\"}}}"));
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private McpSyncClient streamableClient(String token) {
        McpClientTransport transport = HttpClientStreamableHttpTransport
                .builder("http://localhost:" + port).endpoint("/mcp")
                .customizeRequest(builder -> builder.header("Authorization", "Bearer " + token))
                .build();
        return McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
    }

    private McpSyncClient sseClient(String token) {
        McpClientTransport transport = HttpClientSseClientTransport
                .builder("http://localhost:" + port).sseEndpoint("/api/mcp/sse")
                .customizeRequest(builder -> builder.header("Authorization", "Bearer " + token))
                .build();
        return McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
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

    private DatasourceMetadataResp demoMetadata() {
        User admin = DataUtils.getUser();
        DatabaseResp database = databaseService.getDatabaseList(admin).stream()
                .filter(item -> "S2数据库DEMO".equals(item.getName())).findFirst()
                .orElseThrow(() -> new IllegalStateException("demo database not found"));
        return datasourceMetadataService.getMetadata(database.getId(), admin);
    }

    private DatabaseResp createTestDatabase() {
        User admin = DataUtils.getUser();
        DatabaseReq req = new DatabaseReq();
        req.setName("mcp-server-test-" + System.currentTimeMillis());
        req.setType("H2");
        req.setUrl(dataSourceProperties.getUrl());
        req.setUsername(dataSourceProperties.getUsername());
        req.setPassword(dataSourceProperties.getPassword());
        req.setDescription("mcp server test database");
        DatabaseResp database = databaseService.createOrUpdateDatabase(req, admin);
        cleanups.add(() -> databaseService.deleteDatabase(database.getId(), admin));
        return database;
    }

    private List<Map<String, Object>> listDatasources(McpSyncClient client) throws Exception {
        CallToolResult result = callTool(client, "list_datasources", Map.of());
        assertFalse(isError(result), textOf(result));
        return parseList(textOf(result));
    }

    private List<Map<String, Object>> parseList(String text) {
        try {
            return objectMapper.readValue(text, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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

    private Map<String, Object> createDomainViaMcp(McpSyncClient client, Map<String, Object> args) {
        CallToolResult result = callTool(client, "create_domain", args);
        assertFalse(isError(result), textOf(result));
        Map<String, Object> domain = parseObject(textOf(result));
        Long id = ((Number) domain.get("id")).longValue();
        cleanups.add(() -> domainService.deleteDomain(id));
        return domain;
    }

    private Map<String, Object> webDomain(Long domainId) throws Exception {
        Map<String, Object> resp = apiGet("/api/semantic/domain/getDomainList");
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> domains = (List<Map<String, Object>>) resp.get("data");
        return domains.stream().filter(entry -> ((Number) entry.get("id")).longValue() == domainId)
                .findFirst().orElseThrow();
    }

    private Map<String, Object> createAgentViaMcp(McpSyncClient client, Map<String, Object> args) {
        CallToolResult result = callTool(client, "create_agent", args);
        assertFalse(isError(result), textOf(result));
        Map<String, Object> agent = parseObject(textOf(result));
        Integer id = ((Number) agent.get("id")).intValue();
        cleanups.add(() -> agentService.deleteAgent(id));
        return agent;
    }

    private Map<String, Object> webAgent(Integer agentId) throws Exception {
        Map<String, Object> resp = apiGet("/api/chat/agent/getAgentList");
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> agents = (List<Map<String, Object>>) resp.get("data");
        return agents.stream().filter(entry -> ((Number) entry.get("id")).intValue() == agentId)
                .findFirst().orElseThrow();
    }

    private Map<String, Object> createDatasetViaMcp(McpSyncClient client,
            Map<String, Object> args) {
        CallToolResult result = callTool(client, "create_dataset", args);
        assertFalse(isError(result), textOf(result));
        Map<String, Object> dataset = parseObject(textOf(result));
        Long id = ((Number) dataset.get("id")).longValue();
        cleanups.add(() -> dataSetService.delete(id, DataUtils.getUser()));
        return dataset;
    }

    private Map<String, Object> webDataset(Long datasetId) throws Exception {
        Map<String, Object> resp = apiGet("/api/semantic/dataSet/" + datasetId);
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        return (Map<String, Object>) resp.get("data");
    }

    /** 测试用快速建模：sql 单模型路径，自动登记模型清理。 */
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

    private List<Long> longIds(Object value) {
        return ((List<?>) value).stream().map(id -> ((Number) id).longValue())
                .collect(Collectors.toList());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testListDomainsReturnsFlatFilteredList() throws Exception {
        DatabaseResp otherDatabase = createTestDatabase();
        String token =
                createToken("domain-list-token", Collections.singletonList(otherDatabase.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // 主题域是全局分组：token 只绑定了其他数据源也能看到全部主题域
            CallToolResult listResult = callTool(client, "list_domains", Map.of());
            assertFalse(isError(listResult), textOf(listResult));
            List<Map<String, Object>> domains = parseList(textOf(listResult));
            assertTrue(domains.stream()
                    .anyMatch(domain -> ((Number) domain.get("id")).longValue() == 1L
                            && "supersonic".equals(domain.get("bizName"))));
            for (Map<String, Object> domain : domains) {
                assertTrue(domain.keySet().containsAll(
                        List.of("id", "name", "bizName", "description", "parentId", "fullPath")),
                        String.valueOf(domain.keySet()));
                assertFalse(domain.containsKey("admins"));
                assertFalse(domain.containsKey("viewers"));
                assertFalse(domain.containsKey("adminOrgs"));
                assertFalse(domain.containsKey("viewOrgs"));
            }

            Map<String, Object> webList = apiGet("/api/semantic/domain/getDomainList");
            assertEquals(200, webList.get("code"), String.valueOf(webList.get("msg")));
            List<Map<String, Object>> webDomains = (List<Map<String, Object>>) webList.get("data");
            assertEquals(
                    webDomains.stream().map(entry -> ((Number) entry.get("id")).longValue())
                            .sorted().collect(Collectors.toList()),
                    domains.stream().map(entry -> ((Number) entry.get("id")).longValue()).sorted()
                            .collect(Collectors.toList()));

            long suffix = System.currentTimeMillis();
            String description = "用于MCP测试的主题域" + suffix;
            Map<String, Object> created = createDomainViaMcp(client, Map.of("name", "MCP域" + suffix,
                    "bizName", "mcp_domain_" + suffix, "description", description));
            assertEquals("mcp_domain_" + suffix + "/", created.get("fullPath"));

            CallToolResult hit =
                    callTool(client, "list_domains", Map.of("keyword", "MCP_DOMAIN_" + suffix));
            assertFalse(isError(hit), textOf(hit));
            List<Map<String, Object>> hits = parseList(textOf(hit));
            assertEquals(1, hits.size());
            assertEquals(((Number) created.get("id")).longValue(),
                    ((Number) hits.get(0).get("id")).longValue());
            assertEquals(description, hits.get(0).get("description"));

            CallToolResult hitByDescription =
                    callTool(client, "list_domains", Map.of("keyword", description));
            assertFalse(isError(hitByDescription), textOf(hitByDescription));
            assertEquals(1, parseList(textOf(hitByDescription)).size());

            CallToolResult miss = callTool(client, "list_domains",
                    Map.of("keyword", "no_such_domain_kw_" + suffix));
            assertFalse(isError(miss), textOf(miss));
            assertTrue(parseList(textOf(miss)).isEmpty());
        }
    }

    @Test
    public void testCreateDomainValidatesAndPersists() throws Exception {
        String token = createToken("domain-create-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            CallToolResult missingName =
                    callTool(client, "create_domain", Map.of("bizName", "mcp_domain_no_name"));
            assertTrue(isError(missingName));
            assertTrue(textOf(missingName).contains("name"), textOf(missingName));

            CallToolResult blankName = callTool(client, "create_domain",
                    Map.of("name", "   ", "bizName", "mcp_domain_blank_name"));
            assertTrue(isError(blankName));
            assertTrue(textOf(blankName).contains("name"), textOf(blankName));

            CallToolResult missingBizName =
                    callTool(client, "create_domain", Map.of("name", "缺少英文名"));
            assertTrue(isError(missingBizName));
            assertTrue(textOf(missingBizName).contains("bizName"), textOf(missingBizName));

            CallToolResult missingParent = callTool(client, "create_domain",
                    Map.of("name", "孤儿主题域", "bizName", "mcp_domain_orphan", "parentId", 99999999));
            assertTrue(isError(missingParent));
            assertTrue(textOf(missingParent).contains("父级"), textOf(missingParent));

            long suffix = System.currentTimeMillis();
            Map<String, Object> parent = createDomainViaMcp(client, Map.of("name", "MCP父域" + suffix,
                    "bizName", "mcp_parent_" + suffix, "description", "父级描述"));
            Long parentId = ((Number) parent.get("id")).longValue();
            assertEquals(0, ((Number) parent.get("parentId")).intValue());
            assertEquals("mcp_parent_" + suffix + "/", parent.get("fullPath"));

            Map<String, Object> child = createDomainViaMcp(client, Map.of("name", "MCP子域" + suffix,
                    "bizName", "mcp_child_" + suffix, "parentId", parentId));
            assertEquals(parentId.longValue(), ((Number) child.get("parentId")).longValue());
            assertEquals("mcp_parent_" + suffix + "/mcp_child_" + suffix + "/",
                    child.get("fullPath"));
            assertNull(child.get("description"));

            Map<String, Object> webParent = webDomain(parentId);
            assertEquals("MCP父域" + suffix, webParent.get("name"));
            assertEquals("mcp_parent_" + suffix, webParent.get("bizName"));
            assertEquals("父级描述", webParent.get("description"));
            assertEquals("admin", webParent.get("createdBy"));

            Map<String, Object> webChild = webDomain(((Number) child.get("id")).longValue());
            assertEquals("MCP子域" + suffix, webChild.get("name"));
            assertEquals(parentId.longValue(), ((Number) webChild.get("parentId")).longValue());
            assertEquals("mcp_parent_" + suffix + "/mcp_child_" + suffix + "/",
                    webChild.get("fullPath"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateDomainMergesFieldsAndValidates() throws Exception {
        long suffix = System.currentTimeMillis();
        // targetParent 先于 domainA 创建，使倒序清理时依次删除子域、domainA、targetParent
        Map<String, Object> targetParentResp = apiPost("/api/semantic/domain/createDomain",
                Map.of("name", "MCP目标父域" + suffix, "bizName", "mcp_target_" + suffix));
        assertEquals(200, targetParentResp.get("code"),
                String.valueOf(targetParentResp.get("msg")));
        Long targetParentId =
                ((Number) ((Map<String, Object>) targetParentResp.get("data")).get("id"))
                        .longValue();
        cleanups.add(() -> domainService.deleteDomain(targetParentId));

        Map<String, Object> createResp = apiPost("/api/semantic/domain/createDomain", Map.of("name",
                "MCP改名域" + suffix, "bizName", "mcp_rename_" + suffix, "description", "初始描述"));
        assertEquals(200, createResp.get("code"), String.valueOf(createResp.get("msg")));
        Long domainAId =
                ((Number) ((Map<String, Object>) createResp.get("data")).get("id")).longValue();
        cleanups.add(() -> domainService.deleteDomain(domainAId));

        String token = createToken("domain-update-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // 只改名，其余字段保持原值
            CallToolResult renameResult = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "name", "MCP新名" + suffix));
            assertFalse(isError(renameResult), textOf(renameResult));
            Map<String, Object> renamed = parseObject(textOf(renameResult));
            assertEquals("MCP新名" + suffix, renamed.get("name"));
            assertEquals("mcp_rename_" + suffix, renamed.get("bizName"));
            assertEquals("初始描述", renamed.get("description"));
            assertEquals(0, ((Number) renamed.get("parentId")).intValue());
            assertEquals("mcp_rename_" + suffix + "/", renamed.get("fullPath"));

            // 只改描述，名称保持原值
            CallToolResult descResult = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "description", "更新后的描述"));
            assertFalse(isError(descResult), textOf(descResult));
            Map<String, Object> described = parseObject(textOf(descResult));
            assertEquals("MCP新名" + suffix, described.get("name"));
            assertEquals("更新后的描述", described.get("description"));

            CallToolResult listed =
                    callTool(client, "list_domains", Map.of("keyword", "mcp_rename_" + suffix));
            assertFalse(isError(listed), textOf(listed));
            List<Map<String, Object>> listedDomains = parseList(textOf(listed));
            assertEquals(1, listedDomains.size());
            assertEquals("MCP新名" + suffix, listedDomains.get(0).get("name"));
            assertEquals("更新后的描述", listedDomains.get(0).get("description"));

            // 只改英文名，fullPath 随之变化
            CallToolResult bizNameResult = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "bizName", "mcp_rename2_" + suffix));
            assertFalse(isError(bizNameResult), textOf(bizNameResult));
            Map<String, Object> bizRenamed = parseObject(textOf(bizNameResult));
            assertEquals("mcp_rename2_" + suffix, bizRenamed.get("bizName"));
            assertEquals("MCP新名" + suffix, bizRenamed.get("name"));
            assertEquals("mcp_rename2_" + suffix + "/", bizRenamed.get("fullPath"));

            CallToolResult unknownDomain =
                    callTool(client, "update_domain", Map.of("domainId", 99999999L, "name", "不存在"));
            assertTrue(isError(unknownDomain));
            assertTrue(textOf(unknownDomain).contains("不存在"), textOf(unknownDomain));

            CallToolResult selfParent = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "parentId", domainAId));
            assertTrue(isError(selfParent));
            assertTrue(textOf(selfParent).contains("自己"), textOf(selfParent));

            CallToolResult unknownParent = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "parentId", 99999999L));
            assertTrue(isError(unknownParent));
            assertTrue(textOf(unknownParent).contains("父级"), textOf(unknownParent));

            Map<String, Object> child = createDomainViaMcp(client, Map.of("name", "MCP子域" + suffix,
                    "bizName", "mcp_child_" + suffix, "parentId", domainAId));
            Long childId = ((Number) child.get("id")).longValue();

            CallToolResult cycleParent = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "parentId", childId));
            assertTrue(isError(cycleParent));
            assertTrue(textOf(cycleParent).contains("父级"), textOf(cycleParent));

            CallToolResult moveResult = callTool(client, "update_domain",
                    Map.of("domainId", domainAId, "parentId", targetParentId));
            assertFalse(isError(moveResult), textOf(moveResult));
            Map<String, Object> moved = parseObject(textOf(moveResult));
            assertEquals(targetParentId.longValue(), ((Number) moved.get("parentId")).longValue());
            assertEquals("mcp_target_" + suffix + "/mcp_rename2_" + suffix + "/",
                    moved.get("fullPath"));

            Map<String, Object> webDomain = webDomain(domainAId);
            assertEquals(targetParentId.longValue(),
                    ((Number) webDomain.get("parentId")).longValue());
            assertEquals("MCP新名" + suffix, webDomain.get("name"));
            assertEquals("更新后的描述", webDomain.get("description"));
            assertEquals("admin", webDomain.get("createdBy"));

            // 移回顶层（parentId = 0）
            CallToolResult moveToTop =
                    callTool(client, "update_domain", Map.of("domainId", domainAId, "parentId", 0));
            assertFalse(isError(moveToTop), textOf(moveToTop));
            Map<String, Object> topLevel = parseObject(textOf(moveToTop));
            assertEquals(0, ((Number) topLevel.get("parentId")).intValue());
            assertEquals("mcp_rename2_" + suffix + "/", topLevel.get("fullPath"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testListDatasetsReturnsGlobalFilteredList() throws Exception {
        // 数据集是全局资源：token 只绑定其他数据源也能看到全部数据集（含演示数据集）
        DatabaseResp otherDatabase = createTestDatabase();
        String token =
                createToken("dataset-list-token", Collections.singletonList(otherDatabase.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            CallToolResult listResult = callTool(client, "list_datasets", Map.of());
            assertFalse(isError(listResult), textOf(listResult));
            List<Map<String, Object>> datasets = parseList(textOf(listResult));
            assertFalse(datasets.isEmpty());
            for (Map<String, Object> dataset : datasets) {
                assertTrue(
                        dataset.keySet()
                                .containsAll(List.of("id", "name", "bizName", "description",
                                        "domainId", "modelIds", "status")),
                        String.valueOf(dataset.keySet()));
            }
            Map<String, Object> visitsDataset =
                    datasets.stream().filter(dataset -> "超音数数据集".equals(dataset.get("name")))
                            .findFirst().orElseThrow();
            assertFalse(longIds(visitsDataset.get("modelIds")).isEmpty());

            // keyword 命中/未命中
            CallToolResult hit = callTool(client, "list_datasets", Map.of("keyword", "超音数"));
            assertFalse(isError(hit), textOf(hit));
            assertTrue(parseList(textOf(hit)).stream()
                    .anyMatch(dataset -> "超音数数据集".equals(dataset.get("name"))));
            CallToolResult miss = callTool(client, "list_datasets",
                    Map.of("keyword", "no_such_dataset_kw_" + System.currentTimeMillis()));
            assertFalse(isError(miss), textOf(miss));
            assertTrue(parseList(textOf(miss)).isEmpty());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCreateDatasetValidatesAndPersists() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        long suffix = System.currentTimeMillis();
        ModelResp modelA = createModelForTest(database, "MCP数据集模型A" + suffix, "mcp_dsa_" + suffix);
        ModelResp modelB = createModelForTest(database, "MCP数据集模型B" + suffix, "mcp_dsb_" + suffix);
        String token =
                createToken("dataset-create-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // 负例：缺 name / 缺 domainId / 缺 configs / 空数组 / 模型 id 不存在 / 主题域不存在
            CallToolResult missingName =
                    callTool(client, "create_dataset", Map.of("domainId", 1, "dataSetModelConfigs",
                            List.of(Map.of("id", modelA.getId(), "includesAll", true))));
            assertTrue(isError(missingName));
            assertTrue(textOf(missingName).contains("name"), textOf(missingName));

            CallToolResult blankName = callTool(client, "create_dataset", Map.of("name", "   ",
                    "domainId", 1, "dataSetModelConfigs", List.of(Map.of("id", modelA.getId()))));
            assertTrue(isError(blankName));
            assertTrue(textOf(blankName).contains("name"), textOf(blankName));

            CallToolResult missingDomain =
                    callTool(client, "create_dataset", Map.of("name", "缺主题域数据集" + suffix,
                            "dataSetModelConfigs", List.of(Map.of("id", modelA.getId()))));
            assertTrue(isError(missingDomain));
            assertTrue(textOf(missingDomain).contains("domainId"), textOf(missingDomain));

            CallToolResult missingConfigs = callTool(client, "create_dataset",
                    Map.of("name", "缺配置数据集" + suffix, "domainId", 1));
            assertTrue(isError(missingConfigs));
            assertTrue(textOf(missingConfigs).contains("dataSetModelConfigs"),
                    textOf(missingConfigs));

            CallToolResult emptyConfigs = callTool(client, "create_dataset", Map.of("name",
                    "空配置数据集" + suffix, "domainId", 1, "dataSetModelConfigs", List.of()));
            assertTrue(isError(emptyConfigs));
            assertTrue(textOf(emptyConfigs).contains("dataSetModelConfigs"), textOf(emptyConfigs));

            CallToolResult unknownModel = callTool(client, "create_dataset",
                    Map.of("name", "幽灵模型数据集" + suffix, "domainId", 1, "dataSetModelConfigs",
                            List.of(Map.of("id", 99999999L, "includesAll", true))));
            assertTrue(isError(unknownModel));
            assertTrue(textOf(unknownModel).contains("模型不存在"), textOf(unknownModel));

            CallToolResult unknownDomain = callTool(client, "create_dataset",
                    Map.of("name", "幽灵域数据集" + suffix, "domainId", 99999999L, "dataSetModelConfigs",
                            List.of(Map.of("id", modelA.getId()))));
            assertTrue(isError(unknownDomain));
            assertTrue(textOf(unknownDomain).contains("主题域"), textOf(unknownDomain));

            // 正例：模型 A 全量覆盖 + 模型 B 指定指标（内置记录数）
            Map<String, Object> domain = createDomainViaMcp(client,
                    Map.of("name", "MCP数据集域" + suffix, "bizName", "mcp_ds_domain_" + suffix));
            com.tencent.supersonic.headless.api.pojo.response.DatasourceModelMetadata modelBMeta =
                    datasourceMetadataService.getMetadata(database.getId(), admin).getModels()
                            .stream().filter(model -> modelB.getId().equals(model.getId()))
                            .findFirst().orElseThrow();
            Long recordCountMetricId = modelBMeta.getMetrics().stream()
                    .filter(metric -> "record_count".equals(metric.getBizName())).findFirst()
                    .orElseThrow().getId();

            Map<String, Object> args = new LinkedHashMap<>();
            args.put("name", "MCP测试数据集" + suffix);
            args.put("bizName", "mcp_dataset_" + suffix);
            args.put("description", "由 MCP 创建的数据集");
            args.put("domainId", domain.get("id"));
            args.put("dataSetModelConfigs",
                    List.of(Map.of("id", modelA.getId(), "includesAll", true),
                            Map.of("id", modelB.getId(), "includesAll", false, "metrics",
                                    List.of(recordCountMetricId))));
            Map<String, Object> created = createDatasetViaMcp(client, args);
            Long datasetId = ((Number) created.get("id")).longValue();
            assertEquals("MCP测试数据集" + suffix, created.get("name"));
            assertEquals("mcp_dataset_" + suffix, created.get("bizName"));
            assertEquals("由 MCP 创建的数据集", created.get("description"));
            assertEquals(((Number) domain.get("id")).longValue(),
                    ((Number) created.get("domainId")).longValue());
            assertEquals(1, ((Number) created.get("status")).intValue());
            assertEquals(List.of(modelA.getId(), modelB.getId()), longIds(created.get("modelIds")));
            List<Map<String, Object>> configs =
                    (List<Map<String, Object>>) created.get("dataSetModelConfigs");
            assertEquals(2, configs.size(), String.valueOf(configs));
            Map<String, Object> configA = configs.stream().filter(
                    config -> modelA.getId().longValue() == ((Number) config.get("id")).longValue())
                    .findFirst().orElseThrow();
            assertEquals(Boolean.TRUE, configA.get("includesAll"));
            assertTrue(longIds(configA.get("dimensions")).isEmpty());
            assertTrue(longIds(configA.get("metrics")).isEmpty());
            Map<String, Object> configB = configs.stream().filter(
                    config -> modelB.getId().longValue() == ((Number) config.get("id")).longValue())
                    .findFirst().orElseThrow();
            assertEquals(Boolean.FALSE, configB.get("includesAll"));
            assertEquals(List.of(recordCountMetricId), longIds(configB.get("metrics")));

            // list_datasets 立即可见
            CallToolResult listed =
                    callTool(client, "list_datasets", Map.of("keyword", "mcp_dataset_" + suffix));
            assertFalse(isError(listed), textOf(listed));
            List<Map<String, Object>> hits = parseList(textOf(listed));
            assertEquals(1, hits.size(), String.valueOf(hits));
            assertEquals(List.of(modelA.getId(), modelB.getId()),
                    longIds(hits.get(0).get("modelIds")));

            // REST 读回（与网页端同一份真相）
            Map<String, Object> webDataset = webDataset(datasetId);
            assertEquals("MCP测试数据集" + suffix, webDataset.get("name"));
            assertEquals("mcp_dataset_" + suffix, webDataset.get("bizName"));
            assertEquals("admin", webDataset.get("createdBy"));
            Map<String, Object> webList =
                    apiGet("/api/semantic/dataSet/getDataSetList?domainId=" + domain.get("id"));
            assertEquals(200, webList.get("code"), String.valueOf(webList.get("msg")));
            List<Map<String, Object>> webDatasets = (List<Map<String, Object>>) webList.get("data");
            assertEquals(1, webDatasets.size());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateDatasetMergesFieldsAndValidates() throws Exception {
        DatabaseResp database = createTestDatabase();
        long suffix = System.currentTimeMillis();
        ModelResp modelA =
                createModelForTest(database, "MCP更新数据集模型A" + suffix, "mcp_usa_" + suffix);
        ModelResp modelB =
                createModelForTest(database, "MCP更新数据集模型B" + suffix, "mcp_usb_" + suffix);
        String token =
                createToken("dataset-update-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            Map<String, Object> domain = createDomainViaMcp(client,
                    Map.of("name", "MCP更新数据集域" + suffix, "bizName", "mcp_us_domain_" + suffix));
            Map<String, Object> created = createDatasetViaMcp(client,
                    Map.of("name", "MCP更新数据集" + suffix, "bizName", "mcp_update_ds_" + suffix,
                            "description", "初始描述", "domainId", domain.get("id"),
                            "dataSetModelConfigs",
                            List.of(Map.of("id", modelA.getId(), "includesAll", true),
                                    Map.of("id", modelB.getId(), "includesAll", true))));
            Long datasetId = ((Number) created.get("id")).longValue();

            // 只改名：其余字段保持原值
            CallToolResult renamed = callTool(client, "update_dataset",
                    Map.of("datasetId", datasetId, "name", "MCP更新数据集改名" + suffix));
            assertFalse(isError(renamed), textOf(renamed));
            Map<String, Object> renamedDataset = parseObject(textOf(renamed));
            assertEquals("MCP更新数据集改名" + suffix, renamedDataset.get("name"));
            assertEquals("mcp_update_ds_" + suffix, renamedDataset.get("bizName"));
            assertEquals("初始描述", renamedDataset.get("description"));
            assertEquals(List.of(modelA.getId(), modelB.getId()),
                    longIds(renamedDataset.get("modelIds")));

            // 只改描述：名称保持
            CallToolResult described = callTool(client, "update_dataset",
                    Map.of("datasetId", datasetId, "description", "更新后的描述"));
            assertFalse(isError(described), textOf(described));
            Map<String, Object> describedDataset = parseObject(textOf(described));
            assertEquals("MCP更新数据集改名" + suffix, describedDataset.get("name"));
            assertEquals("更新后的描述", describedDataset.get("description"));

            // 只改模型覆盖：剔除模型 B，bizName 等未传字段保持
            CallToolResult narrowed = callTool(client, "update_dataset",
                    Map.of("datasetId", datasetId, "dataSetModelConfigs",
                            List.of(Map.of("id", modelA.getId(), "includesAll", true))));
            assertFalse(isError(narrowed), textOf(narrowed));
            Map<String, Object> narrowedDataset = parseObject(textOf(narrowed));
            assertEquals(List.of(modelA.getId()), longIds(narrowedDataset.get("modelIds")));
            assertEquals("mcp_update_ds_" + suffix, narrowedDataset.get("bizName"));
            assertEquals("更新后的描述", narrowedDataset.get("description"));

            // 负例：未知 datasetId / 更新时模型 id 不存在 / 非法 includesAll
            CallToolResult unknown = callTool(client, "update_dataset",
                    Map.of("datasetId", 99999999L, "name", "不存在"));
            assertTrue(isError(unknown));
            assertTrue(textOf(unknown).contains("不存在"), textOf(unknown));

            CallToolResult unknownModel = callTool(client, "update_dataset", Map.of("datasetId",
                    datasetId, "dataSetModelConfigs", List.of(Map.of("id", 99999999L))));
            assertTrue(isError(unknownModel));
            assertTrue(textOf(unknownModel).contains("模型不存在"), textOf(unknownModel));

            CallToolResult badIncludesAll = callTool(client, "update_dataset",
                    Map.of("datasetId", datasetId, "dataSetModelConfigs",
                            List.of(Map.of("id", modelA.getId(), "includesAll", "maybe"))));
            assertTrue(isError(badIncludesAll));
            assertTrue(textOf(badIncludesAll).contains("includesAll"), textOf(badIncludesAll));

            // REST 读回合并结果
            Map<String, Object> webDataset = webDataset(datasetId);
            assertEquals("MCP更新数据集改名" + suffix, webDataset.get("name"));
            assertEquals("更新后的描述", webDataset.get("description"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDeleteDatasetRemovesDataset() throws Exception {
        DatabaseResp database = createTestDatabase();
        long suffix = System.currentTimeMillis();
        ModelResp model = createModelForTest(database, "MCP删除数据集模型" + suffix, "mcp_dsd_" + suffix);
        String token =
                createToken("dataset-delete-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            Map<String, Object> created = createDatasetViaMcp(client,
                    Map.of("name", "MCP删除数据集" + suffix, "domainId", 1, "dataSetModelConfigs",
                            List.of(Map.of("id", model.getId(), "includesAll", true))));
            Long datasetId = ((Number) created.get("id")).longValue();
            assertNotNull(webDataset(datasetId));

            CallToolResult deleted =
                    callTool(client, "delete_dataset", Map.of("datasetId", datasetId));
            assertFalse(isError(deleted), textOf(deleted));

            // list_datasets 不再返回软删除的数据集
            CallToolResult listed =
                    callTool(client, "list_datasets", Map.of("keyword", "MCP删除数据集" + suffix));
            assertFalse(isError(listed), textOf(listed));
            assertTrue(parseList(textOf(listed)).isEmpty());

            // 再次删除报不存在（软删除后不可再删/不可见）
            CallToolResult twice =
                    callTool(client, "delete_dataset", Map.of("datasetId", datasetId));
            assertTrue(isError(twice));
            assertTrue(textOf(twice).contains("不存在"), textOf(twice));

            CallToolResult unknown =
                    callTool(client, "delete_dataset", Map.of("datasetId", 99999999L));
            assertTrue(isError(unknown));
            assertTrue(textOf(unknown).contains("不存在"), textOf(unknown));
        }
    }

    /** issue #21 全链路：建模 → create_dataset → create_agent 绑 datasetId → list_agents 回读；全程无 SQL 直改。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testCreateDatasetFullChainToAgentBinding() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        long suffix = System.currentTimeMillis();
        String token = createToken("fullchain-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // ① create_model：纯 MCP 建模
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("name", "MCP全链路模型" + suffix);
            payload.put("bizName", "mcp_chain_model_" + suffix);
            payload.put("sql", "select user_name, page, 1 as pv from s2_pv_uv_statis");
            CallToolResult createdModel = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", payload));
            assertFalse(isError(createdModel), textOf(createdModel));
            Long modelId = createdId(createdModel);
            cleanups.add(
                    () -> datasourceMetadataService.deleteModel(database.getId(), modelId, admin));

            // ② get_datasource_metadata 立即可见
            Map<String, Object> metadata = readMetadata(client, database.getId(),
                    Map.of("entity", "MODEL", "modelId", modelId));
            List<Map<String, Object>> models = (List<Map<String, Object>>) metadata.get("models");
            assertEquals(1, models.size(), String.valueOf(models));

            // ③ create_dataset 覆盖该模型（chat 层按 s2_data_set 解析，建模后必须建数据集）
            Map<String, Object> dataset = createDatasetViaMcp(client,
                    Map.of("name", "MCP全链路数据集" + suffix, "bizName", "mcp_chain_ds_" + suffix,
                            "domainId", 1, "dataSetModelConfigs",
                            List.of(Map.of("id", modelId, "includesAll", true))));
            Long datasetId = ((Number) dataset.get("id")).longValue();

            // ④ list_datasets 能同时看到 demo 数据集与新建数据集
            CallToolResult listedDatasets = callTool(client, "list_datasets", Map.of());
            assertFalse(isError(listedDatasets), textOf(listedDatasets));
            List<Map<String, Object>> allDatasets = parseList(textOf(listedDatasets));
            assertTrue(allDatasets.stream().anyMatch(item -> "超音数数据集".equals(item.get("name"))));
            assertTrue(allDatasets.stream().anyMatch(
                    item -> datasetId.longValue() == ((Number) item.get("id")).longValue()));

            // ⑤ create_agent 绑定数据集 id（s2_data_set.id），list_agents 回读
            Map<String, Object> agent = createAgentViaMcp(client,
                    Map.of("name", "MCP全链路助理" + suffix, "datasetIds", List.of(datasetId)));
            assertEquals(List.of(datasetId), longIds(agent.get("dataSetIds")));
            CallToolResult listedAgents =
                    callTool(client, "list_agents", Map.of("keyword", "MCP全链路助理" + suffix));
            assertFalse(isError(listedAgents), textOf(listedAgents));
            List<Map<String, Object>> agents = parseList(textOf(listedAgents));
            assertEquals(1, agents.size());
            assertEquals(List.of(datasetId), longIds(agents.get(0).get("dataSetIds")));

            // ⑥ chat 层解析口径：模型 → 数据集映射可消费（等价于 query 上下文 modelIdToDataSetIds）
            Map<Long, List<Long>> modelIdToDataSetIds =
                    dataSetService.getModelIdToDataSetIds(List.of(datasetId), admin);
            assertTrue(modelIdToDataSetIds.containsKey(modelId),
                    String.valueOf(modelIdToDataSetIds));
            assertTrue(modelIdToDataSetIds.get(modelId).contains(datasetId));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testListAgentsKeywordAndView() throws Exception {
        String token = createToken("agent-list-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // 全量列出：能看到演示助理，字段齐备
            CallToolResult listResult = callTool(client, "list_agents", Map.of());
            assertFalse(isError(listResult), textOf(listResult));
            List<Map<String, Object>> agents = parseList(textOf(listResult));
            assertFalse(agents.isEmpty());
            for (Map<String, Object> agent : agents) {
                assertTrue(agent.keySet()
                        .containsAll(List.of("id", "name", "description", "status", "dataSetIds",
                                "admins", "viewers", "adminOrgs", "viewOrgs", "isOpen")),
                        String.valueOf(agent.keySet()));
            }
            Map<String, Object> visitsAgent = agents.stream()
                    .filter(agent -> S2VisitsDemo.AGENT_NAME.equals(agent.get("name"))).findFirst()
                    .orElseThrow();
            assertFalse(longIds(visitsAgent.get("dataSetIds")).isEmpty());
            assertEquals(List.of("tom"), visitsAgent.get("admins"));

            // keyword 命中/未命中
            CallToolResult hit =
                    callTool(client, "list_agents", Map.of("keyword", S2VisitsDemo.AGENT_NAME));
            assertFalse(isError(hit), textOf(hit));
            List<Map<String, Object>> hits = parseList(textOf(hit));
            assertEquals(1, hits.size());
            assertEquals(S2VisitsDemo.AGENT_NAME, hits.get(0).get("name"));
            CallToolResult miss = callTool(client, "list_agents",
                    Map.of("keyword", "no_such_agent_kw_" + System.currentTimeMillis()));
            assertFalse(isError(miss), textOf(miss));
            assertTrue(parseList(textOf(miss)).isEmpty());

            // VIEWER/ADMIN 视角都可用，非法视角报错
            CallToolResult adminView = callTool(client, "list_agents", Map.of("view", "ADMIN"));
            assertFalse(isError(adminView), textOf(adminView));
            assertFalse(parseList(textOf(adminView)).isEmpty());
            CallToolResult viewerView = callTool(client, "list_agents", Map.of("view", "VIEWER"));
            assertFalse(isError(viewerView), textOf(viewerView));
            CallToolResult badView = callTool(client, "list_agents", Map.of("view", "WRONG"));
            assertTrue(isError(badView));
            assertTrue(textOf(badView).contains("view"), textOf(badView));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testCreateAgentValidatesAndPersists() throws Exception {
        String token = createToken("agent-create-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            CallToolResult missingName = callTool(client, "create_agent", Map.of());
            assertTrue(isError(missingName));
            assertTrue(textOf(missingName).contains("name"), textOf(missingName));

            CallToolResult blankName = callTool(client, "create_agent", Map.of("name", "   "));
            assertTrue(isError(blankName));
            assertTrue(textOf(blankName).contains("name"), textOf(blankName));

            long suffix = System.currentTimeMillis();
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("name", "MCP创建助理" + suffix);
            args.put("description", "由 MCP 创建的测试助理");
            args.put("examples", List.of("示例问题一", "示例问题二"));
            args.put("datasetIds", List.of(1));
            args.put("chatAppConfig",
                    Map.of("MEMORY_REVIEW", Map.of("prompt", "检查回答质量", "enable", false)));
            args.put("admins", List.of("tom"));
            args.put("viewers", List.of("alice"));
            args.put("adminOrgs", List.of("org1"));
            args.put("viewOrgs", List.of("org2"));
            args.put("isOpen", 1);
            args.put("enableSearch", 0);
            args.put("enableFeedback", 1);
            Map<String, Object> created = createAgentViaMcp(client, args);
            assertNotNull(created.get("id"));
            assertEquals("MCP创建助理" + suffix, created.get("name"));
            assertEquals("由 MCP 创建的测试助理", created.get("description"));
            assertEquals(List.of("示例问题一", "示例问题二"), created.get("examples"));
            assertEquals(List.of(1L), longIds(created.get("dataSetIds")));
            assertEquals(List.of("tom"), created.get("admins"));
            assertEquals(List.of("alice"), created.get("viewers"));
            assertEquals(List.of("org1"), created.get("adminOrgs"));
            assertEquals(List.of("org2"), created.get("viewOrgs"));
            assertEquals(1, ((Number) created.get("isOpen")).intValue());
            assertEquals(0, ((Number) created.get("enableSearch")).intValue());
            assertEquals(1, ((Number) created.get("enableFeedback")).intValue());
            assertEquals(1, ((Number) created.get("status")).intValue());
            Map<String, Object> chatAppConfig = (Map<String, Object>) created.get("chatAppConfig");
            Map<String, Object> reviewApp =
                    (Map<String, Object>) chatAppConfig.get("MEMORY_REVIEW");
            assertEquals("检查回答质量", reviewApp.get("prompt"));
            assertEquals(Boolean.FALSE, reviewApp.get("enable"));

            // MCP 创建的助理在网页端 REST 列表可见（与 REST 共同一份真相）
            Map<String, Object> webAgent = webAgent(((Number) created.get("id")).intValue());
            assertEquals("MCP创建助理" + suffix, webAgent.get("name"));
            assertEquals("由 MCP 创建的测试助理", webAgent.get("description"));
            assertEquals("admin", webAgent.get("createdBy"));
            assertEquals(List.of("tom"), webAgent.get("admins"));
            assertEquals(List.of(1L), longIds(webAgent.get("dataSetIds")));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateAgentMergesFields() throws Exception {
        long suffix = System.currentTimeMillis();
        String token = createToken("agent-update-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            Map<String, Object> created = createAgentViaMcp(client,
                    Map.of("name", "MCP合并助理" + suffix, "description", "初始描述", "datasetIds",
                            List.of(1), "admins", List.of("tom"), "examples", List.of("初始示例")));
            Integer agentId = ((Number) created.get("id")).intValue();

            // 只改名：描述/绑定/管理员/示例保持原值
            CallToolResult renamed = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "name", "MCP合并助理改名" + suffix));
            assertFalse(isError(renamed), textOf(renamed));
            Map<String, Object> renamedAgent = parseObject(textOf(renamed));
            assertEquals("MCP合并助理改名" + suffix, renamedAgent.get("name"));
            assertEquals("初始描述", renamedAgent.get("description"));
            assertEquals(List.of(1L), longIds(renamedAgent.get("dataSetIds")));
            assertEquals(List.of("tom"), renamedAgent.get("admins"));
            assertEquals(List.of("初始示例"), renamedAgent.get("examples"));

            // 只改描述：名称保持
            CallToolResult described = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "description", "更新后的描述"));
            assertFalse(isError(described), textOf(described));
            Map<String, Object> describedAgent = parseObject(textOf(described));
            assertEquals("MCP合并助理改名" + suffix, describedAgent.get("name"));
            assertEquals("更新后的描述", describedAgent.get("description"));

            CallToolResult unknown =
                    callTool(client, "update_agent", Map.of("agentId", 99999999, "name", "不存在"));
            assertTrue(isError(unknown));
            assertTrue(textOf(unknown).contains("不存在"), textOf(unknown));

            // REST 读回合并结果
            Map<String, Object> webAgent = webAgent(agentId);
            assertEquals("MCP合并助理改名" + suffix, webAgent.get("name"));
            assertEquals("更新后的描述", webAgent.get("description"));
            assertEquals("admin", webAgent.get("updatedBy"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateAgentStatusAndBindDatasets() throws Exception {
        long suffix = System.currentTimeMillis();
        String token = createToken("agent-status-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            Map<String, Object> created = createAgentViaMcp(client,
                    Map.of("name", "MCP状态助理" + suffix, "datasetIds", List.of(1)));
            Integer agentId = ((Number) created.get("id")).intValue();
            assertEquals(1, ((Number) created.get("status")).intValue());

            // 下线 / 上线：status 已并入 update_agent（issue #61）
            CallToolResult offline = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "status", 0));
            assertFalse(isError(offline), textOf(offline));
            assertEquals(0, ((Number) parseObject(textOf(offline)).get("status")).intValue());
            CallToolResult online = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "status", 1));
            assertFalse(isError(online), textOf(online));
            assertEquals(1, ((Number) parseObject(textOf(online)).get("status")).intValue());

            // 未传 status 保持原值；非法 status 报错；未知 agentId 报错
            CallToolResult keepStatus = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "description", "保持上线状态"));
            assertFalse(isError(keepStatus), textOf(keepStatus));
            assertEquals(1, ((Number) parseObject(textOf(keepStatus)).get("status")).intValue());
            CallToolResult badStatus = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "status", 2));
            assertTrue(isError(badStatus));
            assertTrue(textOf(badStatus).contains("status"), textOf(badStatus));
            CallToolResult unknownStatus = callTool(client, "update_agent",
                    Map.of("agentId", 99999999, "status", 1));
            assertTrue(isError(unknownStatus));
            assertTrue(textOf(unknownStatus).contains("不存在"), textOf(unknownStatus));

            // bind 已并入 update_agent 的 datasetIds：改绑 + list 回读
            CallToolResult bound = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "datasetIds", List.of(2, 3)));
            assertFalse(isError(bound), textOf(bound));
            assertEquals(List.of(2L, 3L), longIds(parseObject(textOf(bound)).get("dataSetIds")));
            CallToolResult listed =
                    callTool(client, "list_agents", Map.of("keyword", "MCP状态助理" + suffix));
            assertFalse(isError(listed), textOf(listed));
            List<Map<String, Object>> listedAgents = parseList(textOf(listed));
            assertEquals(1, listedAgents.size());
            assertEquals(List.of(2L, 3L), longIds(listedAgents.get(0).get("dataSetIds")));

            // 空数组解绑
            CallToolResult unbound = callTool(client, "update_agent",
                    Map.of("agentId", agentId, "datasetIds", List.of()));
            assertFalse(isError(unbound), textOf(unbound));
            assertTrue(longIds(parseObject(textOf(unbound)).get("dataSetIds")).isEmpty());

            // 未知 agentId 的绑定更新报错
            CallToolResult unknownBind = callTool(client, "update_agent",
                    Map.of("agentId", 99999999, "datasetIds", List.of(1)));
            assertTrue(isError(unknownBind));
            assertTrue(textOf(unknownBind).contains("不存在"), textOf(unknownBind));

            // REST 读回绑定（解绑后为空）
            Map<String, Object> webAgent = webAgent(agentId);
            assertTrue(longIds(webAgent.get("dataSetIds")).isEmpty());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDeleteAgentRemovesAgent() throws Exception {
        long suffix = System.currentTimeMillis();
        String token = createToken("agent-delete-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            Map<String, Object> created =
                    createAgentViaMcp(client, Map.of("name", "MCP删除助理" + suffix));
            Integer agentId = ((Number) created.get("id")).intValue();
            assertNotNull(webAgent(agentId));

            CallToolResult deleted = callTool(client, "delete_agent", Map.of("agentId", agentId));
            assertFalse(isError(deleted), textOf(deleted));

            // REST 列表不再可见
            Map<String, Object> listResp = apiGet("/api/chat/agent/getAgentList");
            assertEquals(200, listResp.get("code"), String.valueOf(listResp.get("msg")));
            List<Map<String, Object>> agents = (List<Map<String, Object>>) listResp.get("data");
            assertTrue(agents.stream()
                    .noneMatch(agent -> ((Number) agent.get("id")).intValue() == agentId));

            CallToolResult unknown = callTool(client, "delete_agent", Map.of("agentId", 99999999));
            assertTrue(isError(unknown));
            assertTrue(textOf(unknown).contains("不存在"), textOf(unknown));
        }
    }

    @Test
    public void testMcpEndpointsRequireActiveToken() throws Exception {
        String token = createToken("auth-test-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));

        assertEquals(401, rawMcpStatus(null, "/mcp"));
        assertEquals(401, rawMcpStatus("mcp_not-a-real-token", "/mcp"));
        assertEquals(401, rawMcpStatus(null, "/api/mcp/sse"));
        assertEquals(401, rawMcpStatus(null, "/api/mcp/message"));
        assertEquals(401, rawMcpStatusWithHeader(token, "/mcp"));
        assertEquals(200, rawMcpStatus(token, "/mcp"));

        Map<String, Object> disable = apiPut("/api/semantic/mcpToken/update",
                Map.of("id", tokenIdOf(token), "status", 2));
        assertEquals(200, disable.get("code"), String.valueOf(disable.get("msg")));
        assertEquals(401, rawMcpStatus(token, "/mcp"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testTokenCrudMasksAndRotatesSecret() throws Exception {
        DatasourceMetadataResp metadata = demoMetadata();
        Long databaseId = metadata.getDatabaseId();
        Map<String, Object> createdData =
                createTokenData("crud-token", Collections.singletonList(databaseId));
        Long id = ((Number) createdData.get("id")).longValue();
        String plainToken = (String) createdData.get("token");
        assertNotNull(plainToken);
        assertTrue(plainToken.startsWith("mcp_"));
        assertNotEquals(plainToken, createdData.get("maskedToken"));
        assertTrue(((String) createdData.get("maskedToken")).contains("****"));
        assertEquals(Collections.singletonList(databaseId.intValue()),
                ((List<?>) createdData.get("databaseIds")).stream()
                        .map(value -> ((Number) value).intValue()).collect(Collectors.toList()));
        List<Map<String, Object>> createdDatabases =
                (List<Map<String, Object>>) createdData.get("databases");
        assertEquals(1, createdDatabases.size());
        assertEquals("S2数据库DEMO", createdDatabases.get(0).get("name"));
        assertFalse(createdData.containsKey("modelIds"));
        assertFalse(createdData.containsKey("models"));

        Map<String, Object> listed = apiGet("/api/semantic/mcpToken/list");
        List<Map<String, Object>> items = (List<Map<String, Object>>) listed.get("data");
        Map<String, Object> item =
                items.stream().filter(entry -> id.equals(((Number) entry.get("id")).longValue()))
                        .findFirst().orElseThrow();
        assertNull(item.get("token"));
        String maskedToken = (String) item.get("maskedToken");
        assertTrue(maskedToken.startsWith(plainToken.substring(0, 8)));
        assertTrue(maskedToken.endsWith(plainToken.substring(plainToken.length() - 4)));
        assertEquals(Collections.singletonList(databaseId.intValue()),
                ((List<?>) item.get("databaseIds")).stream()
                        .map(value -> ((Number) value).intValue()).collect(Collectors.toList()));
        List<Map<String, Object>> databases = (List<Map<String, Object>>) item.get("databases");
        assertFalse(databases.isEmpty());
        assertEquals(databaseId, ((Number) databases.get(0).get("id")).longValue());
        assertEquals("S2数据库DEMO", databases.get(0).get("name"));
        assertFalse(item.containsKey("modelIds"));
        assertFalse(item.containsKey("models"));

        Map<String, Object> rotated = apiPost("/api/semantic/mcpToken/" + id + "/rotate", Map.of());
        @SuppressWarnings("unchecked")
        Map<String, Object> rotatedData = (Map<String, Object>) rotated.get("data");
        String newToken = (String) rotatedData.get("token");
        assertNotEquals(plainToken, newToken);
        assertNull(mcpTokenService.resolveContext(plainToken));
        assertNotNull(mcpTokenService.resolveContext(newToken));

        assertEquals(200, apiDelete("/api/semantic/mcpToken/" + id).get("code"));
        assertNull(mcpTokenService.resolveContext(newToken));
    }

    @Test
    public void testTokenCreateRequiresNameAndAtLeastOneDatasource() throws Exception {
        Long databaseId = demoMetadata().getDatabaseId();
        int before = ((List<?>) apiGet("/api/semantic/mcpToken/list").get("data")).size();

        Map<String, Object> noName = apiPost("/api/semantic/mcpToken/create",
                Map.of("databaseIds", List.of(databaseId)));
        assertNotEquals(200, noName.get("code"));

        Map<String, Object> blankName = apiPost("/api/semantic/mcpToken/create",
                Map.of("name", "   ", "databaseIds", List.of(databaseId)));
        assertNotEquals(200, blankName.get("code"));

        Map<String, Object> noDatasource =
                apiPost("/api/semantic/mcpToken/create", Map.of("name", "no-datasource"));
        assertNotEquals(200, noDatasource.get("code"));

        Map<String, Object> emptyDatasource = apiPost("/api/semantic/mcpToken/create",
                Map.of("name", "empty-datasource", "databaseIds", List.of()));
        assertNotEquals(200, emptyDatasource.get("code"));

        int after = ((List<?>) apiGet("/api/semantic/mcpToken/list").get("data")).size();
        assertEquals(before, after);

        Map<String, Object> nonAdminList =
                apiGetAs(jwtFor("tom", 3L, 0), "/api/semantic/mcpToken/list");
        assertNotEquals(200, nonAdminList.get("code"));
    }

    @Test
    public void testUpdatingBindingTakesEffectForExistingToken() throws Exception {
        DatasourceMetadataResp metadata = demoMetadata();
        Long demoDatabaseId = metadata.getDatabaseId();
        DatabaseResp otherDatabase = createTestDatabase();
        String token =
                createToken("rebind-token", Collections.singletonList(otherDatabase.getId()));
        Long id = tokenIdOf(token);

        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            List<Map<String, Object>> datasources = listDatasources(client);
            assertEquals(1, datasources.size());
            assertEquals(otherDatabase.getId(),
                    ((Number) datasources.get(0).get("id")).longValue());
        }

        Map<String, Object> rebound = apiPut("/api/semantic/mcpToken/update",
                Map.of("id", id, "databaseIds", List.of(demoDatabaseId)));
        assertEquals(200, rebound.get("code"), String.valueOf(rebound.get("msg")));

        assertEquals(Set.of(demoDatabaseId),
                mcpTokenService.resolveContext(token).getDatabaseIds());
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            List<Map<String, Object>> datasources = listDatasources(client);
            assertEquals(1, datasources.size());
            assertEquals(demoDatabaseId, ((Number) datasources.get(0).get("id")).longValue());
        }

        Map<String, Object> clearBinding =
                apiPut("/api/semantic/mcpToken/update", Map.of("id", id, "databaseIds", List.of()));
        assertNotEquals(200, clearBinding.get("code"));
        assertEquals(Set.of(demoDatabaseId),
                mcpTokenService.resolveContext(token).getDatabaseIds());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testBothTransportsShareToolsAndScopeFiltering() throws Exception {
        DatasourceMetadataResp metadata = demoMetadata();
        Long databaseId = metadata.getDatabaseId();
        DatabaseResp otherDatabase = createTestDatabase();
        String token = createToken("transport-test-token", Collections.singletonList(databaseId));

        Map<String, Object> scopeForbiddenArgs = new LinkedHashMap<>();
        scopeForbiddenArgs.put("databaseId", otherDatabase.getId());

        List<String> toolNamesByTransport = new ArrayList<>();
        List<String> datasourceIdsByTransport = new ArrayList<>();
        List<String> metadataByTransport = new ArrayList<>();
        List<String> domainsByTransport = new ArrayList<>();
        List<String> datasetsByTransport = new ArrayList<>();
        List<String> agentsByTransport = new ArrayList<>();

        Long demoModelId = metadata.getModels().get(0).getId();

        for (McpSyncClient client : new McpSyncClient[] {streamableClient(token),
                        sseClient(token)}) {
            try (client) {
                assertNotNull(client.initialize());
                List<String> names = client.listTools().tools().stream().map(Tool::name)
                        .collect(Collectors.toList());
                assertTrue(names.containsAll(EXPECTED_TOOLS), "missing tools: " + names);
                assertTrue(Collections.disjoint(names, REMOVED_TOOLS),
                        "旧 update_*_status/bind_agent_datasets 应已删除: " + names);
                assertEquals(EXPECTED_TOOLS.size(), names.size());
                toolNamesByTransport.add(String.join(",", names));

                List<Map<String, Object>> datasourceList = listDatasources(client);
                datasourceIdsByTransport.add(String.valueOf(datasourceList));
                assertEquals(1, datasourceList.size());
                assertEquals(databaseId, ((Number) datasourceList.get(0).get("id")).longValue());

                CallToolResult metadataResult = callTool(client, "get_datasource_metadata",
                        Map.of("databaseId", databaseId));
                assertFalse(isError(metadataResult), textOf(metadataResult));
                Map<String, Object> metadataJson = parseObject(textOf(metadataResult));
                List<Map<String, Object>> models =
                        (List<Map<String, Object>>) metadataJson.get("models");
                assertEquals(metadata.getModels().size(), models.size());
                List<?> relations = (List<?>) metadataJson.get("relations");
                assertEquals(metadata.getRelations().size(), relations.size());
                metadataByTransport.add(String.join(",",
                        models.stream().map(model -> String.valueOf(model.get("id")))
                                .collect(Collectors.toList())));

                CallToolResult forbidden =
                        callTool(client, "get_datasource_metadata", scopeForbiddenArgs);
                assertTrue(isError(forbidden));
                assertTrue(textOf(forbidden).contains("未授权"));

                CallToolResult domainResult = callTool(client, "list_domains", Map.of());
                assertFalse(isError(domainResult), textOf(domainResult));
                assertFalse(parseList(textOf(domainResult)).isEmpty());
                domainsByTransport.add(textOf(domainResult));

                // 助理管理组同样在两种传输上可用且返回一致
                CallToolResult agentResult = callTool(client, "list_agents", Map.of());
                assertFalse(isError(agentResult), textOf(agentResult));
                assertFalse(parseList(textOf(agentResult)).isEmpty());
                agentsByTransport.add(textOf(agentResult));

                // 数据集组同样在两种传输上可用且返回一致
                CallToolResult datasetResult = callTool(client, "list_datasets", Map.of());
                assertFalse(isError(datasetResult), textOf(datasetResult));
                assertFalse(parseList(textOf(datasetResult)).isEmpty());
                datasetsByTransport.add(textOf(datasetResult));
            }
        }
        assertEquals(toolNamesByTransport.get(0), toolNamesByTransport.get(1));
        assertEquals(datasourceIdsByTransport.get(0), datasourceIdsByTransport.get(1));
        assertEquals(metadataByTransport.get(0), metadataByTransport.get(1));
        assertEquals(domainsByTransport.get(0), domainsByTransport.get(1));
        assertEquals(datasetsByTransport.get(0), datasetsByTransport.get(1));
        assertEquals(agentsByTransport.get(0), agentsByTransport.get(1));

        // create_domain / update_domain 在两种传输上都可用
        long suffix = System.currentTimeMillis();
        int transportIndex = 0;
        for (McpSyncClient client : new McpSyncClient[] {streamableClient(token),
                        sseClient(token)}) {
            int index = transportIndex++;
            try (client) {
                client.initialize();
                Map<String, Object> createdDomain = createDomainViaMcp(client, Map.of("name",
                        "MCP传输域" + suffix + index, "bizName", "mcp_transport_" + suffix + index));
                CallToolResult updatedDomain = callTool(client, "update_domain", Map.of("domainId",
                        createdDomain.get("id"), "description", "由传输 " + index + " 更新"));
                assertFalse(isError(updatedDomain), textOf(updatedDomain));
                assertEquals("由传输 " + index + " 更新",
                        parseObject(textOf(updatedDomain)).get("description"));

                // 助理管理组写工具同样在两种传输上可用（创建→下线→删除）
                Map<String, Object> createdAgent = createAgentViaMcp(client,
                        Map.of("name", "MCP传输助理" + suffix + index, "datasetIds", List.of(1)));
                CallToolResult offlineResult = callTool(client, "update_agent",
                        Map.of("agentId", createdAgent.get("id"), "status", 0));
                assertFalse(isError(offlineResult), textOf(offlineResult));
                assertEquals(0,
                        ((Number) parseObject(textOf(offlineResult)).get("status")).intValue());
                CallToolResult deletedAgent =
                        callTool(client, "delete_agent", Map.of("agentId", createdAgent.get("id")));
                assertFalse(isError(deletedAgent), textOf(deletedAgent));

                // 数据集组写工具同样在两种传输上可用（创建→更新→删除）
                Map<String, Object> createdDataset = createDatasetViaMcp(client,
                        Map.of("name", "MCP传输数据集" + suffix + index, "domainId", 1,
                                "dataSetModelConfigs",
                                List.of(Map.of("id", demoModelId, "includesAll", true))));
                CallToolResult renamedDataset =
                        callTool(client, "update_dataset", Map.of("datasetId",
                                createdDataset.get("id"), "description", "由传输 " + index + " 更新"));
                assertFalse(isError(renamedDataset), textOf(renamedDataset));
                assertEquals("由传输 " + index + " 更新",
                        parseObject(textOf(renamedDataset)).get("description"));
                CallToolResult deletedDataset = callTool(client, "delete_dataset",
                        Map.of("datasetId", createdDataset.get("id")));
                assertFalse(isError(deletedDataset), textOf(deletedDataset));
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testWriteToolsScopedByDatasource() throws Exception {
        DatasourceMetadataResp metadata = demoMetadata();
        Long databaseId = metadata.getDatabaseId();
        assertTrue(metadata.getModels().size() >= 2, "demo database should hold multiple models");
        Long firstModelId = metadata.getModels().get(0).getId();
        Long secondModelId = metadata.getModels().get(1).getId();
        DatabaseResp otherDatabase = createTestDatabase();
        String token = createToken("scope-test-token", Collections.singletonList(databaseId));
        String otherToken = createToken("other-scope-test-token",
                Collections.singletonList(otherDatabase.getId()));
        String originalDescription = metadata.getModels().get(1).getDescription();

        try {
            try (McpSyncClient client = streamableClient(token)) {
                client.initialize();

                // any model of a bound datasource is writable
                CallToolResult inScopeUpdate = callTool(client, "update_model",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "changes",
                                Map.of("description", "updated by mcp scope test")));
                assertFalse(isError(inScopeUpdate), textOf(inScopeUpdate));
                assertEquals("updated by mcp scope test",
                        datasourceMetadataService.getMetadata(databaseId, DataUtils.getUser())
                                .getModels().stream()
                                .filter(model -> secondModelId.equals(model.getId())).findFirst()
                                .orElseThrow().getDescription());

                // status 已并入 update_model（issue #61）：顶层 status 与 changes.status 两种写法均生效
                CallToolResult statusUpdate = callTool(client, "update_model",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "status",
                                "OFFLINE"));
                assertFalse(isError(statusUpdate), textOf(statusUpdate));
                CallToolResult statusBackOnline = callTool(client, "update_model",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "changes",
                                Map.of("description", "updated by mcp scope test", "status",
                                        "ONLINE")));
                assertFalse(isError(statusBackOnline), textOf(statusBackOnline));
                Integer modelStatusAfter = datasourceMetadataService
                        .getMetadata(databaseId, DataUtils.getUser()).getModels().stream()
                        .filter(model -> secondModelId.equals(model.getId())).findFirst()
                        .orElseThrow().getStatus();
                assertEquals(StatusEnum.ONLINE.getCode(), modelStatusAfter, "changes.status 应生效");

                // metrics and dimensions can be created under any model of the bound datasource
                long suffix = System.currentTimeMillis();
                CallToolResult createdMetric = callTool(client, "create_metric",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "payload",
                                Map.of("name", "mcp指标" + suffix, "bizName", "mcp_metric_" + suffix,
                                        "expr", "pv", "defaultAgg", "SUM")));
                assertFalse(isError(createdMetric), textOf(createdMetric));
                Long metricId = createdId(createdMetric);
                // status 已并入 update_metric（issue #61）
                CallToolResult metricStatusUpdate = callTool(client, "update_metric",
                        Map.of("databaseId", databaseId, "metricId", metricId, "status",
                                "OFFLINE"));
                assertFalse(isError(metricStatusUpdate), textOf(metricStatusUpdate));
                Integer metricStatusAfter = metricService.getMetric(metricId).getStatus();
                assertEquals(StatusEnum.OFFLINE.getCode(), metricStatusAfter,
                        "update_metric 顶层 status 应生效");
                CallToolResult deletedMetric = callTool(client, "delete_metric",
                        Map.of("databaseId", databaseId, "metricId", metricId));
                assertFalse(isError(deletedMetric), textOf(deletedMetric));

                CallToolResult createdDimension = callTool(client, "create_dimension",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "payload",
                                Map.of("name", "mcp维度" + suffix, "bizName", "mcp_dim_" + suffix,
                                        "expr", "department")));
                assertFalse(isError(createdDimension), textOf(createdDimension));
                Long dimensionId = createdId(createdDimension);
                // status 已并入 update_dimension（issue #61），changes.status 写法同样生效
                CallToolResult dimensionStatusUpdate = callTool(client, "update_dimension",
                        Map.of("databaseId", databaseId, "dimensionId", dimensionId, "changes",
                                Map.of("description", "mcp 维度描述", "status", "OFFLINE")));
                assertFalse(isError(dimensionStatusUpdate), textOf(dimensionStatusUpdate));
                assertEquals(StatusEnum.OFFLINE.getCode().intValue(),
                        dimensionStatus(dimensionId), "update_dimension changes.status 应生效");
                CallToolResult deletedDimension = callTool(client, "delete_dimension",
                        Map.of("databaseId", databaseId, "dimensionId", dimensionId));
                assertFalse(isError(deletedDimension), textOf(deletedDimension));

                // model relations between two models of the bound datasource can be maintained
                Map<String, Object> relationPayload = new LinkedHashMap<>();
                relationPayload.put("fromModelId", firstModelId);
                relationPayload.put("toModelId", secondModelId);
                relationPayload.put("joinType", "left join");
                relationPayload.put("joinConditions", Collections.singletonList(Map.of("leftField",
                        "user_name", "rightField", "user_name", "operator", "EQUALS")));
                CallToolResult createdRelation = callTool(client, "create_model_relation",
                        Map.of("databaseId", databaseId, "payload", relationPayload));
                assertFalse(isError(createdRelation), textOf(createdRelation));
                Long relationId = createdId(createdRelation);
                assertNotNull(relationId);

                Map<String, Object> relationChanges = new LinkedHashMap<>();
                relationChanges.put("id", relationId);
                relationChanges.put("joinType", "inner join");
                CallToolResult updatedRelation = callTool(client, "update_model_relation",
                        Map.of("databaseId", databaseId, "payload", relationChanges));
                assertFalse(isError(updatedRelation), textOf(updatedRelation));

                CallToolResult deletedRelation = callTool(client, "delete_model_relation",
                        Map.of("databaseId", databaseId, "relationId", relationId));
                assertFalse(isError(deletedRelation), textOf(deletedRelation));
            }

            // a token bound to another datasource cannot touch the demo datasource
            try (McpSyncClient otherClient = streamableClient(otherToken)) {
                otherClient.initialize();
                CallToolResult forbiddenUpdate = callTool(otherClient, "update_model",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "changes",
                                Map.of("description", "should be rejected")));
                assertTrue(isError(forbiddenUpdate));
                assertTrue(textOf(forbiddenUpdate).contains("未授权"));

                CallToolResult forbiddenStatus = callTool(otherClient, "update_model",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "status",
                                "OFFLINE"));
                assertTrue(isError(forbiddenStatus));
                assertTrue(textOf(forbiddenStatus).contains("未授权"));

                CallToolResult forbiddenMetadata = callTool(otherClient, "get_datasource_metadata",
                        Map.of("databaseId", databaseId));
                assertTrue(isError(forbiddenMetadata));
                assertTrue(textOf(forbiddenMetadata).contains("未授权"));

                Long demoMetricId = metadata.getModels().stream()
                        .filter(model -> model.getMetrics() != null
                                && !model.getMetrics().isEmpty())
                        .findFirst().orElseThrow().getMetrics().get(0).getId();
                CallToolResult forbiddenDeleteMetric = callTool(otherClient, "delete_metric",
                        Map.of("databaseId", databaseId, "metricId", demoMetricId));
                assertTrue(isError(forbiddenDeleteMetric));
                assertTrue(textOf(forbiddenDeleteMetric).contains("未授权"));
                assertTrue(datasourceMetadataService.getMetadata(databaseId, DataUtils.getUser())
                        .getModels().stream().flatMap(model -> model.getMetrics().stream())
                        .anyMatch(metric -> demoMetricId.equals(metric.getId())));
            }
        } finally {
            Map<String, Object> revert = new LinkedHashMap<>();
            revert.put("description", originalDescription == null ? "" : originalDescription);
            try {
                datasourceMetadataService.updateModel(databaseId, secondModelId, revert,
                        DataUtils.getUser());
            } catch (Exception ignored) {
                // best effort restore
            }
        }
    }

    @Test
    public void testTableSchemaSyncRequiresEditPermission() throws Exception {
        User admin = DataUtils.getUser();
        DatabaseReq req = new DatabaseReq();
        req.setName("mcp-viewer-test-" + System.currentTimeMillis());
        req.setType("H2");
        req.setUrl(dataSourceProperties.getUrl());
        req.setUsername(dataSourceProperties.getUsername());
        req.setPassword(dataSourceProperties.getPassword());
        req.setDescription("mcp viewer permission test");
        req.setViewers(Collections.singletonList("tom"));
        DatabaseResp database = databaseService.createOrUpdateDatabase(req, admin);
        cleanups.add(() -> databaseService.deleteDatabase(database.getId(), admin));

        String tomJwt = jwtFor("tom", 3L, 0);
        Map<String, Object> syncBody = new LinkedHashMap<>();
        syncBody.put("databaseId", database.getId());
        syncBody.put("catalog", "");
        syncBody.put("db", "semantic");
        syncBody.put("tables", List.of("s2_pv_uv_statis"));
        Map<String, Object> syncResp =
                apiPostAs(tomJwt, "/api/semantic/datasourceSchema/sync", syncBody);
        assertNotEquals(200, syncResp.get("code"));
        assertTrue(String.valueOf(syncResp.get("msg")).contains("权限"));

        assertEquals(200,
                apiGetAs(tomJwt,
                        "/api/semantic/datasourceSchema/list?databaseId=" + database.getId())
                                .get("code"));
    }

    @Test
    public void testTableSchemaSyncAndMcpTools() throws Exception {
        User admin = DataUtils.getUser();
        DatabaseResp database = createTestDatabase();
        Map<String, Object> modelPayload = new LinkedHashMap<>();
        modelPayload.put("name", "mcp_sync_model_" + System.currentTimeMillis());
        modelPayload.put("bizName", "mcp_sync_model_" + System.currentTimeMillis());
        modelPayload.put("sql", "select * from s2_pv_uv_statis");
        com.tencent.supersonic.headless.api.pojo.response.ModelResp model =
                datasourceMetadataService.createModel(database.getId(), modelPayload, admin);
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), model.getId(),
                admin));
        String token =
                createToken("table-schema-token", Collections.singletonList(database.getId()));
        String demoToken = createToken("table-schema-demo-token",
                Collections.singletonList(demoMetadata().getDatabaseId()));

        String tableName = "mcp_sync_table";
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop table if exists " + tableName);
            statement.execute("create table " + tableName
                    + " (id int comment '主键', name varchar(64) comment '名称')");
        }

        Map<String, Object> syncBody = new LinkedHashMap<>();
        syncBody.put("databaseId", database.getId());
        syncBody.put("catalog", "");
        syncBody.put("db", "semantic");
        syncBody.put("tables", List.of(tableName, "s2_pv_uv_statis"));
        Map<String, Object> syncResp = apiPost("/api/semantic/datasourceSchema/sync", syncBody);
        assertEquals(200, syncResp.get("code"), String.valueOf(syncResp.get("msg")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> synced = (List<Map<String, Object>>) syncResp.get("data");
        assertEquals(2, synced.size());

        Map<String, Object> listResp =
                apiGet("/api/semantic/datasourceSchema/list?databaseId=" + database.getId());
        assertEquals(200, listResp.get("code"), String.valueOf(listResp.get("msg")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> listed = (List<Map<String, Object>>) listResp.get("data");
        assertEquals(2, listed.size());
        Map<String, Object> tableSummary =
                listed.stream().filter(entry -> tableName.equals(entry.get("tableName")))
                        .findFirst().orElseThrow();
        assertEquals(2, ((Number) tableSummary.get("columnCount")).intValue());

        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            CallToolResult schemas = callTool(client, "list_table_schemas", Map.of());
            assertFalse(isError(schemas), textOf(schemas));
            List<Map<String, Object>> schemaList = objectMapper.readValue(textOf(schemas),
                    new TypeReference<List<Map<String, Object>>>() {});
            assertEquals(2, schemaList.size());
            assertTrue(schemaList.stream()
                    .anyMatch(entry -> tableName.equals(entry.get("tableName"))));

            CallToolResult detail = callTool(client, "get_table_schema",
                    Map.of("databaseId", database.getId(), "db", "semantic", "table", tableName));
            assertFalse(isError(detail), textOf(detail));
            Map<String, Object> detailJson = objectMapper.readValue(textOf(detail),
                    new TypeReference<Map<String, Object>>() {});
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> columns =
                    (List<Map<String, Object>>) detailJson.get("columns");
            assertEquals(2, columns.size());
            assertTrue(columns.stream().anyMatch(column -> "id".equals(column.get("columnName"))));
            assertTrue(columns.stream().anyMatch(column -> "主键".equals(column.get("comment"))));

            CallToolResult missing = callTool(client, "get_table_schema", Map.of("databaseId",
                    database.getId(), "db", "semantic", "table", "not_synced_table"));
            assertTrue(isError(missing));
            assertTrue(textOf(missing).contains("同步"));

            // keyword filter and scoped visibility
            CallToolResult filtered =
                    callTool(client, "list_table_schemas", Map.of("keyword", "pv_uv"));
            List<Map<String, Object>> filteredList = objectMapper.readValue(textOf(filtered),
                    new TypeReference<List<Map<String, Object>>>() {});
            assertEquals(1, filteredList.size());
        }

        try (McpSyncClient demoClient = streamableClient(demoToken)) {
            demoClient.initialize();
            CallToolResult scoped = callTool(demoClient, "list_table_schemas", Map.of());
            List<Map<String, Object>> scopedList = objectMapper.readValue(textOf(scoped),
                    new TypeReference<List<Map<String, Object>>>() {});
            assertTrue(scopedList.stream()
                    .noneMatch(entry -> tableName.equals(entry.get("tableName"))));
            CallToolResult forbidden = callTool(demoClient, "get_table_schema",
                    Map.of("databaseId", database.getId(), "db", "semantic", "table", tableName));
            assertTrue(isError(forbidden));
            assertTrue(textOf(forbidden).contains("未授权"));
        }

        // re-sync overwrites with the latest columns
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("alter table " + tableName + " add column extra_col int");
        }
        Map<String, Object> resyncBody = new LinkedHashMap<>();
        resyncBody.put("databaseId", database.getId());
        resyncBody.put("catalog", "");
        resyncBody.put("db", "semantic");
        resyncBody.put("tables", List.of(tableName));
        assertEquals(200, apiPost("/api/semantic/datasourceSchema/sync", resyncBody).get("code"));
        Map<String, Object> afterResync =
                apiGet("/api/semantic/datasourceSchema/list?databaseId=" + database.getId());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> afterResyncList =
                (List<Map<String, Object>>) afterResync.get("data");
        Map<String, Object> refreshed =
                afterResyncList.stream().filter(entry -> tableName.equals(entry.get("tableName")))
                        .findFirst().orElseThrow();
        assertEquals(3, ((Number) refreshed.get("columnCount")).intValue());

        // table not existing on the datasource fails with a readable message
        Map<String, Object> missingTableBody = new LinkedHashMap<>();
        missingTableBody.put("databaseId", database.getId());
        missingTableBody.put("catalog", "");
        missingTableBody.put("db", "semantic");
        missingTableBody.put("tables", List.of("table_that_does_not_exist"));
        Map<String, Object> missingResp =
                apiPost("/api/semantic/datasourceSchema/sync", missingTableBody);
        assertNotEquals(200, missingResp.get("code"));
        assertTrue(String.valueOf(missingResp.get("msg")).contains("table_that_does_not_exist"));

        // delete one synced table
        Long syncedId = ((Number) tableSummary.get("id")).longValue();
        assertEquals(200, apiDelete("/api/semantic/datasourceSchema/" + syncedId).get("code"));
        Map<String, Object> afterDelete =
                apiGet("/api/semantic/datasourceSchema/list?databaseId=" + database.getId());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> afterDeleteList =
                (List<Map<String, Object>>) afterDelete.get("data");
        assertEquals(1, afterDeleteList.size());

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop table if exists " + tableName);
        }
    }

    private Map<String, Object> readMetadata(McpSyncClient client, Long databaseId,
            Map<String, Object> extraArgs) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("databaseId", databaseId);
        args.putAll(extraArgs);
        CallToolResult result = callTool(client, "get_datasource_metadata", args);
        assertFalse(isError(result), textOf(result));
        return parseObject(textOf(result));
    }

    /** 缺陷①：create_model 的 modelDetail.metrics 传了就必须落库，不再静默丢弃。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testCreateModelPersistsMetricsFromPayload() throws Exception {
        DatabaseResp database = createTestDatabase();
        String token =
                createToken("model-metrics-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            long suffix = System.currentTimeMillis();
            Map<String, Object> modelDetail = new LinkedHashMap<>();
            modelDetail.put("queryType", "sql_query");
            modelDetail.put("sqlQuery", "select user_name, page, 1 as pv from s2_pv_uv_statis");
            modelDetail.put("dimensions",
                    List.of(Map.of("name", "用户名", "bizName", "user_name", "expr", "user_name",
                            "type", "categorical", "isCreateDimension", 1),
                            Map.of("name", "页面", "bizName", "page", "expr", "page", "type",
                                    "categorical", "isCreateDimension", 1)));
            modelDetail.put("metrics",
                    List.of(Map.of("name", "访问次数" + suffix, "bizName", "mcp_pv_total_" + suffix,
                            "expr", "pv", "agg", "SUM", "description", "built via create_model")));
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("name", "MCP指标模型" + suffix);
            payload.put("bizName", "mcp_metric_model_" + suffix);
            payload.put("description", "created via mcp create_model with metrics");
            payload.put("modelDetail", modelDetail);
            CallToolResult created = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", payload));
            assertFalse(isError(created), textOf(created));
            Long modelId = createdId(created);
            cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelId,
                    DataUtils.getUser()));

            // 创建后 get_datasource_metadata(modelId) 立即可见 dimensions + metrics
            Map<String, Object> metadata = readMetadata(client, database.getId(),
                    Map.of("entity", "MODEL", "modelId", modelId));
            List<Map<String, Object>> models = (List<Map<String, Object>>) metadata.get("models");
            assertEquals(1, models.size(), String.valueOf(models));
            Map<String, Object> model = models.get(0);
            assertEquals(2, ((Number) model.get("dimensionCount")).intValue());
            // payload 指标 1 个 + create_model 内置「记录数」指标 1 个 = 2
            assertEquals(2, ((Number) model.get("metricCount")).intValue());
            List<Map<String, Object>> metrics = (List<Map<String, Object>>) model.get("metrics");
            assertEquals(2, metrics.size(), String.valueOf(metrics));
            // payload 指标已落库
            Map<String, Object> payloadMetric =
                    findByField(metrics, "bizName", "mcp_pv_total_" + suffix);
            assertNotNull(payloadMetric, String.valueOf(metrics));
            // 内置记录数指标与 payload metrics 并存
            Map<String, Object> recordCount = findByField(metrics, "bizName", "record_count");
            assertNotNull(recordCount, String.valueOf(metrics));
            assertEquals("记录数", recordCount.get("name"));
            assertEquals("count(1)", recordCount.get("expr"));
            List<Map<String, Object>> dimensions =
                    (List<Map<String, Object>>) model.get("dimensions");
            assertTrue(
                    dimensions.stream().anyMatch(item -> "user_name".equals(item.get("bizName"))));
            assertTrue(dimensions.stream().anyMatch(item -> "page".equals(item.get("bizName"))));

            // 落库的指标走 create_metric 同一条服务路径：expr 与聚合函数保持传入值
            MetricResp storedMetric =
                    metricService.getMetric(((Number) payloadMetric.get("id")).longValue());
            assertNotNull(storedMetric);
            assertEquals("pv", storedMetric.getExpr());
            assertEquals("SUM",
                    storedMetric.getMetricDefineByMeasureParams().getMeasures().get(0).getAgg());
        }
    }

    /** 缺陷⑤：create_model 对未知/废弃顶层字段返回明确参数错误，不再静默忽略。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testCreateModelRejectsUnknownPayloadFields() throws Exception {
        DatabaseResp database = createTestDatabase();
        String token = createToken("model-unknown-field-token",
                Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            long suffix = System.currentTimeMillis();
            String bizName = "mcp_unknown_field_model_" + suffix;

            // 顶层 semanticColumns 是未文档化字段，必须报错而不是静默忽略
            Map<String, Object> badPayload = new LinkedHashMap<>();
            badPayload.put("name", "MCP未知字段模型" + suffix);
            badPayload.put("bizName", bizName);
            badPayload.put("modelDetail", Map.of("queryType", "sql_query", "sqlQuery",
                    "select user_name from s2_pv_uv_statis"));
            badPayload.put("semanticColumns", List.of(Map.of("columnName", "user_name")));
            CallToolResult rejected = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", badPayload));
            assertTrue(isError(rejected), textOf(rejected));
            assertTrue(textOf(rejected).contains("semanticColumns"), textOf(rejected));
            assertTrue(textOf(rejected).contains("未知"), textOf(rejected));

            // 顶层 metrics 同样是错误形状（metrics 应在 modelDetail 内），必须报错提示正确形状
            Map<String, Object> misplaced = new LinkedHashMap<>();
            misplaced.put("name", "MCP错位指标模型" + suffix);
            misplaced.put("bizName", bizName + "_b");
            misplaced.put("modelDetail", Map.of("queryType", "sql_query", "sqlQuery",
                    "select user_name from s2_pv_uv_statis"));
            misplaced.put("metrics", List.of(Map.of("bizName", "mcp_wrong_place")));
            CallToolResult rejectedMisplaced = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", misplaced));
            assertTrue(isError(rejectedMisplaced), textOf(rejectedMisplaced));
            assertTrue(textOf(rejectedMisplaced).contains("metrics"), textOf(rejectedMisplaced));

            // 两次被拒调用都不应留下半成品模型
            Map<String, Object> metadata =
                    readMetadata(client, database.getId(), Map.of("keyword", bizName));
            List<Map<String, Object>> models = (List<Map<String, Object>>) metadata.get("models");
            assertTrue(models.isEmpty(), String.valueOf(models));
        }
    }

    /** 缺陷②：create_metric 不传 domainId 自动继承所属模型的 domainId，创建后立即可见。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testCreateMetricInheritsDomainIdAndImmediatelyVisible() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        long suffix = System.currentTimeMillis();
        ModelResp model =
                datasourceMetadataService.createModel(database.getId(),
                        Map.of("name", "MCP游离指标模型" + suffix, "bizName", "mcp_float_model_" + suffix,
                                "sql", "select user_name, page, 1 as pv from s2_pv_uv_statis"),
                        admin);
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), model.getId(),
                admin));
        assertNotNull(model.getDomainId());

        String token =
                createToken("float-metric-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            CallToolResult createdMetric = callTool(client, "create_metric",
                    Map.of("databaseId", database.getId(), "modelId", model.getId(), "payload",
                            Map.of("name", "游离指标" + suffix, "bizName", "mcp_float_metric_" + suffix,
                                    "expr", "pv", "defaultAgg", "SUM")));
            assertFalse(isError(createdMetric), textOf(createdMetric));
            Long metricId = createdId(createdMetric);

            // 继承了所属模型的 domain（s2_metric 不落 domain 列，读取侧从所属模型推导）
            MetricResp stored = metricService
                    .getMetrics(new com.tencent.supersonic.headless.api.pojo.MetaFilter(
                            List.of(model.getId())))
                    .stream().filter(item -> metricId.equals(item.getId())).findFirst()
                    .orElseThrow();
            assertEquals(model.getDomainId(), stored.getDomainId());

            // get_datasource_metadata(modelId 维度) 立即可见，读后写一致
            // （自动构建会额外生成默认 pv 指标，这里只断言新指标立即可见）
            Map<String, Object> metadata = readMetadata(client, database.getId(),
                    Map.of("entity", "METRIC", "modelId", model.getId()));
            List<Map<String, Object>> metrics = (List<Map<String, Object>>) metadata.get("metrics");
            Map<String, Object> created = metrics.stream()
                    .filter(item -> ("mcp_float_metric_" + suffix).equals(item.get("bizName")))
                    .findFirst().orElseThrow();
            assertEquals(model.getId().longValue(), ((Number) created.get("modelId")).longValue());
        }
    }

    /** 缺陷③：get_datasource_metadata 的 keyword/name/entity/modelId 过滤真实生效。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testDatasourceMetadataFiltersActuallyFilter() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        long suffix = System.currentTimeMillis();
        String prefix = "mcp_fil_" + suffix;
        ModelResp modelA =
                datasourceMetadataService.createModel(
                        database.getId(), Map.of("name", "过滤模型A" + suffix, "bizName", prefix + "_a",
                                "sql", "select user_name, page, 1 as pv from s2_pv_uv_statis"),
                        admin);
        ModelResp modelB = datasourceMetadataService.createModel(
                database.getId(), Map
                        .of("name", "过滤模型B" + suffix, "bizName", prefix + "_b", "description",
                                "BrandAlpha Dashboard", "modelDetail",
                                Map.of("queryType", "sql_query", "sqlQuery",
                                        "select user_name, page, 1 as pv from s2_pv_uv_statis")),
                admin);
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelA.getId(),
                admin));
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelB.getId(),
                admin));

        MetricResp metric = datasourceMetadataService.createMetric(database.getId(), modelA.getId(),
                Map.of("name", "过滤指标" + suffix, "bizName", "mcp_fil_metric_" + suffix, "expr", "pv",
                        "defaultAgg", "SUM", "description", "BrandAlpha Metric"),
                admin);
        cleanups.add(() -> {
            try {
                datasourceMetadataService.deleteMetric(database.getId(), metric.getId(), admin);
            } catch (Exception ignored) {
                // best effort cleanup
            }
        });

        datasourceMetadataService.createRelation(
                database.getId(), Map.of("fromModelId", modelA.getId(), "toModelId", modelB.getId(),
                        "joinType", "left join", "joinConditions", List.of(Map.of("leftField",
                                "user_name", "rightField", "user_name", "operator", "EQUALS"))),
                admin);

        String token =
                createToken("metadata-filter-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // keyword 按模型 bizName 精确过滤（此前返回的是不相关模型）
            Map<String, Object> byModelBiz =
                    readMetadata(client, database.getId(), Map.of("keyword", prefix + "_b"));
            List<Map<String, Object>> models = (List<Map<String, Object>>) byModelBiz.get("models");
            assertEquals(1, models.size(), String.valueOf(models));
            assertEquals(prefix + "_b", models.get(0).get("bizName"));
            // 关系只保留两端都在命中集合内的：仅命中 B 时 A-B 关系被过滤掉
            assertTrue(((List<?>) byModelBiz.get("relations")).isEmpty());

            // keyword 同时命中两个模型时关系保留
            Map<String, Object> byCommonPrefix =
                    readMetadata(client, database.getId(), Map.of("keyword", prefix));
            assertEquals(2, ((List<Map<String, Object>>) byCommonPrefix.get("models")).size());
            assertEquals(1, ((List<?>) byCommonPrefix.get("relations")).size());

            // keyword 大小写不敏感子串匹配 description
            Map<String, Object> byDescription =
                    readMetadata(client, database.getId(), Map.of("keyword", "brandalpha"));
            models = (List<Map<String, Object>>) byDescription.get("models");
            assertEquals(1, models.size(), String.valueOf(models));
            assertEquals(prefix + "_b", models.get(0).get("bizName"));

            // 无匹配返回空集合而不是不相关结果
            Map<String, Object> noMatch = readMetadata(client, database.getId(),
                    Map.of("keyword", "mcp_no_such_keyword_" + suffix));
            assertTrue(((List<?>) noMatch.get("models")).isEmpty());
            assertTrue(((List<?>) noMatch.get("relations")).isEmpty());

            // modelId 未传 entity 时同样生效
            Map<String, Object> byModelId =
                    readMetadata(client, database.getId(), Map.of("modelId", modelA.getId()));
            models = (List<Map<String, Object>>) byModelId.get("models");
            assertEquals(1, models.size());
            assertEquals(modelA.getId().longValue(),
                    ((Number) models.get(0).get("id")).longValue());

            // entity=MODEL + name 组合
            Map<String, Object> byName = readMetadata(client, database.getId(),
                    Map.of("entity", "MODEL", "name", "过滤模型A" + suffix));
            models = (List<Map<String, Object>>) byName.get("models");
            assertEquals(1, models.size());
            assertEquals(prefix + "_a", models.get(0).get("bizName"));

            // entity=METRIC + modelId + keyword 组合
            Map<String, Object> metricHit = readMetadata(client, database.getId(), Map.of("entity",
                    "METRIC", "modelId", modelA.getId(), "keyword", "mcp_fil_metric_" + suffix));
            List<Map<String, Object>> metrics =
                    (List<Map<String, Object>>) metricHit.get("metrics");
            assertEquals(1, metrics.size(), String.valueOf(metrics));
            assertEquals("mcp_fil_metric_" + suffix, metrics.get(0).get("bizName"));

            // entity=METRIC + keyword 命中 description，大小写不敏感
            Map<String, Object> metricByDesc = readMetadata(client, database.getId(),
                    Map.of("entity", "METRIC", "keyword", "brandalpha metric"));
            metrics = (List<Map<String, Object>>) metricByDesc.get("metrics");
            assertEquals(1, metrics.size(), String.valueOf(metrics));

            // entity=METRIC + keyword 无匹配返回空集合
            Map<String, Object> metricMiss = readMetadata(client, database.getId(),
                    Map.of("entity", "METRIC", "keyword", "mcp_no_such_metric_" + suffix));
            assertTrue(((List<?>) metricMiss.get("metrics")).isEmpty());

            // entity 值非法时返回明确参数错误
            CallToolResult badEntity = callTool(client, "get_datasource_metadata",
                    Map.of("databaseId", database.getId(), "entity", "NOT_AN_ENTITY"));
            assertTrue(isError(badEntity), textOf(badEntity));
            assertTrue(textOf(badEntity).contains("entity"), textOf(badEntity));
        }
    }

    /** issue #23：create_model_relation 落库前校验并规范化 joinType/joinConditions。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testCreateModelRelationNormalizesJoinShape() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        long suffix = System.currentTimeMillis();
        ModelResp modelA =
                datasourceMetadataService.createModel(database.getId(),
                        Map.of("name", "关系模型A" + suffix, "bizName", "mcp_rela_" + suffix + "_a",
                                "sql", "select user_name, page, 1 as pv from s2_pv_uv_statis"),
                        admin);
        ModelResp modelB =
                datasourceMetadataService.createModel(database.getId(),
                        Map.of("name", "关系模型B" + suffix, "bizName", "mcp_rela_" + suffix + "_b",
                                "sql", "select user_name, page, 1 as pv from s2_pv_uv_statis"),
                        admin);
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelA.getId(),
                admin));
        cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelB.getId(),
                admin));

        String token =
                createToken("relation-shape-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // joinType 简写归一 + 缺 operator 补 "="，落库即规范形状（可被语义图读回）
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("fromModelId", modelA.getId());
            payload.put("toModelId", modelB.getId());
            payload.put("joinType", "left");
            payload.put("joinConditions",
                    List.of(Map.of("leftField", "user_name", "rightField", "user_name")));
            CallToolResult created = callTool(client, "create_model_relation",
                    Map.of("databaseId", database.getId(), "payload", payload));
            assertFalse(isError(created), textOf(created));
            Long relationId = createdId(created);

            DatasourceRelationMetadata persisted =
                    findPersistedRelation(database.getId(), relationId);
            assertEquals("left join", persisted.getJoinType());
            assertEquals(1, persisted.getJoinConditions().size());
            assertEquals(FilterOperatorEnum.EQUALS,
                    persisted.getJoinConditions().get(0).getOperator());
            assertEquals("user_name", persisted.getJoinConditions().get(0).getLeftField());

            // operator 传 "=" 符号同样归一为 EQUALS；joinType 大小写/多空格也归一
            Map<String, Object> symbolPayload = new LinkedHashMap<>();
            symbolPayload.put("fromModelId", modelB.getId());
            symbolPayload.put("toModelId", modelA.getId());
            symbolPayload.put("joinType", "INNER   JOIN");
            symbolPayload.put("joinConditions", List.of(
                    Map.of("leftField", "user_name", "rightField", "user_name", "operator", "=")));
            CallToolResult symbolCreated = callTool(client, "create_model_relation",
                    Map.of("databaseId", database.getId(), "payload", symbolPayload));
            assertFalse(isError(symbolCreated), textOf(symbolCreated));
            DatasourceRelationMetadata symbolPersisted =
                    findPersistedRelation(database.getId(), createdId(symbolCreated));
            assertEquals("inner join", symbolPersisted.getJoinType());
            assertEquals(FilterOperatorEnum.EQUALS,
                    symbolPersisted.getJoinConditions().get(0).getOperator());

            // 非法 joinType 明确报错
            CallToolResult badJoinType = callTool(client, "create_model_relation", Map.of(
                    "databaseId", database.getId(), "payload",
                    Map.of("fromModelId", modelA.getId(), "toModelId", modelB.getId(), "joinType",
                            "cross join", "joinConditions",
                            List.of(Map.of("leftField", "user_name", "rightField", "user_name")))));
            assertTrue(isError(badJoinType), textOf(badJoinType));
            assertTrue(textOf(badJoinType).contains("joinType"), textOf(badJoinType));

            // joinConditions 空数组报错
            CallToolResult emptyConditions = callTool(client, "create_model_relation",
                    Map.of("databaseId", database.getId(), "payload",
                            Map.of("fromModelId", modelA.getId(), "toModelId", modelB.getId(),
                                    "joinType", "left join", "joinConditions", List.of())));
            assertTrue(isError(emptyConditions), textOf(emptyConditions));
            assertTrue(textOf(emptyConditions).contains("joinConditions"), textOf(emptyConditions));

            // joinConditions 元素缺 rightField 报错
            CallToolResult missingField = callTool(client, "create_model_relation",
                    Map.of("databaseId", database.getId(), "payload",
                            Map.of("fromModelId", modelA.getId(), "toModelId", modelB.getId(),
                                    "joinType", "left join", "joinConditions",
                                    List.of(Map.of("leftField", "user_name")))));
            assertTrue(isError(missingField), textOf(missingField));
            assertTrue(textOf(missingField).contains("rightField"), textOf(missingField));

            // 关联字段不存在于对应模型报错
            CallToolResult unknownField = callTool(client, "create_model_relation", Map.of(
                    "databaseId", database.getId(), "payload",
                    Map.of("fromModelId", modelA.getId(), "toModelId", modelB.getId(), "joinType",
                            "left join", "joinConditions", List.of(Map.of("leftField",
                                    "no_such_field", "rightField", "user_name")))));
            assertTrue(isError(unknownField), textOf(unknownField));
            assertTrue(textOf(unknownField).contains("no_such_field"), textOf(unknownField));

            // from/to 模型不存在（或不属于该数据源）报错
            CallToolResult unknownModel = callTool(client, "create_model_relation", Map.of(
                    "databaseId", database.getId(), "payload",
                    Map.of("fromModelId", 999999999L, "toModelId", modelB.getId(), "joinType",
                            "left join", "joinConditions",
                            List.of(Map.of("leftField", "user_name", "rightField", "user_name")))));
            assertTrue(isError(unknownModel), textOf(unknownModel));
            assertTrue(textOf(unknownModel).contains("fromModel"), textOf(unknownModel));

            // update_model_relation 同样归一：joinType 简写 inner → inner join 落库
            Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("id", relationId);
            changes.put("joinType", "inner");
            CallToolResult updated = callTool(client, "update_model_relation",
                    Map.of("databaseId", database.getId(), "payload", changes));
            assertFalse(isError(updated), textOf(updated));
            assertEquals("inner join",
                    findPersistedRelation(database.getId(), relationId).getJoinType());
        }
    }

    private DatasourceRelationMetadata findPersistedRelation(Long databaseId, Long relationId) {
        return datasourceMetadataService.getMetadata(databaseId, DataUtils.getUser()).getRelations()
                .stream().filter(rela -> relationId.equals(rela.getId())).findFirst().orElseThrow(
                        () -> new IllegalStateException("relation not persisted: " + relationId));
    }

    /** 缺陷④：preview_model_build 返回的 semanticColumns 每列只出现一次。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testPreviewModelBuildReturnsEachColumnOnce() throws Exception {
        DatabaseResp database = createTestDatabase();
        String token =
                createToken("preview-unique-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // 构造同一列重复出现的输入（对应实测中数据库元数据/SQL 返回重复列的场景）
            Map<String, Object> payload = Map.of("dbSchemas",
                    List.of(Map.of("table", "mcp_dup_preview_table", "dbColumns",
                            List.of(Map.of("columnName", "user_name", "dataType", "varchar"),
                                    Map.of("columnName", "user_name", "dataType", "varchar"),
                                    Map.of("columnName", "pv", "dataType", "int")))));
            CallToolResult preview = callTool(client, "preview_model_build",
                    Map.of("databaseId", database.getId(), "payload", payload));
            assertFalse(isError(preview), textOf(preview));
            Map<String, Object> previewJson = parseObject(textOf(preview));
            // #16 信封契约：表级结果在 models 键下，其余 payload 字段原样回显
            Map<String, Object> previewModels = (Map<String, Object>) previewJson.get("models");
            assertNotNull(previewModels, String.valueOf(previewJson));
            Map<String, Object> schema =
                    (Map<String, Object>) previewModels.get("mcp_dup_preview_table");
            assertNotNull(schema, String.valueOf(previewModels));
            List<Map<String, Object>> semanticColumns =
                    (List<Map<String, Object>>) schema.get("semanticColumns");
            assertEquals(2, semanticColumns.size(), String.valueOf(semanticColumns));
            List<String> names =
                    semanticColumns.stream().map(column -> String.valueOf(column.get("columnName")))
                            .collect(Collectors.toList());
            assertEquals(List.of("user_name", "pv"), names);

            // 正常 SQL 预览的每列同样只出现一次
            Map<String, Object> sqlPayload =
                    Map.of("sql", "select user_name, page, 1 as pv from s2_pv_uv_statis");
            CallToolResult sqlPreview = callTool(client, "preview_model_build",
                    Map.of("databaseId", database.getId(), "payload", sqlPayload));
            assertFalse(isError(sqlPreview), textOf(sqlPreview));
            Map<String, Object> sqlPreviewJson = parseObject(textOf(sqlPreview));
            Map<String, Object> sqlPreviewModels =
                    (Map<String, Object>) sqlPreviewJson.get("models");
            assertNotNull(sqlPreviewModels, String.valueOf(sqlPreviewJson));
            assertEquals(1, sqlPreviewModels.size(), String.valueOf(sqlPreviewModels));
            Map<String, Object> sqlSchema =
                    (Map<String, Object>) sqlPreviewModels.values().iterator().next();
            List<Map<String, Object>> sqlColumns =
                    (List<Map<String, Object>>) sqlSchema.get("semanticColumns");
            List<String> sqlNames =
                    sqlColumns.stream().map(column -> String.valueOf(column.get("columnName")))
                            .collect(Collectors.toList());
            assertEquals(sqlNames.size(), new java.util.HashSet<>(sqlNames).size(),
                    String.valueOf(sqlNames));
            assertTrue(sqlNames.containsAll(List.of("user_name", "page", "pv")),
                    String.valueOf(sqlNames));
        }
    }

    private void createQualityTable(String tableName) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop table if exists " + tableName);
            statement.execute("create table " + tableName + " (id bigint comment '主键', "
                    + "agent_id bigint comment '代理ID', " + "user_name varchar(64) comment '用户', "
                    + "created_at timestamp comment '创建时间', " + "ts timestamp comment '时间戳', "
                    + "content clob comment '内容', " + "latency int comment '延迟', "
                    + "amount decimal(10,2) comment '金额')");
        }
    }

    private Map<String, Object> findByField(List<Map<String, Object>> items, String key,
            Object value) {
        for (Map<String, Object> item : items) {
            if (value.equals(item.get(key))) {
                return item;
            }
        }
        return null;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testAutoBuildClassificationAndRoundTripCreate() throws Exception {
        DatabaseResp database = createTestDatabase();
        String tableName = "mcp_quality_" + System.currentTimeMillis();
        createQualityTable(tableName);
        cleanups.add(() -> {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute("drop table if exists " + tableName);
            } catch (Exception ignored) {
                // best effort cleanup
            }
        });
        String token = createToken("quality-token", Collections.singletonList(database.getId()));

        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            // preview：分类正例 + 负例断言
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("db", "semantic");
            payload.put("tables", List.of(tableName));
            CallToolResult preview = callTool(client, "preview_model_build",
                    Map.of("databaseId", database.getId(), "payload", payload));
            assertFalse(isError(preview), textOf(preview));
            Map<String, Object> envelope = parseObject(textOf(preview));
            assertEquals("semantic", envelope.get("db"));
            assertEquals(List.of(tableName), envelope.get("tables"));
            assertTrue(envelope.containsKey("models"));
            Map<String, Object> modelsMap = (Map<String, Object>) envelope.get("models");
            Map<String, Object> tableSchema = (Map<String, Object>) modelsMap.get(tableName);
            List<Map<String, Object>> semanticColumns =
                    (List<Map<String, Object>>) tableSchema.get("semanticColumns");
            Map<String, Map<String, Object>> byColumn = new LinkedHashMap<>();
            for (Map<String, Object> column : semanticColumns) {
                byColumn.put(String.valueOf(column.get("columnName")), column);
            }

            // ID 列 → categorical 维度（不再是 SUM 指标），agg 为 NONE
            assertEquals("categorical", byColumn.get("id").get("filedType"));
            assertEquals("categorical", byColumn.get("agent_id").get("filedType"));
            assertEquals("NONE", byColumn.get("agent_id").get("agg"));
            // 主时间列按命名优先级命中 created_at；非主时间列归为 categorical
            assertEquals("partition_time", byColumn.get("created_at").get("filedType"));
            assertEquals("categorical", byColumn.get("ts").get("filedType"));
            // 负例：长文本列不进模型
            assertFalse(byColumn.containsKey("content"));
            // 其余数值列默认 SUM 度量；字符串列归为 categorical
            assertEquals("measure", byColumn.get("latency").get("filedType"));
            assertEquals("SUM", byColumn.get("latency").get("agg"));
            assertEquals("categorical", byColumn.get("user_name").get("filedType"));

            // preview 输出直喂 create（形状一致性）+ 列级中文名映射
            Map<String, Object> createPayload = new LinkedHashMap<>(envelope);
            createPayload.put("columnNames", Map.of("user_name", "用户名", "latency", "耗时"));
            CallToolResult created = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", createPayload));
            assertFalse(isError(created), textOf(created));
            Long modelId = createdId(created);
            assertNotNull(modelId);
            cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelId,
                    DataUtils.getUser()));

            // 元数据读回：中文维度名落库、time 维、内置记录数指标、无 ID 指标
            CallToolResult metadata = callTool(client, "get_datasource_metadata", Map
                    .of("databaseId", database.getId(), "entity", "MODEL", "keyword", tableName));
            assertFalse(isError(metadata), textOf(metadata));
            List<Map<String, Object>> models =
                    (List<Map<String, Object>>) parseObject(textOf(metadata)).get("models");
            assertEquals(1, models.size());
            Map<String, Object> model = models.get(0);
            assertEquals(tableName, model.get("name"));
            List<Map<String, Object>> dimensions =
                    (List<Map<String, Object>>) model.get("dimensions");
            Map<String, Object> userNameDim = findByField(dimensions, "bizName", "user_name");
            assertNotNull(userNameDim, "dimensions: " + dimensions);
            assertEquals("用户名", userNameDim.get("name"));
            // latency 是数值度量（耗时），出现在 metrics 而非 dimensions
            assertNull(findByField(dimensions, "bizName", "latency"));
            Map<String, Object> agentIdDim = findByField(dimensions, "bizName", "agent_id");
            assertNotNull(agentIdDim);
            assertEquals("categorical", agentIdDim.get("type"));
            Map<String, Object> timeDim = findByField(dimensions, "type", "partition_time");
            assertNotNull(timeDim);
            assertEquals("created_at", timeDim.get("bizName"));
            List<String> fields = (List<String>) model.get("fields");
            assertTrue(fields.stream().noneMatch("content"::equals));
            assertTrue(fields.contains("agent_id"));

            List<Map<String, Object>> metrics = (List<Map<String, Object>>) model.get("metrics");
            Map<String, Object> recordCount = findByField(metrics, "bizName", "record_count");
            assertNotNull(recordCount);
            assertEquals("记录数", recordCount.get("name"));
            assertEquals("count(1)", recordCount.get("expr"));
            // 数值列默认 SUM 度量落为指标，中文映射同步生效
            Map<String, Object> latencyMetric = findByField(metrics, "bizName", "latency");
            assertNotNull(latencyMetric, "metrics: " + metrics);
            assertEquals("耗时", latencyMetric.get("name"));
            assertNull(findByField(metrics, "bizName", "agent_id"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testBatchCreateModelReturnsPerTableResults() throws Exception {
        DatabaseResp database = createTestDatabase();
        long suffix = System.currentTimeMillis();
        String tableA = "mcp_batch_a_" + suffix;
        String tableB = "mcp_batch_b_" + suffix;
        String missingTable = "mcp_missing_" + suffix;
        createQualityTable(tableA);
        createQualityTable(tableB);
        cleanups.add(() -> {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute("drop table if exists " + tableA);
                statement.execute("drop table if exists " + tableB);
            } catch (Exception ignored) {
                // best effort cleanup
            }
        });
        String token = createToken("batch-token", Collections.singletonList(database.getId()));

        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("db", "semantic");
            payload.put("tables", List.of(tableA, tableB, missingTable));
            CallToolResult result = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", payload));
            // 批量建模不整体报错，逐表回显结果
            assertFalse(isError(result), textOf(result));
            List<Map<String, Object>> batchResult = parseList(textOf(result));
            assertEquals(3, batchResult.size());

            Map<String, Object> first = findByField(batchResult, "table", tableA);
            assertNotNull(first);
            assertNotNull(first.get("modelId"));
            assertNull(first.get("error"));
            Long modelAId = ((Number) first.get("modelId")).longValue();
            cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelAId,
                    DataUtils.getUser()));

            Map<String, Object> second = findByField(batchResult, "table", tableB);
            assertNotNull(second);
            assertNotNull(second.get("modelId"));
            Long modelBId = ((Number) second.get("modelId")).longValue();
            cleanups.add(() -> datasourceMetadataService.deleteModel(database.getId(), modelBId,
                    DataUtils.getUser()));

            // 故意失败表：回显 error 且无 modelId，其余表不受影响
            Map<String, Object> failed = findByField(batchResult, "table", missingTable);
            assertNotNull(failed);
            assertNull(failed.get("modelId"));
            assertTrue(String.valueOf(failed.get("error")).contains(missingTable),
                    String.valueOf(failed.get("error")));

            // 批量创建成功表逐表独立建模，且都带内置记录数指标
            CallToolResult metadata = callTool(client, "get_datasource_metadata",
                    Map.of("databaseId", database.getId(), "entity", "MODEL", "keyword",
                            String.valueOf(suffix)));
            assertFalse(isError(metadata), textOf(metadata));
            List<Map<String, Object>> models =
                    (List<Map<String, Object>>) parseObject(textOf(metadata)).get("models");
            assertEquals(2, models.size());
            for (Map<String, Object> model : models) {
                List<Map<String, Object>> metrics =
                        (List<Map<String, Object>>) model.get("metrics");
                assertNotNull(findByField(metrics, "bizName", "record_count"));
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDbNamesExcludeSystemSchemas() throws Exception {
        // 库列表与数据库客户端同口径：不含系统库/系统 schema，业务库保留
        DatabaseResp database = createTestDatabase();
        Map<String, Object> resp =
                apiGet("/api/semantic/database/getDbNames?id=" + database.getId());
        assertEquals(200, resp.get("code"), String.valueOf(resp.get("msg")));
        List<String> dbs = (List<String>) resp.get("data");
        assertNotNull(dbs);
        assertTrue(dbs.stream().noneMatch(db -> "INFORMATION_SCHEMA".equalsIgnoreCase(db)),
                "库列表不应包含系统 schema: " + dbs);
        assertTrue(dbs.stream().anyMatch(db -> "PUBLIC".equalsIgnoreCase(db)),
                "业务 schema 应保留: " + dbs);
        assertTrue(dbs.stream().anyMatch(db -> "semantic".equalsIgnoreCase(db)), "业务库应保留: " + dbs);
    }

    /** issue #32 子项①：sync_table_schemas 正负例（指定表/全量/缺 databaseId/越权 token/不存在表）。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testSyncTableSchemasTool() throws Exception {
        DatabaseResp database = createTestDatabase();
        DatabaseResp otherDatabase = createTestDatabase();
        String token = createToken("sync-tool-token", Collections.singletonList(database.getId()));
        String otherToken = createToken("sync-tool-other-token",
                Collections.singletonList(otherDatabase.getId()));
        String tableName = "mcp_sync_tool_" + System.currentTimeMillis();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop table if exists " + tableName);
            statement.execute("create table " + tableName
                    + " (id int comment '主键', name varchar(64) comment '名称')");
        }
        cleanups.add(() -> {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute("drop table if exists " + tableName);
            } catch (Exception ignored) {
                // best effort cleanup
            }
        });

        try (McpSyncClient client = streamableClient(token);
                McpSyncClient otherClient = streamableClient(otherToken)) {
            client.initialize();
            otherClient.initialize();

            // 负例：缺 databaseId
            CallToolResult missingDatabaseId =
                    callTool(client, "sync_table_schemas", Map.of("tables", List.of(tableName)));
            assertTrue(isError(missingDatabaseId));
            assertTrue(textOf(missingDatabaseId).contains("databaseId"), textOf(missingDatabaseId));

            // 负例：token 未授权该数据源
            CallToolResult forbidden =
                    callTool(otherClient, "sync_table_schemas", Map.of("databaseId",
                            database.getId(), "db", "semantic", "tables", List.of(tableName)));
            assertTrue(isError(forbidden));
            assertTrue(textOf(forbidden).contains("未授权"), textOf(forbidden));

            // 正例：指定 db + tables（含一张不存在的表，逐表结果而非整体失败）
            CallToolResult synced =
                    callTool(client, "sync_table_schemas", Map.of("databaseId", database.getId(),
                            "db", "semantic", "tables", List.of(tableName, "s2_pv_uv_statis")));
            assertFalse(isError(synced), textOf(synced));
            List<Map<String, Object>> results = parseList(textOf(synced));
            assertEquals(2, results.size(), String.valueOf(results));
            Map<String, Object> newTableResult = results.stream()
                    .filter(item -> tableName.equals(item.get("table"))).findFirst().orElseThrow();
            assertEquals("synced", newTableResult.get("status"));
            assertEquals("semantic", newTableResult.get("db"));
            assertEquals(2, ((Number) newTableResult.get("columnCount")).intValue());
            Map<String, Object> demoTableResult =
                    results.stream().filter(item -> "s2_pv_uv_statis".equals(item.get("table")))
                            .findFirst().orElseThrow();
            assertEquals("synced", demoTableResult.get("status"));

            // 同步后 get_table_schema 立即可读
            CallToolResult detail = callTool(client, "get_table_schema",
                    Map.of("databaseId", database.getId(), "db", "semantic", "table", tableName));
            assertFalse(isError(detail), textOf(detail));

            // 正例：tables 缺省全量，业务库已有表都在结果里；指定不存在的表逐表报 failed
            CallToolResult syncAll =
                    callTool(client, "sync_table_schemas", Map.of("databaseId", database.getId()));
            assertFalse(isError(syncAll), textOf(syncAll));
            List<Map<String, Object>> allResults = parseList(textOf(syncAll));
            assertTrue(
                    allResults.stream()
                            .anyMatch(item -> tableName.equals(item.get("table"))
                                    && "synced".equals(item.get("status"))),
                    String.valueOf(allResults));
            assertTrue(
                    allResults.stream()
                            .anyMatch(item -> "s2_pv_uv_statis".equals(item.get("table"))
                                    && "synced".equals(item.get("status"))),
                    "全量同步应包含业务库已有表: " + allResults);

            // 指定一张不存在的表：工具不整体报错，逐表结果里给 failed 与可读 error
            CallToolResult ghost = callTool(client, "sync_table_schemas", Map.of("databaseId",
                    database.getId(), "tables", List.of("ghost_table_missing")));
            assertFalse(isError(ghost), textOf(ghost));
            List<Map<String, Object>> ghostResults = parseList(textOf(ghost));
            assertEquals(1, ghostResults.size(), String.valueOf(ghostResults));
            assertEquals("ghost_table_missing", ghostResults.get(0).get("table"));
            assertEquals("failed", ghostResults.get(0).get("status"));
            assertNotNull(ghostResults.get(0).get("error"));

            // list_table_schemas 能看到同步结果，且按 token 范围隔离
            CallToolResult listed = callTool(client, "list_table_schemas",
                    Map.of("databaseId", database.getId(), "keyword", tableName));
            assertFalse(isError(listed), textOf(listed));
            List<Map<String, Object>> listedSchemas = parseList(textOf(listed));
            assertEquals(1, listedSchemas.size(), String.valueOf(listedSchemas));
            assertEquals(tableName, listedSchemas.get(0).get("tableName"));
        }
    }

    /** issue #41：delete_table_schema 按 schemaId/按表名删除、不存在明确返回、作用域外拒绝。 */
    @Test
    @SuppressWarnings("unchecked")
    public void testDeleteTableSchemaTool() throws Exception {
        DatabaseResp database = createTestDatabase();
        DatabaseResp otherDatabase = createTestDatabase();
        String token =
                createToken("delete-schema-token", Collections.singletonList(database.getId()));
        String otherToken = createToken("delete-schema-other-token",
                Collections.singletonList(otherDatabase.getId()));
        String tableA = "mcp_del_a_" + System.currentTimeMillis();
        String tableB = "mcp_del_b_" + System.currentTimeMillis();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("drop table if exists " + tableA);
            statement.execute("create table " + tableA
                    + " (id int comment '主键', name varchar(64) comment '名称')");
            statement.execute("drop table if exists " + tableB);
            statement.execute(
                    "create table " + tableB + " (id int comment '主键', amount int comment '金额')");
        }
        cleanups.add(() -> {
            try (Connection connection = dataSource.getConnection();
                    Statement statement = connection.createStatement()) {
                statement.execute("drop table if exists " + tableA);
                statement.execute("drop table if exists " + tableB);
            } catch (Exception ignored) {
                // best effort cleanup
            }
        });

        try (McpSyncClient client = streamableClient(token);
                McpSyncClient otherClient = streamableClient(otherToken)) {
            client.initialize();
            otherClient.initialize();

            // 先同步两张表，拿到 list_table_schemas 返回的 id
            CallToolResult synced = callTool(client, "sync_table_schemas", Map.of("databaseId",
                    database.getId(), "db", "semantic", "tables", List.of(tableA, tableB)));
            assertFalse(isError(synced), textOf(synced));
            CallToolResult listed =
                    callTool(client, "list_table_schemas", Map.of("databaseId", database.getId()));
            assertFalse(isError(listed), textOf(listed));
            List<Map<String, Object>> schemaList = parseList(textOf(listed));
            assertEquals(2, schemaList.size(), String.valueOf(schemaList));
            Map<String, Object> summaryA =
                    schemaList.stream().filter(entry -> tableA.equals(entry.get("tableName")))
                            .findFirst().orElseThrow();
            Long idA = ((Number) summaryA.get("id")).longValue();
            assertNotNull(idA, "list_table_schemas 应返回同步记录 id");

            // 负例：schemaId/table 都缺
            CallToolResult missingArgs =
                    callTool(client, "delete_table_schema", Map.of("databaseId", database.getId()));
            assertTrue(isError(missingArgs), textOf(missingArgs));
            assertTrue(textOf(missingArgs).contains("schemaId"), textOf(missingArgs));

            // 负例：作用域外 —— token 只绑定 otherDatabase，删 database 的记录被拒
            CallToolResult forbidden = callTool(otherClient, "delete_table_schema",
                    Map.of("databaseId", otherDatabase.getId(), "schemaId", idA));
            assertTrue(isError(forbidden), textOf(forbidden));
            assertTrue(textOf(forbidden).contains("未授权"), textOf(forbidden));
            CallToolResult stillListed = callTool(client, "list_table_schemas",
                    Map.of("databaseId", database.getId(), "keyword", tableA));
            assertEquals(1, parseList(textOf(stillListed)).size(), "被拒后记录不应被删除");

            // 正例：按 schemaId 删除 tableA，删除后 list_table_schemas 不再列出
            CallToolResult deletedById = callTool(client, "delete_table_schema",
                    Map.of("databaseId", database.getId(), "schemaId", idA));
            assertFalse(isError(deletedById), textOf(deletedById));
            Map<String, Object> deletedJson = parseObject(textOf(deletedById));
            assertEquals("deleted", deletedJson.get("status"));
            assertEquals(tableA, deletedJson.get("table"));
            assertEquals(idA, ((Number) deletedJson.get("schemaId")).longValue());
            CallToolResult afterDelete = callTool(client, "list_table_schemas",
                    Map.of("databaseId", database.getId(), "keyword", tableA));
            assertTrue(parseList(textOf(afterDelete)).isEmpty(),
                    "删除后不应再列出: " + textOf(afterDelete));

            // 正例：按表名删除 tableB
            CallToolResult deletedByTable = callTool(client, "delete_table_schema",
                    Map.of("databaseId", database.getId(), "table", tableB));
            assertFalse(isError(deletedByTable), textOf(deletedByTable));
            Map<String, Object> byTableJson = parseObject(textOf(deletedByTable));
            assertEquals("deleted", byTableJson.get("status"));
            assertEquals(tableB, byTableJson.get("table"));
            assertNotNull(byTableJson.get("schemaId"));
            CallToolResult afterDeleteByTable =
                    callTool(client, "list_table_schemas", Map.of("databaseId", database.getId()));
            assertTrue(parseList(textOf(afterDeleteByTable)).isEmpty(),
                    "两张记录都应已删除: " + textOf(afterDeleteByTable));

            // 不存在的 id / 表名：明确 not_found 结果而非报错、也非静默
            CallToolResult missingId = callTool(client, "delete_table_schema",
                    Map.of("databaseId", database.getId(), "schemaId", 987654321L));
            assertFalse(isError(missingId), textOf(missingId));
            Map<String, Object> missingIdJson = parseObject(textOf(missingId));
            assertEquals("not_found", missingIdJson.get("status"));
            assertNotNull(missingIdJson.get("message"));
            CallToolResult missingTable = callTool(client, "delete_table_schema",
                    Map.of("databaseId", database.getId(), "table", "ghost_table_missing"));
            assertFalse(isError(missingTable), textOf(missingTable));
            assertEquals("not_found", parseObject(textOf(missingTable)).get("status"));
        }
    }

    /**
     * issue #32 子项②回归：update_dimension 改名后立即查询，s2_dimension 行与内嵌 modelDetail 两处表示一致生效；改 bizName
     * 不残留旧内嵌条目。
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateDimensionUpdatesBothRepresentations() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        long suffix = System.currentTimeMillis();
        ModelResp model = createModelForTest(database, "MCP维度一致性模型" + suffix,
                "mcp_dim_consistency_" + suffix);
        String token = createToken("dim-update-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();

            Map<String, Object> createPayload = new LinkedHashMap<>();
            createPayload.put("name", "初始维度名" + suffix);
            createPayload.put("bizName", "mcp_dim_" + suffix);
            createPayload.put("expr", "user_name");
            createPayload.put("type", "categorical");
            CallToolResult created = callTool(client, "create_dimension", Map.of("databaseId",
                    database.getId(), "modelId", model.getId(), "payload", createPayload));
            assertFalse(isError(created), textOf(created));
            Long dimensionId = createdId(created);

            // 改名后立即查询：行表示与内嵌表示都生效
            String newName = "改名后维度" + suffix;
            CallToolResult renamed =
                    callTool(client, "update_dimension", Map.of("databaseId", database.getId(),
                            "dimensionId", dimensionId, "changes", Map.of("name", newName)));
            assertFalse(isError(renamed), textOf(renamed));

            DimensionResp rowAfterRename = dimensionServiceGet(dimensionId);
            assertEquals(newName, rowAfterRename.getName(), "改名后 s2_dimension 行应立即生效");
            List<Map<String, Object>> dimensionsFromMetadata =
                    (List<Map<String, Object>>) readMetadata(client, database.getId(),
                            Map.of("entity", "DIMENSION", "modelId", model.getId()))
                                    .get("dimensions");
            assertTrue(
                    dimensionsFromMetadata.stream()
                            .anyMatch(item -> newName.equals(item.get("name"))
                                    && ("mcp_dim_" + suffix).equals(item.get("bizName"))),
                    "get_datasource_metadata 应立即读到新维度名: " + String.valueOf(dimensionsFromMetadata));
            assertEquals(newName, embeddedDimensionName(model.getId(), "mcp_dim_" + suffix),
                    "改名后内嵌 modelDetail 应立即生效（两处表示一致）");

            // 改 bizName：内嵌原位更新，不残留旧 bizName 条目
            String newBizName = "mcp_dim_renamed_" + suffix;
            CallToolResult bizRenamed =
                    callTool(client, "update_dimension", Map.of("databaseId", database.getId(),
                            "dimensionId", dimensionId, "changes", Map.of("bizName", newBizName)));
            assertFalse(isError(bizRenamed), textOf(bizRenamed));
            // embeddedDimensionName 按 bizName 定位内嵌条目并返回其 name：能按新 bizName 找到且 name 保持
            assertEquals(newName, embeddedDimensionName(model.getId(), newBizName),
                    "改 bizName 后内嵌条目应同步新 bizName");
            ModelResp modelAfterBizRename = modelService.getModel(model.getId());
            long entriesForDimension = modelAfterBizRename.getModelDetail().getDimensions().stream()
                    .filter(dimension -> newName.equals(dimension.getName())
                            || newBizName.equals(dimension.getBizName())
                            || ("mcp_dim_" + suffix).equals(dimension.getBizName()))
                    .count();
            assertEquals(1, entriesForDimension, "内嵌 modelDetail 不应残留旧 bizName 重复条目: "
                    + modelAfterBizRename.getModelDetail().getDimensions());

            // 改名 + 改 bizName + 改 expr 一次完成：仍应原位更新而非追加
            String thirdName = "三改维度" + suffix;
            String thirdBizName = "mcp_dim_third_" + suffix;
            CallToolResult tripleRenamed = callTool(client, "update_dimension",
                    Map.of("databaseId", database.getId(), "dimensionId", dimensionId, "changes",
                            Map.of("name", thirdName, "bizName", thirdBizName, "expr", "page")));
            assertFalse(isError(tripleRenamed), textOf(tripleRenamed));
            ModelResp modelAfterTriple = modelService.getModel(model.getId());
            List<String> embeddedBizNames = modelAfterTriple.getModelDetail().getDimensions()
                    .stream().map(dimension -> dimension.getBizName()).collect(Collectors.toList());
            assertTrue(embeddedBizNames.contains(thirdBizName),
                    "三字段同改后内嵌应有新 bizName 条目: " + embeddedBizNames);
            assertFalse(embeddedBizNames.contains("mcp_dim_" + suffix),
                    "三字段同改不应残留最初 bizName 条目: " + embeddedBizNames);
            assertFalse(embeddedBizNames.contains(newBizName),
                    "三字段同改不应残留上一版 bizName 条目: " + embeddedBizNames);
            assertEquals(thirdName, embeddedDimensionName(model.getId(), thirdBizName),
                    "三字段同改后应能按新 bizName 定位到原位更新的内嵌条目");
            assertEquals(thirdName, dimensionServiceGet(dimensionId).getName());
        }
    }

    private DimensionResp dimensionServiceGet(Long dimensionId) {
        return dimensionService.getDimension(dimensionId);
    }

    /** 读内嵌 modelDetail 中匹配 bizName 或 name 的维度条目名（断言两处表示一致用）。 */
    private String embeddedDimensionName(Long modelId, String bizNameOrName) {
        ModelResp model = modelService.getModel(modelId);
        return model.getModelDetail().getDimensions().stream()
                .filter(dimension -> bizNameOrName.equals(dimension.getBizName())
                        || bizNameOrName.equals(dimension.getName()))
                .map(dimension -> dimension.getName()).findFirst().orElse(null);
    }

    /**
     * issue #32 owner 最痛点全链路：维度改名后无需手工调 reload 端点，新维度名即可被语义检索 （embedding 映射）召回、旧名不再命中。
     */
    @Test
    public void testDimensionRenameRecalledByEmbeddingWithoutManualReload() throws Exception {
        DatabaseResp database = createTestDatabase();
        long suffix = System.currentTimeMillis();
        ModelResp model =
                createModelForTest(database, "MCP检索召回模型" + suffix, "mcp_recall_model_" + suffix);
        String token = createToken("dim-recall-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            String initialName = "召回初始名" + suffix;
            CallToolResult created = callTool(client, "create_dimension",
                    Map.of("databaseId", database.getId(), "modelId", model.getId(), "payload",
                            Map.of("name", initialName, "bizName", "mcp_recall_dim_" + suffix,
                                    "expr", "user_name")));
            assertFalse(isError(created), textOf(created));
            Long dimensionId = createdId(created);

            // 初始名可被检索召回（新建维度同样自动进入检索索引）
            assertTrue(waitUntilRecalled(initialName, dimensionId, 60_000L),
                    "新建维度名应无需手工 reload 即可被检索召回: " + initialName);

            // 改名：不调 GET /api/semantic/knowledge/embedding/reload，仅靠元数据变更后的自动刷新
            String renamedTo = "召回改名" + suffix;
            CallToolResult renamed =
                    callTool(client, "update_dimension", Map.of("databaseId", database.getId(),
                            "dimensionId", dimensionId, "changes", Map.of("name", renamedTo)));
            assertFalse(isError(renamed), textOf(renamed));

            assertTrue(waitUntilRecalled(renamedTo, dimensionId, 90_000L),
                    "维度改名后应无需手工 reload 即可被检索召回: " + renamedTo);
            assertTrue(waitUntilNotRecalled(initialName, dimensionId, 60_000L),
                    "旧维度名不应继续被检索召回: " + initialName);
        }
    }

    /** 轮询语义检索索引直到该维度名被召回（等价于 Schema 映射的 embedding 检索口径）。 */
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

    /**
     * issue #38：update_model 的维度变更必须落到 s2_dimension 已存在行（此前 alterDimensionBatch 仅判缺插入，走
     * update_model 的改名对已存在行不生效）。 ① update_model 改内嵌维度名/描述/时间格式 → 行原位同步、id 不变；② 与 update_dimension
     * 交替改名两轮后，getAllModelByDomainId 读到的内嵌与 s2_dimension 行字段完全一致；③ 行独有字段（alias）不被 update_model 冲掉；④
     * 内嵌删除维度 → 行同步逻辑删除。
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateModelSyncsExistingDimensionRows() throws Exception {
        DatabaseResp database = createTestDatabase();
        User admin = DataUtils.getUser();
        String token =
                createToken("model-dim-sync-token", Collections.singletonList(database.getId()));
        try (McpSyncClient client = streamableClient(token)) {
            client.initialize();
            String suffix = String.valueOf(System.currentTimeMillis());
            Map<String, Object> dimA = new LinkedHashMap<>();
            dimA.put("name", "维度甲" + suffix);
            dimA.put("bizName", "dim_a_" + suffix);
            // 表达式维度，与主键列（user_name）及其他维度列区分开
            dimA.put("expr", "lower(page)");
            dimA.put("type", "categorical");
            dimA.put("description", "描述甲");
            dimA.put("isCreateDimension", 1);
            Map<String, Object> dimB = new LinkedHashMap<>();
            dimB.put("name", "维度乙" + suffix);
            dimB.put("bizName", "dim_b_" + suffix);
            dimB.put("expr", "page");
            dimB.put("type", "categorical");
            dimB.put("description", "描述乙");
            dimB.put("isCreateDimension", 1);
            Map<String, Object> dimT = new LinkedHashMap<>();
            dimT.put("name", "日期维度" + suffix);
            dimT.put("bizName", "dt_" + suffix);
            dimT.put("expr", "imp_date");
            dimT.put("type", "time");
            dimT.put("description", "日期描述");
            dimT.put("dateFormat", "yyyy-MM-dd");
            dimT.put("isCreateDimension", 1);
            Map<String, Object> modelDetail = new LinkedHashMap<>();
            modelDetail.put("queryType", "sql_query");
            modelDetail.put("sqlQuery",
                    "select imp_date, user_name, page, 1 as pv from s2_pv_uv_statis");
            modelDetail.put("dimensions", new ArrayList<>(List.of(dimA, dimB, dimT)));
            modelDetail.put("identifiers",
                    List.of(Map.of("name", "用户", "type", "primary", "bizName", "user_name")));
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("name", "MCP维度同步模型" + suffix);
            payload.put("bizName", "mcp_dim_sync_model_" + suffix);
            payload.put("modelDetail", modelDetail);
            CallToolResult created = callTool(client, "create_model",
                    Map.of("databaseId", database.getId(), "payload", payload));
            assertFalse(isError(created), textOf(created));
            Long modelId = createdId(created);
            cleanups.add(
                    () -> datasourceMetadataService.deleteModel(database.getId(), modelId, admin));
            Long domainId = modelService.getModel(modelId).getDomainId();

            DimensionResp rowA = dimensionService.getDimension("dim_a_" + suffix, modelId);
            DimensionResp rowB = dimensionService.getDimension("dim_b_" + suffix, modelId);
            DimensionResp rowT = dimensionService.getDimension("dt_" + suffix, modelId);
            assertNotNull(rowA);
            assertNotNull(rowB);
            assertNotNull(rowT);
            assertEquals("描述甲", rowA.getDescription());
            assertEquals("yyyy-MM-dd", rowT.getExt().get(DimensionConstants.DIMENSION_TIME_FORMAT));
            assertRepresentationsConsistent(domainId, modelId);

            // ① update_model 改内嵌：改名 + 改描述 + 改时间格式，独立行原位同步（id 不变）
            Map<String, Object> detail = modelDetailMap(modelId);
            updateEmbeddedDimension(detail, "dim_a_" + suffix, "维度甲·模型改1", null, null, "模型改描述1");
            updateEmbeddedDimension(detail, "dt_" + suffix, null, null, "yyyy-MM-dd HH:mm:ss",
                    null);
            updateModel(client, database.getId(), modelId, detail);
            DimensionResp rowA1 = dimensionService.getDimension(rowA.getId());
            assertEquals("维度甲·模型改1", rowA1.getName(), "update_model 改内嵌维度名应同步到 s2_dimension 已存在行");
            assertEquals("模型改描述1", rowA1.getDescription());
            DimensionResp rowT1 = dimensionService.getDimension(rowT.getId());
            assertEquals("yyyy-MM-dd HH:mm:ss",
                    rowT1.getExt().get(DimensionConstants.DIMENSION_TIME_FORMAT));
            assertEquals(SemanticType.DATE.name(), rowT1.getSemanticType());
            assertRepresentationsConsistent(domainId, modelId);

            // ③ 行独有字段：经 update_dimension 维护的 alias，随后 update_model 改名不得冲掉
            CallToolResult aliased =
                    callTool(client, "update_dimension", Map.of("databaseId", database.getId(),
                            "dimensionId", rowA.getId(), "changes", Map.of("alias", "别名甲")));
            assertFalse(isError(aliased), textOf(aliased));
            assertEquals("别名甲", dimensionService.getDimension(rowA.getId()).getAlias());

            // ② 交替改名两轮：update_dimension（行侧）与 update_model（内嵌侧）轮流同时改 name+bizName，
            // update_model 侧 bizName 与 name 同改时按 expr 认领原行（issue 的「bizName 同时被改」场景），每轮后两处表示都一致
            String[] roundNames = {"维度甲·维度改0", "维度甲·模型改1", "维度甲·维度改2", "维度甲·模型改3"};
            Long dimensionAId = rowA.getId();
            for (int round = 0; round < roundNames.length; round++) {
                String roundBizName = "dim_a_round_" + round + "_" + suffix;
                if (round % 2 == 0) {
                    CallToolResult renamed = callTool(client, "update_dimension",
                            Map.of("databaseId", database.getId(), "dimensionId", dimensionAId,
                                    "changes",
                                    Map.of("name", roundNames[round], "bizName", roundBizName)));
                    assertFalse(isError(renamed), textOf(renamed));
                } else {
                    Map<String, Object> latest = modelDetailMap(modelId);
                    updateEmbeddedDimension(latest, "dim_a_round_" + (round - 1) + "_" + suffix,
                            roundNames[round], roundBizName, null, null);
                    updateModel(client, database.getId(), modelId, latest);
                }
                assertRepresentationsConsistent(domainId, modelId);
                DimensionResp latestRow = dimensionService.getDimension(dimensionAId);
                assertEquals(roundNames[round], latestRow.getName(), "第 " + round + " 轮改名后行名");
                assertEquals("别名甲", latestRow.getAlias(), "update_model 不得冲掉行独有字段 alias");
            }

            // ④ 内嵌删除维度乙 → 独立行同步逻辑删除（status=3），其余维度不受影响
            Map<String, Object> withoutB = modelDetailMap(modelId);
            ((List<Map<String, Object>>) withoutB.get("dimensions"))
                    .removeIf(dimension -> ("dim_b_" + suffix).equals(dimension.get("bizName")));
            updateModel(client, database.getId(), modelId, withoutB);
            assertNull(dimensionService.getDimension("dim_b_" + suffix, modelId),
                    "内嵌删除的维度，其独立行应同步逻辑删除");
            assertEquals(StatusEnum.DELETED.getCode().intValue(), dimensionStatus(rowB.getId()));
            assertNotNull(dimensionService.getDimension(dimensionAId));
            assertRepresentationsConsistent(domainId, modelId);
        }
    }

    /** 经 MCP update_model 提交完整 modelDetail（等价于调用方「先读后改再提交」）。 */
    private void updateModel(McpSyncClient client, Long databaseId, Long modelId,
            Map<String, Object> modelDetail) {
        CallToolResult result = callTool(client, "update_model", Map.of("databaseId", databaseId,
                "modelId", modelId, "changes", Map.of("modelDetail", modelDetail)));
        assertFalse(isError(result), textOf(result));
    }

    private Map<String, Object> modelDetailMap(Long modelId) {
        return objectMapper.convertValue(modelService.getModel(modelId).getModelDetail(),
                new TypeReference<Map<String, Object>>() {});
    }

    /** 在内嵌 modelDetail（Map 形态）里按 bizName 定位维度并改写字段，传 null 的字段不改。 */
    private void updateEmbeddedDimension(Map<String, Object> modelDetail, String bizName,
            String name, String newBizName, String dateFormat, String description) {
        List<Map<String, Object>> dimensions =
                (List<Map<String, Object>>) modelDetail.get("dimensions");
        Map<String, Object> target = dimensions.stream()
                .filter(dimension -> bizName.equals(dimension.get("bizName"))).findFirst()
                .orElseThrow(() -> new IllegalStateException("内嵌维度不存在: " + bizName));
        if (name != null) {
            target.put("name", name);
        }
        if (newBizName != null) {
            target.put("bizName", newBizName);
        }
        if (dateFormat != null) {
            target.put("dateFormat", dateFormat);
        }
        if (description != null) {
            target.put("description", description);
        }
    }

    /**
     * 两处表示一致性断言：经 getAllModelByDomainId 读到的内嵌维度与 s2_dimension 行按 bizName
     * 一一对应，name/bizName/expr/type/ description/dateFormat(ext.time_format) 完全一致，主键/外键维度同样有行。
     */
    private void assertRepresentationsConsistent(Long domainId, Long modelId) {
        ModelResp model = modelService.getAllModelByDomainIds(List.of(domainId)).stream()
                .filter(item -> modelId.equals(item.getId())).findFirst()
                .orElseThrow(() -> new IllegalStateException("模型不在主题域下: " + modelId));
        MetaFilter metaFilter = new MetaFilter();
        metaFilter.setModelIds(List.of(modelId));
        List<DimensionResp> rows = dimensionService.getDimensions(metaFilter);
        List<Dimension> embedded = model.getModelDetail().getDimensions();
        for (Dimension dimension : embedded) {
            DimensionResp row =
                    rows.stream().filter(item -> dimension.getBizName().equals(item.getBizName()))
                            .findFirst().orElse(null);
            assertNotNull(row, "内嵌维度缺少独立行: " + dimension.getBizName());
            String bizName = dimension.getBizName();
            assertEquals(dimension.getName(), row.getName(), "name 不一致: " + bizName);
            assertEquals(dimension.getBizName(), row.getBizName(), "bizName 不一致: " + bizName);
            assertEquals(dimension.getExpr(), row.getExpr(), "expr 不一致: " + bizName);
            assertEquals(dimension.getType(), row.getType(), "type 不一致: " + bizName);
            if (dimension.getDescription() != null) {
                assertEquals(dimension.getDescription(), row.getDescription(),
                        "description 不一致: " + bizName);
            }
            if (DimensionType.isTimeDimension(dimension.getType())) {
                assertEquals(dimension.getDateFormat(),
                        row.getExt().get(DimensionConstants.DIMENSION_TIME_FORMAT),
                        "dateFormat 不一致: " + bizName);
            }
        }
        for (DimensionResp row : rows) {
            assertTrue(
                    embedded.stream()
                            .anyMatch(dimension -> row.getBizName().equals(dimension.getBizName())),
                    "独立行缺少内嵌条目: " + row.getBizName() + "，内嵌现有: "
                            + embedded.stream()
                                    .map(d -> d.getBizName() + "/" + d.getName() + "/isCreate="
                                            + d.getIsCreateDimension())
                                    .collect(Collectors.joining(", ")));
        }
    }

    /**
     * issue #59：list_chat_models 白名单回显；REST getModelList/创建/更新响应与 MCP agent 回显均不得出现 apiKey
     * 字段（整体缺位而非打码）；REST 更新空秘钥 = 保留库内原值，非空才覆盖。
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testListChatModelsAndApiKeyNeverReturned() throws Exception {
        String suffix = String.valueOf(System.currentTimeMillis());
        String originalApiKey = "sk-test-" + suffix;

        // REST 创建带 apiKey 的模型：创建响应不回显 apiKey
        Map<String, Object> createResp = apiPost("/api/chat/model",
                Map.of("name", "MCP模型" + suffix, "description", "模型脱敏回归", "config",
                        Map.of("provider", "OPEN_AI", "baseUrl", "https://api.openai.com/v1",
                                "apiKey", originalApiKey, "modelName", "gpt-4o-mini")));
        assertEquals(200, createResp.get("code"), String.valueOf(createResp));
        Map<String, Object> created = (Map<String, Object>) createResp.get("data");
        Integer modelId = ((Number) created.get("id")).intValue();
        cleanups.add(() -> chatModelService.deleteChatModel(modelId, DataUtils.getUser()));
        assertFalse(objectMapper.writeValueAsString(created).contains("apiKey"),
                "创建响应不应包含 apiKey: " + createResp);

        // REST getModelList：原始响应体不出现 apiKey 字段
        String rawList = rawGet("/api/chat/model/getModelList");
        assertFalse(rawList.contains("apiKey"), "getModelList 响应不应包含 apiKey 字段: " + rawList);

        // REST 更新：空/缺位 apiKey = 保留库内原值
        Map<String, Object> blankKeyUpdate = apiPut("/api/chat/model",
                Map.of("id", modelId, "name", "MCP模型" + suffix, "config",
                        Map.of("provider", "OPEN_AI", "baseUrl", "https://api.openai.com/v2",
                                "modelName", "gpt-4o-mini")));
        assertEquals(200, blankKeyUpdate.get("code"), String.valueOf(blankKeyUpdate));
        assertEquals(originalApiKey, chatModelService.getChatModel(modelId).getConfig().getApiKey(),
                "空秘钥保存不应覆盖库内 apiKey");

        // REST 更新：非空 apiKey = 正常覆盖
        String rotatedApiKey = "sk-rotated-" + suffix;
        Map<String, Object> keyedUpdate = apiPut("/api/chat/model",
                Map.of("id", modelId, "config",
                        Map.of("provider", "OPEN_AI", "apiKey", rotatedApiKey, "baseUrl",
                                "https://api.openai.com/v2", "modelName", "gpt-4o-mini")));
        assertEquals(200, keyedUpdate.get("code"), String.valueOf(keyedUpdate));
        assertEquals(rotatedApiKey, chatModelService.getChatModel(modelId).getConfig().getApiKey(),
                "非空秘钥保存应覆盖库内 apiKey");

        // MCP list_chat_models：白名单字段输出，无 apiKey（token 需绑定至少一个数据源，list_chat_models 不受数据源范围影响）
        String token = createToken("chat-model-token-" + suffix,
                List.of(demoMetadata().getDatabaseId()));
        try (McpSyncClient client = streamableClient(token)) {
            assertNotNull(client.initialize());
            CallToolResult listResult = callTool(client, "list_chat_models", Map.of());
            assertFalse(isError(listResult), textOf(listResult));
            String text = textOf(listResult);
            assertFalse(text.contains("apiKey"), "list_chat_models 不应返回 apiKey: " + text);
            List<Map<String, Object>> models = parseList(text);
            assertFalse(models.isEmpty(), "list_chat_models 应至少返回 demo 模型");
            Map<String, Object> target = models.stream()
                    .filter(item -> ("MCP模型" + suffix).equals(item.get("name"))).findFirst()
                    .orElseThrow(() -> new AssertionError("list_chat_models 应包含新建模型: " + text));
            assertEquals(Set.of("id", "name", "description", "provider", "modelName", "isOpen"),
                    target.keySet(), "白名单字段: " + target);
            assertEquals("OPEN_AI", target.get("provider"));
            assertEquals("gpt-4o-mini", target.get("modelName"));

            CallToolResult filtered =
                    callTool(client, "list_chat_models", Map.of("keyword", "MCP模型" + suffix));
            assertFalse(isError(filtered), textOf(filtered));
            List<Map<String, Object>> filteredModels = parseList(textOf(filtered));
            assertEquals(1, filteredModels.size(), "keyword 过滤应命中新建模型: " + textOf(filtered));
        }

        // agent 写操作回显：apiKey 与 chatModelConfig 整体缺位
        try (McpSyncClient client = streamableClient(token)) {
            assertNotNull(client.initialize());
            Map<String, Object> agent = createAgentViaMcp(client,
                    Map.of("name", "MCP脱敏助理" + suffix, "chatAppConfig", Map.of("s2agent",
                            Map.of("name", "nl2sql", "enable", true, "chatModelId", modelId))));
            String echoJson = objectMapper.writeValueAsString(agent.get("chatAppConfig"));
            assertFalse(echoJson.contains("apiKey"), "agent 回显不应包含 apiKey: " + echoJson);
            assertFalse(echoJson.contains("chatModelConfig"),
                    "agent 回显不应包含 chatModelConfig: " + echoJson);
        }
    }

    private int dimensionStatus(Long dimensionId) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select status from s2_dimension where id = " + dimensionId)) {
            assertTrue(resultSet.next(), "维度行应存在: " + dimensionId);
            return resultSet.getInt(1);
        }
    }
}
