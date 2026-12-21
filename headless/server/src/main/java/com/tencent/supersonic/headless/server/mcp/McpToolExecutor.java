package com.tencent.supersonic.headless.server.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceModelMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceRelationMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceTableSchemaResp;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DatasourceTableSchemaService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Executes MCP tool calls within the scope of the calling token. */
@Slf4j
@Component
public class McpToolExecutor {

    private final DatasourceMetadataService datasourceMetadataService;
    private final DatasourceTableSchemaService tableSchemaService;
    private final DatabaseService databaseService;
    private final ObjectMapper objectMapper;

    public McpToolExecutor(DatasourceMetadataService datasourceMetadataService,
            DatasourceTableSchemaService tableSchemaService, DatabaseService databaseService,
            ObjectMapper objectMapper) {
        this.datasourceMetadataService = datasourceMetadataService;
        this.tableSchemaService = tableSchemaService;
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
        filterByTokenScope(metadata, context);
        Map<String, Object> json = toMap(metadata);
        return filterMetadata(json, stringValue(args.get("entity")), stringValue(args.get("name")),
                stringValue(args.get("keyword")), longValue(args.get("modelId")));
    }

    private Object previewModelBuild(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        try {
            return datasourceMetadataService.previewModels(databaseId, mapValue(args, "payload"),
                    mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object createModel(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        try {
            return datasourceMetadataService.createModel(databaseId, mapValue(args, "payload"),
                    mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object updateModel(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireModelInScope(longValue(args.get("modelId")), context);
        try {
            return datasourceMetadataService.updateModel(databaseId, modelId,
                    mapValue(args, "changes"), mcpUser(context));
        } catch (Exception e) {
            throw asRuntime(e);
        }
    }

    private Object deleteModel(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireModelInScope(longValue(args.get("modelId")), context);
        datasourceMetadataService.deleteModel(databaseId, modelId, mcpUser(context));
        return true;
    }

    private Object updateModelStatus(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        List<Long> modelIds = longList(args.get("modelIds"));
        if (modelIds.isEmpty()) {
            throw new InvalidArgumentException("缺少参数 modelIds");
        }
        for (Long modelId : modelIds) {
            requireModelInScope(modelId, context);
        }
        datasourceMetadataService.updateModelStatus(databaseId, modelIds,
                normalizeStatus(args.get("status")), mcpUser(context));
        return true;
    }

    private Object createMetric(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireModelInScope(longValue(args.get("modelId")), context);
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
        requireModelOwnership(databaseId, findOwnerModelOfMetric(databaseId, metricId, context),
                context);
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
        requireModelOwnership(databaseId, findOwnerModelOfMetric(databaseId, metricId, context),
                context);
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
        for (Long metricId : metricIds) {
            requireModelOwnership(databaseId, findOwnerModelOfMetric(databaseId, metricId, context),
                    context);
        }
        datasourceMetadataService.updateMetricStatus(databaseId, metricIds,
                normalizeStatus(args.get("status")), mcpUser(context));
        return true;
    }

    private Object createDimension(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long modelId = requireModelInScope(longValue(args.get("modelId")), context);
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
        requireModelOwnership(databaseId,
                findOwnerModelOfDimension(databaseId, dimensionId, context), context);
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
        requireModelOwnership(databaseId,
                findOwnerModelOfDimension(databaseId, dimensionId, context), context);
        datasourceMetadataService.deleteDimension(databaseId, dimensionId, mcpUser(context));
        return true;
    }

    private Object updateDimensionStatus(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        List<Long> dimensionIds = longList(args.get("dimensionIds"));
        if (dimensionIds.isEmpty()) {
            throw new InvalidArgumentException("缺少参数 dimensionIds");
        }
        for (Long dimensionId : dimensionIds) {
            requireModelOwnership(databaseId,
                    findOwnerModelOfDimension(databaseId, dimensionId, context), context);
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
        requireModelInScope(fromModelId, context);
        requireModelInScope(toModelId, context);
        return datasourceMetadataService.createRelation(databaseId, payload, mcpUser(context));
    }

    private Object updateModelRelation(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Map<String, Object> payload = mapValue(args, "payload");
        Long relationId = requireNonNull(longValue(payload.get("id")), "缺少参数 id");
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        DatasourceRelationMetadata relation = findRelation(metadata, relationId);
        requireModelOwnership(databaseId, relation.getFromModelId(), context);
        requireModelOwnership(databaseId, relation.getToModelId(), context);
        if (payload.get("fromModelId") != null) {
            requireModelInScope(longValue(payload.get("fromModelId")), context);
        }
        if (payload.get("toModelId") != null) {
            requireModelInScope(longValue(payload.get("toModelId")), context);
        }
        return datasourceMetadataService.updateRelation(databaseId, payload, mcpUser(context));
    }

    private Object deleteModelRelation(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Long relationId = requireNonNull(longValue(args.get("relationId")), "缺少参数 relationId");
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        DatasourceRelationMetadata relation = findRelation(metadata, relationId);
        requireModelOwnership(databaseId, relation.getFromModelId(), context);
        requireModelOwnership(databaseId, relation.getToModelId(), context);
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
            throw new InvalidArgumentException(
                    String.format("表结构尚未同步，请先在数据源管理界面同步该表结构: %s.%s", db, table));
        }
        return schema;
    }

    private void filterByTokenScope(DatasourceMetadataResp metadata, McpTokenContext context) {
        if (metadata == null) {
            return;
        }
        List<DatasourceModelMetadata> models = new ArrayList<>();
        for (DatasourceModelMetadata model : metadata.getModels()) {
            if (context.hasModel(model.getId())) {
                models.add(model);
            }
        }
        metadata.setModels(models);
        List<DatasourceRelationMetadata> relations = new ArrayList<>();
        for (DatasourceRelationMetadata relation : metadata.getRelations()) {
            if (context.hasModel(relation.getFromModelId())
                    && context.hasModel(relation.getToModelId())) {
                relations.add(relation);
            }
        }
        metadata.setRelations(relations);
    }

    private Map<String, Object> filterMetadata(Map<String, Object> metadata, String entity,
            String name, String keyword, Long modelId) {
        String normalizedEntity = entity == null ? "" : entity.trim().toUpperCase();
        Object databaseId = metadata.get("databaseId");
        Object databaseName = metadata.get("databaseName");
        List<Map<String, Object>> models = mapList(metadata.get("models"));
        if ("MODEL".equals(normalizedEntity)) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> model : models) {
                if (modelId != null && !modelId.equals(longValue(model.get("id")))) {
                    continue;
                }
                if (matchText(model, name, keyword)) {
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
                    if (matchText(enriched, name, keyword)) {
                        result.add(enriched);
                    }
                }
            }
            return section(databaseId, databaseName, key, result);
        }
        if ("MODEL_RELA".equals(normalizedEntity)) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (Map<String, Object> relation : mapList(metadata.get("relations"))) {
                if (matchText(relation, name, keyword)) {
                    result.add(relation);
                }
            }
            return section(databaseId, databaseName, "relations", result);
        }
        return metadata;
    }

    private Map<String, Object> section(Object databaseId, Object databaseName, String key,
            List<Map<String, Object>> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("databaseId", databaseId);
        result.put("databaseName", databaseName);
        result.put(key, value);
        return result;
    }

    private boolean matchText(Map<String, Object> obj, String name, String keyword) {
        List<String> needles = new ArrayList<>();
        if (StringUtils.isNotBlank(name)) {
            needles.add(name.trim());
        }
        if (StringUtils.isNotBlank(keyword)) {
            needles.add(keyword.trim());
        }
        if (needles.isEmpty()) {
            return true;
        }
        List<String> exactFields = new ArrayList<>();
        exactFields.add(asString(obj.get("name")));
        exactFields.add(asString(obj.get("bizName")));
        for (String needle : needles) {
            for (String field : exactFields) {
                if (field != null && field.equalsIgnoreCase(needle)) {
                    return true;
                }
            }
        }
        List<String> fuzzyFields = new ArrayList<>(exactFields);
        fuzzyFields.add(asString(obj.get("fromModelName")));
        fuzzyFields.add(asString(obj.get("toModelName")));
        for (String needle : needles) {
            String lower = needle.toLowerCase();
            for (String field : fuzzyFields) {
                if (field != null && field.toLowerCase().contains(lower)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Long findOwnerModelOfMetric(Long databaseId, Long metricId, McpTokenContext context) {
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        for (DatasourceModelMetadata model : metadata.getModels()) {
            if (model.getMetrics() != null && model.getMetrics().stream()
                    .anyMatch(metric -> Objects.equals(metric.getId(), metricId))) {
                return model.getId();
            }
        }
        throw new InvalidArgumentException("指标不存在或不属于当前数据源: " + metricId);
    }

    private Long findOwnerModelOfDimension(Long databaseId, Long dimensionId,
            McpTokenContext context) {
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        for (DatasourceModelMetadata model : metadata.getModels()) {
            if (model.getDimensions() != null && model.getDimensions().stream()
                    .anyMatch(dimension -> Objects.equals(dimension.getId(), dimensionId))) {
                return model.getId();
            }
        }
        throw new InvalidArgumentException("维度不存在或不属于当前数据源: " + dimensionId);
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

    private void requireModelOwnership(Long databaseId, Long modelId, McpTokenContext context) {
        requireModelInScope(modelId, context);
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

    private Long requireModelInScope(Long modelId, McpTokenContext context) {
        if (modelId == null) {
            throw new InvalidArgumentException("缺少参数 modelId");
        }
        if (!context.hasModel(modelId)) {
            throw new InvalidPermissionException("token 未授权操作模型: " + modelId);
        }
        return modelId;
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
            return bool ? 1 : 2;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = String.valueOf(value).trim();
        String upper = text.toUpperCase();
        if (List.of("ONLINE", "1", "上线", "发布", "启用").contains(upper)) {
            return 1;
        }
        if (List.of("OFFLINE", "2", "下线", "停用").contains(upper)) {
            return 2;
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

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private RuntimeException asRuntime(Exception e) {
        if (e instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new InvalidArgumentException(e.getMessage() == null ? e.toString() : e.getMessage());
    }
}
