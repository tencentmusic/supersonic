package com.tencent.supersonic.chat;

import com.alibaba.fastjson.JSONObject;
import com.tencent.supersonic.chat.api.pojo.request.ChatExecuteReq;
import com.tencent.supersonic.chat.api.pojo.request.ChatParseReq;
import com.tencent.supersonic.chat.api.pojo.request.DatasourceSemanticIntent;
import com.tencent.supersonic.chat.api.pojo.response.ChatParseResp;
import com.tencent.supersonic.chat.api.pojo.response.QueryResult;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.agent.AgentToolType;
import com.tencent.supersonic.chat.server.agent.DatasourceTool;
import com.tencent.supersonic.chat.server.agent.ToolConfig;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.chat.server.service.ChatQueryService;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.demo.S2VisitsDemo;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.api.pojo.response.ParseResp;
import com.tencent.supersonic.headless.api.pojo.response.QueryState;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.util.DataUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class DatasourceSemanticChatTest extends BaseTest {

    @Autowired
    private DatasourceMetadataService datasourceMetadataService;

    @Autowired
    private DatabaseService databaseService;

    @Autowired
    private AgentService agentService;

    private DatabaseResp demoDatabase() {
        User admin = DataUtils.getUser();
        return databaseService.getDatabaseList(admin).stream()
                .filter(database -> "S2数据库DEMO".equals(database.getName())).findFirst()
                .orElseGet(() -> databaseService.getDatabaseList(admin).get(0));
    }

    private Agent createDatasourceAgent(Long databaseId, boolean allowMaintain) {
        Agent agent = new Agent();
        agent.setName("数据源语义测试助手-" + System.nanoTime());
        agent.setDescription("datasource semantic test agent");
        agent.setStatus(1);
        agent.setEnableSearch(0);
        agent.setEnableFeedback(0);
        agent.setExamples(Collections.emptyList());
        ToolConfig toolConfig = new ToolConfig();
        DatasourceTool tool = new DatasourceTool();
        tool.setId("ds-1");
        tool.setName("数据源语义");
        tool.setType(AgentToolType.DATASOURCE);
        tool.setDatabaseIds(Collections.singletonList(databaseId));
        tool.setAllowMaintain(allowMaintain);
        toolConfig.getTools().add(tool);
        agent.setToolConfig(JSONObject.toJSONString(toolConfig));
        return agentService.createAgent(agent, DataUtils.getUser());
    }

    private ChatParseReq parseReq(String queryText, Integer agentId, Long databaseId, User user) {
        ChatParseReq req = new ChatParseReq();
        req.setQueryText(queryText);
        req.setChatId(10);
        req.setAgentId(agentId);
        req.setDatabaseId(databaseId);
        req.setChatMode("DATASOURCE");
        req.setUser(user);
        req.setDisableLLM(true);
        return req;
    }

    private ChatParseResp parse(String queryText, Integer agentId, Long databaseId) {
        ChatParseResp resp = chatQueryService
                .parse(parseReq(queryText, agentId, databaseId, DataUtils.getUser()));
        return resp;
    }

    private QueryResult execute(ChatParseResp parseResp, String queryText, Integer agentId,
            Long databaseId, String token, Boolean confirmed) throws Exception {
        ChatExecuteReq req = ChatExecuteReq.builder().queryText(queryText).agentId(agentId)
                .chatId(10).queryId(parseResp.getQueryId())
                .parseId(parseResp.getSelectedParses().get(0).getId()).user(DataUtils.getUser())
                .saveAnswer(false).chatMode("DATASOURCE").databaseId(databaseId)
                .confirmationToken(token).confirmed(confirmed).build();
        return chatQueryService.execute(req);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> response(QueryResult result) {
        assertNotNull(result);
        assertTrue(result.getResponse() instanceof Map);
        return (Map<String, Object>) result.getResponse();
    }

    @Test
    public void testReadNaturalLanguageAndDetail() throws Exception {
        DatabaseResp database = demoDatabase();
        Agent agent = createDatasourceAgent(database.getId(), true);
        ChatParseResp parseResp = parse("这个数据源有哪些模型", agent.getId(), database.getId());
        assertEquals(ParseResp.ParseState.COMPLETED, parseResp.getState());
        assertFalse(parseResp.getSelectedParses().isEmpty());
        assertEquals(DatasourceSemanticIntent.QUERY_MODE,
                parseResp.getSelectedParses().get(0).getQueryMode());

        QueryResult result =
                execute(parseResp, "这个数据源有哪些模型", agent.getId(), database.getId(), null, null);
        assertEquals(QueryState.SUCCESS, result.getQueryState());
        assertEquals(DatasourceSemanticIntent.QUERY_MODE, result.getQueryMode());
        Map<String, Object> response = response(result);
        assertEquals("metadata", response.get("type"));
        assertEquals("MODEL", response.get("entity"));
        List<DatasourceMetadataResp> metadataHolder = Collections.emptyList();
        assertTrue(metadataHolder.isEmpty());
        List<?> models = (List<?>) response.get("models");
        assertFalse(models.isEmpty());

        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(database.getId(), DataUtils.getUser());
        String modelName = metadata.getModels().get(0).getName();
        String detailCommand = String.format(
                "{\"action\":\"READ\",\"entity\":\"MODEL\",\"payload\":{\"name\":\"%s\"}}",
                modelName);
        ChatParseResp detailParse = parse(detailCommand, agent.getId(), database.getId());
        assertEquals(ParseResp.ParseState.COMPLETED, detailParse.getState());
        QueryResult detailResult =
                execute(detailParse, detailCommand, agent.getId(), database.getId(), null, null);
        Map<String, Object> detailResponse = response(detailResult);
        List<?> detailModels = (List<?>) detailResponse.get("models");
        assertFalse(detailModels.isEmpty());
        assertTrue(detailModels.size() <= models.size());

        ChatParseResp metricParse = parse("查看该数据源的指标和维度", agent.getId(), database.getId());
        assertEquals(ParseResp.ParseState.COMPLETED, metricParse.getState());
        QueryResult metricResult =
                execute(metricParse, "查看该数据源的指标和维度", agent.getId(), database.getId(), null, null);
        Map<String, Object> metricResponse = response(metricResult);
        assertEquals("METRIC", metricResponse.get("entity"));
    }

    @Test
    public void testWriteRequiresConfirmationAndExecutesOnce() throws Exception {
        DatabaseResp database = demoDatabase();
        Agent agent = createDatasourceAgent(database.getId(), true);
        long suffix = System.currentTimeMillis();
        Map<String, Object> modelPayload = new HashMap<>();
        modelPayload.put("name", "chat_metric_model_" + suffix);
        modelPayload.put("bizName", "chat_metric_model_" + suffix);
        modelPayload.put("sql", "select * from s2_pv_uv_statis");
        ModelResp model = datasourceMetadataService.createModel(database.getId(), modelPayload,
                DataUtils.getUser());
        try {
            String metricName = "chat_metric_" + suffix;
            String metricBizName = "chat_metric_biz_" + suffix;
            String command = String.format(
                    "{\"action\":\"CREATE\",\"entity\":\"METRIC\",\"payload\":{"
                            + "\"modelId\":%d,\"name\":\"%s\",\"bizName\":\"%s\","
                            + "\"expr\":\"pv\",\"defaultAgg\":\"SUM\"}}",
                    model.getId(), metricName, metricBizName);
            ChatParseResp parseResp = parse(command, agent.getId(), database.getId());
            assertEquals(ParseResp.ParseState.COMPLETED, parseResp.getState());
            QueryResult proposal =
                    execute(parseResp, command, agent.getId(), database.getId(), null, null);
            assertEquals(QueryState.SUCCESS, proposal.getQueryState());
            Map<String, Object> proposalResponse = response(proposal);
            assertEquals("confirmation", proposalResponse.get("type"));
            String token = (String) proposalResponse.get("token");
            assertNotNull(token);
            assertTrue(proposalResponse.get("proposedChange") instanceof Map);
            assertEquals(0, metricCount(database.getId(), model.getId(), metricBizName));

            ChatParseResp cancelledParse = parse(command, agent.getId(), database.getId());
            QueryResult cancelledProposal =
                    execute(cancelledParse, command, agent.getId(), database.getId(), null, null);
            String cancelToken = (String) response(cancelledProposal).get("token");
            QueryResult cancelled = execute(cancelledParse, command, agent.getId(),
                    database.getId(), cancelToken, false);
            assertEquals("cancelled", response(cancelled).get("type"));
            assertEquals(0, metricCount(database.getId(), model.getId(), metricBizName));
            QueryResult afterCancel = execute(cancelledParse, command, agent.getId(),
                    database.getId(), cancelToken, true);
            assertEquals(QueryState.INVALID, afterCancel.getQueryState());
            assertEquals(0, metricCount(database.getId(), model.getId(), metricBizName));

            QueryResult confirmed =
                    execute(parseResp, command, agent.getId(), database.getId(), token, true);
            assertEquals(QueryState.SUCCESS, confirmed.getQueryState());
            Map<String, Object> confirmedResponse = response(confirmed);
            assertEquals("result", confirmedResponse.get("type"));
            assertEquals(1, metricCount(database.getId(), model.getId(), metricBizName));
            assertNotNull(confirmedResponse.get("metadata"));

            QueryResult duplicate =
                    execute(parseResp, command, agent.getId(), database.getId(), token, true);
            assertEquals(QueryState.INVALID, duplicate.getQueryState());
            assertEquals(1, metricCount(database.getId(), model.getId(), metricBizName));
        } finally {
            datasourceMetadataService.deleteModel(database.getId(), model.getId(),
                    DataUtils.getUser());
        }
    }

    @Test
    public void testReadOnlyAgentCannotMaintain() throws Exception {
        DatabaseResp database = demoDatabase();
        Agent agent = createDatasourceAgent(database.getId(), false);
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(database.getId(), DataUtils.getUser());
        long modelId = metadata.getModels().get(0).getId();
        String command = String.format("{\"action\":\"UPDATE\",\"entity\":\"MODEL\",\"payload\":{"
                + "\"modelId\":%d,\"description\":\"should not change\"}}", modelId);
        ChatParseResp parseResp = parse(command, agent.getId(), database.getId());
        assertEquals(ParseResp.ParseState.COMPLETED, parseResp.getState());
        QueryResult result =
                execute(parseResp, command, agent.getId(), database.getId(), null, null);
        assertEquals(QueryState.INVALID, result.getQueryState());
        assertEquals("error", response(result).get("type"));
        assertTrue(String.valueOf(response(result).get("message")).contains("只读"));
    }

    @Test
    public void testPermissionAndDatasourceBoundary() {
        DatabaseResp database = demoDatabase();
        Agent agent = createDatasourceAgent(database.getId(), true);
        ChatParseResp noPermission = chatQueryService.parse(
                parseReq("这个数据源有哪些模型", agent.getId(), database.getId(), DataUtils.getUserAlice()));
        assertEquals(ParseResp.ParseState.FAILED, noPermission.getState());
        assertNotNull(noPermission.getErrorMsg());

        ChatParseResp wrongDatabase = parse("这个数据源有哪些模型", agent.getId(), 99999999L);
        assertEquals(ParseResp.ParseState.FAILED, wrongDatabase.getState());
        assertNotNull(wrongDatabase.getErrorMsg());
    }

    @Test
    public void testSchemaBuildPreviewDoesNotMutate() throws Exception {
        DatabaseResp database = demoDatabase();
        Agent agent = createDatasourceAgent(database.getId(), true);
        int before = datasourceMetadataService.getMetadata(database.getId(), DataUtils.getUser())
                .getModels().size();
        String command = "{\"action\":\"CREATE\",\"entity\":\"SCHEMA_BUILD\","
                + "\"payload\":{\"sql\":\"select * from s2_pv_uv_statis\"}}";
        ChatParseResp parseResp = parse(command, agent.getId(), database.getId());
        assertEquals(ParseResp.ParseState.COMPLETED, parseResp.getState());
        QueryResult result =
                execute(parseResp, command, agent.getId(), database.getId(), null, null);
        assertEquals(QueryState.SUCCESS, result.getQueryState());
        Map<String, Object> response = response(result);
        assertEquals("schema_preview", response.get("type"));
        assertTrue(response.get("models") instanceof Map);
        assertTrue(((Map<?, ?>) response.get("models")).size() > 0);
        assertEquals(before, datasourceMetadataService
                .getMetadata(database.getId(), DataUtils.getUser()).getModels().size());
    }

    @Test
    public void testUpdateModelResolvesTargetByName() throws Exception {
        DatabaseResp database = demoDatabase();
        Agent agent = createDatasourceAgent(database.getId(), true);
        long suffix = System.currentTimeMillis();
        String modelName = "chat_resolve_model_" + suffix;
        Map<String, Object> modelPayload = new HashMap<>();
        modelPayload.put("name", modelName);
        modelPayload.put("bizName", modelName);
        modelPayload.put("sql", "select * from s2_pv_uv_statis");
        ModelResp model = datasourceMetadataService.createModel(database.getId(), modelPayload,
                DataUtils.getUser());
        try {
            String command = String.format(
                    "{\"action\":\"UPDATE\",\"entity\":\"MODEL\",\"payload\":{"
                            + "\"name\":\"%s\",\"description\":\"resolved by name\"}}",
                    modelName);
            ChatParseResp parseResp = parse(command, agent.getId(), database.getId());
            assertEquals(ParseResp.ParseState.COMPLETED, parseResp.getState());
            QueryResult proposal = execute(parseResp, command, agent.getId(), database.getId(),
                    null, null);
            assertEquals(QueryState.SUCCESS, proposal.getQueryState());
            Map<String, Object> proposalResponse = response(proposal);
            assertEquals("confirmation", proposalResponse.get("type"));
            String token = (String) proposalResponse.get("token");
            QueryResult confirmed = execute(parseResp, command, agent.getId(), database.getId(),
                    token, true);
            assertEquals(QueryState.SUCCESS, confirmed.getQueryState());
            DatasourceMetadataResp metadata =
                    datasourceMetadataService.getMetadata(database.getId(), DataUtils.getUser());
            assertTrue(metadata.getModels().stream()
                    .anyMatch(item -> item.getId().equals(model.getId())
                            && "resolved by name".equals(item.getDescription())));
        } finally {
            datasourceMetadataService.deleteModel(database.getId(), model.getId(),
                    DataUtils.getUser());
        }
    }

    @Test
    public void testExistingAgentBehaviourRemainsUnchanged() {
        Agent datasetAgent = getAgentByName(S2VisitsDemo.AGENT_NAME);
        ChatParseResp parseResp = chatQueryService
                .parse(DataUtils.getChatParseReq(10, datasetAgent.getId(), "访问次数", false));
        if (!parseResp.getSelectedParses().isEmpty()) {
            assertFalse(DatasourceSemanticIntent.QUERY_MODE
                    .equals(parseResp.getSelectedParses().get(0).getQueryMode()));
        }
    }

    private int metricCount(Long databaseId, Long modelId, String bizName) {
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, DataUtils.getUser());
        return metadata.getModels().stream().filter(m -> m.getId().equals(modelId))
                .flatMap(m -> m.getMetrics().stream())
                .filter(metric -> bizName.equals(metric.getBizName())).toList().size();
    }
}
