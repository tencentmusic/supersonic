package com.tencent.supersonic.chat;

import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.chat.api.pojo.request.PageQueryInfoReq;
import com.tencent.supersonic.chat.api.pojo.response.QueryResp;
import com.tencent.supersonic.chat.server.persistence.dataobject.ChatQueryDO;
import com.tencent.supersonic.chat.server.persistence.mapper.ChatQueryDOMapper;
import com.tencent.supersonic.chat.server.persistence.repository.ChatQueryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression test for issue #33: queryShowCase used the MySQL-only {@code LIMIT offset, count}
 * syntax, which breaks on PostgreSQL. The mapper now uses dialect-neutral
 * {@code LIMIT count OFFSET offset}, verified here on H2 (also valid on MySQL and PostgreSQL).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class ShowCaseQueryTest extends BaseApplication {

    /** Isolated agent id so data from other tests never interferes. */
    private static final int AGENT_ID = 999001;
    private static final String USER_NAME = "showCaseTestUser";

    @Autowired
    private ChatQueryDOMapper chatQueryDOMapper;

    @Autowired
    private ChatQueryRepository chatQueryRepository;

    @Test
    public void testQueryShowCaseLimitOffset() {
        for (long chatId : new long[] {90001L, 90002L, 90003L}) {
            ChatQueryDO chatQueryDO = new ChatQueryDO();
            chatQueryDO.setAgentId(AGENT_ID);
            chatQueryDO.setChatId(chatId);
            chatQueryDO.setUserName(USER_NAME);
            chatQueryDO.setQueryState(1);
            chatQueryDO.setScore(5);
            chatQueryDO.setQueryText("showcase limit offset test");
            chatQueryDO.setQueryResult("{}");
            chatQueryDO.setCreateTime(new Date());
            chatQueryDOMapper.insert(chatQueryDO);
        }

        // page 1: offset 0, size 2 -> the two highest chat_ids
        PageQueryInfoReq pageQueryInfoReq = new PageQueryInfoReq();
        pageQueryInfoReq.setCurrent(1);
        pageQueryInfoReq.setPageSize(2);
        List<QueryResp> page1 = chatQueryRepository.queryShowCase(pageQueryInfoReq, AGENT_ID);
        assertEquals(2, page1.size());

        // page 2: offset 2, size 2 -> only the remaining row
        pageQueryInfoReq.setCurrent(2);
        List<QueryResp> page2 = chatQueryRepository.queryShowCase(pageQueryInfoReq, AGENT_ID);
        assertEquals(1, page2.size());
    }
}
