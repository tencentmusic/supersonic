package com.tencent.supersonic.headless.api.pojo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.google.gson.annotations.SerializedName;
import lombok.Data;

import java.util.List;

@Data
public class ModelSchema {

    private String name;

    private String bizName;

    private String description;

    @SerializedName(value = "semanticColumns", alternate = {"filedSchemas"})
    private List<SemanticColumn> semanticColumns;

    @JsonIgnore
    public SemanticColumn getColumnByName(String columnName) {
        for (SemanticColumn fieldSchema : semanticColumns) {
            if (fieldSchema.getColumnName().equalsIgnoreCase(columnName)) {
                return fieldSchema;
            }
        }
        return null;
    }

}
