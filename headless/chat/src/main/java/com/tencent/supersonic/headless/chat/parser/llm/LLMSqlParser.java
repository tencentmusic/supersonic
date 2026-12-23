package com.tencent.supersonic.headless.chat.parser.llm;

import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.util.ContextUtils;
import com.tencent.supersonic.common.util.ExceptionUtils;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import com.tencent.supersonic.headless.chat.parser.SemanticParser;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMReq;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMResp;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMSqlResp;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections.MapUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;

/**
 * LLMSqlParser uses large language model to understand query semantics and generate S2SQL
 * statements to be executed by the semantic query engine.
 */
@Slf4j
public class LLMSqlParser implements SemanticParser {

    @Override
    public void parse(ChatQueryContext queryCtx) {
        try {
            // 1.determine whether to skip this parser.
            if (!queryCtx.getRequest().getText2SQLType().enableLLM()) {
                return;
            }
            // 2.get dataSetId from queryCtx and chatCtx.
            LLMRequestService requestService = ContextUtils.getBean(LLMRequestService.class);
            Long dataSetId = requestService.getDataSetId(queryCtx);
            if (dataSetId == null) {
                return;
            }
            log.info("try generating query statement for query:{}, dataSetId:{}",
                    queryCtx.getRequest().getQueryText(), dataSetId);

            // 3.invoke LLM service to do parsing.
            tryParse(queryCtx, dataSetId);
        } catch (Exception e) {
            // 大模型解析器的任何异常都不能静默吞掉（issue #53）：把真实原因记在 queryCtx 上，
            // 由 ChatWorkflowEngine 在最终没有候选时提升为 errorMsg 并标记 LLM_CALL_FAILED
            log.error("failed to parse query by llm, query:{}",
                    queryCtx.getRequest().getQueryText(), e);
            queryCtx.setLlmErrorMsg(describeLlmFailure(e,
                    resolveChatModelConfig(queryCtx.getRequest().getChatAppConfig()), 0));
        }
    }

    private void tryParse(ChatQueryContext queryCtx, Long dataSetId) {
        LLMRequestService requestService = ContextUtils.getBean(LLMRequestService.class);
        LLMResponseService responseService = ContextUtils.getBean(LLMResponseService.class);
        int maxRetries = ContextUtils.getBean(LLMParserConfig.class).getRecallMaxRetries();

        LLMReq llmReq = requestService.getLlmReq(queryCtx, dataSetId);

        int currentRetry = 1;
        Map<String, LLMSqlResp> sqlRespMap = new HashMap<>();
        ParseResult parseResult = null;
        while (currentRetry <= maxRetries) {
            log.info("currentRetryRound:{}, start runText2SQL", currentRetry);
            try {
                LLMResp llmResp = requestService.runText2SQL(llmReq);
                if (Objects.nonNull(llmResp)) {
                    // deduplicate the S2SQL result list and build parserInfo
                    sqlRespMap = responseService.getDeduplicationSqlResp(currentRetry, llmResp);
                    if (MapUtils.isNotEmpty(sqlRespMap)) {
                        parseResult = ParseResult.builder().dataSetId(dataSetId).llmReq(llmReq)
                                .llmResp(llmResp).build();
                        break;
                    }
                    // 大模型有返回但 SQL 不可用：提高温度再来一轮（走到下面的温度调整逻辑）
                }
            } catch (Exception e) {
                // 调用本身失败（超时/网络/鉴权等）：langchain4j 内部已按 ChatModelConfig.maxRetries 重试过，
                // 换温度再调没有意义，直接停止本轮之后的重试，把最坏耗时从
                // timeOut × maxRetries × s2.recall.max.retries 压到 timeOut × maxRetries（issue #53）
                log.error("currentRetryRound:{}, runText2SQL failed", currentRetry, e);
                queryCtx.setLlmErrorMsg(describeLlmFailure(e,
                        resolveChatModelConfig(llmReq.getChatAppConfig()), currentRetry));
                return;
            }
            ChatModelConfig chatModelConfig =
                    OnePassSCSqlGenStrategy.getRequiredChatApp(llmReq).getChatModelConfig();
            Double temperature = chatModelConfig.getTemperature();
            if (temperature == 0) {
                // 报错时增加随机性，减少无效重试
                chatModelConfig.setTemperature(0.5);
            }
            currentRetry++;
        }
        if (MapUtils.isEmpty(sqlRespMap)) {
            return;
        }
        for (Entry<String, LLMSqlResp> entry : sqlRespMap.entrySet()) {
            String sql = entry.getKey();
            double sqlWeight = entry.getValue().getSqlWeight();
            responseService.addParseInfo(queryCtx, parseResult, sql, sqlWeight);
        }
    }

    /** 从 S2SQL_PARSER 应用配置里取大模型配置，只为拼装失败原因，取不到（如未绑定模型）时返回 null 而不抛出。 */
    private static ChatModelConfig resolveChatModelConfig(Map<String, ChatApp> chatAppConfig) {
        ChatApp chatApp =
                chatAppConfig == null ? null : chatAppConfig.get(OnePassSCSqlGenStrategy.APP_KEY);
        return chatApp == null ? null : chatApp.getChatModelConfig();
    }

    /**
     * 把大模型调用异常整理成可直接展示给用户的失败原因：区分超时与其它失败，带上模型名、单次超时与 HTTP 重试次数、失败轮次和底层异常摘要。
     *
     * @param failedRound 失败的召回轮次（从 1 开始）；0 表示不是在重试循环内抛出的（解析器自身异常）
     */
    static String describeLlmFailure(Exception e, ChatModelConfig chatModelConfig,
            int failedRound) {
        // 超时在异常链上往往不是根因帧（如 okhttp InterruptedIOException: timeout 下挂 SocketException: Socket
        // closed）
        String detail = ExceptionUtils.describeFrame(ExceptionUtils.mostRelevantCause(e));
        boolean timeoutLike = ExceptionUtils.isTimeout(e);
        String model =
                chatModelConfig == null || StringUtils.isBlank(chatModelConfig.getModelName())
                        ? "未指定模型"
                        : chatModelConfig.getModelName();
        String timeout = chatModelConfig == null || chatModelConfig.getTimeOut() == null ? ""
                : "，单次超时 " + chatModelConfig.getTimeOut() + "s";
        String httpRetries = chatModelConfig == null || chatModelConfig.getMaxRetries() == null ? ""
                : "，HTTP 重试 " + chatModelConfig.getMaxRetries() + " 次";
        String round = failedRound > 0 ? "，第 " + failedRound + " 轮" : "";
        String kind;
        if (failedRound <= 0) {
            kind = "大模型解析异常";
        } else {
            kind = timeoutLike ? "大模型调用超时" : "大模型调用失败";
        }
        String advice =
                timeoutLike ? "请稍后重试，或在「模型管理」调大该模型的「超时时间(秒)」后重试" : "请检查该模型的地址、密钥与网络连通性，或稍后重试";
        return String.format("%s（模型 %s%s%s%s）：%s。%s", kind, model, timeout, httpRetries, round,
                detail, advice);
    }

}
