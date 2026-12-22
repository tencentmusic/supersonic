package com.tencent.supersonic.headless.chat.parser.llm;

import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMReq;
import org.junit.Assert;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

/**
 * Issue #27: missing chatApp / chatModelConfig must fail with an explicit business exception
 * instead of a bare NPE.
 */
class OnePassSCSqlGenStrategyTest {

    @Test
    void testNullChatAppConfigThrowsBusinessException() {
        LLMReq llmReq = new LLMReq();
        try {
            OnePassSCSqlGenStrategy.getRequiredChatApp(llmReq);
            Assert.fail("expect InvalidArgumentException");
        } catch (InvalidArgumentException e) {
            Assert.assertTrue(e.getMessage().contains("S2SQL_PARSER"));
        }
    }

    @Test
    void testChatAppWithoutModelConfigThrowsBusinessException() {
        LLMReq llmReq = new LLMReq();
        Map<String, ChatApp> chatAppConfig = new HashMap<>();
        chatAppConfig.put(OnePassSCSqlGenStrategy.APP_KEY, ChatApp.builder().build());
        llmReq.setChatAppConfig(chatAppConfig);
        try {
            OnePassSCSqlGenStrategy.getRequiredChatApp(llmReq);
            Assert.fail("expect InvalidArgumentException");
        } catch (InvalidArgumentException e) {
            Assert.assertTrue(e.getMessage().contains("S2SQL_PARSER"));
        }
    }

    @Test
    void testValidChatAppConfigResolved() {
        LLMReq llmReq = new LLMReq();
        Map<String, ChatApp> chatAppConfig = new HashMap<>();
        ChatApp chatApp = ChatApp.builder().chatModelConfig(new ChatModelConfig()).build();
        chatAppConfig.put(OnePassSCSqlGenStrategy.APP_KEY, chatApp);
        llmReq.setChatAppConfig(chatAppConfig);
        Assert.assertSame(chatApp, OnePassSCSqlGenStrategy.getRequiredChatApp(llmReq));
    }
}
