package com.tencent.supersonic.headless.server.modeller;

import com.tencent.supersonic.common.config.ChatModel;
import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.enums.AppModule;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.service.ChatModelService;
import com.tencent.supersonic.common.util.ChatAppManager;
import com.tencent.supersonic.headless.api.pojo.DBColumn;
import com.tencent.supersonic.headless.api.pojo.DbSchema;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class LLMSemanticModellerTest {

    private final LLMSemanticModeller modeller = new LLMSemanticModeller();

    private ChatModelService chatModelService;

    @BeforeEach
    void setUp() {
        chatModelService = Mockito.mock(ChatModelService.class);
    }

    @AfterEach
    void cleanUp() throws Exception {
        modeller.setModelSchemaGenerator(null);
        setSpringContext(null);
        registerChatApp(null, true);
    }

    @Test
    void keepsRuleResultWhenLlmBuildingIsNotRequested() {
        registerChatApp(null, true);
        AtomicInteger calls = new AtomicInteger();
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> {
            calls.incrementAndGet();
            return llmResult();
        });
        configureEnvironment(false, chatModelService);
        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(false);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals(0, calls.get(), "LLM must not be called when not requested");
        Assertions.assertEquals("用户部门信息", modelSchema.getName());
        Assertions.assertEquals("user_department", modelSchema.getBizName());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void throwsExplicitErrorWhenModelBuildingChatAppIsDisabled() {
        registerChatApp(null, false);
        configureEnvironment(false, chatModelService);
        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("构造数据语义模型"),
                "error should point at the disabled model-building app: " + error.getMessage());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void writesLlmResultBackIntoThePassedModelSchema() {
        registerChatApp(null, true);
        AtomicReference<ChatModelConfig> usedConfig = new AtomicReference<>();
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> {
            usedConfig.set(config);
            return llmResult();
        });
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        ChatModelConfig requestConfig =
                ChatModelConfig.builder().provider("OPEN_AI").modelName("request-model").build();
        req.setChatModelConfig(requestConfig);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals(requestConfig, usedConfig.get());
        Assertions.assertEquals("用户部门信息", modelSchema.getName());
        Assertions.assertEquals("UserDepartmentInfo", modelSchema.getBizName());
        Assertions.assertEquals("记录用户所属的部门信息", modelSchema.getDescription());
        Assertions.assertEquals(2, modelSchema.getSemanticColumns().size());
        Assertions.assertEquals(FieldType.primary_key,
                modelSchema.getColumnByName("user_name").getFiledType());
        Assertions.assertEquals(FieldType.categorical,
                modelSchema.getColumnByName("department").getFiledType());
    }

    @Test
    void resolvesChatModelByRequestChatModelId() {
        registerChatApp(null, true);
        when(chatModelService.getChatModel(7)).thenReturn(chatModel(7, "model-7"));
        AtomicReference<ChatModelConfig> usedConfig = captureUsedConfig();
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelId(7);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals("model-7", usedConfig.get().getModelName());
        Assertions.assertEquals(2, modelSchema.getSemanticColumns().size());
    }

    @Test
    void throwsExplicitErrorWhenRequestChatModelIdDoesNotExist() {
        registerChatApp(null, true);
        when(chatModelService.getChatModel(404)).thenReturn(null);
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelId(404);

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("404"),
                "error should mention the missing chat model id: " + error.getMessage());
    }

    @Test
    void usesChatModelConfiguredOnModelBuildingChatApp() {
        registerChatApp(9, true);
        when(chatModelService.getChatModel(9)).thenReturn(chatModel(9, "app-model"));
        AtomicReference<ChatModelConfig> usedConfig = captureUsedConfig();
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals("app-model", usedConfig.get().getModelName());
    }

    @Test
    void fallsBackToFirstAvailableChatModel() {
        registerChatApp(null, true);
        when(chatModelService.getChatModels(any())).thenReturn(new ArrayList<>(
                Arrays.asList(chatModel(3, "first-model"), chatModel(5, "second-model"))));
        AtomicReference<ChatModelConfig> usedConfig = captureUsedConfig();
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals("first-model", usedConfig.get().getModelName());
    }

    @Test
    void throwsExplicitErrorWhenNoChatModelIsAvailable() {
        registerChatApp(null, true);
        when(chatModelService.getChatModels(any())).thenReturn(Collections.emptyList());
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("大模型"),
                "error should mention chat model configuration: " + error.getMessage());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void throwsExplicitErrorWhenLlmProviderIsUnavailable() {
        registerChatApp(null, true);
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelConfig(ChatModelConfig.builder().provider("NOT_A_PROVIDER")
                .baseUrl("http://localhost:1").build());

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("NOT_A_PROVIDER"),
                "error should carry the provider failure reason: " + error.getMessage());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void throwsExplicitErrorWhenLlmGenerationThrows() {
        registerChatApp(null, true);
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> {
            throw new IllegalStateException("request timed out");
        });
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelConfig(ChatModelConfig.builder().provider("OPEN_AI").build());

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("request timed out"),
                "error should carry the failure reason: " + error.getMessage());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void throwsExplicitErrorWhenLlmReturnsEmptySchema() {
        registerChatApp(null, true);
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> null);
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelConfig(ChatModelConfig.builder().provider("OPEN_AI").build());

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("未返回"),
                "error should explain empty llm result: " + error.getMessage());
    }

    @Test
    void prefersRequestChatModelConfigOverRequestChatModelId() {
        registerChatApp(null, true);
        when(chatModelService.getChatModel(7)).thenReturn(chatModel(7, "model-7"));
        AtomicReference<ChatModelConfig> usedConfig = captureUsedConfig();
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelId(7);
        ChatModelConfig requestConfig = ChatModelConfig.builder().provider("OPEN_AI")
                .modelName("request-config-model").build();
        req.setChatModelConfig(requestConfig);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals(requestConfig, usedConfig.get());
    }

    @Test
    void prefersRequestChatModelIdOverAppChatModelId() {
        registerChatApp(9, true);
        when(chatModelService.getChatModel(7)).thenReturn(chatModel(7, "model-7"));
        when(chatModelService.getChatModel(9)).thenReturn(chatModel(9, "app-model"));
        AtomicReference<ChatModelConfig> usedConfig = captureUsedConfig();
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelId(7);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals("model-7", usedConfig.get().getModelName());
    }

    @Test
    void treatsEmptyGeneratedSchemaAsFailure() {
        registerChatApp(null, true);
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> new ModelSchema());
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelConfig(ChatModelConfig.builder().provider("OPEN_AI").build());

        InvalidArgumentException error = Assertions.assertThrows(InvalidArgumentException.class,
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));

        Assertions.assertTrue(error.getMessage().contains("未返回"),
                "empty llm schema should be reported: " + error.getMessage());
        Assertions.assertEquals("用户部门信息", modelSchema.getName());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void skipsLlmWhenRequestAlreadyCarriesConfirmedModelSchema() {
        registerChatApp(null, false);
        AtomicInteger calls = new AtomicInteger();
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> {
            calls.incrementAndGet();
            return llmResult();
        });
        configureEnvironment(false, chatModelService);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setModelSchema(llmResult());

        Assertions.assertDoesNotThrow(
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));
        Assertions.assertEquals(0, calls.get(), "LLM must not be called on the save path");
    }

    @Test
    void loadsModelBuildingExemplarsByDefault() {
        configureEnvironment(null, chatModelService);
        String exemplars = modeller.loadExemplarJson("s2-buildModel-exemplar.json");
        Assertions.assertTrue(exemplars.contains("s2_user_department"),
                "exemplars should be loaded when the switch is not configured");
    }

    @Test
    void loadsModelBuildingExemplarsWhenSwitchedOn() {
        configureEnvironment(true, chatModelService);
        String exemplars = modeller.loadExemplarJson("s2-buildModel-exemplar.json");
        Assertions.assertTrue(exemplars.contains("s2_user_department"));
    }

    @Test
    void doesNotLoadModelBuildingExemplarsWhenSwitchedOff() {
        configureEnvironment(false, chatModelService);
        Assertions.assertEquals("", modeller.loadExemplarJson("s2-buildModel-exemplar.json"));
    }

    private AtomicReference<ChatModelConfig> captureUsedConfig() {
        AtomicReference<ChatModelConfig> usedConfig = new AtomicReference<>();
        modeller.setModelSchemaGenerator((dbSchema, otherDbSchema, config) -> {
            usedConfig.set(config);
            return llmResult();
        });
        return usedConfig;
    }

    private void registerChatApp(Integer chatModelId, boolean enable) {
        ChatAppManager.register(LLMSemanticModeller.APP_KEY,
                ChatApp.builder().prompt(LLMSemanticModeller.INSTRUCTION).name("构造数据语义模型")
                        .appModule(AppModule.HEADLESS).description("通过大模型来构造数据语义模型").enable(enable)
                        .chatModelId(chatModelId).build());
    }

    private ChatModel chatModel(Integer id, String modelName) {
        ChatModel chatModel = new ChatModel();
        chatModel.setId(id);
        chatModel.setName(modelName);
        chatModel.setConfig(ChatModelConfig.builder().provider("OPEN_AI")
                .baseUrl("http://localhost:1").modelName(modelName).build());
        return chatModel;
    }

    private ModelSchema llmResult() {
        ModelSchema generated = new ModelSchema();
        generated.setName("用户部门信息");
        generated.setBizName("UserDepartmentInfo");
        generated.setDescription("记录用户所属的部门信息");
        SemanticColumn userName = new SemanticColumn();
        userName.setColumnName("user_name");
        userName.setName("用户名");
        userName.setFiledType(FieldType.primary_key);
        SemanticColumn department = new SemanticColumn();
        department.setColumnName("department");
        department.setName("部门");
        department.setFiledType(FieldType.categorical);
        generated.setSemanticColumns(new ArrayList<>(Arrays.asList(userName, department)));
        return generated;
    }

    private ModelSchema existingModelSchema() {
        ModelSchema modelSchema = new ModelSchema();
        modelSchema.setName("用户部门信息");
        modelSchema.setBizName("user_department");
        SemanticColumn col = new SemanticColumn();
        col.setColumnName("user_name");
        col.setName("user_name");
        col.setFiledType(FieldType.categorical);
        modelSchema.setSemanticColumns(new ArrayList<>(Arrays.asList(col)));
        return modelSchema;
    }

    private DbSchema dbSchema() {
        DbSchema dbSchema = new DbSchema();
        dbSchema.setTable("s2_user_department");
        dbSchema.setDbColumns(
                Arrays.asList(new DBColumn("user_name", "VARCHAR", "", FieldType.categorical),
                        new DBColumn("department", "VARCHAR", "", FieldType.categorical)));
        return dbSchema;
    }

    private void configureEnvironment(Boolean exemplarsEnabled,
            ChatModelService chatModelServiceBean) {
        Map<String, Object> properties = new HashMap<>();
        if (exemplarsEnabled != null) {
            properties.put("s2.model.building.exemplars.enabled", String.valueOf(exemplarsEnabled));
        }
        GenericApplicationContext context = new GenericApplicationContext();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", properties));
        if (chatModelServiceBean != null) {
            context.getBeanFactory().registerSingleton("chatModelService", chatModelServiceBean);
        }
        context.refresh();
        try {
            setSpringContext(context);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void setSpringContext(GenericApplicationContext context) throws Exception {
        Field field =
                com.tencent.supersonic.common.util.ContextUtils.class.getDeclaredField("context");
        field.setAccessible(true);
        field.set(null, context);
    }

}
