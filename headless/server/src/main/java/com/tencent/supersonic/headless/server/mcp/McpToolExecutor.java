package com.tencent.supersonic.headless.server.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.FilterOperatorEnum;
import com.tencent.supersonic.common.pojo.enums.StatusEnum;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.DataSetDetail;
import com.tencent.supersonic.headless.api.pojo.DataSetModelConfig;
import com.tencent.supersonic.headless.api.pojo.MetaFilter;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.QueryConfig;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.request.DataSetReq;
import com.tencent.supersonic.headless.api.pojo.request.DomainReq;
import com.tencent.supersonic.headless.api.pojo.request.DomainUpdateReq;
import com.tencent.supersonic.headless.api.pojo.request.DatasourceTableSchemaSyncReq;
import com.tencent.supersonic.headless.api.pojo.response.DataSetResp;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceModelMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceRelationMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceTableSchemaResp;
import com.tencent.supersonic.headless.api.pojo.response.DomainResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.DataSetService;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DatasourceTableSchemaService;
import com.tencent.supersonic.headless.server.service.DomainService;
import com.tencent.supersonic.headless.server.service.ModelService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Executes MCP tool calls within the scope of the calling token. */
@Slf4j
@Component
public class McpToolExecutor {

    private static final Set<String> METADATA_ENTITIES =
            Set.of("MODEL", "METRIC", "DIMENSION", "MODEL_RELA");

    /** issue #23：join_type 简写到权威取值的归一映射。 */
    private static final Map<String, String> JOIN_TYPE_ALIASES =
            Map.of("left", "left join", "inner", "inner join", "right", "right join");

    /** issue #23：join_type 权威取值（与 demo 关系行一致），白名单之外明确报错。 */
    private static final Set<String> CANONICAL_JOIN_TYPES =
            Set.of("left join", "inner join", "right join");

    /** issue #32：create_model 对未同步表报错时追加 sync_table_schemas 指引。 */
    private static final String TABLE_SYNC_HINT =
            "若表结构尚未同步，请先调用 sync_table_schemas 同步该表（tables 缺省同步全量）";

    private final DatasourceMetadataService datasourceMetadataService;
    private final DatasourceTableSchemaService tableSchemaService;
    private final DomainService domainService;
    private final DataSetService dataSetService;
    private final ModelService modelService;
    private final DatabaseService databaseService;
    private final ObjectMapper objectMapper;

    public McpToolExecutor(DatasourceMetadataService datasourceMetadataService,
            DatasourceTableSchemaService tableSchemaService, DomainService domainService,
            DataSetService dataSetService, ModelService modelService,
            DatabaseService databaseService, ObjectMapper objectMapper) {
        this.datasourceMetadataService = datasourceMetadataService;
        this.tableSchemaService = tableSchemaService;
        this.domainService = domainService;
        this.dataSetService = dataSetService;
        this.modelService = modelService;
        this.databaseService = databaseService;
        this.objectMapper = objectMapper;
    }

    public Object call(String name, Map<String, Object> args, McpTokenContext context) {
        if (context == null) {
            throw new InvalidPermissionException("MCP 请求缺少有效的鉴权上下文");
        }
        Map<String, Object> safeArgs = args == null ? new LinkedHashMap<>() : args;
        switch (name) {
            case "list_datasources":
                return listDatasources(context);
            case "get_datasource_metadata":
                return getDatasourceMetadata(safeArgs, context);
            case "preview_model_build":
                return previewModelBuild(safeArgs, context);
            case "create_model":
                return createModel(safeArgs, context);
            case "update_model":
                return updateModel(safeArgs, context);
            case "delete_model":
                return deleteModel(safeArgs, context);
            case "update_model_status":
                return updateModelStatus(safeArgs, context);
            case "create_metric":
                return createMetric(safeArgs, context);
            case "update_metric":
                return updateMetric(safeArgs, context);
            case "delete_metric":
                return deleteMetric(safeArgs, context);
            case "update_metric_status":
                return updateMetricStatus(safeArgs, context);
            case "create_dimension":
                return createDimension(safeArgs, context);
            case "update_dimension":
                return updateDimension(safeArgs, context);
            case "delete_dimension":
                return deleteDimension(safeArgs, context);
            case "update_dimension_status":
                return updateDimensionStatus(safeArgs, context);
            case "create_model_relation":
                return createModelRelation(safeArgs, context);
            case "update_model_relation":
                return updateModelRelation(safeArgs, context);
            case "delete_model_relation":
                return deleteModelRelation(safeArgs, context);
            case "list_table_schemas":
                return listTableSchemas(safeArgs, context);
            case "get_table_schema":
                return getTableSchema(safeArgs, context);
            case "sync_table_schemas":
                return syncTableSchemas(safeArgs, context);
            case "delete_table_schema":
                return deleteTableSchema(safeArgs, context);
            case "list_domains":
                return listDomains(safeArgs);
            case "create_domain":
                return createDomain(safeArgs, context);
            case "update_domain":
                return updateDomain(safeArgs, context);
            case "list_datasets":
                return listDatasets(safeArgs);
            case "create_dataset":
                return createDataset(safeArgs, context);
            case "update_dataset":
                return updateDataset(safeArgs, context);
            case "delete_dataset":
                return deleteDataset(safeArgs, context);
            default:
                throw new InvalidArgumentException("未知工具: " + name);
        }
    }

    private Object listDatasources(McpTokenContext context) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (DatabaseResp database : datasourceMetadataService
                .getAccessibleDatabases(mcpUser(context))) {
            if (!context.hasDatabase(database.getId())) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", database.getId());
            item.put("name", database.getName());
            item.put("description", database.getDescription());
            item.put("type", database.getType());
            item.put("hasUsePermission", database.isHasUsePermission());
            item.put("hasEditPermission", database.isHasEditPermission());
            item.put("isOpen", database.getIsOpen());
            result.add(item);
        }
        return result;
    }

    private Object getDatasourceMetadata(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        Long modelId = longValue(args.get("modelId"));
        Map<String, Object> json = toMap(metadata);
        return filterMetadata(json, stringValue(args.get("entity")), stringValue(args.get("name")),
                stringValue(args.get("keyword")), modelId);
    }

    private Object previewModelBuild(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Map<String, Object> payload = mapValue(args, "payload");
        try {
            Map<String, ModelSchema> schemas =
                    datasourceMetadataService.previewModels(databaseId, payload, mcpUser(context));
            // 先按 #15 契约去重每列语义定义，再按 #16 形状契约回显 payload 并附上逐表结果，
            // 整体返回值可直接作为 create_model 的 payload
            dedupePreviewColumns(schemas);
            Map<String, Object> result = new LinkedHashMap<>(payload);
            result.put("models", schemas);
            return result;
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    /** preview 返回的 semanticColumns 每列只保留一条语义定义，去重后仍保持原顺序。 */
    private void dedupePreviewColumns(Map<String, ModelSchema> schemaMap) {
        for (ModelSchema modelSchema : schemaMap.values()) {
            if (modelSchema.getSemanticColumns() == null) {
                continue;
            }
            Map<String, SemanticColumn> unique = new LinkedHashMap<>();
            for (SemanticColumn column : modelSchema.getSemanticColumns()) {
                String key =
                        firstNonBlank(column.getColumnName(), column.getName(), column.getExpr());
                if (key == null) {
                    continue;
                }
                unique.putIfAbsent(key.toLowerCase(Locale.ROOT), column);
            }
            modelSchema.setSemanticColumns(new ArrayList<>(unique.values()));
        }
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private Object createModel(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Map<String, Object> payload = mapValue(args, "payload");
        List<String> tables = stringList(payload.get("tables"));
        if (tables.size() > 1) {
            return createModelsBatch(databaseId, payload, tables, context);
        }
        try {
            return datasourceMetadataService.createModel(databaseId, payload, mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(withTableSyncHint(payload, e));
        }
    }

    /**
     * 批量建模：逐表独立调用，单表失败不影响其余表，返回 [{table, modelId, name} | {table, error}]。 批量模式下忽略
     * name/bizName/description，模型名默认取表名。
     */
    private List<Map<String, Object>> createModelsBatch(Long databaseId,
            Map<String, Object> payload, List<String> tables, McpTokenContext context) {
        List<Map<String, Object>> results = new ArrayList<>();
        for (String table : tables) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("table", table);
            Map<String, Object> perTablePayload = new LinkedHashMap<>(payload);
            perTablePayload.remove("tables");
            perTablePayload.remove("name");
            perTablePayload.remove("bizName");
            perTablePayload.remove("description");
            perTablePayload.put("table", table);
            try {
                ModelResp model = datasourceMetadataService.createModel(databaseId,
                        perTablePayload, mcpUser(context));
                item.put("modelId", model.getId());
                item.put("name", model.getName());
            } catch (Exception e) {
                RuntimeException runtime = asRuntime(withTableSyncHint(perTablePayload, e));
                item.put("error", runtime.getMessage() == null ? e.toString()
                        : runtime.getMessage());
            }
            results.add(item);
        }
        return results;
    }

    /** 表建模失败时追加 sync_table_schemas 指引（issue #32 子项①），SQL 及其余异常原样返回。 */
    private Exception withTableSyncHint(Map<String, Object> payload, Exception e) {
        if (payload == null || (!payload.containsKey("table") && !payload.containsKey("tables"))) {
            return e;
        }
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        return new InvalidArgumentException(message + "。" + TABLE_SYNC_HINT);
    }

    private Object updateModel(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireNonNull(longValue(args.get("modelId")), "缺少参数 modelId");
        try {
            return datasourceMetadataService.updateModel(databaseId, modelId,
                    mapValue(args, "changes"), mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object deleteModel(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireNonNull(longValue(args.get("modelId")), "缺少参数 modelId");
        datasourceMetadataService.deleteModel(databaseId, modelId, mcpUser(context));
        return true;
    }

    private Object updateModelStatus(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        List<Long> modelIds = longList(args.get("modelIds"));
        if (modelIds.isEmpty()) {
            throw new InvalidArgumentException("缺少参数 modelIds");
        }
        datasourceMetadataService.updateModelStatus(databaseId, modelIds,
                normalizeStatus(args.get("status")), mcpUser(context));
        return true;
    }

    private Object createMetric(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireNonNull(longValue(args.get("modelId")), "缺少参数 modelId");
        try {
            return datasourceMetadataService.createMetric(databaseId, modelId,
                    mapValue(args, "payload"), mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object updateMetric(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long metricId = requireNonNull(longValue(args.get("metricId")), "缺少参数 metricId");
        try {
            return datasourceMetadataService.updateMetric(databaseId, metricId,
                    mapValue(args, "changes"), mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object deleteMetric(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long metricId = requireNonNull(longValue(args.get("metricId")), "缺少参数 metricId");
        try {
            datasourceMetadataService.deleteMetric(databaseId, metricId, mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
        return true;
    }

    private Object updateMetricStatus(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        List<Long> metricIds = longList(args.get("metricIds"));
        if (metricIds.isEmpty()) {
            throw new InvalidArgumentException("缺少参数 metricIds");
        }
        datasourceMetadataService.updateMetricStatus(databaseId, metricIds,
                normalizeStatus(args.get("status")), mcpUser(context));
        return true;
    }

    private Object createDimension(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireNonNull(longValue(args.get("modelId")), "缺少参数 modelId");
        try {
            return datasourceMetadataService.createDimension(databaseId, modelId,
                    mapValue(args, "payload"), mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object updateDimension(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long dimensionId = requireNonNull(longValue(args.get("dimensionId")), "缺少参数 dimensionId");
        try {
            datasourceMetadataService.updateDimension(databaseId, dimensionId,
                    mapValue(args, "changes"), mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
        return true;
    }

    private Object deleteDimension(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long dimensionId = requireNonNull(longValue(args.get("dimensionId")), "缺少参数 dimensionId");
        datasourceMetadataService.deleteDimension(databaseId, dimensionId, mcpUser(context));
        return true;
    }

    private Object updateDimensionStatus(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        List<Long> dimensionIds = longList(args.get("dimensionIds"));
        if (dimensionIds.isEmpty()) {
            throw new InvalidArgumentException("缺少参数 dimensionIds");
        }
        datasourceMetadataService.updateDimensionStatus(databaseId, dimensionIds,
                normalizeStatus(args.get("status")), mcpUser(context));
        return true;
    }

    private Object createModelRelation(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Map<String, Object> payload = mapValue(args, "payload");
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        Long fromModelId = resolveModelId(payload.get("fromModelId"), payload.get("fromModelName"),
                metadata, "fromModel");
        Long toModelId = resolveModelId(payload.get("toModelId"), payload.get("toModelName"),
                metadata, "toModel");
        requireRelationModelsExist(metadata, fromModelId, toModelId);
        // 名称解析出的模型 id 回写 payload，下游 toModelRela 才能拿到左右模型
        payload.put("fromModelId", fromModelId);
        payload.put("toModelId", toModelId);
        normalizeRelationPayload(payload, metadata, fromModelId, toModelId, true);
        return datasourceMetadataService.createRelation(databaseId, payload, mcpUser(context));
    }

    private Object updateModelRelation(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Map<String, Object> payload = mapValue(args, "payload");
        Long relationId = requireNonNull(longValue(payload.get("id")), "缺少参数 id");
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        DatasourceRelationMetadata existing = findRelation(metadata, relationId);
        Long fromModelId =
                payload.get("fromModelId") == null && payload.get("fromModelName") == null
                        ? existing.getFromModelId()
                        : resolveModelId(payload.get("fromModelId"), payload.get("fromModelName"),
                                metadata, "fromModel");
        Long toModelId = payload.get("toModelId") == null && payload.get("toModelName") == null
                ? existing.getToModelId()
                : resolveModelId(payload.get("toModelId"), payload.get("toModelName"), metadata,
                        "toModel");
        normalizeRelationPayload(payload, metadata, fromModelId, toModelId, false);
        return datasourceMetadataService.updateRelation(databaseId, payload, mcpUser(context));
    }

    /**
     * issue #23：落库前校验并规范化关系形状——joinType 归一到 left join/inner join/right join， joinConditions 每项补齐
     * operator（缺省 =）并校验字段非空、字段存在于对应模型。 不规范化时缺 operator 的条件在语义图读取阶段被丢弃，JOIN 退化成笛卡尔积。
     */
    private void normalizeRelationPayload(Map<String, Object> payload,
            DatasourceMetadataResp metadata, Long fromModelId, Long toModelId, boolean creating) {
        normalizeJoinType(payload, creating);
        normalizeJoinConditions(payload, metadata, fromModelId, toModelId, creating);
    }

    private void normalizeJoinType(Map<String, Object> payload, boolean creating) {
        Object raw = payload.get("joinType");
        if (raw == null) {
            raw = payload.get("join_type");
        }
        if (raw == null || StringUtils.isBlank(String.valueOf(raw))) {
            if (creating) {
                throw new InvalidArgumentException(
                        "payload 缺少 joinType（连接类型），取值: left join/inner join/right join");
            }
            return; // update 未传 joinType 时保持原值
        }
        String normalized =
                String.valueOf(raw).trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        String canonical = JOIN_TYPE_ALIASES.getOrDefault(normalized, normalized);
        if (!CANONICAL_JOIN_TYPES.contains(canonical)) {
            throw new InvalidArgumentException("joinType 非法: " + raw
                    + "，仅支持 left join/inner join/right join（简写 left/inner/right 自动归一）");
        }
        payload.put("joinType", canonical);
        payload.remove("join_type");
    }

    private void normalizeJoinConditions(Map<String, Object> payload,
            DatasourceMetadataResp metadata, Long fromModelId, Long toModelId, boolean creating) {
        Object raw = payload.get("joinConditions");
        if (raw == null) {
            if (creating) {
                throw new InvalidArgumentException("payload 缺少 joinConditions（关联条件）");
            }
            return; // update 未传 joinConditions 时保持原值
        }
        if (!(raw instanceof List<?> list)) {
            throw new InvalidArgumentException("joinConditions 必须为 JSON 数组");
        }
        if (creating && list.isEmpty()) {
            throw new InvalidArgumentException("joinConditions 不能为空数组（至少一条关联条件）");
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (!(item instanceof Map<?, ?> map)) {
                throw new InvalidArgumentException(
                        "joinConditions[" + i + "] 必须为 JSON 对象: " + item);
            }
            Map<String, Object> condition = new LinkedHashMap<>();
            map.forEach((key, value) -> condition.put(String.valueOf(key), value));
            String leftField = stringValue(condition.get("leftField"));
            if (StringUtils.isBlank(leftField)) {
                throw new InvalidArgumentException("joinConditions[" + i + "].leftField 不能为空");
            }
            String rightField = stringValue(condition.get("rightField"));
            if (StringUtils.isBlank(rightField)) {
                throw new InvalidArgumentException("joinConditions[" + i + "].rightField 不能为空");
            }
            leftField = leftField.trim();
            rightField = rightField.trim();
            condition.put("leftField", leftField);
            condition.put("rightField", rightField);
            // 缺省补 "="；落库写成 fastjson 能读回的枚举名（"=" 会被 fastjson 解析成 null，
            // 语义图读取时该条件被 FilterOperatorEnum.isValueCompare 丢弃，JOIN 丢 ON）
            String operatorText = stringValue(condition.get("operator"));
            FilterOperatorEnum resolved =
                    StringUtils.isBlank(operatorText) ? FilterOperatorEnum.EQUALS
                            : FilterOperatorEnum.getSqlOperator(operatorText.trim());
            if (resolved == null) {
                throw new InvalidArgumentException("joinConditions[" + i + "].operator 非法: "
                        + operatorText + "，可用 =/!=/>/>=/</<= 或 EQUALS/GREATER_THAN 等枚举名");
            }
            condition.put("operator", resolved.name());
            requireConditionFieldInModel(metadata, fromModelId, leftField, "leftField");
            requireConditionFieldInModel(metadata, toModelId, rightField, "rightField");
            normalized.add(condition);
        }
        payload.put("joinConditions", normalized);
    }

    /** 校验关联字段确实存在于对应模型（模型字段清单缺失时跳过，避免误伤）。 */
    private void requireConditionFieldInModel(DatasourceMetadataResp metadata, Long modelId,
            String field, String label) {
        DatasourceModelMetadata model = findModel(metadata, modelId);
        if (model == null || CollectionUtils.isEmpty(model.getFields())) {
            return;
        }
        boolean exists = model.getFields().stream().filter(Objects::nonNull)
                .anyMatch(candidate -> field.equalsIgnoreCase(candidate.trim()));
        if (!exists) {
            throw new InvalidArgumentException(String.format(
                    "关联字段 %s 不存在于模型 %s 的字段中（joinConditions.%s），请确认字段名或先补充模型字段", field,
                    StringUtils.defaultIfBlank(model.getName(), String.valueOf(modelId)), label));
        }
    }

    /** issue #23 可选加固：from/to 模型必须存在且属于当前数据源。 */
    private void requireRelationModelsExist(DatasourceMetadataResp metadata, Long fromModelId,
            Long toModelId) {
        if (findModel(metadata, fromModelId) == null) {
            throw new InvalidArgumentException("fromModel 模型不存在或不属于该数据源: " + fromModelId);
        }
        if (findModel(metadata, toModelId) == null) {
            throw new InvalidArgumentException("toModel 模型不存在或不属于该数据源: " + toModelId);
        }
    }

    private DatasourceModelMetadata findModel(DatasourceMetadataResp metadata, Long modelId) {
        if (modelId == null || metadata == null || metadata.getModels() == null) {
            return null;
        }
        for (DatasourceModelMetadata model : metadata.getModels()) {
            if (Objects.equals(model.getId(), modelId)) {
                return model;
            }
        }
        return null;
    }

    private Object deleteModelRelation(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long relationId = requireNonNull(longValue(args.get("relationId")), "缺少参数 relationId");
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        findRelation(metadata, relationId);
        datasourceMetadataService.deleteRelation(databaseId, relationId, mcpUser(context));
        return true;
    }

    private Object listTableSchemas(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = longValue(args.get("databaseId"));
        if (databaseId != null && !context.hasDatabase(databaseId)) {
            throw new InvalidPermissionException("token 未授权访问数据源: " + databaseId);
        }
        List<DatasourceTableSchemaResp> schemas = tableSchemaService
                .listScoped(context.getDatabaseIds(), databaseId, stringValue(args.get("keyword")));
        List<Map<String, Object>> result = new ArrayList<>();
        for (DatasourceTableSchemaResp schema : schemas) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", schema.getId());
            item.put("databaseId", schema.getDatabaseId());
            item.put("databaseName", schema.getDatabaseName());
            item.put("catalog", schema.getCatalog());
            item.put("db", schema.getDb());
            item.put("tableName", schema.getTableName());
            item.put("columnCount", schema.getColumnCount());
            item.put("syncedAt", schema.getSyncedAt());
            item.put("syncedBy", schema.getSyncedBy());
            result.add(item);
        }
        return result;
    }

    private Object getTableSchema(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        String db = stringValue(args.get("db"));
        String table = stringValue(args.get("table"));
        if (StringUtils.isBlank(db) || StringUtils.isBlank(table)) {
            throw new InvalidArgumentException("缺少参数 db 或 table");
        }
        DatasourceTableSchemaResp schema =
                tableSchemaService.findScoped(context.getDatabaseIds(), databaseId, db, table);
        if (schema == null) {
            throw new InvalidArgumentException(String.format(
                    "表结构尚未同步，请先调用 sync_table_schemas 同步该表结构（tables 传 [\"%s\"]）: %s.%s",
                    table, db, table));
        }
        return schema;
    }

    /**
     * sync_table_schemas（issue #32 子项①）：复用 admin 网页端同步用的同一服务
     * DatasourceTableSchemaService.sync。tables 缺省同步全库全表；指定 tables 时不传 db
     * 则自动在各库中定位；逐表同步互不影响，返回逐表结果清单。
     */
    private Object syncTableSchemas(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        // 前置统一校验编辑权限，避免权限问题被逐表吞成 failed 结果
        datasourceMetadataService.checkEditPermission(databaseId, mcpUser(context));
        String catalog = stringValue(args.get("catalog"));
        catalog = catalog == null ? "" : catalog.trim();
        String dbArg = stringValue(args.get("db"));
        List<String> requestedTables = stringList(args.get("tables"));

        // 解析目标库列表：显式指定 db 时只同步该库；否则枚举数据源全部业务库（已过滤系统库）
        List<String> dbs;
        if (StringUtils.isNotBlank(dbArg)) {
            dbs = List.of(dbArg.trim());
        } else {
            try {
                dbs = databaseService.getDbNames(databaseId, catalog);
            } catch (Exception e) {
                throw new InvalidArgumentException(String.format("枚举数据源库列表失败: %s",
                        e.getMessage() == null ? e.toString() : e.getMessage()));
            }
            if (CollectionUtils.isEmpty(dbs)) {
                throw new InvalidArgumentException("数据源下未发现任何库，无法同步表结构");
            }
            dbs = dbs.stream().map(String::trim).collect(Collectors.toList());
        }

        List<Map<String, Object>> results = new ArrayList<>();
        Set<String> attemptedTables = new HashSet<>();
        for (String db : dbs) {
            List<String> tables = resolveTablesForSync(databaseId, catalog, db, requestedTables);
            if (CollectionUtils.isEmpty(tables)) {
                continue;
            }
            for (String table : tables) {
                attemptedTables.add(table);
                results.add(syncSingleTable(databaseId, catalog, db, table, context));
            }
        }
        // 指定了 tables 但在所有库都未找到时，给出可读的失败结果而不是静默漏掉
        for (String table : requestedTables) {
            if (!attemptedTables.contains(table)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("db", StringUtils.isBlank(dbArg) ? StringUtils.join(dbs, ",") : dbArg.trim());
                item.put("table", table);
                item.put("status", "failed");
                item.put("error", "在数据源的所有库中都未找到该表");
                results.add(item);
            }
        }
        if (results.isEmpty()) {
            throw new InvalidArgumentException("数据源下未发现任何可同步的表");
        }
        return results;
    }

    /** 解析某个库下待同步的表：指定了 tables 时取交集（未指定 db 时自动定位到含该表的库）。 */
    private List<String> resolveTablesForSync(Long databaseId, String catalog, String db,
            List<String> requestedTables) {
        List<String> dbTables;
        try {
            dbTables = databaseService.getTables(databaseId, catalog, db);
        } catch (Exception e) {
            log.warn("Failed to list tables of database {} db {}", databaseId, db, e);
            return requestedTables.isEmpty() ? List.of() : requestedTables;
        }
        if (CollectionUtils.isEmpty(dbTables)) {
            return List.of();
        }
        if (requestedTables.isEmpty()) {
            return dbTables;
        }
        Set<String> dbTableSet = dbTables.stream().map(String::trim).collect(Collectors.toSet());
        return requestedTables.stream().filter(dbTableSet::contains).collect(Collectors.toList());
    }

    /** 逐表同步：复用 DatasourceTableSchemaService.sync，单表失败不影响其余表。 */
    private Map<String, Object> syncSingleTable(Long databaseId, String catalog, String db,
            String table, McpTokenContext context) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("db", db);
        item.put("table", table);
        DatasourceTableSchemaSyncReq req = new DatasourceTableSchemaSyncReq();
        req.setDatabaseId(databaseId);
        req.setCatalog(catalog);
        req.setDb(db);
        req.setTables(List.of(table));
        try {
            List<DatasourceTableSchemaResp> synced = tableSchemaService.sync(req,
                    mcpUser(context));
            item.put("status", "synced");
            if (!CollectionUtils.isEmpty(synced)) {
                item.put("id", synced.get(0).getId());
                item.put("columnCount", synced.get(0).getColumnCount());
                item.put("syncedAt", synced.get(0).getSyncedAt());
            }
        } catch (Exception e) {
            item.put("status", "failed");
            item.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
        }
        return item;
    }

    /**
     * delete_table_schema（issue #41）：复用 Controller DELETE /{id} 同款的
     * DatasourceTableSchemaService.delete（内部已带 checkEditPermission 作用域校验，
     * 对不存在记录静默返回）。仅删除已同步的表结构记录，不影响已基于该表创建的模型。 工具层负责 token 作用域校验，并把「记录不存在」转成明确的 not_found 结果。
     */
    private Object deleteTableSchema(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long schemaId = longValue(args.get("schemaId"));
        String table = stringValue(args.get("table"));
        String db = stringValue(args.get("db"));
        if (schemaId == null && StringUtils.isBlank(table)) {
            throw new InvalidArgumentException("缺少参数 schemaId 或 table（二选一）");
        }
        if (schemaId == null) {
            schemaId = resolveSchemaIdByTable(databaseId, context, db, table.trim());
            if (schemaId == null) {
                return notFoundSchemaResult(null, databaseId, db, table.trim());
            }
        }
        DatasourceTableSchemaResp schema;
        try {
            schema = tableSchemaService.detail(schemaId, mcpUser(context));
        } catch (InvalidArgumentException e) {
            // service.delete 对不存在的记录静默返回，这里转成明确的 not_found 结果
            return notFoundSchemaResult(schemaId, databaseId, db, table);
        }
        if (!context.hasDatabase(schema.getDatabaseId())) {
            throw new InvalidPermissionException("token 未授权访问数据源: " + schema.getDatabaseId());
        }
        if (!Objects.equals(schema.getDatabaseId(), databaseId)) {
            throw new InvalidArgumentException(
                    String.format("schemaId %d 属于数据源 %d，与传入 databaseId %d 不一致", schemaId,
                            schema.getDatabaseId(), databaseId));
        }
        tableSchemaService.delete(schemaId, mcpUser(context));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "deleted");
        result.put("schemaId", schemaId);
        result.put("databaseId", schema.getDatabaseId());
        result.put("db", schema.getDb());
        result.put("table", schema.getTableName());
        return result;
    }

    /** 按表名定位同数据源下的表结构记录：精确匹配表名；同名表分布多库且未传 db 时报错列出候选。 */
    private Long resolveSchemaIdByTable(Long databaseId, McpTokenContext context, String db,
            String table) {
        String dbFilter = StringUtils.isBlank(db) ? null : db.trim();
        List<DatasourceTableSchemaResp> matches = tableSchemaService
                .listScoped(context.getDatabaseIds(), databaseId, table).stream()
                .filter(schema -> table.equalsIgnoreCase(schema.getTableName()))
                .filter(schema -> dbFilter == null || dbFilter.equalsIgnoreCase(schema.getDb()))
                .collect(Collectors.toList());
        if (matches.size() == 1) {
            return matches.get(0).getId();
        }
        if (matches.isEmpty()) {
            return null;
        }
        String candidates = matches.stream().map(
                schema -> String.format("{schemaId: %d, db: %s}", schema.getId(), schema.getDb()))
                .collect(Collectors.joining(", "));
        throw new InvalidArgumentException(
                String.format("表 %s 在数据源 %d 下有多条表结构记录: %s；请传 schemaId 精确删除（或加 db 区分）", table,
                        databaseId, candidates));
    }

    private Map<String, Object> notFoundSchemaResult(Long schemaId, Long databaseId, String db,
            String table) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "not_found");
        if (schemaId != null) {
            result.put("schemaId", schemaId);
        }
        result.put("databaseId", databaseId);
        if (StringUtils.isNotBlank(table)) {
            result.put("table", table);
        }
        result.put("message",
                StringUtils.isNotBlank(table) ? String.format("表 %s 的表结构记录不存在（未同步或已删除）", table)
                        : String.format("表结构记录不存在（未同步或已删除）: %s", schemaId));
        return result;
    }

    private Object listDomains(Map<String, Object> args) {
        String keyword = stringValue(args.get("keyword"));
        String needle =
                StringUtils.isBlank(keyword) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<DomainResp> domains = new ArrayList<>(domainService.getDomainList());
        domains.sort(
                Comparator.comparingLong(domain -> domain.getId() == null ? 0L : domain.getId()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (DomainResp domain : domains) {
            if (needle != null && !domainMatches(domain, needle)) {
                continue;
            }
            result.add(domainItem(domain));
        }
        return result;
    }

    private Object createDomain(Map<String, Object> args, McpTokenContext context) {
        String name = requireText(args.get("name"), "name");
        String bizName = requireText(args.get("bizName"), "bizName");
        Long parentId = longValue(args.get("parentId"));
        if (parentId == null) {
            parentId = 0L;
        }
        if (parentId != 0L) {
            requireDomainExists(parentId, "父级主题域");
        }
        DomainReq domainReq = new DomainReq();
        domainReq.setName(name);
        domainReq.setBizName(bizName);
        domainReq.setDescription(stringValue(args.get("description")));
        domainReq.setParentId(parentId);
        DomainResp created = domainService.createDomain(domainReq, mcpUser(context));
        return domainItem(domainService.getDomain(created.getId()));
    }

    private Object updateDomain(Map<String, Object> args, McpTokenContext context) {
        Long domainId = requireNonNull(longValue(args.get("domainId")), "缺少参数 domainId");
        DomainResp existing = requireDomainExists(domainId, "主题域");
        DomainUpdateReq domainUpdateReq = new DomainUpdateReq();
        domainUpdateReq.setId(domainId);
        domainUpdateReq.setName(existing.getName());
        domainUpdateReq.setBizName(existing.getBizName());
        domainUpdateReq.setDescription(existing.getDescription());
        domainUpdateReq.setParentId(existing.getParentId());
        domainUpdateReq.setStatus(existing.getStatus());
        domainUpdateReq.setIsOpen(existing.getIsOpen());
        domainUpdateReq.setAdmins(existing.getAdmins());
        domainUpdateReq.setAdminOrgs(existing.getAdminOrgs());
        domainUpdateReq.setViewers(existing.getViewers());
        domainUpdateReq.setViewOrgs(existing.getViewOrgs());
        if (args.get("name") != null) {
            domainUpdateReq.setName(requireText(args.get("name"), "name"));
        }
        if (args.get("bizName") != null) {
            domainUpdateReq.setBizName(requireText(args.get("bizName"), "bizName"));
        }
        if (args.get("description") != null) {
            domainUpdateReq.setDescription(stringValue(args.get("description")));
        }
        Long parentId = longValue(args.get("parentId"));
        if (parentId != null) {
            if (parentId.equals(domainId)) {
                throw new InvalidArgumentException("父级主题域不能是自己: " + domainId);
            }
            if (parentId != 0L) {
                requireDomainExists(parentId, "父级主题域");
                Set<DomainResp> children = domainService.getDomainChildren(List.of(domainId));
                if (children.stream().anyMatch(child -> Objects.equals(child.getId(), parentId))) {
                    throw new InvalidArgumentException("父级主题域不能是自己的子主题域: " + parentId);
                }
            }
            domainUpdateReq.setParentId(parentId);
        }
        domainService.updateDomain(domainUpdateReq, mcpUser(context));
        return domainItem(domainService.getDomain(domainId));
    }

    private Object listDatasets(Map<String, Object> args) {
        String keyword = stringValue(args.get("keyword"));
        String needle =
                StringUtils.isBlank(keyword) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<DataSetResp> datasets =
                new ArrayList<>(dataSetService.getDataSetList(new MetaFilter()));
        datasets.sort(Comparator
                .comparingLong(dataset -> dataset.getId() == null ? 0L : dataset.getId()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (DataSetResp dataset : datasets) {
            if (needle != null && !datasetMatches(dataset, needle)) {
                continue;
            }
            result.add(datasetItem(dataset));
        }
        return result;
    }

    private Object createDataset(Map<String, Object> args, McpTokenContext context) {
        String name = requireText(args.get("name"), "name");
        Long domainId = requireNonNull(longValue(args.get("domainId")), "缺少参数 domainId");
        requireDomainExists(domainId, "主题域");
        if (args.get("dataSetModelConfigs") == null) {
            throw new InvalidArgumentException("缺少参数 dataSetModelConfigs");
        }
        List<DataSetModelConfig> configs =
                parseDataSetModelConfigs(args.get("dataSetModelConfigs"));
        DataSetReq dataSetReq = new DataSetReq();
        dataSetReq.setName(name);
        String bizName = stringValue(args.get("bizName"));
        dataSetReq.setBizName(StringUtils.isBlank(bizName) ? name : bizName.trim());
        dataSetReq.setDescription(stringValue(args.get("description")));
        dataSetReq.setDomainId(domainId);
        DataSetDetail dataSetDetail = new DataSetDetail();
        dataSetDetail.setDataSetModelConfigs(configs);
        dataSetReq.setDataSetDetail(dataSetDetail);
        DataSetResp created = dataSetService.save(dataSetReq, mcpUser(context));
        return datasetEcho(requireDataset(created.getId()));
    }

    private Object updateDataset(Map<String, Object> args, McpTokenContext context) {
        Long datasetId = requireNonNull(longValue(args.get("datasetId")), "缺少参数 datasetId");
        DataSetResp existing = requireDataset(datasetId);
        // 以已加载的完整配置为基础，仅覆盖传入字段；dataSetDetail/queryConfig 缺省会覆盖旧配置，必须预填
        DataSetReq dataSetReq = new DataSetReq();
        dataSetReq.setId(datasetId);
        dataSetReq.setName(existing.getName());
        dataSetReq.setBizName(existing.getBizName());
        dataSetReq.setDescription(existing.getDescription());
        dataSetReq.setDomainId(existing.getDomainId());
        dataSetReq.setAlias(existing.getAlias());
        dataSetReq.setStatus(existing.getStatus());
        dataSetReq.setAdmins(existing.getAdmins());
        dataSetReq.setAdminOrgs(existing.getAdminOrgs());
        dataSetReq.setDataSetDetail(existing.getDataSetDetail() == null ? new DataSetDetail()
                : existing.getDataSetDetail());
        dataSetReq.setQueryConfig(
                existing.getQueryConfig() == null ? new QueryConfig() : existing.getQueryConfig());
        if (args.get("name") != null) {
            dataSetReq.setName(requireText(args.get("name"), "name"));
        }
        if (args.get("bizName") != null) {
            dataSetReq.setBizName(requireText(args.get("bizName"), "bizName"));
        }
        if (args.get("description") != null) {
            dataSetReq.setDescription(stringValue(args.get("description")));
        }
        if (args.get("dataSetModelConfigs") != null) {
            dataSetReq.getDataSetDetail().setDataSetModelConfigs(
                    parseDataSetModelConfigs(args.get("dataSetModelConfigs")));
        }
        dataSetService.update(dataSetReq, mcpUser(context));
        return datasetEcho(requireDataset(datasetId));
    }

    private Object deleteDataset(Map<String, Object> args, McpTokenContext context) {
        Long datasetId = requireNonNull(longValue(args.get("datasetId")), "缺少参数 datasetId");
        requireDataset(datasetId);
        dataSetService.delete(datasetId, mcpUser(context));
        return true;
    }

    /** dataSetModelConfigs 权威形状：[{id: 模型 id, includesAll, dimensions?, metrics?}]。 */
    private List<DataSetModelConfig> parseDataSetModelConfigs(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            throw new InvalidArgumentException("dataSetModelConfigs 必须为非空 JSON 数组");
        }
        List<DataSetModelConfig> configs = new ArrayList<>();
        Set<Long> seenModelIds = new HashSet<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new InvalidArgumentException("dataSetModelConfigs 元素必须为 JSON 对象: " + item);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            map.forEach((key, entryValue) -> entry.put(String.valueOf(key), entryValue));
            Long modelId = requireNonNull(longValue(entry.get("id")),
                    "dataSetModelConfigs 元素缺少 id（模型 ID）");
            if (!seenModelIds.add(modelId)) {
                throw new InvalidArgumentException("dataSetModelConfigs 中模型重复: " + modelId);
            }
            if (modelService.getModel(modelId) == null) {
                throw new InvalidArgumentException("模型不存在: " + modelId);
            }
            DataSetModelConfig config = new DataSetModelConfig();
            config.setId(modelId);
            config.setIncludesAll(Boolean.TRUE.equals(includesAllValue(entry.get("includesAll"))));
            config.setDimensions(entry.get("dimensions") == null ? new ArrayList<Long>()
                    : new ArrayList<>(longList(entry.get("dimensions"))));
            config.setMetrics(entry.get("metrics") == null ? new ArrayList<Long>()
                    : new ArrayList<>(longList(entry.get("metrics"))));
            configs.add(config);
        }
        return configs;
    }

    private Boolean includesAllValue(Object value) {
        if (value == null) {
            return Boolean.FALSE;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim();
        if (text.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (text.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        throw new InvalidArgumentException("includesAll 仅支持 true/false: " + value);
    }

    /** 列表项按 issue 口径暴露 id、名称、英文名、描述、所属主题域、覆盖的模型、状态。 */
    private Map<String, Object> datasetItem(DataSetResp dataset) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", dataset.getId());
        item.put("name", dataset.getName());
        item.put("bizName", dataset.getBizName());
        item.put("description", dataset.getDescription());
        item.put("domainId", dataset.getDomainId());
        List<Long> modelIds = new ArrayList<>(dataset.getAllModels());
        modelIds.sort(Comparator.comparingLong(modelId -> modelId == null ? 0L : modelId));
        item.put("modelIds", modelIds);
        item.put("status", dataset.getStatus());
        return item;
    }

    /** 写操作回显：列表项 + 模型覆盖配置，对齐 domain 工具的对象回显风格。 */
    private Map<String, Object> datasetEcho(DataSetResp dataset) {
        Map<String, Object> item = datasetItem(dataset);
        List<Map<String, Object>> configs = new ArrayList<>();
        if (dataset.getDataSetDetail() != null
                && dataset.getDataSetDetail().getDataSetModelConfigs() != null) {
            for (DataSetModelConfig config : dataset.getDataSetDetail().getDataSetModelConfigs()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", config.getId());
                entry.put("includesAll", config.getIncludesAll());
                entry.put("dimensions",
                        config.getDimensions() == null ? List.of() : config.getDimensions());
                entry.put("metrics", config.getMetrics() == null ? List.of() : config.getMetrics());
                configs.add(entry);
            }
        }
        item.put("dataSetModelConfigs", configs);
        return item;
    }

    private DataSetResp requireDataset(Long datasetId) {
        // getDataSet 对不存在的 id 会因空 DO 转换抛出不可读异常；用列表接口按 id 精确查且天然排除软删除
        MetaFilter metaFilter = new MetaFilter();
        metaFilter.setIds(List.of(datasetId));
        List<DataSetResp> datasets = dataSetService.getDataSetList(metaFilter);
        if (datasets.isEmpty()) {
            throw new InvalidArgumentException("数据集不存在: " + datasetId);
        }
        return datasets.get(0);
    }

    private boolean datasetMatches(DataSetResp dataset, String lowerKeyword) {
        for (String field : List.of(StringUtils.defaultString(dataset.getName()),
                StringUtils.defaultString(dataset.getBizName()),
                StringUtils.defaultString(dataset.getDescription()))) {
            if (field.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true;
            }
        }
        return false;
    }

    private DomainResp requireDomainExists(Long domainId, String label) {
        DomainResp domain = domainService.getDomain(domainId);
        if (domain == null) {
            throw new InvalidArgumentException(label + "不存在: " + domainId);
        }
        return domain;
    }

    private String requireText(Object value, String paramName) {
        String text = stringValue(value);
        if (StringUtils.isBlank(text)) {
            throw new InvalidArgumentException("缺少参数 " + paramName);
        }
        return text.trim();
    }

    private boolean domainMatches(DomainResp domain, String lowerKeyword) {
        for (String field : List.of(StringUtils.defaultString(domain.getName()),
                StringUtils.defaultString(domain.getBizName()),
                StringUtils.defaultString(domain.getDescription()))) {
            if (field.toLowerCase(Locale.ROOT).contains(lowerKeyword)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> domainItem(DomainResp domain) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", domain.getId());
        item.put("name", domain.getName());
        item.put("bizName", domain.getBizName());
        item.put("description", domain.getDescription());
        item.put("parentId", domain.getParentId());
        item.put("fullPath", domain.getFullPath());
        return item;
    }

    private Map<String, Object> filterMetadata(Map<String, Object> metadata, String entity,
            String name, String keyword, Long modelId) {
        String normalizedEntity = entity == null ? "" : entity.trim().toUpperCase(Locale.ROOT);
        if (StringUtils.isNotBlank(normalizedEntity)
                && !METADATA_ENTITIES.contains(normalizedEntity)) {
            throw new InvalidArgumentException("entity 仅支持: MODEL, METRIC, DIMENSION, MODEL_RELA");
        }
        Object databaseId = metadata.get("databaseId");
        Object databaseName = metadata.get("databaseName");
        List<Map<String, Object>> models = mapList(metadata.get("models"));
        if ("MODEL".equals(normalizedEntity)) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> model : models) {
                if (matchesModelFilters(model, name, keyword, modelId)) {
                    result.add(model);
                }
            }
            return section(databaseId, databaseName, "models", result);
        }
        if ("METRIC".equals(normalizedEntity) || "DIMENSION".equals(normalizedEntity)) {
            String key = "METRIC".equals(normalizedEntity) ? "metrics" : "dimensions";
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> model : models) {
                if (modelId != null && !modelId.equals(longValue(model.get("id")))) {
                    continue;
                }
                for (Map<String, Object> item : mapList(model.get(key))) {
                    Map<String, Object> enriched = new LinkedHashMap<>(item);
                    if (enriched.get("modelName") == null) {
                        enriched.put("modelName", model.get("name"));
                    }
                    if (enriched.get("modelBizName") == null) {
                        enriched.put("modelBizName", model.get("bizName"));
                    }
                    if (matchesModelFilters(enriched, name, keyword, null)) {
                        result.add(enriched);
                    }
                }
            }
            return section(databaseId, databaseName, key, result);
        }
        if ("MODEL_RELA".equals(normalizedEntity)) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> relation : mapList(metadata.get("relations"))) {
                if (matchesModelFilters(relation, name, keyword, null)) {
                    result.add(relation);
                }
            }
            return section(databaseId, databaseName, "relations", result);
        }
        // 未指定 entity：有任一过滤参数时按模型级过滤（无匹配返回空集合），否则返回完整元数据
        if (name == null && keyword == null && modelId == null) {
            return metadata;
        }
        List<Map<String, Object>> keptModels = new ArrayList<>();
        Set<Long> keptModelIds = new HashSet<>();
        for (Map<String, Object> model : models) {
            if (matchesModelFilters(model, name, keyword, modelId)) {
                keptModels.add(model);
                Long id = longValue(model.get("id"));
                if (id != null) {
                    keptModelIds.add(id);
                }
            }
        }
        List<Map<String, Object>> keptRelations = new ArrayList<>();
        for (Map<String, Object> relation : mapList(metadata.get("relations"))) {
            Long fromModelId = longValue(relation.get("fromModelId"));
            Long toModelId = longValue(relation.get("toModelId"));
            if (keptModelIds.contains(fromModelId) && keptModelIds.contains(toModelId)) {
                keptRelations.add(relation);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("databaseId", databaseId);
        result.put("databaseName", databaseName);
        result.put("models", keptModels);
        result.put("relations", keptRelations);
        return result;
    }

    private boolean matchesModelFilters(Map<String, Object> obj, String name, String keyword,
            Long modelId) {
        if (modelId != null && !modelId.equals(longValue(obj.get("id")))) {
            return false;
        }
        return nameMatches(obj, name) && keywordMatches(obj, keyword);
    }

    private boolean nameMatches(Map<String, Object> obj, String name) {
        if (StringUtils.isBlank(name)) {
            return true;
        }
        String needle = name.trim();
        List<String> fields =
                Arrays.asList(stringValue(obj.get("name")), stringValue(obj.get("bizName")),
                        stringValue(obj.get("fromModelName")), stringValue(obj.get("toModelName")));
        for (String field : fields) {
            if (field == null) {
                continue;
            }
            if (field.equalsIgnoreCase(needle)
                    || field.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** keyword 对 name/bizName/description 做大小写不敏感的子串匹配。 */
    private boolean keywordMatches(Map<String, Object> obj, String keyword) {
        if (StringUtils.isBlank(keyword)) {
            return true;
        }
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        List<String> fields = Arrays.asList(stringValue(obj.get("name")),
                stringValue(obj.get("bizName")), stringValue(obj.get("description")),
                stringValue(obj.get("fromModelName")), stringValue(obj.get("toModelName")));
        for (String field : fields) {
            if (field != null && field.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> section(Object databaseId, Object databaseName, String key,
            List<Map<String, Object>> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("databaseId", databaseId);
        result.put("databaseName", databaseName);
        result.put(key, value);
        return result;
    }

    private DatasourceRelationMetadata findRelation(DatasourceMetadataResp metadata,
            Long relationId) {
        for (DatasourceRelationMetadata relation : metadata.getRelations()) {
            if (Objects.equals(relation.getId(), relationId)) {
                return relation;
            }
        }
        throw new InvalidArgumentException("模型关系不存在或不属于当前数据源: " + relationId);
    }

    private Long resolveModelId(Object modelIdValue, Object modelNameValue,
            DatasourceMetadataResp metadata, String label) {
        Long modelId = longValue(modelIdValue);
        if (modelId != null) {
            return modelId;
        }
        String modelName = stringValue(modelNameValue);
        if (StringUtils.isNotBlank(modelName)) {
            for (DatasourceModelMetadata model : metadata.getModels()) {
                if (modelName.equalsIgnoreCase(model.getName())
                        || modelName.equalsIgnoreCase(model.getBizName())) {
                    return model.getId();
                }
            }
        }
        throw new InvalidArgumentException("缺少参数 " + label);
    }

    private Long requireDatabaseInScope(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = longValue(args.get("databaseId"));
        if (databaseId == null) {
            throw new InvalidArgumentException("缺少参数 databaseId");
        }
        if (!context.hasDatabase(databaseId)) {
            throw new InvalidPermissionException("token 未授权访问数据源: " + databaseId);
        }
        return databaseId;
    }

    private Long requireNonNull(Long value, String message) {
        if (value == null) {
            throw new InvalidArgumentException(message);
        }
        return value;
    }

    private User mcpUser(McpTokenContext context) {
        String name = StringUtils.isBlank(context.getUser()) ? "admin" : context.getUser();
        return User.get(1L, name, name, name + "@mcp", 1);
    }

    private Integer normalizeStatus(Object value) {
        if (value instanceof Boolean bool) {
            return bool ? StatusEnum.ONLINE.getCode() : StatusEnum.OFFLINE.getCode();
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            throw new InvalidArgumentException("缺少参数 status");
        }
        String text = String.valueOf(value).trim();
        String upper = text.toUpperCase();
        if (List.of("ONLINE", "1", "上线", "发布", "启用").contains(upper)) {
            return StatusEnum.ONLINE.getCode();
        }
        if (List.of("OFFLINE", "2", "下线", "停用").contains(upper)) {
            return StatusEnum.OFFLINE.getCode();
        }
        return Integer.parseInt(text);
    }

    private Map<String, Object> mapValue(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        throw new InvalidArgumentException(key + " 必须为 JSON 对象");
    }

    private Map<String, Object> toMap(Object value) {
        return objectMapper.convertValue(value, new TypeReference<Map<String, Object>>() {});
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List)) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : (List<Object>) value) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> entry = new LinkedHashMap<>();
                map.forEach((k, v) -> entry.put(String.valueOf(k), v));
                result.add(entry);
            }
        }
        return result;
    }

    private List<Long> longList(Object value) {
        List<Long> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                Long parsed = longValue(item);
                if (parsed != null) {
                    result.add(parsed);
                }
            }
        }
        return result;
    }

    private List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && StringUtils.isNotBlank(String.valueOf(item))) {
                    result.add(String.valueOf(item).trim());
                }
            }
        } else if (value instanceof String text && StringUtils.isNotBlank(text)) {
            result.add(text.trim());
        }
        return result;
    }

    private Long longValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new InvalidArgumentException("参数必须为整数: " + value);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private RuntimeException asRuntime(Exception e) {
        if (e instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new InvalidArgumentException(e.getMessage() == null ? e.toString() : e.getMessage());
    }
}
