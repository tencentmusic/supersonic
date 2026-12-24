package com.tencent.supersonic.headless.server.rest;

import com.tencent.supersonic.auth.api.authentication.utils.UserHolder;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.request.DatasourceTableSchemaSyncReq;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceTableSchemaResp;
import com.tencent.supersonic.headless.server.service.DatasourceTableSchemaService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/semantic/datasourceSchema")
public class DatasourceTableSchemaController {

    private final DatasourceTableSchemaService datasourceTableSchemaService;

    public DatasourceTableSchemaController(
            DatasourceTableSchemaService datasourceTableSchemaService) {
        this.datasourceTableSchemaService = datasourceTableSchemaService;
    }

    @PostMapping("/sync")
    public List<DatasourceTableSchemaResp> sync(@RequestBody DatasourceTableSchemaSyncReq req,
            HttpServletRequest request, HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceTableSchemaService.sync(req, user);
    }

    @GetMapping("/list")
    public List<DatasourceTableSchemaResp> list(@RequestParam("databaseId") Long databaseId,
            HttpServletRequest request, HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceTableSchemaService.listSynced(databaseId, user);
    }

    @GetMapping("/{id}")
    public DatasourceTableSchemaResp detail(@PathVariable("id") Long id, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceTableSchemaService.detail(id, user);
    }

    @DeleteMapping("/{id}")
    public Boolean delete(@PathVariable("id") Long id, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        datasourceTableSchemaService.delete(id, user);
        return true;
    }
}
