package com.tencent.supersonic.headless.chat.parser.llm;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

@Configuration
@Data
public class LLMParserConfig {
    /**
     * 大模型解析（LLMSqlParser）的召回重试轮数（s2.recall.max.retries，默认 3）： 大模型返回的 SQL
     * 不可用时换温度重试的轮数。注意：大模型“调用本身失败”（超时/网络/鉴权）时不消耗轮数， 直接失败并返回真实原因（issue #53），因此 LLM 解析失败的最坏耗时 =
     * ChatModelConfig.timeOut × maxRetries。
     */
    @Value("${s2.recall.max.retries:3}")
    private int recallMaxRetries;

    @Value("${s2.tag.topn:20}")
    private Integer tagTopN;

    @Value("${s2.all.model:false}")
    private Boolean allModel;
}
