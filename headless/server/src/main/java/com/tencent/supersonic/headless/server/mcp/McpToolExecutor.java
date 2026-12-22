package com.tencent.supersonic.headless.server.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.StatusEnum;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.request.DomainReq;
import com.tencent.supersonic.headless.api.pojo.request.DomainUpdateReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceModelMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceRelationMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceTableSchemaResp;
import com.tencent.supersonic.headless.api.pojo.response.DomainResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DatasourceTableSchemaService;
import com.tencent.supersonic.headless.server.service.DomainService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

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

/** Executes MCP tool calls within the scope of the calling token. */
@Slf4j
@Component
public class McpToolExecutor {

    private static final Set<String> METADATA_ENTITIES =
            Set.of("MODEL", "METRIC", "DIMENSION", "MODEL_RELA");

    private final DatasourceMetadataService datasourceMetadataService;
    private final DatasourceTableSchemaService tableSchemaService;
    private final DomainService domainService;
    private final ObjectMapper objectMapper;

    public McpToolExecutor(DatasourceMetadataService datasourceMetadataService,
            DatasourceTableSchemaService tableSchemaService, DomainService domainService,
            ObjectMapper objectMapper) {
        this.datasourceMetadataService = datasourceMetadataService;
        this.tableSchemaService = tableSchemaService;
        this.domainService = domainService;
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
            case "list_domains":
                return listDomains(safeArgs);
            case "create_domain":
                return createDomain(safeArgs, context);
            case "update_domain":
                return updateDomain(safeArgs, context);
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
            throw asRuntime(e);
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
            try {
                Map<String, Object> perTablePayload = new LinkedHashMap<>(payload);
                perTablePayload.remove("tables");
                perTablePayload.remove("name");
                perTablePayload.remove("bizName");
                perTablePayload.remove("description");
                perTablePayload.put("table", table);
                ModelResp model = datasourceMetadataService.createModel(databaseId, perTablePayload,
                        mcpUser(context));
                item.put("modelId", model.getId());
                item.put("name", model.getName());
            } catch (Exception e) {
                item.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
            }
            results.add(item);
        }
        return results;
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
        resolveModelId(payload.get("fromModelId"), payload.get("fromModelName"), metadata,
                "fromModel");
        resolveModelId(payload.get("toModelId"), payload.get("toModelName"), metadata, "toModel");
        return datasourceMetadataService.createRelation(databaseId, payload, mcpUser(context));
    }

    private Object updateModelRelation(Map<String, Object> args, McpTokenContext context) {
        Long databaseId = requireDatabaseInScope(args, context);
        Map<String, Object> payload = mapValue(args, "payload");
        Long relationId = requireNonNull(longValue(payload.get("id")), "缺少参数 id");
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(databaseId, mcpUser(context));
        findRelation(metadata, relationId);
        return datasourceMetadataService.updateRelation(databaseId, payload, mcpUser(context));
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
            throw new InvalidArgumentException(
                    String.format("表结构尚未同步，请先在数据源管理界面同步该表结构: %s.%s", db, table));
        }
        return schema;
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
