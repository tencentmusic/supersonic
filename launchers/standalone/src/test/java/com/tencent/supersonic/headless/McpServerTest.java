package com.tencent.supersonic.headless;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.request.DatabaseReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import com.tencent.supersonic.util.DataUtils;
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

    private static final List<String> EXPECTED_TOOLS =
            List.of("list_datasources", "get_datasource_metadata", "preview_model_build",
                    "create_model", "update_model", "delete_model", "update_model_status",
                    "create_metric", "update_metric", "delete_metric", "update_metric_status",
                    "create_dimension", "update_dimension", "delete_dimension",
                    "update_dimension_status", "create_model_relation", "update_model_relation",
                    "delete_model_relation", "list_table_schemas", "get_table_schema");

    @LocalServerPort
    private int port;

    @Autowired
    private McpTokenService mcpTokenService;

    @Autowired
    private DatasourceMetadataService datasourceMetadataService;

    @Autowired
    private DatabaseService databaseService;

    @Autowired
    private TokenService tokenService;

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

        for (McpSyncClient client : new McpSyncClient[] {streamableClient(token),
                        sseClient(token)}) {
            try (client) {
                assertNotNull(client.initialize());
                List<String> names = client.listTools().tools().stream().map(Tool::name)
                        .collect(Collectors.toList());
                assertTrue(names.containsAll(EXPECTED_TOOLS), "missing tools: " + names);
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
            }
        }
        assertEquals(toolNamesByTransport.get(0), toolNamesByTransport.get(1));
        assertEquals(datasourceIdsByTransport.get(0), datasourceIdsByTransport.get(1));
        assertEquals(metadataByTransport.get(0), metadataByTransport.get(1));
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

                CallToolResult statusUpdate = callTool(client, "update_model_status",
                        Map.of("databaseId", databaseId, "modelIds",
                                Collections.singletonList(secondModelId), "status", "ONLINE"));
                assertFalse(isError(statusUpdate), textOf(statusUpdate));

                // metrics and dimensions can be created under any model of the bound datasource
                long suffix = System.currentTimeMillis();
                CallToolResult createdMetric = callTool(client, "create_metric",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "payload",
                                Map.of("name", "mcp指标" + suffix, "bizName", "mcp_metric_" + suffix,
                                        "expr", "pv", "defaultAgg", "SUM")));
                assertFalse(isError(createdMetric), textOf(createdMetric));
                Long metricId = createdId(createdMetric);
                CallToolResult deletedMetric = callTool(client, "delete_metric",
                        Map.of("databaseId", databaseId, "metricId", metricId));
                assertFalse(isError(deletedMetric), textOf(deletedMetric));

                CallToolResult createdDimension = callTool(client, "create_dimension",
                        Map.of("databaseId", databaseId, "modelId", secondModelId, "payload",
                                Map.of("name", "mcp维度" + suffix, "bizName", "mcp_dim_" + suffix,
                                        "expr", "department")));
                assertFalse(isError(createdDimension), textOf(createdDimension));
                Long dimensionId = createdId(createdDimension);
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

                CallToolResult forbiddenStatus = callTool(otherClient, "update_model_status",
                        Map.of("databaseId", databaseId, "modelIds",
                                Collections.singletonList(secondModelId), "status", "OFFLINE"));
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
}
