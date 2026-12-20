package com.tencent.supersonic.headless.server.rest;

import com.tencent.supersonic.auth.api.authentication.utils.UserHolder;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceMetadataResp;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/semantic/datasourceMetadata")
public class DatasourceMetadataController {

    private final DatasourceMetadataService datasourceMetadataService;

    public DatasourceMetadataController(DatasourceMetadataService datasourceMetadataService) {
        this.datasourceMetadataService = datasourceMetadataService;
    }

    @GetMapping("/{databaseId}")
    public DatasourceMetadataResp getMetadata(@PathVariable("databaseId") Long databaseId,
            HttpServletRequest request, HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return datasourceMetadataService.getMetadata(databaseId, user);
    }
}
