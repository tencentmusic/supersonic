package com.tencent.supersonic.headless.server.persistence.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

@Data
@TableName("s2_datasource_table_schema")
public class DatasourceTableSchemaDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long databaseId;

    private String catalogName;

    private String dbName;

    private String tableName;

    /** column definitions in json array */
    private String columnDefs;

    private Integer columnCount;

    private Date syncedAt;

    private String syncedBy;

    private Date createdAt;

    private String createdBy;

    private Date updatedAt;

    private String updatedBy;
}
