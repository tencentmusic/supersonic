package com.tencent.supersonic.headless.chat.parser.llm;

import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.enums.Text2SQLType;
import com.tencent.supersonic.common.util.ContextUtils;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMReq;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMResp;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMSqlResp;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Issue #53：大模型调用本身失败（超时/网络/鉴权）时，LLMSqlParser 必须在 1 轮后停止（不再消耗 s2.recall.max.retries 轮）， 并把真实原因记录到
 * ChatQueryContext.llmErrorMsg，而不是被上层泛化成 "No semantic queries can be parsed out."。
 */
class LLMSqlParserTimeoutTest {

    /** 模拟真实 getLlmReq：把 chatAppConfig 透传给 LLMReq（失败原因从 llmReq 侧解析模型配置） */
    private LLMReq buildLlmReq(ChatQueryContext queryCtx) {
        LLMReq llmReq = new LLMReq();
        llmReq.setChatAppConfig(queryCtx.getRequest().getChatAppConfig());
        return llmReq;
    }

    private ChatQueryContext buildQueryContext() {
        ChatModelConfig modelConfig = new ChatModelConfig();
        modelConfig.setModelName("slow-model-for-test");
        modelConfig.setTimeOut(5L);
        modelConfig.setMaxRetries(3);
        ChatApp chatApp = ChatApp.builder().enable(true).chatModelConfig(modelConfig).build();
        Map<String, ChatApp> chatAppConfig = new HashMap<>();
        chatAppConfig.put(OnePassSCSqlGenStrategy.APP_KEY, chatApp);

        ChatQueryContext queryCtx = new ChatQueryContext();
        queryCtx.getRequest().setText2SQLType(Text2SQLType.LLM_OR_RULE);
        queryCtx.getRequest().setChatAppConfig(chatAppConfig);
        return queryCtx;
    }

    @Test
    void callFailureStopsAfterOneRoundAndRecordsRealReason() {
        try (MockedStatic<ContextUtils> contextUtils = Mockito.mockStatic(ContextUtils.class)) {
            LLMRequestService requestService = mock(LLMRequestService.class);
            LLMResponseService responseService = mock(LLMResponseService.class);
            LLMParserConfig parserConfig = mock(LLMParserConfig.class); // 测试直接 new 不会应用 @Value 默认值
            when(parserConfig.getRecallMaxRetries()).thenReturn(3);
            contextUtils.when(() -> ContextUtils.getBean(LLMRequestService.class))
                    .thenReturn(requestService);
            contextUtils.when(() -> ContextUtils.getBean(LLMResponseService.class))
                    .thenReturn(responseService);
            contextUtils.when(() -> ContextUtils.getBean(LLMParserConfig.class))
                    .thenReturn(parserConfig);
            when(requestService.getDataSetId(any())).thenReturn(1L);
            ChatQueryContext queryCtx = buildQueryContext();
            when(requestService.getLlmReq(any(), eq(1L))).thenReturn(buildLlmReq(queryCtx));
            when(requestService.runText2SQL(any()))
                    .thenThrow(new RuntimeException(new InterruptedIOException("timeout")));

            new LLMSqlParser().parse(queryCtx);

            // 修复前：调用失败也会消耗满 recallMaxRetries=3 轮；修复后 1 轮即停（issue #53）
            verify(requestService, times(1)).runText2SQL(any());
            verify(responseService, times(0)).addParseInfo(any(), any(), anyString(), any());

            String llmErrorMsg = queryCtx.getLlmErrorMsg();
            assertTrue(llmErrorMsg.contains("大模型调用超时"), llmErrorMsg);
            assertTrue(llmErrorMsg.contains("slow-model-for-test"), llmErrorMsg);
            assertTrue(llmErrorMsg.contains("单次超时 5s"), llmErrorMsg);
            assertTrue(llmErrorMsg.contains("HTTP 重试 3 次"), llmErrorMsg);
            assertTrue(llmErrorMsg.contains("第 1 轮"), llmErrorMsg);
            assertTrue(llmErrorMsg.contains("InterruptedIOException"), llmErrorMsg);
        }
    }

    @Test
    void emptySqlResponseStillRetriesByRecallRounds() {
        try (MockedStatic<ContextUtils> contextUtils = Mockito.mockStatic(ContextUtils.class)) {
            LLMRequestService requestService = mock(LLMRequestService.class);
            LLMResponseService responseService = mock(LLMResponseService.class);
            LLMParserConfig parserConfig = mock(LLMParserConfig.class);
            when(parserConfig.getRecallMaxRetries()).thenReturn(3);
            contextUtils.when(() -> ContextUtils.getBean(LLMRequestService.class))
                    .thenReturn(requestService);
            contextUtils.when(() -> ContextUtils.getBean(LLMResponseService.class))
                    .thenReturn(responseService);
            contextUtils.when(() -> ContextUtils.getBean(LLMParserConfig.class))
                    .thenReturn(parserConfig);
            when(requestService.getDataSetId(any())).thenReturn(1L);
            ChatQueryContext queryCtx = buildQueryContext();
            when(requestService.getLlmReq(any(), eq(1L))).thenReturn(buildLlmReq(queryCtx));
            // 大模型有返回但 SQL 不可用：仍按原语义换温度重试满 recallMaxRetries 轮
            when(requestService.runText2SQL(any())).thenReturn(new LLMResp());
            Mockito.when(responseService.getDeduplicationSqlResp(anyInt(), any())).thenReturn(
                    new HashMap<>(), new HashMap<>(),
                    Map.of("SELECT 1", LLMSqlResp.builder().sqlWeight(1D).build()));

            new LLMSqlParser().parse(queryCtx);

            verify(requestService, times(3)).runText2SQL(any());
            verify(responseService, times(1)).addParseInfo(any(), any(), eq("SELECT 1"), any());
            assertNull(queryCtx.getLlmErrorMsg(), "正常产出 SQL 时不应留下失败原因");
        }
    }

    @Test
    void describeLlmFailureDistinguishesTimeoutFromOtherFailures() {
        ChatModelConfig config = new ChatModelConfig();
        config.setModelName("m1");
        config.setTimeOut(60L);
        config.setMaxRetries(3);

        String timeoutMsg = LLMSqlParser.describeLlmFailure(
                new RuntimeException(new SocketTimeoutException("Read timed out")), config, 1);
        assertTrue(timeoutMsg.contains("大模型调用超时"), timeoutMsg);
        assertTrue(timeoutMsg.contains("请稍后重试，或在「模型管理」调大该模型的「超时时间(秒)」后重试"), timeoutMsg);

        String failureMsg = LLMSqlParser.describeLlmFailure(
                new RuntimeException(new IllegalStateException("401 Unauthorized")), config, 2);
        assertTrue(failureMsg.contains("大模型调用失败"), failureMsg);
        assertFalse(failureMsg.contains("大模型调用超时"), failureMsg);
        assertTrue(failureMsg.contains("第 2 轮"), failureMsg);

        // 解析器自身异常（未进入重试循环）
        String parserErrorMsg = LLMSqlParser.describeLlmFailure(
                new RuntimeException(new NullPointerException("chatApp is null")), null, 0);
        assertTrue(parserErrorMsg.contains("大模型解析异常"), parserErrorMsg);
        assertTrue(parserErrorMsg.contains("NullPointerException"), parserErrorMsg);
    }
}
