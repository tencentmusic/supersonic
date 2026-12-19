package com.tencent.supersonic.headless.server.modeller;

import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.enums.AppModule;
import com.tencent.supersonic.common.util.ChatAppManager;
import com.tencent.supersonic.headless.api.pojo.DBColumn;
import com.tencent.supersonic.headless.api.pojo.DbSchema;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

class LLMSemanticModellerTest {

    private final LLMSemanticModeller modeller = new LLMSemanticModeller();

    @AfterEach
    void cleanUp() throws Exception {
        modeller.setExtractorOverride(null);
        setSpringContext(null);
        ChatAppManager.register(LLMSemanticModeller.APP_KEY,
                ChatApp.builder().prompt(LLMSemanticModeller.INSTRUCTION).name("构造数据语义模型")
                        .appModule(AppModule.HEADLESS).description("通过大模型来构造数据语义模型")
                        .enable(true).build());
    }

    @Test
    void keepsRuleResultWhenLlmBuildingIsNotRequested() {
        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(false);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals("用户部门信息", modelSchema.getName());
        Assertions.assertEquals("user_department", modelSchema.getBizName());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void keepsRuleResultWhenModelBuildingChatAppIsDisabled() {
        ChatAppManager.register(LLMSemanticModeller.APP_KEY,
                ChatApp.builder().prompt(LLMSemanticModeller.INSTRUCTION).name("构造数据语义模型")
                        .appModule(AppModule.HEADLESS).enable(false).build());
        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelConfig(ChatModelConfig.builder().provider("IN_MEMORY").build());

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

        Assertions.assertEquals("用户部门信息", modelSchema.getName());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void writesLlmResultBackIntoThePassedModelSchema() {
        modeller.setExtractorOverride((dbSchema, otherDbSchema) -> llmResult());
        configureEnvironment(false);

        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);

        modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req);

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
    void keepsRuleResultWhenLlmIsUnavailable() {
        configureEnvironment(false);
        ModelSchema modelSchema = existingModelSchema();
        ModelBuildReq req = new ModelBuildReq();
        req.setBuildByLLM(true);
        req.setChatModelConfig(ChatModelConfig.builder().provider("NOT_A_PROVIDER").build());

        Assertions.assertDoesNotThrow(
                () -> modeller.build(dbSchema(), Arrays.asList(dbSchema()), modelSchema, req));
        Assertions.assertEquals("用户部门信息", modelSchema.getName());
        Assertions.assertEquals(1, modelSchema.getSemanticColumns().size());
    }

    @Test
    void loadsModelBuildingExemplarsByDefault() {
        configureEnvironment(null);
        String exemplars = modeller.loadExemplarJson("s2-buildModel-exemplar.json");
        Assertions.assertTrue(exemplars.contains("s2_user_department"),
                "exemplars should be loaded when the switch is not configured");
    }

    @Test
    void loadsModelBuildingExemplarsWhenSwitchedOn() {
        configureEnvironment(true);
        String exemplars = modeller.loadExemplarJson("s2-buildModel-exemplar.json");
        Assertions.assertTrue(exemplars.contains("s2_user_department"));
    }

    @Test
    void doesNotLoadModelBuildingExemplarsWhenSwitchedOff() {
        configureEnvironment(false);
        Assertions.assertEquals("", modeller.loadExemplarJson("s2-buildModel-exemplar.json"));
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
        dbSchema.setDbColumns(Arrays.asList(
                new DBColumn("user_name", "VARCHAR", "", FieldType.categorical),
                new DBColumn("department", "VARCHAR", "", FieldType.categorical)));
        return dbSchema;
    }

    private void configureEnvironment(Boolean exemplarsEnabled) {
        Map<String, Object> properties = new HashMap<>();
        if (exemplarsEnabled != null) {
            properties.put("s2.model.building.exemplars.enabled",
                    String.valueOf(exemplarsEnabled));
        }
        GenericApplicationContext context = new GenericApplicationContext();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", properties));
        context.refresh();
        try {
            setSpringContext(context);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void setSpringContext(GenericApplicationContext context) throws Exception {
        Field field = com.tencent.supersonic.common.util.ContextUtils.class
                .getDeclaredField("context");
        field.setAccessible(true);
        field.set(null, context);
    }

}
