package com.tencent.supersonic.headless.api.pojo.request;

import lombok.Data;

import java.util.List;

@Data
public class DatasourceTableSchemaSyncReq {

    private Long databaseId;

    private String catalog;

    private String db;

    private List<String> tables;
}
