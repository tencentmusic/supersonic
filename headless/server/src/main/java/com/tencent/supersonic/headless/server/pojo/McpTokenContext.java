package com.tencent.supersonic.headless.server.pojo;

import lombok.Data;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Resolved scope of an MCP token: the bound models and the datasources derived from them. */
@Data
public class McpTokenContext {

    private Long tokenId;

    private String name;

    private String user;

    private Set<Long> modelIds = new LinkedHashSet<>();

    private Set<Long> databaseIds = new LinkedHashSet<>();

    public boolean hasModel(Long modelId) {
        return modelId != null && modelIds.contains(modelId);
    }

    public boolean hasDatabase(Long databaseId) {
        return databaseId != null && databaseIds.contains(databaseId);
    }

    public boolean hasAnyDatabase() {
        return !databaseIds.isEmpty();
    }

    public Set<Long> getModelIds() {
        return modelIds == null ? Collections.emptySet() : modelIds;
    }

    public Set<Long> getDatabaseIds() {
        return databaseIds == null ? Collections.emptySet() : databaseIds;
    }
}
