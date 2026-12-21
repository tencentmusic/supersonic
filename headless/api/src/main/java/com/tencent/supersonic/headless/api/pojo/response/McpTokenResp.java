package com.tencent.supersonic.headless.api.pojo.response;

import lombok.Data;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Data
public class McpTokenResp {

    private Long id;

    private String name;

    /** masked token, always present */
    private String maskedToken;

    /** plaintext token, only returned on create/rotate */
    private String token;

    private List<Long> modelIds = new ArrayList<>();

    private List<McpTokenModelResp> models = new ArrayList<>();

    private List<Long> databaseIds = new ArrayList<>();

    private List<McpTokenDatasourceResp> databases = new ArrayList<>();

    /** 1 enabled, 2 disabled */
    private Integer status;

    private Date createdAt;

    private String createdBy;

    private Date updatedAt;

    private String updatedBy;
}
