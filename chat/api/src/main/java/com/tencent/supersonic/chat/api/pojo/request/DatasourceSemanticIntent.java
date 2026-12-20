package com.tencent.supersonic.chat.api.pojo.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceSemanticIntent {

    public static final String QUERY_MODE = "DATASOURCE_SEMANTIC";

    public static final String ACTION_READ = "READ";
    public static final String ACTION_CREATE = "CREATE";
    public static final String ACTION_UPDATE = "UPDATE";
    public static final String ACTION_DELETE = "DELETE";
    public static final String ACTION_STATUS = "STATUS";

    public static final String ENTITY_MODEL = "MODEL";
    public static final String ENTITY_METRIC = "METRIC";
    public static final String ENTITY_DIMENSION = "DIMENSION";
    public static final String ENTITY_MODEL_RELA = "MODEL_RELA";
    public static final String ENTITY_SCHEMA_BUILD = "SCHEMA_BUILD";

    private String action;

    private String entity;

    @Builder.Default
    private Map<String, Object> payload = new LinkedHashMap<>();

    public String normalizedAction() {
        return action == null ? ACTION_READ : action.trim().toUpperCase();
    }

    public String normalizedEntity() {
        return entity == null ? ENTITY_MODEL : entity.trim().toUpperCase();
    }

    public boolean isWrite() {
        String act = normalizedAction();
        return !ACTION_READ.equals(act);
    }
}
