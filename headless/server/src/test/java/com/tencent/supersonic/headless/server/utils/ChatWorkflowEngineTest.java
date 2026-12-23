package com.tencent.supersonic.headless.server.utils;

import com.tencent.supersonic.headless.api.pojo.enums.ChatWorkflowState;
import com.tencent.supersonic.headless.api.pojo.response.ParseResp;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #53：解析最终没有任何候选时，ChatWorkflowEngine 不得用泛化的 "No semantic queries can be parsed out."
 * 覆盖大模型调用失败的真实原因。
 *
 * <p>
 * 测试模块的 test classpath 没有 spring.factories 注册的 SemanticParser，performParsing 为空操作， 恰好可以孤立地驱动
 * PARSING 分支的终态提升逻辑。
 * </p>
 */
class ChatWorkflowEngineTest {

    private ChatQueryContext buildContextAtParsing() {
        ChatQueryContext queryCtx = new ChatQueryContext();
        // mapInfo 有 key（即使匹配列表为空）才会从 PARSING 起步，跳过 MAPPING 失败分支
        queryCtx.getMapInfo().setMatchedElements(1L, List.of());
        ParseResp parseResp = new ParseResp("测试问题");
        queryCtx.setParseResp(parseResp);
        return queryCtx;
    }

    @Test
    void failedParsingPromotesLlmErrorInsteadOfGenericMessage() {
        ChatQueryContext queryCtx = buildContextAtParsing();
        queryCtx.setLlmErrorMsg("大模型调用超时（模型 slow-model-for-test，单次超时 1s，HTTP 重试 1 次，第 1 轮）："
                + "InterruptedIOException: timeout。请稍后重试，或在「模型管理」调大该模型的「超时时间(秒)」后重试");

        new ChatWorkflowEngine().start(ChatWorkflowState.MAPPING, queryCtx);

        ParseResp parseResp = queryCtx.getParseResp();
        assertEquals(ParseResp.ParseState.FAILED, parseResp.getState());
        assertTrue(parseResp.getErrorMsg().startsWith("大模型调用超时"),
                "应保留真实原因而不是泛化文案: " + parseResp.getErrorMsg());
        assertEquals(ParseResp.ErrorType.LLM_CALL_FAILED, parseResp.getErrorType());
    }

    @Test
    void failedParsingWithoutLlmErrorKeepsGenericMessage() {
        ChatQueryContext queryCtx = buildContextAtParsing();

        new ChatWorkflowEngine().start(ChatWorkflowState.MAPPING, queryCtx);

        ParseResp parseResp = queryCtx.getParseResp();
        assertEquals(ParseResp.ParseState.FAILED, parseResp.getState());
        assertEquals("No semantic queries can be parsed out.", parseResp.getErrorMsg());
        assertNull(parseResp.getErrorType());
    }
}
