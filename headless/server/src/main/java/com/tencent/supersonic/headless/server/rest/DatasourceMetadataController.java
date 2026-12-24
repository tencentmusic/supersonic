package com.tencent.supersonic.headless.server.rest;

import com.tencent.supersonic.auth.api.authentication.utils.UserHolder;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/semantic/datasourceMetadata")
public class DatasourceMetadataController {

    private final DatasourceMetadataService datasourceMetadataService;

    public DatasourceMetadataController(DatasourceMetadataService datasourceMetadataService) {
        this.datasourceMetadataService = datasourceMetadataService;
    }

    @GetMapping("/databases")
    public List<Map<String, Object>> listDatabases(HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        List<Map<String, Object>> result = new ArrayList<>();
        for (DatabaseResp database : datasourceMetadataService.getAccessibleDatabases(user)) {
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

    @GetMapping("/{databaseId}")
    public DatasourceMetadataResp getMetadata(@PathVariable("databaseId") Long databaseId,
            HttpServletRequest request, HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.getMetadata(databaseId, user);
    }

    @PostMapping("/{databaseId}/model")
    public Object createModel(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> payload, HttpServletRequest request,
            HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.createModel(databaseId, payload, user);
    }

    @PutMapping("/{databaseId}/model/{modelId}")
    public Object updateModel(@PathVariable("databaseId") Long databaseId,
            @PathVariable("modelId") Long modelId, @RequestBody Map<String, Object> changes,
            HttpServletRequest request, HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.updateModel(databaseId, modelId, changes, user);
    }

    @DeleteMapping("/{databaseId}/model/{modelId}")
    public Boolean deleteModel(@PathVariable("databaseId") Long databaseId,
            @PathVariable("modelId") Long modelId, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.deleteModel(databaseId, modelId, user);
        return true;
    }

    @PostMapping("/{databaseId}/model/status")
    public Boolean updateModelStatus(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> body, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.updateModelStatus(databaseId, longList(body, "modelIds"),
                integerValue(body.get("status")), user);
        return true;
    }

    @PostMapping("/{databaseId}/model/{modelId}/metric")
    public Object createMetric(@PathVariable("databaseId") Long databaseId,
            @PathVariable("modelId") Long modelId, @RequestBody Map<String, Object> payload,
            HttpServletRequest request, HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.createMetric(databaseId, modelId, payload, user);
    }

    @PutMapping("/{databaseId}/metric/{metricId}")
    public Object updateMetric(@PathVariable("databaseId") Long databaseId,
            @PathVariable("metricId") Long metricId, @RequestBody Map<String, Object> changes,
            HttpServletRequest request, HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.updateMetric(databaseId, metricId, changes, user);
    }

    @DeleteMapping("/{databaseId}/metric/{metricId}")
    public Boolean deleteMetric(@PathVariable("databaseId") Long databaseId,
            @PathVariable("metricId") Long metricId, HttpServletRequest request,
            HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.deleteMetric(databaseId, metricId, user);
        return true;
    }

    @PostMapping("/{databaseId}/metric/status")
    public Boolean updateMetricStatus(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> body, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.updateMetricStatus(databaseId, longList(body, "metricIds"),
                integerValue(body.get("status")), user);
        return true;
    }

    @PostMapping("/{databaseId}/model/{modelId}/dimension")
    public Object createDimension(@PathVariable("databaseId") Long databaseId,
            @PathVariable("modelId") Long modelId, @RequestBody Map<String, Object> payload,
            HttpServletRequest request, HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.createDimension(databaseId, modelId, payload, user);
    }

    @PutMapping("/{databaseId}/dimension/{dimensionId}")
    public Boolean updateDimension(@PathVariable("databaseId") Long databaseId,
            @PathVariable("dimensionId") Long dimensionId, @RequestBody Map<String, Object> changes,
            HttpServletRequest request, HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.updateDimension(databaseId, dimensionId, changes, user);
        return true;
    }

    @DeleteMapping("/{databaseId}/dimension/{dimensionId}")
    public Boolean deleteDimension(@PathVariable("databaseId") Long databaseId,
            @PathVariable("dimensionId") Long dimensionId, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.deleteDimension(databaseId, dimensionId, user);
        return true;
    }

    @PostMapping("/{databaseId}/dimension/status")
    public Boolean updateDimensionStatus(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> body, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.updateDimensionStatus(databaseId, longList(body, "dimensionIds"),
                integerValue(body.get("status")), user);
        return true;
    }

    @PostMapping("/{databaseId}/relation")
    public Object createRelation(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> payload, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.createRelation(databaseId, payload, user);
    }

    @PutMapping("/{databaseId}/relation")
    public Object updateRelation(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> payload, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.updateRelation(databaseId, payload, user);
    }

    @DeleteMapping("/{databaseId}/relation/{relationId}")
    public Boolean deleteRelation(@PathVariable("databaseId") Long databaseId,
            @PathVariable("relationId") Long relationId, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceMetadataService.deleteRelation(databaseId, relationId, user);
        return true;
    }

    @PostMapping("/{databaseId}/modelBuild/preview")
    public Map<String, ModelSchema> previewModels(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> payload, HttpServletRequest request,
            HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.previewModels(databaseId, payload, user);
    }

    @PostMapping("/{databaseId}/modelBuild")
    public Object createModelsFromBuild(@PathVariable("databaseId") Long databaseId,
            @RequestBody Map<String, Object> payload, HttpServletRequest request,
            HttpServletResponse response) throws Exception {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.createModelsFromBuild(databaseId, payload, user);
    }

    private List<Long> longList(Map<String, Object> body, String key) {
        List<Long> result = new ArrayList<>();
        Object value = body == null ? null : body.get(key);
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                if (item instanceof Number) {
                    result.add(((Number) item).longValue());
                } else if (item != null) {
                    result.add(Long.parseLong(String.valueOf(item)));
                }
            }
        }
        return result;
    }

    private Integer integerValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }
}
