package com.tencent.supersonic.headless;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import com.tencent.supersonic.common.config.ChatModel;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.EmbeddingModelConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.service.ChatModelService;
import com.tencent.supersonic.util.DataUtils;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.provider.ModelFactory;
import dev.langchain4j.provider.ModelProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class LLMEnhancedModelBuildTest extends BaseApplication {

    private static final String TEST_PROVIDER = "LLM_ENHANCE_TEST";

    /** Mimics real llm output guided by the model-building exemplar. */
    private static final String LLM_MODEL_SCHEMA_JSON = "{" + "\"name\":\"大模型生成的部门模型\","
            + "\"bizName\":\"llm_user_department\"," + "\"description\":\"由大模型生成的模型描述\","
            + "\"filedSchemas\":[" + "{\"columnName\":\"user_name\",\"name\":\"用户名\","
            + "\"dataType\":\"VARCHAR\",\"expr\":\"user_name\","
            + "\"filedType\":\"primary_key\",\"agg\":\"NONE\"},"
            + "{\"columnName\":\"department\",\"name\":\"部门\","
            + "\"dataType\":\"VARCHAR\",\"expr\":\"department\","
            + "\"filedType\":\"dimension\",\"agg\":\"NONE\"},"
            + "{\"columnName\":\"imp_date\",\"name\":\"导入日期\","
            + "\"dataType\":\"VARCHAR\",\"expr\":\"imp_date\","
            + "\"filedType\":\"data_time\",\"agg\":\"NONE\"}" + "]}";

    @LocalServerPort
    private int port;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ChatModelService chatModelService;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final List<Runnable> cleanups = new ArrayList<>();

    @BeforeEach
    public void setUp() {
        ModelProvider.add(TEST_PROVIDER, new ModelFactory() {
            @Override
            public ChatLanguageModel createChatModel(ChatModelConfig modelConfig) {
                return messages -> Response.from(AiMessage.from(LLM_MODEL_SCHEMA_JSON));
            }

            @Override
            public OpenAiStreamingChatModel createChatStreamingModel(ChatModelConfig modelConfig) {
                throw new UnsupportedOperationException("Not supported yet.");
            }

            @Override
            public EmbeddingModel createEmbeddingModel(EmbeddingModelConfig embeddingModel) {
                throw new UnsupportedOperationException("Not supported yet.");
            }
        });
    }

    @AfterEach
    public void cleanup() {
        for (int i = cleanups.size() - 1; i >= 0; i--) {
            try {
                cleanups.get(i).run();
            } catch (Exception ignored) {
                // best effort cleanup
            }
        }
        cleanups.clear();
    }

    @Test
    public void buildModelSchemaReturnsExplicitErrorWhenNoChatModelIsConfigured() throws Exception {
        removeExistingChatModels();

        Map<String, Object> resp = buildModelSchema(true, null);

        Assertions.assertNotEquals(200, ((Number) resp.get("code")).intValue(),
                "should not silently fall back to rule result");
        String msg = String.valueOf(resp.get("msg"));
        Assertions.assertTrue(msg.contains("大模型"), "error message should be readable: " + msg);
    }

    @Test
    public void buildModelSchemaReturnsExplicitErrorWhenRequestedChatModelDoesNotExist()
            throws Exception {
        Map<String, Object> resp = buildModelSchema(true, 999999);

        Assertions.assertNotEquals(200, ((Number) resp.get("code")).intValue());
        String msg = String.valueOf(resp.get("msg"));
        Assertions.assertTrue(msg.contains("999999"),
                "error message should mention the missing chat model id: " + msg);
    }

    @Test
    public void buildModelSchemaUsesConfiguredChatModelWhenLlmEnhanced() throws Exception {
        Integer chatModelId = createChatModel();
        Map<String, Object> llmResp = buildModelSchema(true, chatModelId);
        Assertions.assertEquals(200, ((Number) llmResp.get("code")).intValue(),
                String.valueOf(llmResp.get("msg")));
        Map<String, Object> llmSchema = schemaOf(llmResp, "s2_user_department");
        Assertions.assertEquals("大模型生成的部门模型", llmSchema.get("name"));
        Assertions.assertEquals("llm_user_department", llmSchema.get("bizName"));
        Assertions.assertEquals("primary_key", columnOf(llmSchema, "user_name").get("filedType"));
        Assertions.assertEquals("categorical", columnOf(llmSchema, "department").get("filedType"));
        Assertions.assertEquals("partition_time", columnOf(llmSchema, "imp_date").get("filedType"));

        Map<String, Object> ruleResp = buildModelSchema(false, chatModelId);
        Assertions.assertEquals(200, ((Number) ruleResp.get("code")).intValue(),
                String.valueOf(ruleResp.get("msg")));
        Map<String, Object> ruleSchema = schemaOf(ruleResp, "s2_user_department");
        Assertions.assertNotEquals("大模型生成的部门模型", ruleSchema.get("name"),
                "rule path should not use llm output");
        // s2_user_department 有组合主键 (user_name, department)，规则路径应从键元数据识别为 primary_key
        Assertions.assertEquals("primary_key", columnOf(ruleSchema, "user_name").get("filedType"));
    }

    private Integer createChatModel() {
        User admin = DataUtils.getUser();
        ChatModel chatModel = new ChatModel();
        chatModel.setName("test-llm-" + System.currentTimeMillis());
        chatModel.setDescription("local fake chat model for llm-enhanced model build");
        chatModel.setConfig(ChatModelConfig.builder().provider(TEST_PROVIDER)
                .baseUrl("http://localhost:1").modelName("fake-model").build());
        chatModel.setIsOpen(1);
        ChatModel created = chatModelService.createChatModel(chatModel, admin);
        cleanups.add(() -> chatModelService.deleteChatModel(created.getId(), admin));
        return created.getId();
    }

    private void removeExistingChatModels() {
        User admin = DataUtils.getUser();
        for (ChatModel existing : new ArrayList<>(chatModelService.getChatModels(admin))) {
            chatModelService.deleteChatModel(existing.getId(), admin);
            cleanups.add(() -> recreateChatModel(existing));
        }
    }

    private void recreateChatModel(ChatModel existing) {
        ChatModel restored = new ChatModel();
        restored.setName(existing.getName());
        restored.setDescription(existing.getDescription());
        restored.setConfig(existing.getConfig());
        restored.setIsOpen(existing.getIsOpen());
        chatModelService.createChatModel(restored, DataUtils.getUser());
    }

    private Map<String, Object> buildModelSchema(boolean buildByLLM, Integer chatModelId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("databaseId", 1L);
        body.put("db", "semantic");
        body.put("tables", List.of("s2_user_department"));
        body.put("buildByLLM", buildByLLM);
        if (chatModelId != null) {
            body.put("chatModelId", chatModelId);
        }
        return apiPost("/api/semantic/model/buildModelSchema", body);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> schemaOf(Map<String, Object> resp, String table) {
        Map<String, Object> data = (Map<String, Object>) resp.get("data");
        Assertions.assertNotNull(data, "response data should not be null");
        Map<String, Object> schema = (Map<String, Object>) data.get(table);
        Assertions.assertNotNull(schema, "schema for table " + table + " should exist");
        return schema;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> columnOf(Map<String, Object> schema, String columnName) {
        List<Map<String, Object>> columns =
                (List<Map<String, Object>>) schema.get("semanticColumns");
        Assertions.assertNotNull(columns, "semanticColumns should not be null");
        return columns.stream().filter(column -> columnName.equals(column.get("columnName")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("column not found: " + columnName));
    }

    private Map<String, Object> apiPost(String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + adminJwt())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        return objectMapper.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
    }

    private String adminJwt() {
        UserWithPassword admin = UserWithPassword.get(1L, "admin", "admin", "admin@email", "", 1);
        return tokenService.generateToken(UserWithPassword.convert(admin), 3600_000L);
    }

}
