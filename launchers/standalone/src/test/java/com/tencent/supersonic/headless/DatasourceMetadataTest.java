package com.tencent.supersonic.headless;

import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.request.DatabaseReq;
import com.tencent.supersonic.headless.api.pojo.request.MetaBatchReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.api.pojo.response.DimensionResp;
import com.tencent.supersonic.headless.api.pojo.response.MetricResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.util.DataUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class DatasourceMetadataTest extends BaseApplication {

    @Autowired
    private DatasourceMetadataService datasourceMetadataService;

    @Autowired
    private DatabaseService databaseService;

    @Autowired
    private DataSourceProperties dataSourceProperties;

    private DatabaseResp demoDatabase() {
        User admin = DataUtils.getUser();
        return databaseService.getDatabaseList(admin).stream()
                .filter(database -> database.getName() != null
                        && database.getName().contains(" DEMO".trim())
                        || "S2数据库DEMO".equals(database.getName()))
                .findFirst().orElseGet(() -> databaseService.getDatabaseList(admin).get(0));
    }

    private DatabaseResp createTestDatabase(boolean withViewer) {
        User admin = DataUtils.getUser();
        DatabaseReq req = new DatabaseReq();
        req.setName("datasource-facade-test-" + System.currentTimeMillis());
        req.setType("H2");
        req.setUrl(dataSourceProperties.getUrl());
        req.setUsername(dataSourceProperties.getUsername());
        req.setPassword(dataSourceProperties.getPassword());
        req.setDescription("datasource metadata test");
        if (withViewer) {
            req.setViewers(Collections.singletonList("tom"));
        }
        return databaseService.createOrUpdateDatabase(req, admin);
    }

    @Test
    public void testDatasourceMetadataScopedTree() {
        DatabaseResp database = demoDatabase();
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(database.getId(), DataUtils.getUser());
        assertNotNull(metadata);
        assertEquals(database.getId(), metadata.getDatabaseId());
        assertFalse(metadata.getModels().isEmpty());
        DatasourceMetadataResp emptyMetadata =
                datasourceMetadataService.getMetadata(database.getId(), DataUtils.getUser());
        assertEquals(emptyMetadata.getModels().size(), metadata.getModels().size());
        assertTrue(metadata.getModels().stream()
                .anyMatch(model -> model.getName() != null && model.getName().contains("部门")));
        metadata.getModels().forEach(model -> {
            assertEquals(model.getMetrics().size(), model.getMetricCount());
            assertEquals(model.getDimensions().size(), model.getDimensionCount());
            assertEquals(model.getFieldCount(), model.getFields().size());
            assertTrue(metadata.getModels().stream()
                    .noneMatch(other -> !other.getDatabaseId().equals(database.getId())));
        });
        assertFalse(metadata.getRelations().isEmpty());
        metadata.getRelations().forEach(relation -> {
            assertNotNull(relation.getFromModelId());
            assertNotNull(relation.getToModelId());
            assertNotNull(relation.getFromModelName());
            assertNotNull(relation.getToModelName());
        });
    }

    @Test
    public void testEmptyDatasourceAndPermissionBoundary() {
        DatabaseResp emptyDb = createTestDatabase(false);
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(emptyDb.getId(), DataUtils.getUser());
        assertTrue(metadata.getModels().isEmpty());
        assertTrue(metadata.getRelations().isEmpty());

        User alice = DataUtils.getUserAlice();
        assertThrows(InvalidPermissionException.class,
                () -> datasourceMetadataService.getMetadata(emptyDb.getId(), alice));
        assertThrows(InvalidPermissionException.class,
                () -> datasourceMetadataService.checkEditPermission(emptyDb.getId(), alice));
    }

    @Test
    public void testReadOnlyViewerCannotMutate() {
        DatabaseResp viewerDb = createTestDatabase(true);
        User tom = DataUtils.getUserTom();
        DatasourceMetadataResp metadata =
                datasourceMetadataService.getMetadata(viewerDb.getId(), tom);
        assertEquals(viewerDb.getId(), metadata.getDatabaseId());
        assertThrows(InvalidPermissionException.class,
                () -> datasourceMetadataService.checkEditPermission(viewerDb.getId(), tom));
        Map<String, Object> payload = new HashMap<>();
        payload.put("name", "forbidden-model");
        payload.put("bizName", "forbidden_model");
        payload.put("sql", "select * from s2_pv_uv_statis");
        assertThrows(InvalidPermissionException.class,
                () -> datasourceMetadataService.createModel(viewerDb.getId(), payload, tom));
    }

    @Test
    public void testDatasourceScopedCrudAndCacheRefresh() throws Exception {
        User admin = DataUtils.getUser();
        DatabaseResp database = demoDatabase();
        long suffix = System.currentTimeMillis();
        String modelName = "datasource_crud_model_" + suffix;
        String modelBizName = "datasource_crud_model_" + suffix;

        Map<String, Object> buildPayload = new HashMap<>();
        buildPayload.put("name", modelName);
        buildPayload.put("bizName", modelBizName);
        buildPayload.put("sql", "select * from s2_pv_uv_statis");
        Map<String, ModelSchema> preview =
                datasourceMetadataService.previewModels(database.getId(), buildPayload, admin);
        assertFalse(preview.isEmpty());
        DatasourceMetadataResp beforeCreate =
                datasourceMetadataService.getMetadata(database.getId(), admin);
        assertTrue(beforeCreate.getModels().stream()
                .noneMatch(model -> modelName.equals(model.getName())));

        ModelResp model =
                datasourceMetadataService.createModel(database.getId(), buildPayload, admin);
        Long relationId = null;
        try {
            assertNotNull(model.getId());
            DatasourceMetadataResp afterCreate =
                    datasourceMetadataService.getMetadata(database.getId(), admin);
            assertTrue(afterCreate.getModels().stream()
                    .anyMatch(item -> item.getId().equals(model.getId())));
            Map<String, Object> modelChanges = new HashMap<>();
            modelChanges.put("description", "updated model description");
            ModelResp updatedModel = datasourceMetadataService.updateModel(database.getId(),
                    model.getId(), modelChanges, admin);
            assertEquals("updated model description", updatedModel.getDescription());

            Map<String, Object> metricPayload = new HashMap<>();
            metricPayload.put("name", "指标" + suffix);
            metricPayload.put("bizName", "metric_" + suffix);
            metricPayload.put("expr", "pv");
            metricPayload.put("defaultAgg", "SUM");
            MetricResp metric = datasourceMetadataService.createMetric(database.getId(),
                    model.getId(), metricPayload, admin);
            assertNotNull(metric.getId());
            Map<String, Object> metricChanges = new HashMap<>();
            metricChanges.put("description", "updated metric description");
            MetricResp updatedMetric = datasourceMetadataService.updateMetric(database.getId(),
                    metric.getId(), metricChanges, admin);
            assertEquals("updated metric description", updatedMetric.getDescription());
            DatasourceMetadataResp afterMetric =
                    datasourceMetadataService.getMetadata(database.getId(), admin);
            assertTrue(afterMetric.getModels().stream().filter(m -> m.getId().equals(model.getId()))
                    .flatMap(m -> m.getMetrics().stream())
                    .anyMatch(item -> item.getId().equals(metric.getId())
                            && "updated metric description".equals(item.getDescription())));

            Map<String, Object> dimensionPayload = new HashMap<>();
            dimensionPayload.put("name", "维度" + suffix);
            dimensionPayload.put("bizName", "dim_" + suffix);
            dimensionPayload.put("expr", "department");
            DimensionResp dimension = datasourceMetadataService.createDimension(database.getId(),
                    model.getId(), dimensionPayload, admin);
            assertNotNull(dimension.getId());
            Map<String, Object> dimensionChanges = new HashMap<>();
            dimensionChanges.put("description", "updated dimension description");
            datasourceMetadataService.updateDimension(database.getId(), dimension.getId(),
                    dimensionChanges, admin);

            Map<String, Object> relaPayload = new HashMap<>();
            relaPayload.put("fromModelId", model.getId());
            relaPayload.put("toModelId", metadataFirstOtherModelId(afterCreate, model.getId()));
            relaPayload.put("joinType", "left join");
            Map<String, Object> condition = new HashMap<>();
            condition.put("leftField", "user_name");
            condition.put("rightField", "user_name");
            condition.put("operator", "EQUALS");
            relaPayload.put("joinConditions", Collections.singletonList(condition));
            Object relation =
                    datasourceMetadataService.createRelation(database.getId(), relaPayload, admin);
            assertNotNull(relation);
            DatasourceMetadataResp afterRela =
                    datasourceMetadataService.getMetadata(database.getId(), admin);
            Long createdRelationId = afterRela.getRelations().stream()
                    .filter(r -> r.getFromModelId().equals(model.getId())).map(r -> r.getId())
                    .findFirst().orElse(null);
            relationId = createdRelationId;
            assertNotNull(createdRelationId);
            Map<String, Object> relationChanges = new HashMap<>();
            relationChanges.put("id", createdRelationId);
            relationChanges.put("joinType", "inner join");
            datasourceMetadataService.updateRelation(database.getId(), relationChanges, admin);
            DatasourceMetadataResp afterRelaUpdate =
                    datasourceMetadataService.getMetadata(database.getId(), admin);
            assertTrue(afterRelaUpdate.getRelations().stream()
                    .anyMatch(r -> createdRelationId.equals(r.getId())
                            && "inner join".equals(r.getJoinType())));
            datasourceMetadataService.deleteRelation(database.getId(), createdRelationId, admin);
            relationId = null;

            datasourceMetadataService.updateMetricStatus(database.getId(),
                    Collections.singletonList(metric.getId()), 2, admin);
            datasourceMetadataService.deleteMetric(database.getId(), metric.getId(), admin);
            datasourceMetadataService.deleteDimension(database.getId(), dimension.getId(), admin);
            datasourceMetadataService.deleteModel(database.getId(), model.getId(), admin);
            DatasourceMetadataResp afterDelete =
                    datasourceMetadataService.getMetadata(database.getId(), admin);
            assertTrue(afterDelete.getModels().stream()
                    .noneMatch(item -> item.getId().equals(model.getId())));
        } finally {
            if (relationId != null) {
                try {
                    datasourceMetadataService.deleteRelation(database.getId(), relationId, admin);
                } catch (Exception ignored) {
                    // best effort cleanup
                }
            }
            try {
                datasourceMetadataService.deleteModel(database.getId(), model.getId(), admin);
            } catch (Exception ignored) {
                // best effort cleanup
            }
        }
    }

    private Long metadataFirstOtherModelId(DatasourceMetadataResp metadata, Long excludeId) {
        return metadata.getModels().stream().map(m -> m.getId()).filter(id -> !id.equals(excludeId))
                .findFirst().orElseThrow(() -> new IllegalStateException("no other model"));
    }
}
