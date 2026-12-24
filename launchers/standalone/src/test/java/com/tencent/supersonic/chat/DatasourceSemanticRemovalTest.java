package com.tencent.supersonic.chat;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.tencent.supersonic.chat.api.pojo.request.ChatExecuteReq;
import com.tencent.supersonic.chat.api.pojo.request.ChatParseReq;
import com.tencent.supersonic.chat.api.pojo.response.ChatParseResp;
import com.tencent.supersonic.chat.api.pojo.response.QueryResult;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.agent.AgentToolType;
import com.tencent.supersonic.chat.server.rest.AgentController;
import com.tencent.supersonic.common.util.JsonUtil;
import com.tencent.supersonic.demo.S2VisitsDemo;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.api.pojo.response.QueryState;
import com.tencent.supersonic.headless.chat.query.rule.metric.MetricModelQuery;
import com.tencent.supersonic.util.DataUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class DatasourceSemanticRemovalTest extends BaseTest {

    @Autowired
    private AgentController agentController;

    @Test
    public void testAgentToolTypesOnlyExposeDatasetAndPlugin() {
        Map<AgentToolType, String> toolTypes = agentController.getToolTypes();
        assertEquals(2, toolTypes.size());
        assertTrue(toolTypes.containsKey(AgentToolType.DATASET));
        assertTrue(toolTypes.containsKey(AgentToolType.PLUGIN));
        assertTrue(toolTypes.keySet().stream().noneMatch(type -> "DATASOURCE".equals(type.name())));
    }

    @Test
    public void testLegacyRequestFieldsAreIgnoredByDefaultChatPipeline() throws Exception {
        Agent visitsAgent = getAgentByName(S2VisitsDemo.AGENT_NAME);

        String parseJson = String.format("{\"queryText\":\"超音数访问次数\",\"chatId\":%d,"
                + "\"agentId\":%d,\"disableLLM\":true,\"chatMode\":\"DATASOURCE\","
                + "\"databaseId\":1}", DataUtils.ONE_TURNS_CHAT_ID, visitsAgent.getId());
        ChatParseReq parseReq = JsonUtil.toObject(parseJson, ChatParseReq.class);
        parseReq.setUser(DataUtils.getUser());

        ChatParseResp parseResp = chatQueryService.parse(parseReq);
        assertTrue(parseResp.getSelectedParses().size() > 0);
        SemanticParseInfo parseInfo = parseResp.getSelectedParses().get(0);
        assertEquals(MetricModelQuery.QUERY_MODE, parseInfo.getQueryMode());

        String executeJson = String.format(
                "{\"queryText\":\"超音数访问次数\",\"chatId\":%d,"
                        + "\"agentId\":%d,\"parseId\":%d,\"queryId\":%d,\"saveAnswer\":false,"
                        + "\"chatMode\":\"DATASOURCE\",\"databaseId\":1,"
                        + "\"confirmationToken\":\"legacy-token\",\"confirmed\":true}",
                DataUtils.ONE_TURNS_CHAT_ID, visitsAgent.getId(), parseInfo.getId(),
                parseResp.getQueryId());
        ChatExecuteReq executeReq = JsonUtil.toObject(executeJson, ChatExecuteReq.class);
        executeReq.setUser(DataUtils.getUser());

        QueryResult result = chatQueryService.execute(executeReq);
        assertEquals(QueryState.SUCCESS, result.getQueryState());
        assertEquals(MetricModelQuery.QUERY_MODE, result.getQueryMode());
    }

    @Test
    public void testLegacyDatasourceToolConfigIsIgnored() throws Exception {
        Agent visitsAgent = getAgentByName(S2VisitsDemo.AGENT_NAME);
        JSONObject toolConfig = JSONObject.parseObject(visitsAgent.getToolConfig());
        JSONArray tools = toolConfig.getJSONArray("tools");
        JSONObject legacyTool = new JSONObject();
        legacyTool.put("id", "ds-1");
        legacyTool.put("name", "数据源语义");
        legacyTool.put("type", "DATASOURCE");
        legacyTool.put("databaseIds", Collections.singletonList(1L));
        legacyTool.put("allowMaintain", true);
        tools.add(legacyTool);

        Agent agent = new Agent();
        agent.setName("历史数据源工具助手-" + System.nanoTime());
        agent.setDescription("legacy datasource tool agent");
        agent.setStatus(1);
        agent.setEnableSearch(0);
        agent.setEnableFeedback(0);
        agent.setExamples(Collections.emptyList());
        agent.setToolConfig(toolConfig.toJSONString());

        Agent created = agentService.createAgent(agent, DataUtils.getUser());
        try {
            assertNotNull(created.getId());

            created.setDescription("updated legacy datasource tool agent");
            Agent updated = agentService.updateAgent(created, DataUtils.getUser());
            assertEquals("updated legacy datasource tool agent", updated.getDescription());

            ChatParseResp parseResp =
                    chatQueryService.parse(DataUtils.getChatParseReq(DataUtils.ONE_TURNS_CHAT_ID,
                            created.getId(), "超音数访问次数", false));
            assertTrue(parseResp.getSelectedParses().size() > 0);
        } finally {
            agentService.deleteAgent(created.getId());
        }
    }
}
