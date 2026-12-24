package com.tencent.supersonic.chat;

import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.chat.api.pojo.request.ChatParseReq;
import com.tencent.supersonic.chat.api.pojo.response.ChatParseResp;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.chat.server.service.ChatManageService;
import com.tencent.supersonic.chat.server.service.ChatQueryService;
import com.tencent.supersonic.demo.S2VisitsDemo;
import com.tencent.supersonic.headless.api.pojo.response.ParseResp;
import com.tencent.supersonic.util.DataUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #63：会话记录（s2_chat_query）插入失败时解析必须短路落 FAILED，绝不把 question_id=null
 * 的解析行写进 s2_chat_parse 撞 NOT NULL。
 *
 * <p>
 * 用 H2 模拟存量库未迁移场景：先 DROP 掉 #58 新增的 parse_state / parse_error_msg 两列，
 * 让 createChatQuery 的 insert 必败（等价内网 PG 缺列报 column does not exist）。修复前该异常
 * 被吞掉并返回 null questionId，解析继续走，最终在 batchSaveParseInfo 撞 NOT NULL 冒泡 500；
 * 修复后 parse 返回 FAILED + 提示 schema 迁移缺失的 errorMsg，且 s2_chat_parse 无孤儿解析行。
 * </p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class ChatParseCreateQueryFailureTest extends BaseApplication {

    @Autowired
    private ChatQueryService chatQueryService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ChatManageService chatManageService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Integer demoAgentId() {
        Optional<Agent> agent = agentService.getAgents().stream()
                .filter(a -> S2VisitsDemo.AGENT_NAME.equals(a.getName())).findFirst();
        assertTrue(agent.isPresent(), "demo agent not found");
        return agent.get().getId();
    }

    /** s2_chat_parse 不允许存在 question_id 在 s2_chat_query 中无对应行的孤儿解析行 */
    private long orphanParseRowCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM s2_chat_parse p "
                + "LEFT JOIN s2_chat_query q ON p.question_id = q.question_id "
                + "WHERE q.question_id IS NULL", Long.class);
        return count == null ? 0L : count;
    }

    // ---------------- 场景 1：存量库缺列（未迁移）→ FAILED 短路，无孤儿行 ----------------

    /**
     * DROP 掉 s2_chat_query 的 parse_state/parse_error_msg 两列模拟存量库未跑 20261223 迁移：
     * parse 必须返回 FAILED + 明确 errorMsg（含迁移提示），不再把 NOT NULL 违反冒泡成 500；
     * s2_chat_query 无本次问题行、s2_chat_parse 无孤儿行。
     */
    @Test
    public void createQueryInsertFailureShortCircuitsFailedWithoutOrphanParseRows() {
        Integer agentId = demoAgentId();
        Long chatId = chatManageService.addChat(DataUtils.getUser(),
                "create-fail-test-chat", agentId);
        String queryText = "create-fail-test-query-" + System.currentTimeMillis();
        ChatParseReq chatParseReq = DataUtils.getChatParseReq(chatId.intValue(), agentId,
                queryText, false);
        assertNull(chatParseReq.getQueryId(), "新会话首轮 queryId 必须为空，走 createChatQuery 路径");

        jdbcTemplate.execute("ALTER TABLE s2_chat_query DROP COLUMN parse_state");
        jdbcTemplate.execute("ALTER TABLE s2_chat_query DROP COLUMN parse_error_msg");
        try {
            ChatParseResp resp = chatQueryService.parse(chatParseReq);

            assertEquals(ParseResp.ParseState.FAILED, resp.getState(), String.valueOf(resp));
            assertNotNull(resp.getErrorMsg(), "FAILED 必须带明确原因");
            assertTrue(resp.getErrorMsg().contains("会话创建失败"),
                    "应说明会话创建失败: " + resp.getErrorMsg());
            assertTrue(resp.getErrorMsg().contains("迁移"),
                    "应提示检查 schema 迁移脚本: " + resp.getErrorMsg());
            assertNull(resp.getQueryId(), "短路 FAILED 时不应伪造 queryId");
            assertTrue(resp.getSelectedParses().isEmpty(),
                    "FAILED 短路不应产出候选解析: " + resp.getSelectedParses());

            Long queryRowCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM s2_chat_query WHERE query_text = ?", Long.class,
                    queryText);
            assertEquals(0L, queryRowCount, "插入失败的会话不应在 s2_chat_query 留下行");
            assertEquals(0L, orphanParseRowCount(), "s2_chat_parse 不允许孤儿解析行");
        } finally {
            // 还原列，避免污染同上下文的其它测试
            jdbcTemplate.execute("ALTER TABLE s2_chat_query ADD COLUMN IF NOT EXISTS "
                    + "parse_state varchar(20) DEFAULT NULL");
            jdbcTemplate.execute("ALTER TABLE s2_chat_query ADD COLUMN IF NOT EXISTS "
                    + "parse_error_msg varchar(2000) DEFAULT NULL");
        }
    }

    // ---------------- 场景 2：正常解析回归锚点 → 无孤儿行 ----------------

    /**
     * 正常路径（规则解析，不依赖大模型）解析出候选并落库后，s2_chat_parse 所有行的
     * question_id 必须都能在 s2_chat_query 找到对应行（等价 PG NOT NULL + 外键语义的回归锚点）。
     */
    @Test
    public void normalParseLeavesNoOrphanParseRows() {
        Integer agentId = demoAgentId();
        Long chatId = chatManageService.addChat(DataUtils.getUser(),
                "no-orphan-test-chat", agentId);
        ChatParseResp resp = chatQueryService.parse(
                DataUtils.getChatParseReq(chatId.intValue(), agentId, "超音数访问次数", false));

        assertNotNull(resp.getQueryId(), "正常解析必须返回 queryId");
        Long parseRowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM s2_chat_parse WHERE question_id = ?",
                Long.class, resp.getQueryId());
        // 本次会话的解析行必须落在库里（有候选才有行）；若本环境规则解析无候选则跳过该断言
        if (parseRowCount != null && parseRowCount > 0) {
            Long matchedRows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM s2_chat_parse p LEFT JOIN s2_chat_query q "
                            + "ON p.question_id = q.question_id WHERE p.question_id = ?",
                    Long.class, resp.getQueryId());
            assertEquals(parseRowCount, matchedRows, "本次解析行 question_id 必须全部有效");
        }
        assertEquals(0L, orphanParseRowCount(), "正常解析后 s2_chat_parse 不允许孤儿行");
    }
}
