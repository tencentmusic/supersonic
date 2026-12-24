package com.tencent.supersonic.headless.api.pojo.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class TableColumnSchema {

    private String columnName;

    private String dataType;

    private String comment;

    private String fieldType;
}
