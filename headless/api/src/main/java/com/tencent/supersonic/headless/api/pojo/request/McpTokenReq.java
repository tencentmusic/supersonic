package com.tencent.supersonic.headless.api.pojo.request;

import lombok.Data;

import java.util.List;

@Data
public class McpTokenReq {

    private Long id;

    private String name;

    private List<Long> databaseIds;

    /** 1 enabled, 2 disabled */
    private Integer status;
}
