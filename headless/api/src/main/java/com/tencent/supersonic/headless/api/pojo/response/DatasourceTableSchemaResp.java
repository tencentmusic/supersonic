package com.tencent.supersonic.headless.api.pojo.response;

import lombok.Data;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Data
public class DatasourceTableSchemaResp {

    private Long id;

    private Long databaseId;

    private String databaseName;

    private String catalog;

    private String db;

    private String tableName;

    private Integer columnCount;

    private Date syncedAt;

    private String syncedBy;

    private List<TableColumnSchema> columns = new ArrayList<>();
}
