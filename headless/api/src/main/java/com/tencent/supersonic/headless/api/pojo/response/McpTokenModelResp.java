package com.tencent.supersonic.headless.api.pojo.response;

import lombok.Data;

@Data
public class McpTokenModelResp {

    private Long id;

    private String name;

    private String bizName;

    private Long databaseId;

    private String databaseName;
}
