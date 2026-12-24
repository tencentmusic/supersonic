package com.tencent.supersonic.headless.server.service;

import com.tencent.supersonic.common.pojo.ModelRela;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DimensionResp;
import com.tencent.supersonic.headless.api.pojo.response.MetricResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * Datasource-scoped facade over models, metrics, dimensions and model relations. Every read and
 * write is scoped to the given database connection and enforces datasource permissions.
 */
public interface DatasourceMetadataService {

    DatasourceMetadataResp getMetadata(Long databaseId, User user);

    List<DatabaseResp> getAccessibleDatabases(User user);

    void checkEditPermission(Long databaseId, User user);

    ModelResp createModel(Long databaseId, Map<String, Object> payload, User user) throws Exception;

    ModelResp updateModel(Long databaseId, Long modelId, Map<String, Object> changes, User user)
            throws Exception;

    void deleteModel(Long databaseId, Long modelId, User user);

    void updateModelStatus(Long databaseId, List<Long> modelIds, Integer status, User user);

    MetricResp createMetric(Long databaseId, Long modelId, Map<String, Object> payload, User user)
            throws Exception;

    MetricResp updateMetric(Long databaseId, Long metricId, Map<String, Object> changes, User user)
            throws Exception;

    void deleteMetric(Long databaseId, Long metricId, User user) throws Exception;

    void updateMetricStatus(Long databaseId, List<Long> metricIds, Integer status, User user);

    DimensionResp createDimension(Long databaseId, Long modelId, Map<String, Object> payload,
            User user) throws Exception;

    void updateDimension(Long databaseId, Long dimensionId, Map<String, Object> changes, User user)
            throws Exception;

    void deleteDimension(Long databaseId, Long dimensionId, User user);

    void updateDimensionStatus(Long databaseId, List<Long> dimensionIds, Integer status, User user);

    ModelRela createRelation(Long databaseId, Map<String, Object> payload, User user);

    ModelRela updateRelation(Long databaseId, Map<String, Object> payload, User user);

    void deleteRelation(Long databaseId, Long relationId, User user);

    Map<String, ModelSchema> previewModels(Long databaseId, Map<String, Object> payload, User user)
            throws SQLException;

    List<ModelResp> createModelsFromBuild(Long databaseId, Map<String, Object> payload, User user)
            throws Exception;
}
