package com.tencent.supersonic.chat.server.parser;

import com.tencent.supersonic.chat.api.pojo.request.ChatParseReq;
import com.tencent.supersonic.chat.api.pojo.response.ChatParseResp;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.agent.AgentToolType;
import com.tencent.supersonic.chat.server.agent.DatasetTool;
import com.tencent.supersonic.chat.server.agent.ToolConfig;
import com.tencent.supersonic.chat.server.pojo.ParseContext;
import com.tencent.supersonic.common.config.EmbeddingConfig;
import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.AppModule;
import com.tencent.supersonic.common.service.impl.ExemplarServiceImpl;
import com.tencent.supersonic.common.util.ContextUtils;
import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.api.pojo.request.QueryNLReq;
import com.tencent.supersonic.headless.api.pojo.response.ParseResp;
import com.tencent.supersonic.headless.chat.parser.ParserConfig;
import com.tencent.supersonic.headless.chat.parser.llm.OnePassSCSqlGenStrategy;
import com.tencent.supersonic.headless.server.facade.service.ChatLayerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static com.tencent.supersonic.headless.chat.parser.ParserConfig.PARSER_EXEMPLAR_RECALL_NUMBER;
import static com.tencent.supersonic.headless.chat.parser.ParserConfig.PARSER_SHOW_COUNT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Issue #53：大模型调用本身失败（ParseResp.ErrorType.LLM_CALL_FAILED）时，NL2SQLParser 不再做 MapModeEnum.ALL
 * 二轮解析（否则再耗一次 timeOut × maxRetries 也不可能成功）； 大模型有响应但 SQL 不可用时仍保留 ALL 二轮的原有语义。
 */
class NL2SQLParserAllRoundTest {

    private MockedStatic<ContextUtils> contextUtils;
    private ChatLayerService chatLayerService;
    private ExemplarServiceImpl exemplarService;
    private EmbeddingConfig embeddingConfig;
    private ParserConfig parserConfig;

    @BeforeEach
    void setUp() {
        contextUtils = Mockito.mockStatic(ContextUtils.class);
        chatLayerService = mock(ChatLayerService.class);
        exemplarService = mock(ExemplarServiceImpl.class);
        embeddingConfig = mock(EmbeddingConfig.class);
        parserConfig = mock(ParserConfig.class);
        contextUtils.when(() -> ContextUtils.getBean(ChatLayerService.class))
                .thenReturn(chatLayerService);
        contextUtils.when(() -> ContextUtils.getBean(ExemplarServiceImpl.class))
                .thenReturn(exemplarService);
        contextUtils.when(() -> ContextUtils.getBean(EmbeddingConfig.class))
                .thenReturn(embeddingConfig);
        contextUtils.when(() -> ContextUtils.getBean(ParserConfig.class)).thenReturn(parserConfig);
        when(embeddingConfig.getMemoryCollectionName(any())).thenReturn("memory-collection");
        when(parserConfig.getParameterValue(PARSER_EXEMPLAR_RECALL_NUMBER)).thenReturn("0");
        when(parserConfig.getParameterValue(PARSER_SHOW_COUNT)).thenReturn("3");
        when(exemplarService.recallExemplars(anyString(), anyString(), anyInt()))
                .thenReturn(Collections.emptyList());
    }

    @AfterEach
    void tearDown() {
        contextUtils.close();
    }

    /** agent 带 DATASET 工具、S2SQL_PARSER 应用绑定可用模型配置，LLM 开启。 */
    private ParseContext buildParseContext() {
        ChatModelConfig modelConfig = new ChatModelConfig();
        modelConfig.setModelName("slow-model-for-test");
        ChatApp chatApp = ChatApp.builder().name("语义SQL解析").appModule(AppModule.CHAT).enable(true)
                .chatModelConfig(modelConfig).build();
        Map<String, ChatApp> chatAppConfig = new HashMap<>();
        chatAppConfig.put(OnePassSCSqlGenStrategy.APP_KEY, chatApp);

        Agent agent = new Agent();
        agent.setName("test-agent");
        agent.setChatAppConfig(chatAppConfig);
        DatasetTool datasetTool = new DatasetTool();
        datasetTool.setId("1");
        datasetTool.setType(AgentToolType.DATASET);
        datasetTool.setDataSetIds(Collections.singletonList(1L));
        ToolConfig toolConfig = new ToolConfig();
        toolConfig.getTools().add(datasetTool);
        agent.setToolConfig(com.alibaba.fastjson.JSONObject.toJSONString(toolConfig));

        ChatParseReq request = ChatParseReq.builder().queryText("超音数访问次数").chatId(1).agentId(1)
                .user(User.getDefaultUser()).disableLLM(false).build();
        ParseContext parseContext = new ParseContext(request, new ChatParseResp(100L));
        parseContext.setAgent(agent);
        return parseContext;
    }

    /** 规则轮每次调用都返回单候选（使 LLM 轮得以运行）；LLM 轮/ALL 轮按各用例的 consecutive 返回值走。 */
    private ParseResp completedRuleResp() {
        ParseResp ruleResp = new ParseResp("超音数访问次数");
        ruleResp.setState(ParseResp.ParseState.COMPLETED);
        SemanticParseInfo parseInfo = new SemanticParseInfo();
        parseInfo.setScore(10D);
        // sort 需要 dataSetId
        parseInfo.setDataSet(
                SchemaElement.builder().id(1L).dataSetId(1L).name("超音数数据集").bizName("s2").build());
        ruleResp.setSelectedParses(Collections.singletonList(parseInfo));
        return ruleResp;
    }

    private ParseResp failedLlmResp(ParseResp.ErrorType errorType) {
        ParseResp resp = new ParseResp("超音数访问次数");
        resp.setState(ParseResp.ParseState.FAILED);
        resp.setErrorMsg("大模型调用超时（模型 slow-model-for-test，单次超时 60s，HTTP 重试 3 次，第 1 轮）："
                + "InterruptedIOException: timeout。请稍后重试");
        resp.setErrorType(errorType);
        return resp;
    }

    @Test
    void llmCallFailureSkipsAllSecondRound() {
        ParseResp llmResp = failedLlmResp(ParseResp.ErrorType.LLM_CALL_FAILED);
        // 规则轮 2 次（STRICT + MODERATE）+ LLM 轮 1 次；不再有 ALL 二轮（修复前为 4 次）
        when(chatLayerService.parse(any(QueryNLReq.class))).thenReturn(completedRuleResp(),
                completedRuleResp(), llmResp);

        ParseContext parseContext = buildParseContext();
        new NL2SQLParser().parse(parseContext);

        verify(chatLayerService, times(3)).parse(any(QueryNLReq.class));
        assertEquals(ParseResp.ParseState.FAILED, parseContext.getResponse().getState());
        assertEquals(ParseResp.ErrorType.LLM_CALL_FAILED,
                parseContext.getResponse().getErrorType());
        assertEquals(
                "大模型调用超时（模型 slow-model-for-test，单次超时 60s，HTTP 重试 3 次，第 1 轮）："
                        + "InterruptedIOException: timeout。请稍后重试",
                parseContext.getResponse().getErrorMsg());
    }

    @Test
    void failedWithoutLlmErrorTypeKeepsAllSecondRound() {
        ParseResp llmResp = failedLlmResp(null);
        ParseResp allRoundResp = failedLlmResp(null);
        allRoundResp.setErrorMsg("No semantic queries can be parsed out.");
        when(chatLayerService.parse(any(QueryNLReq.class))).thenReturn(completedRuleResp(),
                completedRuleResp(), llmResp, allRoundResp);

        ParseContext parseContext = buildParseContext();
        new NL2SQLParser().parse(parseContext);

        // 规则轮 2 次 + LLM 轮 1 次 + ALL 二轮 1 次：非大模型调用失败时保留原有语义
        verify(chatLayerService, times(4)).parse(any(QueryNLReq.class));
        assertEquals(ParseResp.ParseState.FAILED, parseContext.getResponse().getState());
        assertEquals("No semantic queries can be parsed out.",
                parseContext.getResponse().getErrorMsg());
    }
}
