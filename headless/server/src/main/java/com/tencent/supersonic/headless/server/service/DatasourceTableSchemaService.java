package com.tencent.supersonic.headless.server.service;

import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.request.DatasourceTableSchemaSyncReq;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceTableSchemaResp;

import java.util.List;
import java.util.Set;

public interface DatasourceTableSchemaService {

    List<DatasourceTableSchemaResp> sync(DatasourceTableSchemaSyncReq req, User user);

    List<DatasourceTableSchemaResp> listSynced(Long databaseId, User user);

    DatasourceTableSchemaResp detail(Long id, User user);

    void delete(Long id, User user);

    /** List synced tables inside the given datasource scope, optionally filtered by keyword. */
    List<DatasourceTableSchemaResp> listScoped(Set<Long> databaseIds, Long databaseId,
            String keyword);

    /** Find a synced table inside the given datasource scope, null when not synced. */
    DatasourceTableSchemaResp findScoped(Set<Long> databaseIds, Long databaseId, String db,
            String table);
}
