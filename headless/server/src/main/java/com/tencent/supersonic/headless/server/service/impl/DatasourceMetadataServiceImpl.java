package com.tencent.supersonic.headless.server.service.impl;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.google.common.collect.Lists;
import com.tencent.supersonic.auth.api.authentication.service.UserService;
import com.tencent.supersonic.common.pojo.JoinCondition;
import com.tencent.supersonic.common.pojo.ModelRela;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.AuthType;
import com.tencent.supersonic.common.pojo.enums.StatusEnum;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.DimValueMap;
import com.tencent.supersonic.headless.api.pojo.Dimension;
import com.tencent.supersonic.headless.api.pojo.Field;
import com.tencent.supersonic.headless.api.pojo.Identify;
import com.tencent.supersonic.headless.api.pojo.Measure;
import com.tencent.supersonic.headless.api.pojo.MetaFilter;
import com.tencent.supersonic.headless.api.pojo.ModelDetail;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.enums.MetricDefineType;
import com.tencent.supersonic.headless.api.pojo.request.DimensionReq;
import com.tencent.supersonic.headless.api.pojo.request.MetaBatchReq;
import com.tencent.supersonic.headless.api.pojo.request.MetricReq;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import com.tencent.supersonic.headless.api.pojo.request.ModelReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceDimensionMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetricMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceModelMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceRelationMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DimensionResp;
import com.tencent.supersonic.headless.api.pojo.response.DomainResp;
import com.tencent.supersonic.headless.api.pojo.response.MetricResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.mcp.McpModelSchemaClassifier;
import com.tencent.supersonic.headless.server.mcp.MetadataEmbeddingRefresher;
import com.tencent.supersonic.headless.server.pojo.ModelFilter;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DimensionService;
import com.tencent.supersonic.headless.server.service.DomainService;
import com.tencent.supersonic.headless.server.service.MetricService;
import com.tencent.supersonic.headless.server.service.ModelRelaService;
import com.tencent.supersonic.headless.server.service.ModelService;
import com.tencent.supersonic.headless.server.service.SchemaService;
import com.tencent.supersonic.headless.server.utils.ModelConverter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
public class DatasourceMetadataServiceImpl implements DatasourceMetadataService {

    /**
     * create_model payload 顶层白名单：不在其中的字段一律报参数错误，绝不静默忽略。 模型定义分支支持 ModelReq/SchemaItem 已知字段；表/SQL
     * 自动构建分支额外支持 ModelBuildReq 的字段（table/tables/sql/catalog/db/dbSchemas/modelBuild 等）， 以及 #11
     * 引入的建模增强字段（columnNames/columnAggs/models）。
     */
    private static final List<String> CREATE_MODEL_ALLOWED_FIELDS = List.of("name", "bizName",
            "description", "domainId", "databaseId", "filterSql", "alias", "status",
            "sensitiveLevel", "isOpen", "drillDownDimensions", "sourceType", "ext", "admins",
            "adminOrgs", "viewers", "viewOrgs", "modelDetail", "modelBuild", "table", "tables",
            "sql", "catalog", "db", "dbSchemas", "buildByLLM", "chatModelId", "chatModelConfig",
            "modelSchema", "columnNames", "columnAggs", "models");

    private static final String RECORD_COUNT_METRIC_NAME = "记录数";

    private static final String RECORD_COUNT_METRIC_BIZ_NAME = "record_count";

    private final DatabaseService databaseService;
    private final ModelService modelService;
    private final MetricService metricService;
    private final DimensionService dimensionService;
    private final ModelRelaService modelRelaService;
    private final DomainService domainService;
    private final SchemaService schemaService;
    private final DictWordService dictWordService;
    private final UserService userService;
    private final MetadataEmbeddingRefresher embeddingRefresher;

    public DatasourceMetadataServiceImpl(DatabaseService databaseService, ModelService modelService,
            MetricService metricService, DimensionService dimensionService,
            ModelRelaService modelRelaService, DomainService domainService,
            SchemaService schemaService, DictWordService dictWordService, UserService userService,
            MetadataEmbeddingRefresher embeddingRefresher) {
        this.databaseService = databaseService;
        this.modelService = modelService;
        this.metricService = metricService;
        this.dimensionService = dimensionService;
        this.modelRelaService = modelRelaService;
        this.domainService = domainService;
        this.schemaService = schemaService;
        this.dictWordService = dictWordService;
        this.userService = userService;
        this.embeddingRefresher = embeddingRefresher;
    }

    @Override
    public DatasourceMetadataResp getMetadata(Long databaseId, User user) {
        DatabaseResp database = requireUsePermission(databaseId, user);
        List<ModelResp> models = getVisibleModels(databaseId, user);
        Set<Long> modelIds = models.stream().map(ModelResp::getId)
                .collect(Collectors.toCollection(HashSet::new));
        Map<Long, ModelResp> modelMap =
                models.stream().collect(Collectors.toMap(ModelResp::getId, m -> m, (a, b) -> a));

        Map<Long, List<MetricResp>> metricMap = new LinkedHashMap<>();
        Map<Long, List<DimensionResp>> dimensionMap = new LinkedHashMap<>();
        if (!modelIds.isEmpty()) {
            MetaFilter metaFilter = new MetaFilter(new ArrayList<>(modelIds));
            metricService.getMetrics(metaFilter).forEach(metric -> metricMap
                    .computeIfAbsent(metric.getModelId(), k -> new ArrayList<>()).add(metric));
            dimensionService.getDimensions(metaFilter)
                    .forEach(dimension -> dimensionMap
                            .computeIfAbsent(dimension.getModelId(), k -> new ArrayList<>())
                            .add(dimension));
        }

        List<DatasourceModelMetadata> modelMetadataList = new ArrayList<>();
        for (ModelResp model : models) {
            List<DatasourceMetricMetadata> metricMetadataList = metricMap
                    .getOrDefault(model.getId(), Collections.emptyList()).stream()
                    .map(metric -> convertMetric(metric, model)).collect(Collectors.toList());
            List<DatasourceDimensionMetadata> dimensionMetadataList =
                    dimensionMap.getOrDefault(model.getId(), Collections.emptyList()).stream()
                            .map(dimension -> convertDimension(dimension, model))
                            .collect(Collectors.toList());
            Set<String> fields = model.getFieldList();
            ModelDetail modelDetail = model.getModelDetail();
            modelMetadataList.add(DatasourceModelMetadata.builder().id(model.getId())
                    .databaseId(model.getDatabaseId()).domainId(model.getDomainId())
                    .name(model.getName()).bizName(model.getBizName())
                    .description(model.getDescription()).status(model.getStatus())
                    .filterSql(model.getFilterSql())
                    .queryType(modelDetail == null ? null : modelDetail.getQueryType())
                    .tableQuery(modelDetail == null ? null : modelDetail.getTableQuery())
                    .sqlQuery(modelDetail == null ? null : modelDetail.getSqlQuery())
                    .fields(new ArrayList<>(fields)).fieldCount(fields.size())
                    .metricCount(metricMetadataList.size())
                    .dimensionCount(dimensionMetadataList.size()).metrics(metricMetadataList)
                    .dimensions(dimensionMetadataList).build());
        }

        List<DatasourceRelationMetadata> relationMetadataList = new ArrayList<>();
        if (!modelIds.isEmpty()) {
            List<ModelRela> relas = modelRelaService.getModelRela(new ArrayList<>(modelIds));
            for (ModelRela rela : relas) {
                if (!modelIds.contains(rela.getFromModelId())
                        || !modelIds.contains(rela.getToModelId())) {
                    continue;
                }
                ModelResp from = modelMap.get(rela.getFromModelId());
                ModelResp to = modelMap.get(rela.getToModelId());
                relationMetadataList.add(DatasourceRelationMetadata.builder().id(rela.getId())
                        .domainId(rela.getDomainId()).fromModelId(rela.getFromModelId())
                        .fromModelName(from == null ? null : from.getName())
                        .toModelId(rela.getToModelId())
                        .toModelName(to == null ? null : to.getName()).joinType(rela.getJoinType())
                        .joinConditions(rela.getJoinConditions() == null ? Lists.newArrayList()
                                : rela.getJoinConditions())
                        .build());
            }
        }

        return DatasourceMetadataResp.builder().databaseId(databaseId)
                .databaseName(database.getName()).models(modelMetadataList)
                .relations(relationMetadataList).build();
    }

    @Override
    public List<DatabaseResp> getAccessibleDatabases(User user) {
        return databaseService.getDatabaseList(user);
    }

    @Override
    public void checkEditPermission(Long databaseId, User user) {
        requireEditPermission(databaseId, user);
    }

    @Override
    public ModelResp createModel(Long databaseId, Map<String, Object> payload, User user)
            throws Exception {
        requireEditPermission(databaseId, user);
        JSONObject json = toJson(payload);
        validateCreateModelPayload(json);
        String modelName = json.getString("name");
        String modelBizName = json.getString("bizName");
        boolean buildFromTableOrSql = json.containsKey("modelBuild")
                || (!json.containsKey("modelDetail") && (json.containsKey("tables")
                        || json.containsKey("table") || json.containsKey("sql")));
        if (buildFromTableOrSql) {
            List<ModelResp> created = createModelsFromBuildInternal(databaseId, json, user, true);
            if (created.isEmpty()) {
                throw new InvalidArgumentException("未能根据表或SQL生成模型");
            }
            return created.get(0);
        }
        if (!json.containsKey("modelDetail") || json.getJSONObject("modelDetail") == null) {
            throw new InvalidArgumentException("创建模型需要提供 table、sql 或 modelDetail");
        }
        json.put("databaseId", databaseId);
        if (json.getLong("domainId") == null || json.getLongValue("domainId") == 0L) {
            json.put("domainId", resolveDomainId(user));
        }
        if (StringUtils.isBlank(json.getString("bizName"))) {
            json.put("bizName", modelBizName != null ? modelBizName : modelName);
        }
        if (StringUtils.isBlank(json.getString("name"))) {
            json.put("name", modelBizName);
        }
        ModelReq modelReq = toModelReq(json);
        ModelResp modelResp = modelService.createModel(modelReq, user);
        // #11：内置行数指标（失败只记日志，不影响模型本身）
        createRecordCountMetric(modelResp, user);
        int createdMetricCount = 0;
        try {
            createdMetricCount = createMetricsFromModelDetail(modelResp, json, user);
        } catch (Exception e) {
            // 指标落库失败时回滚刚建的模型（级联删除内置记录数指标），避免留下半成品脏数据
            try {
                modelService.deleteModel(modelResp.getId(), user);
            } catch (Exception cleanupError) {
                log.warn("Failed to rollback model {} after metric creation failure",
                        modelResp.getId(), cleanupError);
            }
            throw e;
        }
        refreshMetadata();
        // 创建过指标时回读最新模型状态，让响应直接反映最终的模型结构
        return createdMetricCount > 0 ? modelService.getModel(modelResp.getId()) : modelResp;
    }

    /**
     * 把 payload 中 modelDetail.metrics 逐个落库，复用 create_metric 同一条服务路径与校验，
     * 保证两条创建路径行为一致（含“表达式不可含聚合函数”等规则），绝不静默丢弃。
     */
    private int createMetricsFromModelDetail(ModelResp model, JSONObject json, User user)
            throws Exception {
        JSONObject modelDetailJson = json.getJSONObject("modelDetail");
        if (modelDetailJson == null) {
            return 0;
        }
        JSONArray metrics = modelDetailJson.getJSONArray("metrics");
        if (metrics == null || metrics.isEmpty()) {
            return 0;
        }
        Long modelId = model.getId();
        int created = 0;
        for (int i = 0; i < metrics.size(); i++) {
            JSONObject metricJson = metrics.getJSONObject(i);
            if (metricJson == null) {
                throw new InvalidArgumentException(
                        String.format("modelDetail.metrics 第 %d 个元素不是对象", i + 1));
            }
            createMetricInternal(modelId, model.getDomainId(), metricJson, user);
            created++;
        }
        return created;
    }

    private void validateCreateModelPayload(JSONObject json) {
        List<String> unknown = new ArrayList<>();
        for (String key : json.keySet()) {
            if (!CREATE_MODEL_ALLOWED_FIELDS.contains(key)) {
                unknown.add(key);
            }
        }
        if (!unknown.isEmpty()) {
            throw new InvalidArgumentException(String.format("创建模型 payload 包含未知字段: %s；支持的顶层字段为: %s",
                    String.join(", ", unknown), String.join(", ", CREATE_MODEL_ALLOWED_FIELDS)));
        }
    }

    @Override
    public ModelResp updateModel(Long databaseId, Long modelId, Map<String, Object> changes,
            User user) throws Exception {
        requireEditPermission(databaseId, user);
        ModelResp existing = requireModelInDatasource(databaseId, modelId);
        JSONObject json = JSON.parseObject(JSON.toJSONString(existing));
        JSONObject changeJson = toJson(changes);
        Integer targetStatus = changeJson.getInteger("status");
        changeJson.remove("status");
        json.putAll(changeJson);
        json.put("id", existing.getId());
        json.put("databaseId", databaseId);
        applyModelDetailChanges(json, changeJson);
        ModelReq modelReq = toModelReq(json);
        ModelResp modelResp = modelService.updateModel(modelReq, user);
        if (targetStatus != null && !targetStatus.equals(existing.getStatus())) {
            updateModelStatus(databaseId, Collections.singletonList(modelId), targetStatus, user);
        } else {
            refreshMetadata();
        }
        return modelResp;
    }

    private void applyModelDetailChanges(JSONObject json, JSONObject changes) {
        if (!changes.containsKey("fields") && !changes.containsKey("sql")
                && !changes.containsKey("table") && !changes.containsKey("tableQuery")
                && !changes.containsKey("sqlQuery") && !changes.containsKey("modelDetail")) {
            return;
        }
        JSONObject modelDetail = json.getJSONObject("modelDetail");
        if (modelDetail == null) {
            modelDetail = new JSONObject();
        }
        if (changes.containsKey("table") && !changes.containsKey("tables")) {
            modelDetail.put("queryType", "table_query");
            modelDetail.put("tableQuery", changes.getString("table"));
        }
        if (changes.containsKey("sql")) {
            modelDetail.put("queryType", "sql_query");
            modelDetail.put("sqlQuery", changes.getString("sql"));
        }
        if (changes.containsKey("tableQuery")) {
            modelDetail.put("queryType", "table_query");
            modelDetail.put("tableQuery", changes.getString("tableQuery"));
        }
        if (changes.containsKey("sqlQuery")) {
            modelDetail.put("queryType", "sql_query");
            modelDetail.put("sqlQuery", changes.getString("sqlQuery"));
        }
        if (changes.containsKey("fields")) {
            applyFieldsModelDetail(modelDetail, changes.getJSONArray("fields"));
        }
        json.put("modelDetail", modelDetail);
        json.remove("fields");
        json.remove("sql");
        json.remove("table");
    }

    private void applyFieldsModelDetail(JSONObject modelDetail, JSONArray fields) {
        JSONArray fieldArray = new JSONArray();
        JSONArray measureArray = new JSONArray();
        JSONArray dimensionArray = new JSONArray();
        JSONArray identifyArray = new JSONArray();
        if (fields != null) {
            for (int i = 0; i < fields.size(); i++) {
                JSONObject field = fields.getJSONObject(i);
                String fieldName = firstNonBlank(field.getString("fieldName"),
                        field.getString("columnName"), field.getString("bizName"));
                if (StringUtils.isBlank(fieldName)) {
                    continue;
                }
                String name = firstNonBlank(field.getString("name"), fieldName);
                String dataType = StringUtils.defaultString(field.getString("dataType"), "");
                String expr = firstNonBlank(field.getString("expr"), fieldName);
                fieldArray.add(new Field(fieldName, dataType));
                String rawType = firstNonBlank(field.getString("semanticType"),
                        field.getString("fieldType"), field.getString("type"), "DIMENSION");
                String typeUpper = rawType.toUpperCase();
                if (typeUpper.contains("MEASURE") || typeUpper.contains("METRIC")) {
                    Measure measure = new Measure(name, fieldName, expr,
                            firstNonBlank(field.getString("agg"), "SUM"), null, 1);
                    measureArray.add(measure);
                } else if (typeUpper.contains("PRIMARY") || typeUpper.contains("FOREIGN")
                        || typeUpper.contains("IDENTIFIER")) {
                    String identifyType = typeUpper.contains("FOREIGN") ? "foreign" : "primary";
                    Identify identify = new Identify(name, identifyType, fieldName, 1);
                    identifyArray.add(identify);
                    Dimension dimension = new Dimension(name, fieldName, expr,
                            com.tencent.supersonic.headless.api.pojo.enums.DimensionType.categorical,
                            dataType, 1);
                    dimensionArray.add(dimension);
                } else {
                    com.tencent.supersonic.headless.api.pojo.enums.DimensionType dimensionType;
                    try {
                        dimensionType = com.tencent.supersonic.headless.api.pojo.enums.DimensionType
                                .valueOf(rawType.toLowerCase());
                    } catch (IllegalArgumentException e) {
                        dimensionType =
                                com.tencent.supersonic.headless.api.pojo.enums.DimensionType.categorical;
                    }
                    Dimension dimension =
                            new Dimension(name, fieldName, expr, dimensionType, dataType, 1);
                    dimensionArray.add(dimension);
                }
            }
        }
        modelDetail.put("fields", fieldArray);
        modelDetail.put("measures", measureArray);
        modelDetail.put("dimensions", dimensionArray);
        modelDetail.put("identifiers", identifyArray);
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private ModelReq toModelReq(JSONObject json) {
        ModelReq modelReq = json.toJavaObject(ModelReq.class);
        ModelDetail modelDetail = modelReq.getModelDetail();
        if (modelDetail == null) {
            throw new InvalidArgumentException("模型定义信息不可为空");
        }
        if (modelDetail.getFields() == null) {
            modelDetail.setFields(new ArrayList<>());
        }
        if (modelDetail.getMeasures() == null) {
            modelDetail.setMeasures(new ArrayList<>());
        }
        if (modelDetail.getDimensions() == null) {
            modelDetail.setDimensions(new ArrayList<>());
        }
        if (modelDetail.getIdentifiers() == null) {
            modelDetail.setIdentifiers(new ArrayList<>());
        }
        if (modelDetail.getSqlVariables() == null) {
            modelDetail.setSqlVariables(new ArrayList<>());
        }
        return modelReq;
    }

    @Override
    public void deleteModel(Long databaseId, Long modelId, User user) {
        requireEditPermission(databaseId, user);
        requireModelInDatasource(databaseId, modelId);
        modelService.deleteModel(modelId, user);
        refreshMetadata();
    }

    @Override
    public void updateModelStatus(Long databaseId, List<Long> modelIds, Integer status, User user) {
        requireEditPermission(databaseId, user);
        if (CollectionUtils.isEmpty(modelIds)) {
            throw new InvalidArgumentException("模型ID不能为空");
        }
        for (Long modelId : modelIds) {
            requireModelInDatasource(databaseId, modelId);
        }
        MetaBatchReq req = new MetaBatchReq();
        req.setIds(modelIds);
        req.setStatus(status);
        modelService.batchUpdateStatus(req, user);
        refreshMetadata();
    }

    @Override
    public MetricResp createMetric(Long databaseId, Long modelId, Map<String, Object> payload,
            User user) throws Exception {
        requireEditPermission(databaseId, user);
        ModelResp model = requireModelInDatasource(databaseId, modelId);
        MetricResp metricResp =
                createMetricInternal(modelId, model.getDomainId(), toJson(payload), user);
        refreshMetadata();
        return metricResp;
    }

    /**
     * 指标创建的统一内部路径：create_metric 工具与 create_model 的 modelDetail.metrics 都走这里。 契约上未显式传 domainId
     * 时继承所属模型的 domainId（s2_metric 本身不落 domain 列， 读取侧从所属模型推导 domain，此处显式继承保证语义一致，也兼容未来落库）。
     */
    private MetricResp createMetricInternal(Long modelId, Long modelDomainId, JSONObject json,
            User user) throws Exception {
        json.put("modelId", modelId);
        if (json.getLong("domainId") == null || json.getLongValue("domainId") == 0L) {
            json.put("domainId", modelDomainId != null ? modelDomainId : resolveDomainId(user));
        }
        normalizeAlias(json);
        if (json.get("description") == null) {
            json.put("description", "");
        }
        normalizeMetricDefinition(json, true);
        MetricReq metricReq = json.toJavaObject(MetricReq.class);
        if (metricReq.getExt() == null) {
            metricReq.setExt(new HashMap<>());
        }
        return metricService.createMetric(metricReq, user);
    }

    @Override
    public MetricResp updateMetric(Long databaseId, Long metricId, Map<String, Object> changes,
            User user) throws Exception {
        requireEditPermission(databaseId, user);
        MetricResp existing = metricService.getMetric(metricId);
        if (existing == null) {
            throw new InvalidArgumentException(String.format("指标不存在: %s", metricId));
        }
        requireModelInDatasource(databaseId, existing.getModelId());
        JSONObject json = JSON.parseObject(JSON.toJSONString(existing));
        JSONObject changeJson = toJson(changes);
        boolean definitionChanged = changeJson.containsKey("expr")
                || changeJson.containsKey("expression") || changeJson.containsKey("defaultAgg")
                || changeJson.containsKey("metricDefineByMeasureParams")
                || changeJson.containsKey("metricDefineByFieldParams")
                || changeJson.containsKey("metricDefineByMetricParams")
                || changeJson.containsKey("metricDefineType");
        json.putAll(changeJson);
        json.put("id", existing.getId());
        json.put("modelId", existing.getModelId());
        normalizeAlias(json);
        if (definitionChanged) {
            normalizeMetricDefinition(json, true);
        }
        MetricReq metricReq = json.toJavaObject(MetricReq.class);
        if (metricReq.getExt() == null) {
            metricReq.setExt(new HashMap<>());
        }
        MetricResp metricResp = metricService.updateMetric(metricReq, user);
        refreshMetadata();
        return metricResp;
    }

    private void normalizeAlias(JSONObject json) {
        if (json.containsKey("aliases") && StringUtils.isBlank(json.getString("alias"))) {
            Object aliases = json.get("aliases");
            if (aliases instanceof List) {
                json.put("alias", ((List<?>) aliases).stream().map(String::valueOf)
                        .collect(Collectors.joining(",")));
            } else if (aliases != null) {
                json.put("alias", String.valueOf(aliases));
            }
        }
    }

    private void normalizeMetricDefinition(JSONObject json, boolean allowTopLevelExpr) {
        String metricDefineType = json.getString("metricDefineType");
        if (StringUtils.isBlank(metricDefineType)) {
            metricDefineType = "MEASURE";
            json.put("metricDefineType", metricDefineType);
        }
        String expr = firstNonBlank(json.getString("expr"), json.getString("expression"));
        String defaultAgg = firstNonBlank(json.getString("defaultAgg"), json.getString("agg"));
        if ("MEASURE".equalsIgnoreCase(metricDefineType)) {
            JSONObject params = json.getJSONObject("metricDefineByMeasureParams");
            if (params == null) {
                if (!allowTopLevelExpr) {
                    return;
                }
                params = new JSONObject();
            }
            if (StringUtils.isNotBlank(expr) && StringUtils.isBlank(params.getString("expr"))) {
                params.put("expr", expr);
            }
            JSONArray measures = params.getJSONArray("measures");
            if (measures == null || measures.isEmpty()) {
                String paramExpr = params.getString("expr");
                if (StringUtils.isNotBlank(paramExpr)) {
                    measures = new JSONArray();
                    JSONObject measure = new JSONObject();
                    measure.put("name",
                            firstNonBlank(json.getString("name"), json.getString("bizName")));
                    measure.put("bizName",
                            firstNonBlank(json.getString("bizName"), json.getString("name")));
                    measure.put("expr", paramExpr);
                    measure.put("agg", StringUtils.defaultIfBlank(defaultAgg, "SUM"));
                    measure.put("isCreateMetric", 1);
                    measures.add(measure);
                    params.put("measures", measures);
                }
            } else if (StringUtils.isNotBlank(defaultAgg)) {
                JSONObject firstMeasure = measures.getJSONObject(0);
                if (firstMeasure != null) {
                    firstMeasure.put("agg", defaultAgg);
                }
            }
            json.put("metricDefineByMeasureParams", params);
        } else if ("FIELD".equalsIgnoreCase(metricDefineType)) {
            JSONObject params = json.getJSONObject("metricDefineByFieldParams");
            if (params == null) {
                params = new JSONObject();
            }
            if (StringUtils.isNotBlank(expr) && StringUtils.isBlank(params.getString("expr"))) {
                params.put("expr", expr);
            }
            json.put("metricDefineByFieldParams", params);
        } else if ("METRIC".equalsIgnoreCase(metricDefineType)) {
            JSONObject params = json.getJSONObject("metricDefineByMetricParams");
            if (params == null) {
                params = new JSONObject();
            }
            if (StringUtils.isNotBlank(expr) && StringUtils.isBlank(params.getString("expr"))) {
                params.put("expr", expr);
            }
            json.put("metricDefineByMetricParams", params);
        }
    }

    @Override
    public void deleteMetric(Long databaseId, Long metricId, User user) throws Exception {
        requireEditPermission(databaseId, user);
        MetricResp existing = metricService.getMetric(metricId);
        if (existing == null) {
            throw new InvalidArgumentException(String.format("指标不存在: %s", metricId));
        }
        requireModelInDatasource(databaseId, existing.getModelId());
        metricService.deleteMetric(metricId, user);
        refreshMetadata();
    }

    @Override
    public void updateMetricStatus(Long databaseId, List<Long> metricIds, Integer status,
            User user) {
        requireEditPermission(databaseId, user);
        if (CollectionUtils.isEmpty(metricIds)) {
            throw new InvalidArgumentException("指标ID不能为空");
        }
        for (Long metricId : metricIds) {
            MetricResp existing = metricService.getMetric(metricId);
            if (existing == null) {
                throw new InvalidArgumentException(String.format("指标不存在: %s", metricId));
            }
            requireModelInDatasource(databaseId, existing.getModelId());
        }
        MetaBatchReq req = new MetaBatchReq();
        req.setIds(metricIds);
        req.setStatus(status);
        metricService.batchUpdateStatus(req, user);
        refreshMetadata();
    }

    @Override
    public DimensionResp createDimension(Long databaseId, Long modelId, Map<String, Object> payload,
            User user) throws Exception {
        requireEditPermission(databaseId, user);
        ModelResp model = requireModelInDatasource(databaseId, modelId);
        JSONObject json = toJson(payload);
        json.put("modelId", modelId);
        // 未显式传 domainId 时继承所属模型的 domainId
        if (json.getLong("domainId") == null || json.getLongValue("domainId") == 0L) {
            json.put("domainId",
                    model.getDomainId() != null ? model.getDomainId() : resolveDomainId(user));
        }
        normalizeDimension(json);
        if (json.get("description") == null) {
            json.put("description", "");
        }
        DimensionReq dimensionReq = json.toJavaObject(DimensionReq.class);
        if (dimensionReq.getExt() == null) {
            dimensionReq.setExt(new HashMap<>());
        }
        DimensionResp dimensionResp = dimensionService.createDimension(dimensionReq, user);
        refreshMetadata();
        return dimensionResp;
    }

    @Override
    public void updateDimension(Long databaseId, Long dimensionId, Map<String, Object> changes,
            User user) throws Exception {
        requireEditPermission(databaseId, user);
        DimensionResp existing = dimensionService.getDimension(dimensionId);
        if (existing == null) {
            throw new InvalidArgumentException(String.format("维度不存在: %s", dimensionId));
        }
        requireModelInDatasource(databaseId, existing.getModelId());
        JSONObject json = JSON.parseObject(JSON.toJSONString(existing));
        json.putAll(toJson(changes));
        json.put("id", existing.getId());
        json.put("modelId", existing.getModelId());
        normalizeDimension(json);
        DimensionReq dimensionReq = json.toJavaObject(DimensionReq.class);
        if (dimensionReq.getExt() == null) {
            dimensionReq.setExt(new HashMap<>());
        }
        dimensionService.updateDimension(dimensionReq, user);
        refreshMetadata();
    }

    private void normalizeDimension(JSONObject json) {
        if (StringUtils.isBlank(json.getString("expr"))) {
            String expression = json.getString("expression");
            if (StringUtils.isNotBlank(expression)) {
                json.put("expr", expression);
            } else if (StringUtils.isNotBlank(json.getString("bizName"))) {
                json.put("expr", json.getString("bizName"));
            }
        }
        normalizeAlias(json);
        if (StringUtils.isBlank(json.getString("type"))) {
            json.put("type", "categorical");
        }
        if (StringUtils.isBlank(json.getString("semanticType"))) {
            json.put("semanticType", "CATEGORY");
        }
        Object dimValueMaps = json.get("dimValueMaps");
        if (dimValueMaps instanceof List) {
            try {
                List<DimValueMap> parsed =
                        JSON.parseArray(JSON.toJSONString(dimValueMaps), DimValueMap.class);
                json.put("dimValueMaps", parsed);
            } catch (Exception ignored) {
                // leave raw payload untouched; service validation will report the issue
            }
        }
    }

    @Override
    public void deleteDimension(Long databaseId, Long dimensionId, User user) {
        requireEditPermission(databaseId, user);
        DimensionResp existing = dimensionService.getDimension(dimensionId);
        if (existing == null) {
            throw new InvalidArgumentException(String.format("维度不存在: %s", dimensionId));
        }
        requireModelInDatasource(databaseId, existing.getModelId());
        dimensionService.deleteDimension(dimensionId, user);
        refreshMetadata();
    }

    @Override
    public void updateDimensionStatus(Long databaseId, List<Long> dimensionIds, Integer status,
            User user) {
        requireEditPermission(databaseId, user);
        if (CollectionUtils.isEmpty(dimensionIds)) {
            throw new InvalidArgumentException("维度ID不能为空");
        }
        for (Long dimensionId : dimensionIds) {
            DimensionResp existing = dimensionService.getDimension(dimensionId);
            if (existing == null) {
                throw new InvalidArgumentException(String.format("维度不存在: %s", dimensionId));
            }
            requireModelInDatasource(databaseId, existing.getModelId());
        }
        MetaBatchReq req = new MetaBatchReq();
        req.setIds(dimensionIds);
        req.setStatus(status);
        dimensionService.batchUpdateStatus(req, user);
        refreshMetadata();
    }

    @Override
    public ModelRela createRelation(Long databaseId, Map<String, Object> payload, User user) {
        requireEditPermission(databaseId, user);
        ModelRela rela = toModelRela(payload, true);
        requireRelationModelsInDatasource(databaseId, rela.getFromModelId(), rela.getToModelId());
        if (rela.getDomainId() == null) {
            ModelResp fromModel = modelService.getModel(rela.getFromModelId());
            rela.setDomainId(fromModel == null ? null : fromModel.getDomainId());
        }
        modelRelaService.save(rela, user);
        refreshMetadata();
        return rela;
    }

    @Override
    public ModelRela updateRelation(Long databaseId, Map<String, Object> payload, User user) {
        requireEditPermission(databaseId, user);
        ModelRela rela = toModelRela(payload, false);
        if (rela.getId() == null) {
            throw new InvalidArgumentException("更新模型关系需要提供关系ID");
        }
        List<Long> allModelIds = getModelIdsInDatasource(databaseId);
        ModelRela existing = modelRelaService.getModelRela(allModelIds).stream()
                .filter(r -> Objects.equals(r.getId(), rela.getId())).findFirst()
                .orElseThrow(() -> new InvalidArgumentException(
                        String.format("模型关系不存在或不属于当前数据源: %s", rela.getId())));
        if (rela.getFromModelId() == null) {
            rela.setFromModelId(existing.getFromModelId());
        }
        if (rela.getToModelId() == null) {
            rela.setToModelId(existing.getToModelId());
        }
        if (rela.getJoinType() == null) {
            rela.setJoinType(existing.getJoinType());
        }
        if (CollectionUtils.isEmpty(rela.getJoinConditions())) {
            rela.setJoinConditions(existing.getJoinConditions());
        }
        if (rela.getDomainId() == null) {
            rela.setDomainId(existing.getDomainId());
        }
        requireRelationModelsInDatasource(databaseId, rela.getFromModelId(), rela.getToModelId());
        modelRelaService.update(rela, user);
        refreshMetadata();
        return rela;
    }

    @Override
    public void deleteRelation(Long databaseId, Long relationId, User user) {
        requireEditPermission(databaseId, user);
        List<Long> allModelIds = getModelIdsInDatasource(databaseId);
        ModelRela existing = modelRelaService.getModelRela(allModelIds).stream()
                .filter(r -> Objects.equals(r.getId(), relationId)).findFirst()
                .orElseThrow(() -> new InvalidArgumentException(
                        String.format("模型关系不存在或不属于当前数据源: %s", relationId)));
        requireRelationModelsInDatasource(databaseId, existing.getFromModelId(),
                existing.getToModelId());
        modelRelaService.delete(relationId);
        refreshMetadata();
    }

    private ModelRela toModelRela(Map<String, Object> payload, boolean requireModels) {
        JSONObject json = toJson(payload);
        ModelRela rela = json.toJavaObject(ModelRela.class);
        if (rela.getFromModelId() == null && json.containsKey("leftModelId")) {
            rela.setFromModelId(json.getLong("leftModelId"));
        }
        if (rela.getToModelId() == null && json.containsKey("rightModelId")) {
            rela.setToModelId(json.getLong("rightModelId"));
        }
        if (rela.getFromModelId() == null || rela.getToModelId() == null) {
            if (requireModels) {
                throw new InvalidArgumentException("模型关系需要提供左右模型ID");
            }
        }
        if (requireModels && CollectionUtils.isEmpty(rela.getJoinConditions())) {
            throw new InvalidArgumentException("模型关系的关联条件不可为空");
        }
        return rela;
    }

    private void requireRelationModelsInDatasource(Long databaseId, Long fromModelId,
            Long toModelId) {
        requireModelInDatasource(databaseId, fromModelId);
        requireModelInDatasource(databaseId, toModelId);
    }

    @Override
    public Map<String, ModelSchema> previewModels(Long databaseId, Map<String, Object> payload,
            User user) throws SQLException {
        requireUsePermission(databaseId, user);
        JSONObject json = toJson(payload);
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(json);
        ModelBuildReq buildReq = buildModelBuildReq(databaseId, json);
        Map<String, ModelSchema> schemaMap = modelService.buildModelSchema(buildReq);
        Map<String, ModelSchema> classified = new LinkedHashMap<>();
        for (Map.Entry<String, ModelSchema> entry : schemaMap.entrySet()) {
            classified.put(entry.getKey(), McpModelSchemaClassifier.classify(entry.getValue(),
                    entry.getKey(), options, !buildReq.isBuildByLLM()));
        }
        return classified;
    }

    @Override
    public List<ModelResp> createModelsFromBuild(Long databaseId, Map<String, Object> payload,
            User user) throws Exception {
        requireEditPermission(databaseId, user);
        JSONObject json = toJson(payload);
        List<ModelResp> created = createModelsFromBuildInternal(databaseId, json, user, false);
        refreshMetadata();
        return created;
    }

    private List<ModelResp> createModelsFromBuildInternal(Long databaseId, JSONObject json,
            User user, boolean refresh) throws Exception {
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(json);
        json.remove("columnNames");
        json.remove("columnAggs");
        json.remove("models");
        ModelBuildReq buildReq = buildModelBuildReq(databaseId, json);
        if (buildReq.getDomainId() == null || buildReq.getDomainId() == 0L) {
            buildReq.setDomainId(resolveDomainId(user));
        }
        List<ModelResp> created = new ArrayList<>();
        List<String> failureReasons = new ArrayList<>();
        Map<String, ModelSchema> schemaMap = modelService.buildModelSchema(buildReq);
        boolean classifyByRules = !buildReq.isBuildByLLM();
        for (Map.Entry<String, ModelSchema> entry : schemaMap.entrySet()) {
            try {
                ModelSchema schema = McpModelSchemaClassifier.classify(entry.getValue(),
                        entry.getKey(), options, classifyByRules);
                ModelReq modelReq = ModelConverter.convert(schema, buildReq, entry.getKey());
                ModelResp modelResp = modelService.createModel(modelReq, user);
                created.add(modelResp);
                createRecordCountMetric(modelResp, user);
            } catch (Exception e) {
                log.error("Failed to create model for table {}", entry.getKey(), e);
                failureReasons.add(String.format("表 %s: %s", entry.getKey(),
                        e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
        if (created.isEmpty() && !failureReasons.isEmpty()) {
            throw new InvalidArgumentException(
                    "未能根据表或SQL生成模型: " + String.join("; ", failureReasons));
        }
        if (refresh) {
            refreshMetadata();
        }
        return created;
    }

    /**
     * Creates the built-in record-count metric (expr count(1)) for models created through the
     * MCP/openAPI layer. FIELD-typed definitions require an aggregate in the expression, so this
     * passes the existing metric validation without weakening create_metric's own checks. Goes
     * through the same internal metric path as create_metric (含 domainId 继承)。Failures are logged
     * but never fail the model creation itself.
     */
    private void createRecordCountMetric(ModelResp model, User user) {
        if (model == null || model.getId() == null) {
            return;
        }
        try {
            JSONObject json = new JSONObject();
            json.put("name", RECORD_COUNT_METRIC_NAME);
            json.put("bizName", RECORD_COUNT_METRIC_BIZ_NAME);
            json.put("description", "模型内置行数指标（count(1)），创建模型时自动生成");
            json.put("metricDefineType", MetricDefineType.FIELD.name());
            json.put("expr", "count(1)");
            createMetricInternal(model.getId(), model.getDomainId(), json, user);
        } catch (Exception e) {
            log.warn("Failed to create built-in record count metric for model {}", model.getId(),
                    e);
        }
    }

    private ModelBuildReq buildModelBuildReq(Long databaseId, JSONObject json) {
        JSONObject copy = JSON.parseObject(json.toJSONString());
        if (copy.getJSONObject("modelBuild") != null) {
            JSONObject nested = copy.getJSONObject("modelBuild");
            JSONObject merged = new JSONObject();
            merged.putAll(copy);
            merged.remove("modelBuild");
            merged.putAll(nested);
            copy = merged;
        }
        if (copy.containsKey("table") && !copy.containsKey("tables")) {
            copy.put("tables", Collections.singletonList(copy.getString("table")));
        }
        copy.put("databaseId", databaseId);
        return copy.toJavaObject(ModelBuildReq.class);
    }

    private void refreshMetadata() {
        schemaService.evictCache();
        try {
            dictWordService.loadDictWord();
        } catch (Exception e) {
            log.warn("Failed to reload dictionary after datasource metadata change", e);
        }
        // issue #32 子项③：元数据变更后自动刷新语义检索索引（异步、合并抖动，最终一致），
        // 与 GET /api/semantic/knowledge/embedding/reload 同一刷新逻辑，免去手工 reload
        try {
            embeddingRefresher.scheduleReload();
        } catch (Exception e) {
            log.warn("Failed to schedule meta embedding reload after datasource metadata change",
                    e);
        }
    }

    private DatabaseResp requireUsePermission(Long databaseId, User user) {
        if (databaseId == null) {
            throw new InvalidArgumentException("数据源ID不能为空");
        }
        DatabaseResp database = databaseService.getDatabaseList(user).stream()
                .filter(d -> Objects.equals(d.getId(), databaseId)).findFirst()
                .orElseThrow(() -> new InvalidPermissionException(
                        String.format("无权限访问数据源: %s", databaseId)));
        if (!database.isHasUsePermission()) {
            throw new InvalidPermissionException(String.format("无权限访问数据源: %s", database.getName()));
        }
        return database;
    }

    private DatabaseResp requireEditPermission(Long databaseId, User user) {
        DatabaseResp database = requireUsePermission(databaseId, user);
        if (!database.isHasEditPermission()) {
            throw new InvalidPermissionException(
                    String.format("当前用户对数据源[%s]没有编辑权限，仅支持查看", database.getName()));
        }
        return database;
    }

    private List<ModelResp> getModelsInDatasource(Long databaseId) {
        ModelFilter modelFilter = new ModelFilter();
        modelFilter.setDatabaseId(databaseId);
        modelFilter.setIncludesDetail(true);
        return modelService.getModelList(modelFilter);
    }

    private List<Long> getModelIdsInDatasource(Long databaseId) {
        return getModelsInDatasource(databaseId).stream().map(ModelResp::getId)
                .collect(Collectors.toList());
    }

    private List<ModelResp> getVisibleModels(Long databaseId, User user) {
        List<ModelResp> models = getModelsInDatasource(databaseId);
        if (user.isSuperAdmin()) {
            return models;
        }
        Set<String> orgIds = userService.getUserAllOrgId(user.getName());
        Set<Long> visibleDomainIds = domainService.getDomainAuthSet(user, AuthType.VIEWER).stream()
                .map(DomainResp::getId).collect(Collectors.toSet());
        return models.stream().filter(
                model -> com.tencent.supersonic.headless.server.service.impl.ModelServiceImpl
                        .checkDataSetPermission(orgIds, user, model)
                        || (model.getDomainId() != null
                                && visibleDomainIds.contains(model.getDomainId())))
                .collect(Collectors.toList());
    }

    private ModelResp requireModelInDatasource(Long databaseId, Long modelId) {
        if (modelId == null) {
            throw new InvalidArgumentException("模型ID不能为空");
        }
        ModelResp model = modelService.getModel(modelId);
        if (model == null || !Objects.equals(model.getDatabaseId(), databaseId)) {
            throw new InvalidArgumentException(String.format("模型不存在或不属于当前数据源: %s", modelId));
        }
        return model;
    }

    private Long resolveDomainId(User user) {
        List<DomainResp> domains = domainService.getDomainList();
        if (CollectionUtils.isEmpty(domains)) {
            return 0L;
        }
        return domains.stream().filter(d -> "supersonic".equalsIgnoreCase(d.getBizName()))
                .map(DomainResp::getId).findFirst().orElse(domains.get(0).getId());
    }

    private JSONObject toJson(Map<String, Object> payload) {
        if (payload == null) {
            return new JSONObject();
        }
        return JSON.parseObject(JSON.toJSONString(payload));
    }

    private DatasourceMetricMetadata convertMetric(MetricResp metric, ModelResp model) {
        String expr = null;
        try {
            expr = metric.getExpr();
        } catch (Exception ignored) {
            // metric definition params may be incomplete in legacy data
        }
        return DatasourceMetricMetadata.builder().id(metric.getId()).modelId(metric.getModelId())
                .modelName(model.getName()).modelBizName(model.getBizName()).name(metric.getName())
                .bizName(metric.getBizName()).description(metric.getDescription())
                .status(metric.getStatus()).type(metric.getType()).expr(expr)
                .defaultAgg(metric.getDefaultAgg()).alias(metric.getAlias()).build();
    }

    private DatasourceDimensionMetadata convertDimension(DimensionResp dimension, ModelResp model) {
        return DatasourceDimensionMetadata.builder().id(dimension.getId())
                .modelId(dimension.getModelId()).modelName(model.getName())
                .modelBizName(model.getBizName()).name(dimension.getName())
                .bizName(dimension.getBizName()).description(dimension.getDescription())
                .status(dimension.getStatus())
                .type(dimension.getType() == null ? null : dimension.getType().name())
                .semanticType(dimension.getSemanticType()).expr(dimension.getExpr())
                .dataType(dimension.getDataType() == null ? null : dimension.getDataType().name())
                .alias(dimension.getAlias()).dimValueMaps(dimension.getDimValueMaps()).build();
    }
}
