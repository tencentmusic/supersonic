package com.tencent.supersonic.headless.server.modeller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.common.config.ChatModel;
import com.tencent.supersonic.common.pojo.ChatApp;
import com.tencent.supersonic.common.pojo.ChatModelConfig;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.AppModule;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.service.ChatModelService;
import com.tencent.supersonic.common.util.ChatAppManager;
import com.tencent.supersonic.common.util.ContextUtils;
import com.tencent.supersonic.common.util.JsonUtil;
import com.tencent.supersonic.headless.api.pojo.DbSchema;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.PromptTemplate;
import dev.langchain4j.provider.ModelProvider;
import dev.langchain4j.service.AiServices;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.env.Environment;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
public class LLMSemanticModeller implements SemanticModeller {

    public static final String APP_KEY = "BUILD_DATA_MODEL";

    private static final String SYS_EXEMPLAR_FILE = "s2-buildModel-exemplar.json";

    public static final String INSTRUCTION = ""
            + "Role: As an experienced data analyst with extensive modeling experience, "
            + "      you are expected to have a deep understanding of data analysis and data modeling concepts."
            + "\nJob: You will be given a database table structure, which includes the database table name, field name,"
            + "       field type, and field comments. Your task is to utilize this information for data modeling."
            + "\nTask:"
            + "\n1. Generate a name and description for the model. Please note, 'bizName' refers to the English name, while 'name' is the Chinese name."
            + "\n2. Create a Chinese name for the field and categorize the field into one of the following five types:"
            + "\n   primary_key: This is a unique identifier for a record row in a database."
            + "\n   foreign_key: This is a key in a database whose value is derived from the primary key of another table."
            + "\n   partition_time: This represents the time when data is generated in the data warehouse."
            + "\n   dimension: Usually a string type, used for grouping and filtering data. No need to generate aggregate functions"
            + "\n   measure: Usually a numeric type, used to quantify data from a certain evaluative perspective. "
            + "              Also, you need to generate aggregate functions(Eg: MAX, MIN, AVG, SUM, COUNT) for the measure type. "
            + "\nTip: I will also give you other related dbSchemas. If you determine that different dbSchemas have the same fields, "
            + "       they can be primary and foreign key relationships."
            + "\nDBSchema: {{DBSchema}}" + "\nOtherRelatedDBSchema: {{otherRelatedDBSchema}}"
            + "\nExemplar: {{exemplar}}";

    private final ObjectMapper objectMapper = JsonUtil.INSTANCE.getObjectMapper();

    private ModelSchemaGenerator modelSchemaGenerator;

    public LLMSemanticModeller() {
        ChatAppManager.register(APP_KEY, ChatApp.builder().prompt(INSTRUCTION).name("构造数据语义模型")
                .appModule(AppModule.HEADLESS).description("通过大模型来构造数据语义模型").enable(true).build());
    }

    interface ModelSchemaExtractor {
        ModelSchema generateModelSchema(String text);
    }

    interface ModelSchemaGenerator {
        ModelSchema generate(DbSchema dbSchema, List<DbSchema> otherDbSchemas,
                ChatModelConfig chatModelConfig);
    }

    @Override
    public void build(DbSchema dbSchema, List<DbSchema> dbSchemas, ModelSchema modelSchema,
            ModelBuildReq modelBuildReq) {
        if (!modelBuildReq.isBuildByLLM()) {
            return;
        }
        if (modelBuildReq.getModelSchema() != null) {
            // caller has already confirmed the model schema (e.g. save path), keep it as is
            return;
        }
        ChatApp chatApp = ChatAppManager.getApp(APP_KEY).orElse(null);
        if (chatApp == null || !chatApp.isEnable()) {
            throw new InvalidArgumentException("「构造数据语义模型」应用未启用，无法使用大模型增强，请先在应用配置中启用该应用");
        }

        ChatModelConfig chatModelConfig = resolveChatModelConfig(modelBuildReq, chatApp);
        List<DbSchema> otherDbSchema = getOtherDbSchema(dbSchema, dbSchemas);
        ModelSchema generated;
        try {
            generated = generateSchema(dbSchema, otherDbSchema, chatApp, chatModelConfig);
        } catch (Exception e) {
            log.warn("LLM model schema generation failed for table {}", dbSchema.getTable(), e);
            throw new InvalidArgumentException("调用大模型生成模型失败: " + rootMessage(e));
        }
        if (generated == null || isEmptyModelSchema(generated)) {
            throw new InvalidArgumentException("大模型未返回模型结构，请检查大模型配置后重试");
        }
        applyGeneratedSchema(modelSchema, generated);
        log.info("dbSchema:  {}\n otherRelatedDBSchema:{}\n modelSchema: {}",
                JsonUtil.toString(dbSchema), JsonUtil.toString(otherDbSchema),
                JsonUtil.toString(modelSchema));
    }

    void setModelSchemaGenerator(ModelSchemaGenerator modelSchemaGenerator) {
        this.modelSchemaGenerator = modelSchemaGenerator;
    }

    private ModelSchema generateSchema(DbSchema dbSchema, List<DbSchema> otherDbSchema,
            ChatApp chatApp, ChatModelConfig chatModelConfig) {
        if (modelSchemaGenerator != null) {
            return modelSchemaGenerator.generate(dbSchema, otherDbSchema, chatModelConfig);
        }
        ChatLanguageModel chatModel = ModelProvider.getChatModel(chatModelConfig);
        ModelSchemaExtractor extractor = AiServices.create(ModelSchemaExtractor.class, chatModel);
        Prompt prompt = generatePrompt(dbSchema, otherDbSchema, chatApp);
        return extractor.generateModelSchema(prompt.toUserMessage().singleText());
    }

    private ChatModelConfig resolveChatModelConfig(ModelBuildReq modelBuildReq, ChatApp chatApp) {
        if (modelBuildReq.getChatModelConfig() != null) {
            return modelBuildReq.getChatModelConfig();
        }
        ChatModelService chatModelService = getChatModelService();
        if (modelBuildReq.getChatModelId() != null) {
            return resolveChatModelById(chatModelService, modelBuildReq.getChatModelId(),
                    String.format("未找到ID为[%s]的大模型配置，请检查大模型管理中的配置", modelBuildReq.getChatModelId()));
        }
        if (chatApp.getChatModelId() != null) {
            return resolveChatModelById(chatModelService, chatApp.getChatModelId(),
                    String.format("「构造数据语义模型」应用配置的大模型[%s]不存在，请检查应用配置", chatApp.getChatModelId()));
        }
        // using the super admin so the fallback covers every model configured by admins,
        // ChatModelService returns models ordered by id
        List<ChatModel> chatModels = chatModelService.getChatModels(User.getDefaultUser());
        if (chatModels == null || chatModels.isEmpty()) {
            throw new InvalidArgumentException("未找到可用的大模型，请先在大模型管理中配置大模型");
        }
        return requireChatModelConfig(chatModels.get(0), "首个可用的大模型");
    }

    private ChatModelService getChatModelService() {
        ChatModelService chatModelService;
        try {
            chatModelService = ContextUtils.getBean(ChatModelService.class);
        } catch (Exception e) {
            chatModelService = null;
        }
        if (chatModelService == null) {
            throw new InvalidArgumentException("未找到大模型配置服务，请先在大模型管理中配置大模型");
        }
        return chatModelService;
    }

    private ChatModelConfig resolveChatModelById(ChatModelService chatModelService, Integer id,
            String missingMessage) {
        ChatModel chatModel = chatModelService.getChatModel(id);
        if (chatModel == null) {
            throw new InvalidArgumentException(missingMessage);
        }
        return requireChatModelConfig(chatModel, "指定的大模型");
    }

    private boolean isEmptyModelSchema(ModelSchema generated) {
        boolean noBasicInfo = StringUtils.isBlank(generated.getName())
                && StringUtils.isBlank(generated.getBizName())
                && StringUtils.isBlank(generated.getDescription());
        boolean noColumns =
                generated.getSemanticColumns() == null || generated.getSemanticColumns().isEmpty();
        return noBasicInfo && noColumns;
    }

    private ChatModelConfig requireChatModelConfig(ChatModel chatModel, String source) {
        if (chatModel.getConfig() == null) {
            throw new InvalidArgumentException(
                    String.format("%s[%s]缺少模型配置，请检查大模型管理中的配置", source, chatModel.getName()));
        }
        return chatModel.getConfig();
    }

    private String rootMessage(Exception e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message != null ? message : cause.getClass().getSimpleName();
    }

    private void applyGeneratedSchema(ModelSchema target, ModelSchema generated) {
        if (generated.getName() != null) {
            target.setName(generated.getName());
        }
        if (generated.getBizName() != null) {
            target.setBizName(generated.getBizName());
        }
        if (generated.getDescription() != null) {
            target.setDescription(generated.getDescription());
        }
        if (generated.getSemanticColumns() != null && !generated.getSemanticColumns().isEmpty()) {
            target.setSemanticColumns(generated.getSemanticColumns());
        }
    }

    private List<DbSchema> getOtherDbSchema(DbSchema curSchema, List<DbSchema> dbSchemas) {
        return dbSchemas.stream()
                .filter(dbSchema -> !dbSchema.getTable().equals(curSchema.getTable()))
                .collect(Collectors.toList());
    }

    private Prompt generatePrompt(DbSchema dbSchema, List<DbSchema> otherDbSchema,
            ChatApp chatApp) {
        Map<String, Object> variable = new HashMap<>();
        variable.put("exemplar", loadExemplars());
        variable.put("DBSchema", JsonUtil.toString(dbSchema));
        variable.put("otherRelatedDBSchema", JsonUtil.toString(otherDbSchema));
        return PromptTemplate.from(chatApp.getPrompt()).apply(variable);
    }

    private String loadExemplars() {
        if (!isModelBuildingExemplarsEnabled()) {
            log.info("Not enable load model-building exemplars");
            return "";
        }
        return loadExemplarFile(SYS_EXEMPLAR_FILE);
    }

    boolean isModelBuildingExemplarsEnabled() {
        Boolean configured = getConfiguredExemplarLoading();
        return configured == null || configured;
    }

    private Boolean getConfiguredExemplarLoading() {
        try {
            Environment environment = ContextUtils.getBean(Environment.class);
            if (environment == null) {
                return null;
            }
            String enableExemplarLoading =
                    environment.getProperty("s2.model.building.exemplars.enabled");
            if (enableExemplarLoading == null) {
                return null;
            }
            return Boolean.parseBoolean(enableExemplarLoading);
        } catch (Exception e) {
            return null;
        }
    }

    String loadExemplarJson(String resourcePath) {
        return isModelBuildingExemplarsEnabled() ? loadExemplarFile(resourcePath) : "";
    }

    private String loadExemplarFile(String resourcePath) {
        try {
            ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
            if (classLoader == null) {
                classLoader = getClass().getClassLoader();
            }
            InputStream inputStream = classLoader.getResourceAsStream(resourcePath);
            if (inputStream != null) {
                return objectMapper
                        .writeValueAsString(objectMapper.readValue(inputStream, Object.class));
            }
        } catch (Exception e) {
            log.error("Failed to load model-building system exemplars: {}", resourcePath, e);
        }
        return "";
    }

}
