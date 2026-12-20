package com.tencent.supersonic.chat.server.executor;

import com.tencent.supersonic.chat.api.pojo.request.ChatExecuteReq;
import com.tencent.supersonic.chat.api.pojo.request.DatasourceSemanticIntent;
import com.tencent.supersonic.chat.api.pojo.response.QueryResult;
import com.tencent.supersonic.chat.server.agent.Agent;
import com.tencent.supersonic.chat.server.pojo.ExecuteContext;
import com.tencent.supersonic.chat.server.service.AgentService;
import com.tencent.supersonic.chat.server.service.DatasourceSemanticConfirmationService;
import com.tencent.supersonic.chat.server.service.DatasourceSemanticConfirmationService.PendingChange;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.common.util.ContextUtils;
import com.tencent.supersonic.common.util.JsonUtil;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceDimensionMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetricMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceModelMetadata;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceRelationMetadata;
import com.tencent.supersonic.headless.api.pojo.response.QueryState;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Slf4j
public class DatasourceSemanticExecutor implements ChatQueryExecutor {

    private static final List<String> MODEL_ID_KEYS = Arrays.asList("modelId", "id");
    private static final List<String> METRIC_ID_KEYS = Arrays.asList("metricId", "id");
    private static final List<String> DIMENSION_ID_KEYS = Arrays.asList("dimensionId", "id");
    private static final List<String> RELATION_ID_KEYS = Arrays.asList("relationId", "id");

    @Override
    public boolean accept(ExecuteContext executeContext) {
        return executeContext.getParseInfo() != null && DatasourceSemanticIntent.QUERY_MODE
                .equals(executeContext.getParseInfo().getQueryMode());
    }

    @Override
    public QueryResult execute(ExecuteContext executeContext) {
        ChatExecuteReq request = executeContext.getRequest();
        SemanticParseInfo parseInfo = executeContext.getParseInfo();
        User user = request.getUser() == null ? User.getDefaultUser() : request.getUser();
        Agent agent = resolveAgent(executeContext);
        DatasourceMetadataService metadataService =
                ContextUtils.getBean(DatasourceMetadataService.class);
        DatasourceSemanticConfirmationService confirmationService =
                ContextUtils.getBean(DatasourceSemanticConfirmationService.class);

        String token = request.getConfirmationToken();
        if (StringUtils.isNotBlank(token)) {
            return handleConfirm(executeContext, request, parseInfo, user, agent, metadataService,
                    confirmationService, token);
        }
        if (Boolean.TRUE.equals(request.getConfirmed())) {
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("type", "cancelled");
            response.put("message", "缺少确认令牌，操作已取消");
            return successResult(parseInfo, request, response);
        }

        try {
            DatasourceSemanticIntent intent = readIntent(parseInfo);
            Long databaseId = readDatabaseId(parseInfo);
            if (intent == null || databaseId == null) {
                return errorResult(parseInfo, request, "数据源语义解析结果缺失，请重新提问");
            }
            if (request.getDatabaseId() != null
                    && !Objects.equals(request.getDatabaseId(), databaseId)) {
                return errorResult(parseInfo, request, "数据源与解析结果不一致，请重新提问");
            }
            if (agent == null || !agent.containsDatasourceTool()
                    || !agent.containsDatabase(databaseId)) {
                return errorResult(parseInfo, request, "所选数据源未配置在该智能体的数据源语义工具中");
            }

            String action = intent.normalizedAction();
            String entity = intent.normalizedEntity();
            Map<String, Object> payload =
                    intent.getPayload() == null ? new LinkedHashMap<>() : intent.getPayload();

            if (DatasourceSemanticIntent.ACTION_READ.equals(action)) {
                DatasourceMetadataResp metadata = metadataService.getMetadata(databaseId, user);
                return successResult(parseInfo, request,
                        buildMetadataResponse(metadata, entity, payload));
            }

            if (DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD.equals(entity) && !isApply(payload)) {
                Map<String, ?> preview = metadataService.previewModels(databaseId, payload, user);
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("type", "schema_preview");
                response.put("entity", entity);
                response.put("action", action);
                response.put("databaseId", databaseId);
                response.put("models", preview);
                response.put("message", String.format("已生成 %d 个模型的预览，确认后可创建",
                        preview == null ? 0 : preview.size()));
                return successResult(parseInfo, request, response);
            }

            if (!agent.allowMaintain(databaseId)) {
                return errorResult(parseInfo, request, "该智能体已关闭语义维护能力，当前为只读模式");
            }
            metadataService.checkEditPermission(databaseId, user);
            DatasourceMetadataResp metadata = metadataService.getMetadata(databaseId, user);
            Map<String, Object> resolvedPayload =
                    resolvePayloadTargets(action, entity, payload, metadata);
            intent.setPayload(resolvedPayload);
            Map<String, Object> proposedChange =
                    buildProposedChange(databaseId, action, entity, resolvedPayload, metadata);
            PendingChange pendingChange = confirmationService.propose(agent.getId(), databaseId,
                    request.getChatId(), request.getQueryId(), parseInfo.getId(), user.getName(),
                    intent, proposedChange);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("type", "confirmation");
            response.put("token", pendingChange.getToken());
            response.put("action", action);
            response.put("entity", entity);
            response.put("databaseId", databaseId);
            response.put("proposedChange", proposedChange);
            response.put("message", proposedChange.get("summary"));
            return successResult(parseInfo, request, response);
        } catch (InvalidPermissionException | InvalidArgumentException e) {
            return errorResult(parseInfo, request, e.getMessage());
        } catch (Exception e) {
            log.error("Datasource semantic execution failed", e);
            return errorResult(parseInfo, request, "语义元数据操作失败: " + e.getMessage());
        }
    }

    private QueryResult handleConfirm(ExecuteContext executeContext, ChatExecuteReq request,
            SemanticParseInfo parseInfo, User user, Agent agent,
            DatasourceMetadataService metadataService,
            DatasourceSemanticConfirmationService confirmationService, String token) {
        try {
            if (!Boolean.TRUE.equals(request.getConfirmed())) {
                PendingChange cancelled = confirmationService.cancel(token, user.getName(),
                        agent == null ? null : agent.getId());
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("type", "cancelled");
                response.put("message", cancelled == null ? "确认令牌不存在或已失效，操作未执行" : "已取消操作，未做任何修改");
                return successResult(parseInfo, request, response);
            }
            PendingChange change = confirmationService.beginConfirm(token, user.getName(),
                    agent == null ? null : agent.getId());
            if (change == null) {
                return errorResult(parseInfo, request, "确认令牌不存在或已失效");
            }
            try {
                if (agent == null || !agent.containsDatasourceTool()
                        || !agent.containsDatabase(change.getDatabaseId())) {
                    throw new InvalidArgumentException("所选数据源未配置在该智能体的数据源语义工具中");
                }
                if (!agent.allowMaintain(change.getDatabaseId())) {
                    throw new InvalidPermissionException("该智能体已关闭语义维护能力，当前为只读模式");
                }
                if (request.getDatabaseId() != null
                        && !Objects.equals(request.getDatabaseId(), change.getDatabaseId())) {
                    throw new InvalidArgumentException("数据源与待确认操作不一致");
                }
                Object mutationResult = applyMutation(change.getDatabaseId(), change.getAction(),
                        change.getEntity(), change.getPayload(), metadataService, user);
                DatasourceMetadataResp metadata =
                        metadataService.getMetadata(change.getDatabaseId(), user);
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("type", "result");
                response.put("action", change.getAction());
                response.put("entity", change.getEntity());
                response.put("databaseId", change.getDatabaseId());
                response.put("databaseName", metadata.getDatabaseName());
                response.put("success", true);
                response.put("mutationResult", mutationResult);
                response.put("metadata", metadata);
                response.put("message",
                        String.format("操作已执行: %s %s", change.getAction(), change.getEntity()));
                return successResult(parseInfo, request, response);
            } catch (Exception e) {
                confirmationService.restore(change);
                if (e instanceof InvalidPermissionException
                        || e instanceof InvalidArgumentException) {
                    return errorResult(parseInfo, request, e.getMessage());
                }
                log.error("Datasource semantic confirm failed", e);
                return errorResult(parseInfo, request, "语义元数据操作失败: " + e.getMessage());
            }
        } catch (InvalidArgumentException e) {
            return errorResult(parseInfo, request, e.getMessage());
        }
    }

    private Object applyMutation(Long databaseId, String action, String entity,
            Map<String, Object> payload, DatasourceMetadataService metadataService, User user)
            throws Exception {
        Map<String, Object> data = payload == null ? Collections.emptyMap() : payload;
        switch (entity) {
            case DatasourceSemanticIntent.ENTITY_MODEL:
                return applyModelMutation(databaseId, action, data, metadataService, user);
            case DatasourceSemanticIntent.ENTITY_METRIC:
                return applyMetricMutation(databaseId, action, data, metadataService, user);
            case DatasourceSemanticIntent.ENTITY_DIMENSION:
                return applyDimensionMutation(databaseId, action, data, metadataService, user);
            case DatasourceSemanticIntent.ENTITY_MODEL_RELA:
                return applyRelationMutation(databaseId, action, data, metadataService, user);
            case DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD:
                return metadataService.createModelsFromBuild(databaseId, data, user);
            default:
                throw new InvalidArgumentException("不支持的语义对象类型: " + entity);
        }
    }

    private Object applyModelMutation(Long databaseId, String action, Map<String, Object> payload,
            DatasourceMetadataService metadataService, User user) throws Exception {
        switch (action) {
            case DatasourceSemanticIntent.ACTION_CREATE:
                return metadataService.createModel(databaseId, payload, user);
            case DatasourceSemanticIntent.ACTION_UPDATE:
                return metadataService.updateModel(databaseId, requireLong(payload, MODEL_ID_KEYS),
                        payload, user);
            case DatasourceSemanticIntent.ACTION_DELETE:
                metadataService.deleteModel(databaseId, requireLong(payload, MODEL_ID_KEYS), user);
                return "deleted";
            case DatasourceSemanticIntent.ACTION_STATUS:
                metadataService.updateModelStatus(databaseId, extractIds(payload, MODEL_ID_KEYS),
                        resolveStatus(payload), user);
                return "status_updated";
            default:
                throw new InvalidArgumentException("不支持的操作类型: " + action);
        }
    }

    private Object applyMetricMutation(Long databaseId, String action, Map<String, Object> payload,
            DatasourceMetadataService metadataService, User user) throws Exception {
        switch (action) {
            case DatasourceSemanticIntent.ACTION_CREATE:
                return metadataService.createMetric(databaseId, requireLong(payload, "modelId"),
                        payload, user);
            case DatasourceSemanticIntent.ACTION_UPDATE:
                return metadataService.updateMetric(databaseId,
                        requireLong(payload, METRIC_ID_KEYS), payload, user);
            case DatasourceSemanticIntent.ACTION_DELETE:
                metadataService.deleteMetric(databaseId, requireLong(payload, METRIC_ID_KEYS),
                        user);
                return "deleted";
            case DatasourceSemanticIntent.ACTION_STATUS:
                metadataService.updateMetricStatus(databaseId, extractIds(payload, METRIC_ID_KEYS),
                        resolveStatus(payload), user);
                return "status_updated";
            default:
                throw new InvalidArgumentException("不支持的操作类型: " + action);
        }
    }

    private Object applyDimensionMutation(Long databaseId, String action,
            Map<String, Object> payload, DatasourceMetadataService metadataService, User user)
            throws Exception {
        switch (action) {
            case DatasourceSemanticIntent.ACTION_CREATE:
                return metadataService.createDimension(databaseId, requireLong(payload, "modelId"),
                        payload, user);
            case DatasourceSemanticIntent.ACTION_UPDATE:
                metadataService.updateDimension(databaseId, requireLong(payload, DIMENSION_ID_KEYS),
                        payload, user);
                return "updated";
            case DatasourceSemanticIntent.ACTION_DELETE:
                metadataService.deleteDimension(databaseId, requireLong(payload, DIMENSION_ID_KEYS),
                        user);
                return "deleted";
            case DatasourceSemanticIntent.ACTION_STATUS:
                metadataService.updateDimensionStatus(databaseId,
                        extractIds(payload, DIMENSION_ID_KEYS), resolveStatus(payload), user);
                return "status_updated";
            default:
                throw new InvalidArgumentException("不支持的操作类型: " + action);
        }
    }

    private Object applyRelationMutation(Long databaseId, String action,
            Map<String, Object> payload, DatasourceMetadataService metadataService, User user) {
        switch (action) {
            case DatasourceSemanticIntent.ACTION_CREATE:
                return metadataService.createRelation(databaseId, payload, user);
            case DatasourceSemanticIntent.ACTION_UPDATE:
                return metadataService.updateRelation(databaseId, payload, user);
            case DatasourceSemanticIntent.ACTION_DELETE:
                metadataService.deleteRelation(databaseId, requireLong(payload, RELATION_ID_KEYS),
                        user);
                return "deleted";
            default:
                throw new InvalidArgumentException("不支持的操作类型: " + action);
        }
    }

    private Map<String, Object> buildProposedChange(Long databaseId, String action, String entity,
            Map<String, Object> payload, DatasourceMetadataResp metadata) {
        validateProposal(action, entity, payload);
        Map<String, Object> proposed = new LinkedHashMap<>();
        proposed.put("action", action);
        proposed.put("entity", entity);
        proposed.put("databaseId", databaseId);
        proposed.put("databaseName", metadata.getDatabaseName());
        proposed.put("target", buildTarget(entity, payload));
        proposed.put("changes", payload);
        Map<String, Object> before = buildBefore(entity, payload, metadata);
        if (before != null) {
            proposed.put("before", before);
        }
        proposed.put("summary", buildSummary(action, entity, payload, metadata));
        return proposed;
    }

    private Map<String, Object> resolvePayloadTargets(String action, String entity,
            Map<String, Object> payload, DatasourceMetadataResp metadata) {
        Map<String, Object> resolved =
                new LinkedHashMap<>(payload == null ? Collections.emptyMap() : payload);
        if (DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD.equals(entity)) {
            return resolved;
        }
        if (DatasourceSemanticIntent.ACTION_CREATE.equals(action)) {
            if (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)
                    || DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity)) {
                resolveModelId(resolved, metadata);
            } else if (DatasourceSemanticIntent.ENTITY_MODEL_RELA.equals(entity)) {
                resolveRelationModelIds(resolved, metadata);
            }
            return resolved;
        }
        if (DatasourceSemanticIntent.ENTITY_MODEL.equals(entity)) {
            resolveEntityId(resolved, MODEL_ID_KEYS, "modelId", "模型",
                    modelNameCandidates(metadata));
        } else if (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)) {
            resolveEntityId(resolved, METRIC_ID_KEYS, "metricId", "指标",
                    metricNameCandidates(metadata));
        } else if (DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity)) {
            resolveEntityId(resolved, DIMENSION_ID_KEYS, "dimensionId", "维度",
                    dimensionNameCandidates(metadata));
        } else if (DatasourceSemanticIntent.ENTITY_MODEL_RELA.equals(entity)) {
            resolveEntityId(resolved, RELATION_ID_KEYS, "relationId", "模型关系",
                    relationNameCandidates(metadata));
        }
        return resolved;
    }

    private void resolveEntityId(Map<String, Object> payload, List<String> idKeys, String idKey,
            String label, List<TargetCandidate> candidates) {
        if (firstLong(payload, idKeys) != null) {
            return;
        }
        String name = firstNonBlank(string(payload, "name"), string(payload, "bizName"),
                string(payload, "keyword"), string(payload, "modelName"),
                string(payload, "modelBizName"), string(payload, "fromModelName"),
                string(payload, "toModelName"));
        if (StringUtils.isBlank(name)) {
            throw new InvalidArgumentException(
                    String.format("请明确要操作的%s，例如提供%s名称或ID", label, label));
        }
        List<TargetCandidate> exact =
                candidates.stream().filter(c -> c.matchesExact(name)).collect(Collectors.toList());
        if (exact.size() == 1) {
            payload.put(idKey, exact.get(0).id);
            return;
        }
        if (exact.size() > 1) {
            throw new InvalidArgumentException(
                    String.format("匹配到多个%s，请提供更精确的名称或ID: %s", label, name));
        }
        List<TargetCandidate> fuzzy = candidates.stream().filter(c -> c.matchesContains(name))
                .collect(Collectors.toList());
        if (fuzzy.size() == 1) {
            payload.put(idKey, fuzzy.get(0).id);
            return;
        }
        if (fuzzy.size() > 1) {
            throw new InvalidArgumentException(
                    String.format("匹配到多个%s，请提供更精确的名称或ID: %s", label, name));
        }
        throw new InvalidArgumentException(String.format("未找到名称为[%s]的%s", name, label));
    }

    private void resolveModelId(Map<String, Object> payload, DatasourceMetadataResp metadata) {
        if (firstLong(payload, "modelId") != null) {
            return;
        }
        Object rawModel = payload.get("model");
        Long byId = toLong(rawModel);
        if (byId != null) {
            payload.put("modelId", byId);
            return;
        }
        String name = firstNonBlank(string(payload, "modelName"), string(payload, "modelBizName"),
                rawModel instanceof String ? (String) rawModel : null);
        if (StringUtils.isBlank(name)) {
            throw new InvalidArgumentException("请指定所属模型（提供 modelId、模型名称或模型 bizName）");
        }
        List<TargetCandidate> exact = modelNameCandidates(metadata).stream()
                .filter(c -> c.matchesExact(name)).collect(Collectors.toList());
        if (exact.size() == 1) {
            payload.put("modelId", exact.get(0).id);
            return;
        }
        if (exact.size() > 1) {
            throw new InvalidArgumentException(String.format("匹配到多个模型，请提供更精确的模型名称或ID: %s", name));
        }
        List<TargetCandidate> fuzzy = modelNameCandidates(metadata).stream()
                .filter(c -> c.matchesContains(name)).collect(Collectors.toList());
        if (fuzzy.size() == 1) {
            payload.put("modelId", fuzzy.get(0).id);
            return;
        }
        throw new InvalidArgumentException(String.format("未找到名称为[%s]的模型", name));
    }

    private void resolveRelationModelIds(Map<String, Object> payload,
            DatasourceMetadataResp metadata) {
        if (firstLong(payload, "fromModelId", "leftModelId") == null) {
            Long fromId = findModelId(metadata, firstNonBlank(string(payload, "fromModelName"),
                    string(payload, "leftModel"), string(payload, "fromModel")));
            if (fromId == null) {
                throw new InvalidArgumentException("请指定模型关系的左模型（提供模型ID或名称）");
            }
            payload.put("fromModelId", fromId);
        }
        if (firstLong(payload, "toModelId", "rightModelId") == null) {
            Long toId = findModelId(metadata, firstNonBlank(string(payload, "toModelName"),
                    string(payload, "rightModel"), string(payload, "toModel")));
            if (toId == null) {
                throw new InvalidArgumentException("请指定模型关系的右模型（提供模型ID或名称）");
            }
            payload.put("toModelId", toId);
        }
    }

    private Long findModelId(DatasourceMetadataResp metadata, String nameOrId) {
        if (StringUtils.isBlank(nameOrId)) {
            return null;
        }
        Long byId = toLong(nameOrId);
        if (byId != null && metadata.getModels().stream().anyMatch(m -> byId.equals(m.getId()))) {
            return byId;
        }
        List<TargetCandidate> exact = modelNameCandidates(metadata).stream()
                .filter(c -> c.matchesExact(nameOrId)).collect(Collectors.toList());
        if (exact.size() == 1) {
            return exact.get(0).id;
        }
        List<TargetCandidate> fuzzy = modelNameCandidates(metadata).stream()
                .filter(c -> c.matchesContains(nameOrId)).collect(Collectors.toList());
        if (fuzzy.size() == 1) {
            return fuzzy.get(0).id;
        }
        return null;
    }

    private List<TargetCandidate> modelNameCandidates(DatasourceMetadataResp metadata) {
        return metadata
                .getModels().stream().map(m -> new TargetCandidate(m.getId(), m.getName(),
                        m.getBizName(), m.getName() + ":" + m.getBizName()))
                .collect(Collectors.toList());
    }

    private List<TargetCandidate> metricNameCandidates(DatasourceMetadataResp metadata) {
        return flatMetrics(metadata).stream().map(m -> new TargetCandidate(m.getId(), m.getName(),
                m.getBizName(), m.getModelName() + "." + m.getName())).collect(Collectors.toList());
    }

    private List<TargetCandidate> dimensionNameCandidates(DatasourceMetadataResp metadata) {
        return flatDimensions(metadata).stream().map(d -> new TargetCandidate(d.getId(),
                d.getName(), d.getBizName(), d.getModelName() + "." + d.getName()))
                .collect(Collectors.toList());
    }

    private List<TargetCandidate> relationNameCandidates(DatasourceMetadataResp metadata) {
        return metadata.getRelations().stream()
                .map(r -> new TargetCandidate(r.getId(), r.getFromModelName(), r.getToModelName(),
                        r.getFromModelName() + "->" + r.getToModelName()))
                .collect(Collectors.toList());
    }

    private static final class TargetCandidate {
        private final Long id;
        private final String name;
        private final String bizName;
        private final String extra;

        private TargetCandidate(Long id, String name, String bizName, String extra) {
            this.id = id;
            this.name = name;
            this.bizName = bizName;
            this.extra = extra;
        }

        private boolean matchesExact(String value) {
            return value.equalsIgnoreCase(StringUtils.defaultString(name))
                    || value.equalsIgnoreCase(StringUtils.defaultString(bizName))
                    || value.equalsIgnoreCase(StringUtils.defaultString(extra));
        }

        private boolean matchesContains(String value) {
            String lower = value.toLowerCase();
            return StringUtils.defaultString(name).toLowerCase().contains(lower)
                    || StringUtils.defaultString(bizName).toLowerCase().contains(lower)
                    || StringUtils.defaultString(extra).toLowerCase().contains(lower);
        }
    }

    private void validateProposal(String action, String entity, Map<String, Object> payload) {
        if (DatasourceSemanticIntent.ACTION_READ.equals(action)) {
            return;
        }
        if (DatasourceSemanticIntent.ACTION_CREATE.equals(action)) {
            if (DatasourceSemanticIntent.ENTITY_MODEL.equals(entity)) {
                if (StringUtils.isBlank(string(payload, "name"))
                        && StringUtils.isBlank(string(payload, "bizName"))) {
                    throw new InvalidArgumentException("创建模型需要提供名称或bizName");
                }
                if (!payload.containsKey("modelDetail") && !payload.containsKey("modelBuild")
                        && !payload.containsKey("tables") && !payload.containsKey("table")
                        && !payload.containsKey("sql")) {
                    throw new InvalidArgumentException("创建模型需要提供 table、sql 或 modelDetail");
                }
            } else if (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)) {
                requireLong(payload, "modelId");
                if (StringUtils.isBlank(string(payload, "name"))
                        && StringUtils.isBlank(string(payload, "bizName"))) {
                    throw new InvalidArgumentException("创建指标需要提供名称或bizName");
                }
            } else if (DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity)) {
                requireLong(payload, "modelId");
                if (StringUtils.isBlank(string(payload, "name"))
                        && StringUtils.isBlank(string(payload, "bizName"))) {
                    throw new InvalidArgumentException("创建维度需要提供名称或bizName");
                }
            } else if (DatasourceSemanticIntent.ENTITY_MODEL_RELA.equals(entity)) {
                if (payload.get("fromModelId") == null && payload.get("leftModelId") == null) {
                    throw new InvalidArgumentException("创建模型关系需要提供左模型ID");
                }
                if (payload.get("toModelId") == null && payload.get("rightModelId") == null) {
                    throw new InvalidArgumentException("创建模型关系需要提供右模型ID");
                }
            } else if (DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD.equals(entity)) {
                if (!payload.containsKey("tables") && !payload.containsKey("table")
                        && !payload.containsKey("sql") && !payload.containsKey("modelBuild")) {
                    throw new InvalidArgumentException("构建模型需要提供 tables 或 sql");
                }
            }
            return;
        }
        if (DatasourceSemanticIntent.ENTITY_MODEL.equals(entity)) {
            requireLong(payload, MODEL_ID_KEYS);
        } else if (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)) {
            requireLong(payload, METRIC_ID_KEYS);
        } else if (DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity)) {
            requireLong(payload, DIMENSION_ID_KEYS);
        } else if (DatasourceSemanticIntent.ENTITY_MODEL_RELA.equals(entity)) {
            requireLong(payload, RELATION_ID_KEYS);
        }
        if (DatasourceSemanticIntent.ACTION_STATUS.equals(action)
                && DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD.equals(entity)) {
            throw new InvalidArgumentException("自动构建模型不支持状态操作");
        }
    }

    private Map<String, Object> buildTarget(String entity, Map<String, Object> payload) {
        Map<String, Object> target = new LinkedHashMap<>();
        if (DatasourceSemanticIntent.ENTITY_MODEL.equals(entity)) {
            putIfPresent(target, "id", firstLong(payload, MODEL_ID_KEYS));
        } else if (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)) {
            putIfPresent(target, "id", firstLong(payload, METRIC_ID_KEYS));
            putIfPresent(target, "modelId", firstLong(payload, "modelId"));
        } else if (DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity)) {
            putIfPresent(target, "id", firstLong(payload, DIMENSION_ID_KEYS));
            putIfPresent(target, "modelId", firstLong(payload, "modelId"));
        } else if (DatasourceSemanticIntent.ENTITY_MODEL_RELA.equals(entity)) {
            putIfPresent(target, "id", firstLong(payload, RELATION_ID_KEYS));
        }
        putIfPresent(target, "name", string(payload, "name"));
        putIfPresent(target, "bizName", string(payload, "bizName"));
        return target;
    }

    private Map<String, Object> buildBefore(String entity, Map<String, Object> payload,
            DatasourceMetadataResp metadata) {
        Long id;
        if (DatasourceSemanticIntent.ENTITY_MODEL.equals(entity)) {
            id = firstLong(payload, MODEL_ID_KEYS);
            return metadata.getModels().stream().filter(m -> Objects.equals(m.getId(), id))
                    .findFirst().map(this::modelSummary).orElse(null);
        } else if (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)) {
            id = firstLong(payload, METRIC_ID_KEYS);
            return flatMetrics(metadata).stream().filter(m -> Objects.equals(m.getId(), id))
                    .findFirst().map(this::metricSummary).orElse(null);
        } else if (DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity)) {
            id = firstLong(payload, DIMENSION_ID_KEYS);
            return flatDimensions(metadata).stream().filter(d -> Objects.equals(d.getId(), id))
                    .findFirst().map(this::dimensionSummary).orElse(null);
        } else if (DatasourceSemanticIntent.ENTITY_MODEL_RELA.equals(entity)) {
            id = firstLong(payload, RELATION_ID_KEYS);
            return metadata.getRelations().stream().filter(r -> Objects.equals(r.getId(), id))
                    .findFirst().map(this::relationSummary).orElse(null);
        }
        return null;
    }

    private Map<String, Object> modelSummary(DatasourceModelMetadata model) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", model.getId());
        map.put("name", model.getName());
        map.put("bizName", model.getBizName());
        map.put("description", model.getDescription());
        map.put("status", model.getStatus());
        map.put("fieldCount", model.getFieldCount());
        map.put("metricCount", model.getMetricCount());
        map.put("dimensionCount", model.getDimensionCount());
        return map;
    }

    private Map<String, Object> metricSummary(DatasourceMetricMetadata metric) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", metric.getId());
        map.put("modelId", metric.getModelId());
        map.put("name", metric.getName());
        map.put("bizName", metric.getBizName());
        map.put("description", metric.getDescription());
        map.put("status", metric.getStatus());
        map.put("type", metric.getType());
        map.put("expr", metric.getExpr());
        map.put("defaultAgg", metric.getDefaultAgg());
        return map;
    }

    private Map<String, Object> dimensionSummary(DatasourceDimensionMetadata dimension) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", dimension.getId());
        map.put("modelId", dimension.getModelId());
        map.put("name", dimension.getName());
        map.put("bizName", dimension.getBizName());
        map.put("description", dimension.getDescription());
        map.put("status", dimension.getStatus());
        map.put("type", dimension.getType());
        map.put("semanticType", dimension.getSemanticType());
        map.put("expr", dimension.getExpr());
        return map;
    }

    private Map<String, Object> relationSummary(DatasourceRelationMetadata relation) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", relation.getId());
        map.put("fromModelId", relation.getFromModelId());
        map.put("fromModelName", relation.getFromModelName());
        map.put("toModelId", relation.getToModelId());
        map.put("toModelName", relation.getToModelName());
        map.put("joinType", relation.getJoinType());
        map.put("joinConditions", relation.getJoinConditions());
        return map;
    }

    private String buildSummary(String action, String entity, Map<String, Object> payload,
            DatasourceMetadataResp metadata) {
        String name = firstNonBlank(string(payload, "name"), string(payload, "bizName"),
                string(payload, "table"));
        Long id = firstLong(payload, "modelId", "metricId", "dimensionId", "relationId", "id");
        String target = name != null ? name : (id != null ? "ID=" + id : "");
        return String.format("%s %s %s (数据源: %s)", actionLabel(action), entityLabel(entity), target,
                metadata.getDatabaseName());
    }

    private String actionLabel(String action) {
        switch (action) {
            case DatasourceSemanticIntent.ACTION_CREATE:
                return "创建";
            case DatasourceSemanticIntent.ACTION_UPDATE:
                return "更新";
            case DatasourceSemanticIntent.ACTION_DELETE:
                return "删除";
            case DatasourceSemanticIntent.ACTION_STATUS:
                return "变更状态";
            default:
                return action;
        }
    }

    private String entityLabel(String entity) {
        switch (entity) {
            case DatasourceSemanticIntent.ENTITY_MODEL:
                return "模型";
            case DatasourceSemanticIntent.ENTITY_METRIC:
                return "指标";
            case DatasourceSemanticIntent.ENTITY_DIMENSION:
                return "维度";
            case DatasourceSemanticIntent.ENTITY_MODEL_RELA:
                return "模型关系";
            case DatasourceSemanticIntent.ENTITY_SCHEMA_BUILD:
                return "自动构建模型";
            default:
                return entity;
        }
    }

    private Map<String, Object> buildMetadataResponse(DatasourceMetadataResp metadata,
            String entity, Map<String, Object> payload) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("type", "metadata");
        response.put("action", DatasourceSemanticIntent.ACTION_READ);
        response.put("entity", entity);
        response.put("databaseId", metadata.getDatabaseId());
        response.put("databaseName", metadata.getDatabaseName());
        response.put("metadata", metadata);

        List<DatasourceModelMetadata> models = metadata.getModels();
        if (DatasourceSemanticIntent.ENTITY_MODEL.equals(entity)) {
            models = models.stream().filter(m -> matchesModel(m, payload))
                    .collect(Collectors.toList());
            response.put("models", models);
        } else {
            response.put("models", models);
        }
        List<DatasourceMetricMetadata> metrics = flatMetrics(metadata).stream()
                .filter(m -> filtersByModel(entity, payload, m.getModelId()))
                .filter(m -> matchesMetric(m, payload)).collect(Collectors.toList());
        response.put("metrics", metrics);
        List<DatasourceDimensionMetadata> dimensions = flatDimensions(metadata).stream()
                .filter(d -> filtersByModel(entity, payload, d.getModelId()))
                .filter(d -> matchesDimension(d, payload)).collect(Collectors.toList());
        response.put("dimensions", dimensions);
        List<DatasourceRelationMetadata> relations = metadata.getRelations().stream()
                .filter(r -> matchesRelation(r, payload)).collect(Collectors.toList());
        response.put("relations", relations);

        int shownModels = ((List<?>) response.get("models")).size();
        int shownMetrics = metrics.size();
        int shownDimensions = dimensions.size();
        int shownRelations = relations.size();
        String message;
        if (metadata.getModels().isEmpty()) {
            message = String.format("数据源[%s]下暂无模型", metadata.getDatabaseName());
        } else {
            message = String.format("数据源[%s] 模型: %d 个, 指标: %d 个, 维度: %d 个, 模型关系: %d 条",
                    metadata.getDatabaseName(), shownModels, shownMetrics, shownDimensions,
                    shownRelations);
        }
        response.put("message", message);
        return response;
    }

    private boolean filtersByModel(String entity, Map<String, Object> payload, Long modelId) {
        Long filterModelId = firstLong(payload, "modelId");
        if (filterModelId != null && (DatasourceSemanticIntent.ENTITY_METRIC.equals(entity)
                || DatasourceSemanticIntent.ENTITY_DIMENSION.equals(entity))) {
            return Objects.equals(filterModelId, modelId);
        }
        return true;
    }

    private boolean matchesModel(DatasourceModelMetadata model, Map<String, Object> payload) {
        Long id = firstLong(payload, MODEL_ID_KEYS);
        if (id != null && !Objects.equals(id, model.getId())) {
            return false;
        }
        return matchesText(payload, model.getName(), model.getBizName());
    }

    private boolean matchesMetric(DatasourceMetricMetadata metric, Map<String, Object> payload) {
        Long id = firstLong(payload, METRIC_ID_KEYS);
        if (id != null && !Objects.equals(id, metric.getId())) {
            return false;
        }
        return matchesText(payload, metric.getName(), metric.getBizName());
    }

    private boolean matchesDimension(DatasourceDimensionMetadata dimension,
            Map<String, Object> payload) {
        Long id = firstLong(payload, DIMENSION_ID_KEYS);
        if (id != null && !Objects.equals(id, dimension.getId())) {
            return false;
        }
        return matchesText(payload, dimension.getName(), dimension.getBizName());
    }

    private boolean matchesRelation(DatasourceRelationMetadata relation,
            Map<String, Object> payload) {
        Long id = firstLong(payload, RELATION_ID_KEYS);
        if (id != null && !Objects.equals(id, relation.getId())) {
            return false;
        }
        Long fromId = firstLong(payload, "fromModelId", "leftModelId");
        if (fromId != null && !Objects.equals(fromId, relation.getFromModelId())) {
            return false;
        }
        Long toId = firstLong(payload, "toModelId", "rightModelId");
        if (toId != null && !Objects.equals(toId, relation.getToModelId())) {
            return false;
        }
        return matchesText(payload, relation.getFromModelName(), relation.getToModelName(),
                String.valueOf(relation.getId()));
    }

    private boolean matchesText(Map<String, Object> payload, String... candidates) {
        String keyword = firstNonBlank(string(payload, "keyword"), string(payload, "name"),
                string(payload, "bizName"));
        if (StringUtils.isBlank(keyword)) {
            return true;
        }
        String lower = keyword.toLowerCase();
        for (String candidate : candidates) {
            if (candidate != null && candidate.toLowerCase().contains(lower)) {
                return true;
            }
        }
        return false;
    }

    private List<DatasourceMetricMetadata> flatMetrics(DatasourceMetadataResp metadata) {
        List<DatasourceMetricMetadata> metrics = new ArrayList<>();
        for (DatasourceModelMetadata model : metadata.getModels()) {
            if (model.getMetrics() != null) {
                metrics.addAll(model.getMetrics());
            }
        }
        return metrics;
    }

    private List<DatasourceDimensionMetadata> flatDimensions(DatasourceMetadataResp metadata) {
        List<DatasourceDimensionMetadata> dimensions = new ArrayList<>();
        for (DatasourceModelMetadata model : metadata.getModels()) {
            if (model.getDimensions() != null) {
                dimensions.addAll(model.getDimensions());
            }
        }
        return dimensions;
    }

    private DatasourceSemanticIntent readIntent(SemanticParseInfo parseInfo) {
        if (parseInfo == null || parseInfo.getProperties() == null) {
            return null;
        }
        Object raw = parseInfo.getProperties().get("DATASOURCE_INTENT");
        if (raw == null) {
            return null;
        }
        try {
            return JsonUtil.toObject(JsonUtil.toString(raw), DatasourceSemanticIntent.class);
        } catch (Exception e) {
            log.warn("Failed to read datasource intent from parse info", e);
            return null;
        }
    }

    private Long readDatabaseId(SemanticParseInfo parseInfo) {
        if (parseInfo == null || parseInfo.getProperties() == null) {
            return null;
        }
        return toLong(parseInfo.getProperties().get("DATABASE_ID"));
    }

    private Agent resolveAgent(ExecuteContext executeContext) {
        Agent agent = executeContext.getAgent();
        if (agent == null && executeContext.getRequest() != null) {
            Integer agentId = executeContext.getRequest().getAgentId();
            if (agentId != null) {
                AgentService agentService = ContextUtils.getBean(AgentService.class);
                agent = agentService.getAgent(agentId);
            }
        }
        return agent;
    }

    private boolean isApply(Map<String, Object> payload) {
        Object apply = payload == null ? null : payload.get("apply");
        return Boolean.TRUE.equals(apply) || "true".equalsIgnoreCase(String.valueOf(apply));
    }

    private Integer resolveStatus(Map<String, Object> payload) {
        Object raw = payload.get("status");
        if (raw == null) {
            raw = payload.get("targetStatus");
        }
        if (raw == null && payload.get("online") != null) {
            return Boolean.TRUE.equals(payload.get("online"))
                    || "true".equalsIgnoreCase(String.valueOf(payload.get("online"))) ? 1 : 2;
        }
        if (raw == null) {
            throw new InvalidArgumentException("状态操作需要提供 status（ONLINE/OFFLINE 或 1/2）");
        }
        String value = String.valueOf(raw).trim();
        if ("ONLINE".equalsIgnoreCase(value) || "上线".equals(value) || "发布".equals(value)
                || "启用".equals(value) || "1".equals(value)) {
            return 1;
        }
        if ("OFFLINE".equalsIgnoreCase(value) || "下线".equals(value) || "停用".equals(value)
                || "2".equals(value)) {
            return 2;
        }
        try {
            int code = Integer.parseInt(value);
            if (code == 1 || code == 2) {
                return code;
            }
        } catch (NumberFormatException ignored) {
            // fall through
        }
        throw new InvalidArgumentException("不支持的状态值: " + value);
    }

    private List<Long> extractIds(Map<String, Object> payload, String singleKey) {
        return extractIds(payload, Collections.singletonList(singleKey));
    }

    private List<Long> extractIds(Map<String, Object> payload, List<String> keys) {
        Object ids = payload.get("ids");
        List<Long> result = new ArrayList<>();
        if (ids instanceof List) {
            for (Object item : (List<?>) ids) {
                Long value = toLong(item);
                if (value != null) {
                    result.add(value);
                }
            }
        }
        if (result.isEmpty()) {
            Long single = firstLong(payload, keys);
            if (single != null) {
                result.add(single);
            }
        }
        if (result.isEmpty()) {
            throw new InvalidArgumentException("缺少目标ID");
        }
        return result;
    }

    private Long requireLong(Map<String, Object> payload, String key) {
        return requireLong(payload, Collections.singletonList(key));
    }

    private Long requireLong(Map<String, Object> payload, List<String> keys) {
        Long value = firstLong(payload, keys);
        if (value == null) {
            throw new InvalidArgumentException("缺少目标ID: " + keys);
        }
        return value;
    }

    private Long firstLong(Map<String, Object> payload, String... keys) {
        if (payload == null) {
            return null;
        }
        for (String key : keys) {
            Long value = toLong(payload.get(key));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private Long firstLong(Map<String, Object> payload, List<String> keys) {
        return firstLong(payload, keys.toArray(new String[0]));
    }

    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String string(Map<String, Object> payload, String key) {
        if (payload == null) {
            return null;
        }
        Object value = payload.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private QueryResult successResult(SemanticParseInfo parseInfo, ChatExecuteReq request,
            Map<String, Object> response) {
        QueryResult result = new QueryResult();
        result.setQueryId(request.getQueryId());
        result.setQueryMode(DatasourceSemanticIntent.QUERY_MODE);
        result.setQueryState(QueryState.SUCCESS);
        result.setChatContext(parseInfo);
        result.setQueryColumns(new ArrayList<>());
        result.setQueryResults(new ArrayList<>());
        result.setResponse(response);
        Object message = response.get("message");
        if (message != null) {
            result.setTextResult(String.valueOf(message));
        }
        return result;
    }

    private QueryResult errorResult(SemanticParseInfo parseInfo, ChatExecuteReq request,
            String message) {
        QueryResult result = new QueryResult();
        result.setQueryId(request.getQueryId());
        result.setQueryMode(DatasourceSemanticIntent.QUERY_MODE);
        result.setQueryState(QueryState.INVALID);
        result.setChatContext(parseInfo);
        result.setQueryColumns(new ArrayList<>());
        result.setQueryResults(new ArrayList<>());
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("type", "error");
        response.put("message", message);
        result.setResponse(response);
        result.setErrorMsg(message);
        result.setTextResult(message);
        return result;
    }
}
