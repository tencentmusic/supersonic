package com.tencent.supersonic.headless.server.pojo;

import lombok.Data;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Resolved scope of an MCP token: the bound datasources. */
@Data
public class McpTokenContext {

    private Long tokenId;

    private String name;

    private String user;

    private Set<Long> databaseIds = new LinkedHashSet<>();

    public boolean hasDatabase(Long databaseId) {
        return databaseId != null && getDatabaseIds().contains(databaseId);
    }

    public Set<Long> getDatabaseIds() {
        return databaseIds == null ? Collections.emptySet() : databaseIds;
    }
}
