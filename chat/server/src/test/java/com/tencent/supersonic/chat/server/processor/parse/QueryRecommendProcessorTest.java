package com.tencent.supersonic.chat.server.processor.parse;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.tencent.supersonic.chat.api.pojo.request.ChatParseReq;
import com.tencent.supersonic.chat.api.pojo.response.ChatParseResp;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.persistence.dataobject.ChatQueryDO;
import com.tencent.supersonic.chat.server.persistence.repository.ChatQueryRepository;
import com.tencent.supersonic.chat.server.pojo.ParseContext;
import com.tencent.supersonic.common.config.EmbeddingConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.service.ExemplarService;
import com.tencent.supersonic.common.util.ContextUtils;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * issue #53：相似问题推荐异步回写 s2_chat_query 时只能更新 similar_queries 一列， 整行回写会用解析完成前读到的 parse_state=PENDING
 * 覆盖刚落库的 COMPLETED/FAILED 终态。
 */
class QueryRecommendProcessorTest {

    @BeforeAll
    static void initTableInfo() {
        // UpdateWrapper.lambda() 依赖 MyBatis-Plus 的实体元数据缓存，纯单测没有 Spring 启动过程，手动初始化
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ChatQueryDO.class);
    }

    @Test
    void updatesOnlySimilarQueriesColumnWithoutReadingWholeRow() {
        try (MockedStatic<ContextUtils> contextUtils = Mockito.mockStatic(ContextUtils.class)) {
            ExemplarService exemplarService = mock(ExemplarService.class);
            EmbeddingConfig embeddingConfig = mock(EmbeddingConfig.class);
            ChatQueryRepository chatQueryRepository = mock(ChatQueryRepository.class);
            contextUtils.when(() -> ContextUtils.getBean(ExemplarService.class))
                    .thenReturn(exemplarService);
            contextUtils.when(() -> ContextUtils.getBean(EmbeddingConfig.class))
                    .thenReturn(embeddingConfig);
            contextUtils.when(() -> ContextUtils.getBean(ChatQueryRepository.class))
                    .thenReturn(chatQueryRepository);
            when(embeddingConfig.getMemoryCollectionName(any())).thenReturn("memory-collection");
            when(exemplarService.recallExemplars(any(), any(), anyInt()))
                    .thenReturn(Collections.emptyList());

            ChatParseReq request = ChatParseReq.builder().queryText("超音数访问次数").chatId(1).agentId(1)
                    .user(User.getDefaultUser()).build();
            ParseContext parseContext = new ParseContext(request, new ChatParseResp(100L));
            Agent agent = new Agent();
            agent.setId(1);
            parseContext.setAgent(agent);
            // process() 异步执行，这里同步调用 doProcess 以便静态 mock 生效
            new QueryRecommendProcessor().doProcess(parseContext);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<UpdateWrapper<ChatQueryDO>> wrapperCaptor =
                    ArgumentCaptor.forClass(UpdateWrapper.class);
            verify(chatQueryRepository).updateChatQuery(isNull(), wrapperCaptor.capture());
            String sqlSet = wrapperCaptor.getValue().getSqlSet();
            assertTrue(sqlSet.contains("similar_queries"), sqlSet);
            assertFalse(sqlSet.contains("parse_state"), "不得整行回写覆盖解析终态: " + sqlSet);
            verify(chatQueryRepository, never()).getChatQueryDO(any());
        }
    }
}
