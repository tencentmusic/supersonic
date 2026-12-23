package com.tencent.supersonic.headless.server.service.impl;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.TypeReference;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.tencent.supersonic.common.pojo.DataEvent;
import com.tencent.supersonic.common.pojo.DataItem;
import com.tencent.supersonic.common.pojo.DimensionConstants;
import com.tencent.supersonic.common.pojo.ModelRela;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.EventType;
import com.tencent.supersonic.common.pojo.enums.StatusEnum;
import com.tencent.supersonic.common.pojo.enums.TypeEnums;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.util.JsonUtil;
import com.tencent.supersonic.headless.api.pojo.DimValueMap;
import com.tencent.supersonic.headless.api.pojo.Dimension;
import com.tencent.supersonic.headless.api.pojo.Identify;
import com.tencent.supersonic.headless.api.pojo.MetaFilter;
import com.tencent.supersonic.headless.api.pojo.ModelDetail;
import com.tencent.supersonic.headless.api.pojo.enums.DimensionType;
import com.tencent.supersonic.headless.api.pojo.enums.ModelDefineType;
import com.tencent.supersonic.headless.api.pojo.enums.SemanticType;
import com.tencent.supersonic.headless.api.pojo.request.DimValueAliasReq;
import com.tencent.supersonic.headless.api.pojo.request.DimensionReq;
import com.tencent.supersonic.headless.api.pojo.request.MetaBatchReq;
import com.tencent.supersonic.headless.api.pojo.request.PageDimensionReq;
import com.tencent.supersonic.headless.api.pojo.response.DataSetResp;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DimensionResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.api.pojo.response.SemanticQueryResp;
import com.tencent.supersonic.headless.server.persistence.dataobject.DimensionDO;
import com.tencent.supersonic.headless.server.persistence.dataobject.ModelDO;
import com.tencent.supersonic.headless.server.persistence.mapper.DimensionDOMapper;
import com.tencent.supersonic.headless.server.persistence.repository.DimensionRepository;
import com.tencent.supersonic.headless.server.pojo.DimensionFilter;
import com.tencent.supersonic.headless.server.pojo.DimensionsFilter;
import com.tencent.supersonic.headless.server.pojo.ModelFilter;
import com.tencent.supersonic.headless.server.service.DataSetService;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DimensionService;
import com.tencent.supersonic.headless.server.service.ModelRelaService;
import com.tencent.supersonic.headless.server.service.ModelService;
import com.tencent.supersonic.headless.server.utils.AliasGenerateHelper;
import com.tencent.supersonic.headless.server.utils.DimensionConverter;
import com.tencent.supersonic.headless.server.utils.ModelConverter;
import com.tencent.supersonic.headless.server.utils.NameCheckUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.builder.EqualsBuilder;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Slf4j
public class DimensionServiceImpl extends ServiceImpl<DimensionDOMapper, DimensionDO>
        implements DimensionService {

    private final DimensionRepository dimensionRepository;

    private final ModelService modelService;

    private final AliasGenerateHelper aliasGenerateHelper;

    private final DatabaseService databaseService;

    private final ModelRelaService modelRelaService;

    private final DataSetService dataSetService;

    private final ApplicationEventPublisher eventPublisher;

    public DimensionServiceImpl(DimensionRepository dimensionRepository, ModelService modelService,
            AliasGenerateHelper aliasGenerateHelper, DatabaseService databaseService,
            ModelRelaService modelRelaService, DataSetService dataSetService,
            ApplicationEventPublisher eventPublisher) {
        this.modelService = modelService;
        this.dimensionRepository = dimensionRepository;
        this.aliasGenerateHelper = aliasGenerateHelper;
        this.databaseService = databaseService;
        this.modelRelaService = modelRelaService;
        this.dataSetService = dataSetService;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public DimensionResp createDimension(DimensionReq dimensionReq, User user) {
        checkExist(Lists.newArrayList(dimensionReq));
        dimensionReq.createdBy(user.getName());
        DimensionDO dimensionDO = DimensionConverter.convert2DimensionDO(dimensionReq);
        dimensionRepository.createDimension(dimensionDO);
        sendEventBatch(Lists.newArrayList(dimensionDO), EventType.ADD, user);

        // should update modelDetail
        modelService.updateModelByDimAndMetric(dimensionReq.getModelId(),
                Lists.newArrayList(dimensionReq), null, user);

        return DimensionConverter.convert2DimensionResp(dimensionDO);
    }

    /**
     * 按模型内嵌 modelDetail 对齐该模型的 s2_dimension 独立行（issue #38）。模型维度同时存在于内嵌 modelDetail 与 s2_dimension
     * 行两处，此前只做「内嵌有、行无 → 插入」，走 update_model 的任何维度变更都不落到已存在的行上。
     *
     * <ul>
     * <li>内嵌有、行有 → 匹配后原位同步可变字段（{@link #syncDimensionRow}）；
     * <li>内嵌有、行无 → 插入（仅 isCreateDimension=1 的维度与主键/外键，保持原语义）；
     * <li>内嵌已删、行有 → 逻辑删除（与 delete_dimension 同一路径，含事件与内嵌清理）。
     * </ul>
     */
    @Override
    public void alterDimensionBatch(ModelDO modelDO, User user) throws Exception {
        Long modelId = modelDO.getId();
        // 允许建行的内嵌条目：isCreateDimension=1 的维度 + 主键/外键
        List<DimensionReq> dimensionsToCreate = ModelConverter.convertDimensionList(modelDO);
        // 参与对齐的内嵌条目：上面这些 + 其余内嵌维度（isCreateDimension≠1，例如 create_dimension 追加的条目）。
        // 后者不建行，但已有行要同步、也不能被当成「内嵌已删」
        List<EmbeddedDimension> embeddedDimensions = loadEmbeddedDimensions(modelDO);

        DimensionFilter dimensionFilter = new DimensionFilter();
        dimensionFilter.setModelIds(Lists.newArrayList(modelId));
        List<DimensionDO> existingDimensions = dimensionRepository.getDimension(dimensionFilter);

        // 1) 内嵌有、行有：按 bizName → name → expr 匹配后原位同步
        Map<Long, EmbeddedDimension> matched =
                matchEmbeddedDimensions(embeddedDimensions, existingDimensions);
        List<DimensionDO> changedDimensions = new ArrayList<>();
        for (DimensionDO existing : existingDimensions) {
            EmbeddedDimension embedded = matched.get(existing.getId());
            if (embedded == null) {
                continue;
            }
            if (syncDimensionRow(existing, embedded)) {
                existing.setUpdatedBy(user.getName());
                existing.setUpdatedAt(new Date());
                dimensionRepository.updateDimension(existing);
                changedDimensions.add(existing);
            }
        }
        // 与 update_dimension 同形：UPDATE 事件让词典/向量索引按新名刷新
        if (!CollectionUtils.isEmpty(changedDimensions)) {
            sendEventBatch(changedDimensions, EventType.UPDATE, user);
        }

        // 2) 内嵌有、行无：插入（保持原行为）
        Set<EmbeddedDimension> claimed = Collections.newSetFromMap(new IdentityHashMap<>());
        claimed.addAll(matched.values());
        Set<String> claimedBizNames = embeddedDimensions.stream().filter(claimed::contains)
                .map(EmbeddedDimension::bizName).collect(Collectors.toSet());
        List<DimensionReq> dimensionsToInsert = dimensionsToCreate.stream()
                .filter(dimension -> !claimedBizNames.contains(dimension.getBizName()))
                .collect(Collectors.toList());
        if (!CollectionUtils.isEmpty(dimensionsToInsert)) {
            createDimensionBatch(dimensionsToInsert, user);
        }

        // 3) 内嵌已删、行有：同步逻辑删除
        List<Long> removedIds = existingDimensions.stream()
                .filter(row -> !isReferencedByEmbedded(row, embeddedDimensions))
                .map(DimensionDO::getId).collect(Collectors.toList());
        if (!CollectionUtils.isEmpty(removedIds)) {
            deleteDimensionBatch(removedIds, user);
        }
    }

    /** 内嵌 modelDetail 里的一个维度条目（dimensions 元素或主键/外键），供对齐 s2_dimension 行用。 */
    private record EmbeddedDimension(String name, String bizName, String expr, String type,
            String description, String dateFormat) {}

    /** 读取内嵌 modelDetail 中的全部维度条目与主键/外键，只要求 bizName 非空、不看 isCreateDimension。 */
    private List<EmbeddedDimension> loadEmbeddedDimensions(ModelDO modelDO) {
        List<EmbeddedDimension> result = new ArrayList<>();
        ModelDetail modelDetail =
                JSONObject.parseObject(modelDO.getModelDetail(), ModelDetail.class);
        if (modelDetail == null) {
            return result;
        }
        if (!CollectionUtils.isEmpty(modelDetail.getDimensions())) {
            for (Dimension dimension : modelDetail.getDimensions()) {
                if (StringUtils.isBlank(dimension.getBizName())) {
                    continue;
                }
                result.add(new EmbeddedDimension(dimension.getName(), dimension.getBizName(),
                        dimension.getExpr(),
                        dimension.getType() == null ? null : dimension.getType().name(),
                        dimension.getDescription(), dimension.getDateFormat()));
            }
        }
        if (!CollectionUtils.isEmpty(modelDetail.getIdentifiers())) {
            for (Identify identify : modelDetail.getIdentifiers()) {
                if (StringUtils.isBlank(identify.getBizName())) {
                    continue;
                }
                // 与 ModelConverter#convert(Identify, ModelDO) 同口径：expr 取 bizName
                result.add(new EmbeddedDimension(identify.getName(), identify.getBizName(),
                        identify.getBizName(),
                        DimensionType.fromIdentify(identify.getType()).name(), null, null));
            }
        }
        return result;
    }

    /**
     * 内嵌条目 ↔ 独立行匹配，返回 rowId → 内嵌条目。与 update_dimension 侧「新 bizName → 旧 bizName → 新 name → 旧 name → 新
     * expr → 旧 expr」对称：内嵌是期望态、独立行是现状，同一比较同时覆盖新/旧两侧，故归并为 bizName → name → expr 三轮；逐轮进行是为了让 bizName
     * 未改的条目先认领自己的行，改名条目再按 name/expr 认领，避免抢占。同轮多候选时优先 type 相同（如主键字段同时有主键维度行与分类维度行）。
     */
    private Map<Long, EmbeddedDimension> matchEmbeddedDimensions(
            List<EmbeddedDimension> embeddedDimensions, List<DimensionDO> existingDimensions) {
        Map<Long, EmbeddedDimension> matched = new LinkedHashMap<>();
        Set<EmbeddedDimension> unmatchedEmbedded =
                Collections.newSetFromMap(new IdentityHashMap<>());
        unmatchedEmbedded.addAll(embeddedDimensions);
        Set<Long> unmatchedRows = existingDimensions.stream().map(DimensionDO::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        matchRound(embeddedDimensions, existingDimensions, unmatchedEmbedded, unmatchedRows,
                matched, EmbeddedDimension::bizName, DimensionDO::getBizName);
        matchRound(embeddedDimensions, existingDimensions, unmatchedEmbedded, unmatchedRows,
                matched, EmbeddedDimension::name, DimensionDO::getName);
        matchRound(embeddedDimensions, existingDimensions, unmatchedEmbedded, unmatchedRows,
                matched, EmbeddedDimension::expr, DimensionDO::getExpr);
        return matched;
    }

    private void matchRound(List<EmbeddedDimension> embeddedDimensions,
            List<DimensionDO> existingDimensions, Set<EmbeddedDimension> unmatchedEmbedded,
            Set<Long> unmatchedRows, Map<Long, EmbeddedDimension> matched,
            Function<EmbeddedDimension, String> embeddedKey, Function<DimensionDO, String> rowKey) {
        for (EmbeddedDimension embedded : embeddedDimensions) {
            if (!unmatchedEmbedded.contains(embedded)) {
                continue;
            }
            String key = embeddedKey.apply(embedded);
            if (StringUtils.isBlank(key)) {
                continue;
            }
            DimensionDO candidate = null;
            for (DimensionDO existing : existingDimensions) {
                if (!unmatchedRows.contains(existing.getId())
                        || !key.equals(rowKey.apply(existing))) {
                    continue;
                }
                if (candidate == null || (!Objects.equals(embedded.type(), candidate.getType())
                        && Objects.equals(embedded.type(), existing.getType()))) {
                    candidate = existing;
                }
            }
            if (candidate != null) {
                unmatchedEmbedded.remove(embedded);
                unmatchedRows.remove(candidate.getId());
                matched.put(candidate.getId(), embedded);
            }
        }
    }

    /** 独立行是否仍被任一内嵌条目引用（bizName / name / expr 任一相等即算）；都未引用即内嵌已删除该维度。 */
    private boolean isReferencedByEmbedded(DimensionDO existing,
            List<EmbeddedDimension> embeddedDimensions) {
        return embeddedDimensions.stream()
                .anyMatch(embedded -> sameNotBlank(embedded.bizName(), existing.getBizName())
                        || sameNotBlank(embedded.name(), existing.getName())
                        || sameNotBlank(embedded.expr(), existing.getExpr()));
    }

    private boolean sameNotBlank(String left, String right) {
        return StringUtils.isNotBlank(left) && left.equals(right);
    }

    /**
     * 用内嵌条目同步独立行的可变字段，字段集与 update_dimension 侧的内嵌原位同步（ModelService#syncDimensionToModelDetail）
     * 对称：name/bizName/expr/type/description/dateFormat（存于 ext.time_format），semanticType 随 type 推导。
     *
     * <ul>
     * <li>内嵌未携带的值不覆盖行上已有值：description 为空、非时间维度的 dateFormat 均跳过（模型表单不携带 description， 不能把维度页维护的描述冲掉）；
     * <li>行独有的 alias/dimValueMaps/defaultValues/sensitiveLevel/dataType/typeParams 不触碰，两条更新通道互不回退；
     * <li>expr 仅在内嵌显式给了非默认表达式、或行上本就是「默认取列」形态时同步：模型表单不携带 expr、服务端会补成 bizName，不能用它覆盖维度页维护的自定义表达式。
     * </ul>
     *
     * @return 是否有字段变化
     */
    private boolean syncDimensionRow(DimensionDO row, EmbeddedDimension embedded) {
        boolean changed = false;
        boolean rowExprIsDefault =
                StringUtils.isBlank(row.getExpr()) || row.getExpr().equals(row.getBizName());
        boolean embeddedExprIsDefault =
                StringUtils.isBlank(embedded.expr()) || embedded.expr().equals(embedded.bizName());
        if (StringUtils.isNotBlank(embedded.name()) && !embedded.name().equals(row.getName())) {
            row.setName(embedded.name());
            changed = true;
        }
        if (StringUtils.isNotBlank(embedded.bizName())
                && !embedded.bizName().equals(row.getBizName())) {
            row.setBizName(embedded.bizName());
            changed = true;
        }
        if (StringUtils.isNotBlank(embedded.expr()) && (!embeddedExprIsDefault || rowExprIsDefault)
                && !embedded.expr().equals(row.getExpr())) {
            row.setExpr(embedded.expr());
            changed = true;
        }
        if (StringUtils.isNotBlank(embedded.type()) && !embedded.type().equals(row.getType())) {
            row.setType(embedded.type());
            changed = true;
        }
        String semanticType = isTimeType(embedded.type()) ? SemanticType.DATE.name()
                : SemanticType.CATEGORY.name();
        if (!semanticType.equals(row.getSemanticType())) {
            row.setSemanticType(semanticType);
            changed = true;
        }
        if (embedded.description() != null
                && !embedded.description().equals(row.getDescription())) {
            row.setDescription(embedded.description());
            changed = true;
        }
        if (applyTimeFormat(row, embedded)) {
            changed = true;
        }
        return changed;
    }

    /**
     * 时间维度：把内嵌 dateFormat 写进行 ext.time_format（与建行时 ModelConverter#convert(Dimension, ModelDO) 同口径）。
     */
    private boolean applyTimeFormat(DimensionDO row, EmbeddedDimension embedded) {
        if (!isTimeType(embedded.type()) || StringUtils.isBlank(embedded.dateFormat())) {
            return false;
        }
        Map<String, Object> ext = parseExt(row.getExt());
        if (ext == null || embedded.dateFormat()
                .equals(ext.get(DimensionConstants.DIMENSION_TIME_FORMAT))) {
            return false;
        }
        ext.put(DimensionConstants.DIMENSION_TIME_FORMAT, embedded.dateFormat());
        row.setExt(JSONObject.toJSONString(ext));
        return true;
    }

    private boolean isTimeType(String type) {
        // DimensionType.isTimeDimension(String) 对 null 会 NPE，内嵌条目可能没有 type
        return type != null && DimensionType.isTimeDimension(type);
    }

    /** 行 ext 解析为可写 Map；为空返回空 Map，解析失败（非 JSON 对象）返回 null 以跳过同步、不破坏原值。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseExt(String ext) {
        if (StringUtils.isBlank(ext)) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = JSONObject.parseObject(ext, Map.class);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (Exception e) {
            log.warn("Failed to parse dimension ext, skip time format sync. ext={}", ext);
            return null;
        }
    }

    @Override
    public void createDimensionBatch(List<DimensionReq> dimensionReqs, User user) {
        List<DimensionDO> dimensionDOS =
                dimensionReqs.stream().peek(dimension -> dimension.createdBy(user.getName()))
                        .map(DimensionConverter::convert2DimensionDO).collect(Collectors.toList());
        dimensionRepository.createDimensionBatch(dimensionDOS);
        // should update modelDetail as well
        modelService.updateModelByDimAndMetric(dimensionReqs.get(0).getModelId(), dimensionReqs,
                null, user);

        sendEventBatch(dimensionDOS, EventType.ADD, user);
    }

    @Override
    public void updateDimension(DimensionReq dimensionReq, User user) {
        checkExist(Lists.newArrayList(dimensionReq));
        DimensionDO dimensionDO = dimensionRepository.getDimensionById(dimensionReq.getId());
        dimensionReq.updatedBy(user.getName());
        String oldName = dimensionDO.getName();
        String oldBizName = dimensionDO.getBizName();
        String oldExpr = dimensionDO.getExpr();
        // 行状态快照：内嵌 modelDetail 更新失败时回滚维度行，保证两处表示一致（issue #32 子项②）
        DimensionDO snapshot =
                JSON.parseObject(JSON.toJSONString(dimensionDO), DimensionDO.class);
        DimensionConverter.convert(dimensionDO, dimensionReq);
        dimensionRepository.updateDimension(dimensionDO);
        try {
            // should update modelDetail as well：按旧身份定位内嵌条目原位同步（含 bizName），
            // 不再按新 bizName 单键匹配导致改名后追加重复条目/两处表示不一致
            modelService.syncDimensionToModelDetail(dimensionReq.getModelId(), dimensionReq,
                    oldBizName, oldName, oldExpr, user);
        } catch (Exception e) {
            rollbackDimensionRow(snapshot);
            throw new InvalidArgumentException(String.format(
                    "维度行已更新但模型内嵌配置(modelDetail)更新失败，已回滚维度行，请重试或联系管理员: %s",
                    e.getMessage() == null ? e.toString() : e.getMessage()));
        }

        if (!oldName.equals(dimensionDO.getName())) {
            sendEvent(getDataItem(dimensionDO), EventType.UPDATE, user.getName());
        }
    }

    private void rollbackDimensionRow(DimensionDO snapshot) {
        try {
            dimensionRepository.updateDimension(snapshot);
        } catch (Exception rollbackError) {
            log.error("Failed to rollback dimension row after modelDetail update failure, id={}",
                    snapshot == null ? null : snapshot.getId(), rollbackError);
        }
    }

    @Override
    public void updateDimensionBatch(List<DimensionReq> dimensionReqList, User user) {
        checkExist(dimensionReqList);
        List<DimensionDO> dimensionDOS = dimensionReqList.stream()
                .map(DimensionConverter::convert2DimensionDO).collect(Collectors.toList());
        dimensionRepository.batchUpdate(dimensionDOS);
        // should update modelDetail as well
        modelService.updateModelByDimAndMetric(dimensionReqList.get(0).getModelId(),
                dimensionReqList, null, user);
        sendEventBatch(dimensionDOS, EventType.UPDATE, user);
    }

    @Override
    public void batchUpdateStatus(MetaBatchReq metaBatchReq, User user) {
        if (CollectionUtils.isEmpty(metaBatchReq.getIds())) {
            return;
        }
        DimensionFilter dimensionFilter = new DimensionFilter();
        dimensionFilter.setIds(metaBatchReq.getIds());
        List<DimensionDO> dimensionDOS = dimensionRepository.getDimension(dimensionFilter);
        if (CollectionUtils.isEmpty(dimensionDOS)) {
            return;
        }
        dimensionDOS = dimensionDOS.stream().peek(dimensionDO -> {
            dimensionDO.setStatus(metaBatchReq.getStatus());
            dimensionDO.setUpdatedAt(new Date());
            dimensionDO.setUpdatedBy(user.getName());
        }).collect(Collectors.toList());
        dimensionRepository.batchUpdateStatus(dimensionDOS);
        if (StatusEnum.OFFLINE.getCode().equals(metaBatchReq.getStatus())
                || StatusEnum.DELETED.getCode().equals(metaBatchReq.getStatus())) {
            sendEventBatch(dimensionDOS, EventType.DELETE, user);
        } else if (StatusEnum.ONLINE.getCode().equals(metaBatchReq.getStatus())) {
            sendEventBatch(dimensionDOS, EventType.ADD, user);
        }
    }

    @Override
    public void batchUpdateSensitiveLevel(MetaBatchReq metaBatchReq, User user) {
        if (CollectionUtils.isEmpty(metaBatchReq.getIds())) {
            return;
        }
        DimensionFilter metaFilter = new DimensionFilter();
        metaFilter.setIds(metaBatchReq.getIds());
        List<DimensionDO> dimensionDOS = queryDimension(metaFilter);
        for (DimensionDO dimensionDO : dimensionDOS) {
            dimensionDO.setUpdatedAt(new Date());
            dimensionDO.setUpdatedBy(user.getName());
            dimensionDO.setSensitiveLevel(metaBatchReq.getSensitiveLevel());
        }
        updateBatchById(dimensionDOS);
    }

    @Override
    public void deleteDimension(Long id, User user) {
        DimensionDO dimensionDO = dimensionRepository.getDimensionById(id);
        if (dimensionDO == null) {
            throw new RuntimeException(String.format("the dimension %s not exist", id));
        }
        dimensionDO.setStatus(StatusEnum.DELETED.getCode());
        dimensionDO.setUpdatedAt(new Date());
        dimensionDO.setUpdatedBy(user.getName());
        dimensionRepository.updateDimension(dimensionDO);
        // should update modelDetail
        modelService.deleteModelDetailByDimAndMetric(dimensionDO.getModelId(),
                Lists.newArrayList(dimensionDO), null);
        sendEventBatch(Lists.newArrayList(dimensionDO), EventType.DELETE, user);
    }

    @Override
    public void deleteDimensionBatch(List<Long> idList, User user) {
        DimensionsFilter dimensionFilter = new DimensionsFilter();
        dimensionFilter.setDimensionIds(idList);
        List<DimensionDO> dimensionDOList = dimensionRepository.getDimensions(dimensionFilter);
        if (CollectionUtils.isEmpty(dimensionDOList)) {
            throw new RuntimeException(
                    String.format("the dimension %s not exist", StringUtils.join(",", idList)));
        }
        dimensionDOList.forEach(dimensionDO -> {
            dimensionDO.setStatus(StatusEnum.DELETED.getCode());
            dimensionDO.setUpdatedAt(new Date());
            dimensionDO.setUpdatedBy(user.getName());
        });
        dimensionRepository.batchUpdateStatus(dimensionDOList);
        // should update modelDetail
        modelService.deleteModelDetailByDimAndMetric(dimensionDOList.get(0).getModelId(),
                dimensionDOList, null);
        sendEventBatch(dimensionDOList, EventType.DELETE, user);
    }

    @Override
    public DimensionResp getDimension(String bizName, Long modelId) {
        List<DimensionResp> dimensionResps = getDimensions(modelId);
        if (CollectionUtils.isEmpty(dimensionResps)) {
            return null;
        }
        for (DimensionResp dimensionResp : dimensionResps) {
            if (dimensionResp.getBizName().equalsIgnoreCase(bizName)) {
                return dimensionResp;
            }
        }
        return null;
    }

    @Override
    public DimensionResp getDimension(Long id) {
        DimensionDO dimensionDO = dimensionRepository.getDimensionById(id);
        if (dimensionDO == null) {
            return null;
        }
        return DimensionConverter.convert2DimensionResp(dimensionDO, new HashMap<>());
    }

    @Override
    public PageInfo<DimensionResp> queryDimension(PageDimensionReq pageDimensionReq) {
        DimensionFilter dimensionFilter = new DimensionFilter();
        BeanUtils.copyProperties(pageDimensionReq, dimensionFilter);
        dimensionFilter.setModelIds(pageDimensionReq.getModelIds());
        PageInfo<DimensionDO> dimensionDOPageInfo =
                PageHelper.startPage(pageDimensionReq.getCurrent(), pageDimensionReq.getPageSize())
                        .doSelectPageInfo(() -> queryDimension(dimensionFilter));
        PageInfo<DimensionResp> pageInfo = new PageInfo<>();
        BeanUtils.copyProperties(dimensionDOPageInfo, pageInfo);
        pageInfo.setList(convertList(dimensionDOPageInfo.getList()));
        return pageInfo;
    }

    private List<DimensionDO> queryDimension(DimensionFilter dimensionFilter) {
        return dimensionRepository.getDimension(dimensionFilter);
    }

    @Override
    public List<DimensionResp> queryDimensions(DimensionsFilter dimensionsFilter) {
        List<DimensionDO> dimensions = dimensionRepository.getDimensions(dimensionsFilter);
        return convertList(dimensions);
    }

    @Override
    public List<DimensionResp> getDimensions(MetaFilter metaFilter) {
        DimensionFilter dimensionFilter = new DimensionFilter();
        BeanUtils.copyProperties(metaFilter, dimensionFilter);
        List<DimensionDO> dimensionDOS = dimensionRepository.getDimension(dimensionFilter);
        List<DimensionResp> dimensionResps = convertList(dimensionDOS);

        if (!CollectionUtils.isEmpty(metaFilter.getFieldsDepend())) {
            return filterByField(dimensionResps, metaFilter.getFieldsDepend());
        }
        if (metaFilter.getDataSetId() != null) {
            DataSetResp dataSetResp = dataSetService.getDataSet(metaFilter.getDataSetId());
            return DimensionConverter.filterByDataSet(dimensionResps, dataSetResp);
        }
        return dimensionResps;
    }

    private List<DimensionResp> getDimensions(Long modelId) {
        return getDimensions(new MetaFilter(Lists.newArrayList(modelId)));
    }

    private List<DimensionResp> filterByField(List<DimensionResp> dimensionResps,
            List<String> fields) {
        List<DimensionResp> dimensionFiltered = Lists.newArrayList();
        for (DimensionResp dimensionResp : dimensionResps) {
            for (String field : fields) {
                if (dimensionResp.getExpr().contains(field)) {
                    dimensionFiltered.add(dimensionResp);
                }
            }
        }
        return dimensionFiltered;
    }

    @Override
    public List<DimensionResp> getDimensionInModelCluster(Long modelId) {
        ModelResp modelResp = modelService.getModel(modelId);
        List<ModelRela> modelRelas = modelRelaService.getModelRelaList(modelResp.getDomainId());
        List<Long> modelIds = new ArrayList<>();
        modelIds.add(modelId);
        for (ModelRela modelRela : modelRelas) {
            modelIds.add(modelRela.getFromModelId());
            modelIds.add(modelRela.getToModelId());
        }
        DimensionFilter dimensionFilter = new DimensionFilter();
        dimensionFilter.setModelIds(modelIds);
        return getDimensions(dimensionFilter);
    }

    private List<DimensionResp> convertList(List<DimensionDO> dimensionDOS) {
        List<Long> modelIds =
                dimensionDOS.stream().map(DimensionDO::getModelId).collect(Collectors.toList());
        ModelFilter modelFilter = new ModelFilter(false, modelIds);
        Map<Long, ModelResp> modelMap = modelService.getModelMap(modelFilter);
        List<DimensionResp> dimensionResps = Lists.newArrayList();
        if (!CollectionUtils.isEmpty(dimensionDOS)) {
            dimensionResps = dimensionDOS.stream().map(
                    dimensionDO -> DimensionConverter.convert2DimensionResp(dimensionDO, modelMap))
                    .collect(Collectors.toList());
        }
        return dimensionResps;
    }

    @Override
    public List<String> mockAlias(DimensionReq dimensionReq, String mockType, User user) {
        String mockAlias = aliasGenerateHelper.generateAlias(mockType, dimensionReq.getName(),
                dimensionReq.getBizName(), "", dimensionReq.getDescription());
        String ret = aliasGenerateHelper.extractJsonStringFromAiMessage(mockAlias);
        return JSONObject.parseObject(ret, new TypeReference<List<String>>() {});
    }

    @Override
    public List<DimValueMap> mockDimensionValueAlias(DimensionReq dimensionReq, User user) {
        ModelResp modelResp = modelService.getModel(dimensionReq.getModelId());
        ModelDetail modelDetail = modelResp.getModelDetail();
        String sqlQuery = modelDetail.getSqlQuery();
        if (ModelDefineType.TABLE_QUERY.getName().equals(modelDetail.getQueryType())) {
            String tableQuery = modelDetail.getTableQuery();
            sqlQuery = "SELECT * FROM " + tableQuery;
        }
        DatabaseResp database = databaseService.getDatabase(modelResp.getDatabaseId());

        String sql = "select ai_talk." + dimensionReq.getBizName() + " from (" + sqlQuery
                + ") as ai_talk group by ai_talk." + dimensionReq.getBizName();
        SemanticQueryResp semanticQueryResp = databaseService.executeSql(sql, database);
        List<Map<String, Object>> resultList = semanticQueryResp.getResultList();
        List<String> valueList = new ArrayList<>();
        for (Map<String, Object> stringObjectMap : resultList) {
            String value = String.valueOf(stringObjectMap.get(dimensionReq.getBizName()));
            valueList.add(value);
        }
        String json = aliasGenerateHelper.generateDimensionValueAlias(JSON.toJSONString(valueList));
        log.info("return llm res is :{}", json);
        String ret = aliasGenerateHelper.extractJsonStringFromAiMessage(json);
        JSONObject jsonObject = JSON.parseObject(ret);
        List<DimValueMap> dimValueMapsResp = new ArrayList<>();
        int i = 0;
        for (Map<String, Object> stringObjectMap : resultList) {
            DimValueMap dimValueMap = new DimValueMap();
            dimValueMap.setTechName(String.valueOf(stringObjectMap.get(dimensionReq.getBizName())));
            try {
                String tran = jsonObject.getJSONArray("tran").getString(i);
                dimValueMap.setBizName(tran);
            } catch (Exception exception) {
                dimValueMap.setBizName("");
            }
            try {
                dimValueMap.setAlias(jsonObject.getJSONObject("alias")
                        .getJSONArray(stringObjectMap.get(dimensionReq.getBizName()) + "")
                        .toJavaList(String.class));
            } catch (Exception exception) {
                dimValueMap.setAlias(null);
            }
            dimValueMapsResp.add(dimValueMap);
            i++;
        }
        return dimValueMapsResp;
    }

    private void checkExist(List<DimensionReq> dimensionReqs) {
        Long modelId = dimensionReqs.get(0).getModelId();
        List<DimensionResp> dimensionResps = getDimensions(modelId);
        Map<String, DimensionResp> bizNameMap = dimensionResps.stream()
                .collect(Collectors.toMap(DimensionResp::getBizName, a -> a, (k1, k2) -> k1));
        Map<String, DimensionResp> nameMap = dimensionResps.stream()
                .collect(Collectors.toMap(DimensionResp::getName, a -> a, (k1, k2) -> k1));
        for (DimensionReq dimensionReq : dimensionReqs) {
            String forbiddenCharacters =
                    NameCheckUtils.findForbiddenCharacters(dimensionReq.getName());
            if (StringUtils.isNotBlank(forbiddenCharacters)) {
                throw new InvalidArgumentException(String.format("名称包含特殊字符, 请修改: %s，特殊字符: %s",
                        dimensionReq.getName(), forbiddenCharacters));
            }
            if (bizNameMap.containsKey(dimensionReq.getBizName())) {
                DimensionResp dimensionResp = bizNameMap.get(dimensionReq.getBizName());
                if (!dimensionResp.getId().equals(dimensionReq.getId())) {
                    throw new RuntimeException(String.format("该主题域下存在相同的维度字段名:%s 创建人:%s",
                            dimensionReq.getBizName(), dimensionResp.getCreatedBy()));
                }
            }
            if (nameMap.containsKey(dimensionReq.getName())) {
                DimensionResp dimensionResp = nameMap.get(dimensionReq.getName());
                if (!dimensionResp.getId().equals(dimensionReq.getId())) {
                    throw new RuntimeException(String.format("该主题域下存在相同的维度名:%s 创建人:%s",
                            dimensionReq.getName(), dimensionResp.getCreatedBy()));
                }
            }
        }
    }

    @Override
    public void sendDimensionEventBatch(List<Long> modelIds, EventType eventType, User user) {
        DimensionFilter dimensionFilter = new DimensionFilter();
        dimensionFilter.setModelIds(modelIds);
        List<DimensionDO> dimensionDOS = queryDimension(dimensionFilter);
        sendEventBatch(dimensionDOS, eventType, user);
    }

    private void sendEventBatch(List<DimensionDO> dimensionDOS, EventType eventType, User user) {
        DataEvent dataEvent = getDataEvent(dimensionDOS, eventType, user.getName());
        eventPublisher.publishEvent(dataEvent);
    }

    public DataEvent getAllDataEvents() {
        DimensionFilter dimensionFilter = new DimensionFilter();
        List<DimensionDO> dimensionDOS = queryDimension(dimensionFilter);
        return getDataEvent(dimensionDOS, EventType.ADD, "");
    }

    @Override
    public Boolean updateDimValueAlias(DimValueAliasReq req, User user) {
        DimensionDO dimensionDO = getById(req.getId());
        List<DimValueMap> dimValueMapList = new ArrayList<>();
        if (StringUtils.isNotEmpty(dimensionDO.getDimValueMaps())) {
            dimValueMapList = JsonUtil.toList(dimensionDO.getDimValueMaps(), DimValueMap.class);
        }

        // 预先处理请求列表，设置默认的 techName
        for (DimValueMap dimValueMap : req.getDimValueMaps()) {
            if (StringUtils.isEmpty(dimValueMap.getTechName())) {
                dimValueMap.setTechName(dimValueMap.getValue());
            }
        }

        // 构建现有数据的 Map，用于快速查找 (value -> DimValueMap)
        Map<String, DimValueMap> existingMap = dimValueMapList.stream()
                .collect(Collectors.toMap(DimValueMap::getValue, v -> v, (v1, v2) -> v2));

        // 收集需要删除的 values（alias 为空的）
        Set<String> valuesToDelete = req.getDimValueMaps().stream()
                .filter(dimValueMap -> CollectionUtils.isEmpty(dimValueMap.getAlias()))
                .map(DimValueMap::getValue).collect(Collectors.toSet());

        // 一次性删除所有需要删除的数据
        if (!valuesToDelete.isEmpty()) {
            dimValueMapList =
                    dimValueMapList.stream().filter(map -> !valuesToDelete.contains(map.getValue()))
                            .collect(Collectors.toList());
            // 同时从 existingMap 中移除
            existingMap.keySet().removeAll(valuesToDelete);
        }

        // 处理新增和更新
        for (DimValueMap dimValueMap : req.getDimValueMaps()) {
            // 跳过需要删除的
            if (CollectionUtils.isEmpty(dimValueMap.getAlias())) {
                continue;
            }

            String value = dimValueMap.getValue();
            if (!existingMap.containsKey(value)) {
                // 新增
                dimValueMapList.add(dimValueMap);
                existingMap.put(value, dimValueMap);
            } else {
                // 更新 - 直接更新已存在的对象
                DimValueMap existing = existingMap.get(value);
                existing.setAlias(dimValueMap.getAlias());
                existing.setTechName(dimValueMap.getTechName());
                existing.setBizName(dimValueMap.getBizName());
            }
        }

        dimensionDO.setDimValueMaps(JsonUtil.toString(dimValueMapList));
        updateById(dimensionDO);
        return true;
    }

    private DataItem getDataItem(DimensionDO dimensionDO) {
        ModelResp modelResp = modelService.getModel(dimensionDO.getModelId());
        if (modelResp == null) {
            return null;
        }
        DimensionResp dimensionResp = DimensionConverter.convert2DimensionResp(dimensionDO,
                ImmutableMap.of(modelResp.getId(), modelResp));
        return DataItem.builder().id(dimensionResp.getId().toString()).name(dimensionResp.getName())
                .bizName(dimensionResp.getBizName()).modelId(dimensionResp.getModelId().toString())
                .domainId(dimensionResp.getDomainId().toString()).type(TypeEnums.DIMENSION).build();
    }

    private DataEvent getDataEvent(List<DimensionDO> dimensionDOS, EventType eventType,
            String userName) {
        List<DataItem> dataItems = dimensionDOS.stream().map(this::getDataItem)
                .filter(Objects::nonNull).collect(Collectors.toList());
        return new DataEvent(this, dataItems, eventType, userName);
    }

    private void sendEvent(DataItem dataItem, EventType eventType, String userName) {
        eventPublisher.publishEvent(
                new DataEvent(this, Lists.newArrayList(dataItem), eventType, userName));
    }

    private boolean isChange(DimensionReq dimensionReq, DimensionResp dimensionResp) {
        boolean isNameChange = !dimensionReq.getName().equals(dimensionResp.getName());
        boolean isExtChange = !new EqualsBuilder()
                .append(dimensionReq.getExt(), dimensionResp.getExt()).isEquals();
        boolean isTypeParamChange =
                !Objects.equals(dimensionReq.getTypeParams(), dimensionResp.getTypeParams());
        return isNameChange || isExtChange || isTypeParamChange;
    }
}
