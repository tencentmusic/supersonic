package com.tencent.supersonic.headless.server.service.impl;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.DBColumn;
import com.tencent.supersonic.headless.api.pojo.request.DatasourceTableSchemaSyncReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.DatasourceTableSchemaResp;
import com.tencent.supersonic.headless.api.pojo.response.TableColumnSchema;
import com.tencent.supersonic.headless.server.persistence.dataobject.DatasourceTableSchemaDO;
import com.tencent.supersonic.headless.server.persistence.mapper.DatasourceTableSchemaDOMapper;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.DatasourceMetadataService;
import com.tencent.supersonic.headless.server.service.DatasourceTableSchemaService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Slf4j
@Service
public class DatasourceTableSchemaServiceImpl implements DatasourceTableSchemaService {

    private final DatasourceTableSchemaDOMapper mapper;
    private final DatabaseService databaseService;
    private final DatasourceMetadataService datasourceMetadataService;

    public DatasourceTableSchemaServiceImpl(DatasourceTableSchemaDOMapper mapper,
            DatabaseService databaseService, DatasourceMetadataService datasourceMetadataService) {
        this.mapper = mapper;
        this.databaseService = databaseService;
        this.datasourceMetadataService = datasourceMetadataService;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<DatasourceTableSchemaResp> sync(DatasourceTableSchemaSyncReq req, User user) {
        if (req == null || req.getDatabaseId() == null) {
            throw new InvalidArgumentException("数据源ID不能为空");
        }
        if (StringUtils.isBlank(req.getDb())) {
            throw new InvalidArgumentException("库名不能为空");
        }
        if (req.getTables() == null || req.getTables().isEmpty()) {
            throw new InvalidArgumentException("请至少选择一张表");
        }
        datasourceMetadataService.checkEditPermission(req.getDatabaseId(), user);
        String catalog = normalize(req.getCatalog());
        String db = req.getDb().trim();

        Map<String, List<TableColumnSchema>> fetched = new LinkedHashMap<>();
        for (String rawTable : new LinkedHashSet<>(req.getTables())) {
            String table = normalize(rawTable);
            if (StringUtils.isBlank(table)) {
                continue;
            }
            List<DBColumn> columns;
            try {
                columns = databaseService.getColumns(req.getDatabaseId(), catalog, db, table);
            } catch (Exception e) {
                throw new InvalidArgumentException(
                        String.format("读取表[%s]列结构失败: %s", table, e.getMessage()));
            }
            if (columns == null || columns.isEmpty()) {
                throw new InvalidArgumentException(String.format("表不存在或无法读取列结构: %s", table));
            }
            List<TableColumnSchema> schemaColumns = convertColumns(columns);
            fetched.put(table, schemaColumns);
        }
        if (fetched.isEmpty()) {
            throw new InvalidArgumentException("请至少选择一张表");
        }

        Date now = new Date();
        List<DatasourceTableSchemaResp> result = new ArrayList<>();
        for (Map.Entry<String, List<TableColumnSchema>> entry : fetched.entrySet()) {
            DatasourceTableSchemaDO entity =
                    findByKey(req.getDatabaseId(), catalog, db, entry.getKey());
            if (entity == null) {
                entity = new DatasourceTableSchemaDO();
                entity.setDatabaseId(req.getDatabaseId());
                entity.setCatalogName(catalog);
                entity.setDbName(db);
                entity.setTableName(entry.getKey());
                entity.setCreatedAt(now);
                entity.setCreatedBy(user.getName());
            }
            entity.setColumnDefs(JSON.toJSONString(entry.getValue()));
            entity.setColumnCount(entry.getValue().size());
            entity.setSyncedAt(now);
            entity.setSyncedBy(user.getName());
            entity.setUpdatedAt(now);
            entity.setUpdatedBy(user.getName());
            if (entity.getId() == null) {
                mapper.insert(entity);
            } else {
                mapper.updateById(entity);
            }
            result.add(toResp(entity, false));
        }
        return result;
    }

    @Override
    public List<DatasourceTableSchemaResp> listSynced(Long databaseId, User user) {
        if (databaseId == null) {
            throw new InvalidArgumentException("数据源ID不能为空");
        }
        requireReadPermission(databaseId, user);
        return listScoped(Collections.singleton(databaseId), databaseId, null);
    }

    @Override
    public DatasourceTableSchemaResp detail(Long id, User user) {
        if (id == null) {
            throw new InvalidArgumentException("表结构ID不能为空");
        }
        DatasourceTableSchemaDO entity = mapper.selectById(id);
        if (entity == null) {
            throw new InvalidArgumentException("已同步表结构不存在: " + id);
        }
        requireReadPermission(entity.getDatabaseId(), user);
        return toResp(entity, true);
    }

    @Override
    public void delete(Long id, User user) {
        if (id == null) {
            throw new InvalidArgumentException("表结构ID不能为空");
        }
        DatasourceTableSchemaDO entity = mapper.selectById(id);
        if (entity == null) {
            return;
        }
        datasourceMetadataService.checkEditPermission(entity.getDatabaseId(), user);
        mapper.deleteById(id);
    }

    @Override
    public List<DatasourceTableSchemaResp> listScoped(Set<Long> databaseIds, Long databaseId,
            String keyword) {
        if (databaseIds == null || databaseIds.isEmpty()) {
            return new ArrayList<>();
        }
        QueryWrapper<DatasourceTableSchemaDO> wrapper =
                new QueryWrapper<DatasourceTableSchemaDO>().in("database_id", databaseIds);
        if (databaseId != null) {
            if (!databaseIds.contains(databaseId)) {
                return new ArrayList<>();
            }
            wrapper.eq("database_id", databaseId);
        }
        wrapper.orderByAsc("database_id", "db_name", "table_name");
        List<DatasourceTableSchemaResp> result = new ArrayList<>();
        for (DatasourceTableSchemaDO entity : mapper.selectList(wrapper)) {
            if (StringUtils.isNotBlank(keyword) && !matches(entity, keyword.trim())) {
                continue;
            }
            result.add(toResp(entity, false));
        }
        return result;
    }

    @Override
    public DatasourceTableSchemaResp findScoped(Set<Long> databaseIds, Long databaseId, String db,
            String table) {
        if (databaseIds == null || databaseIds.isEmpty() || databaseId == null
                || !databaseIds.contains(databaseId)) {
            return null;
        }
        if (StringUtils.isBlank(db) || StringUtils.isBlank(table)) {
            return null;
        }
        DatasourceTableSchemaDO entity = findByKey(databaseId, "", db.trim(), table.trim());
        if (entity == null) {
            entity = findAnyCatalog(databaseId, db.trim(), table.trim());
        }
        return entity == null ? null : toResp(entity, true);
    }

    private void requireReadPermission(Long databaseId, User user) {
        boolean allowed = databaseService.getDatabaseList(user).stream()
                .anyMatch(database -> Objects.equals(database.getId(), databaseId)
                        && database.isHasUsePermission());
        if (!allowed) {
            throw new InvalidPermissionException("无权限访问数据源: " + databaseId);
        }
    }

    private DatasourceTableSchemaDO findAnyCatalog(Long databaseId, String db, String table) {
        List<DatasourceTableSchemaDO> matched =
                mapper.selectList(new QueryWrapper<DatasourceTableSchemaDO>()
                        .eq("database_id", databaseId).eq("db_name", db).eq("table_name", table));
        return matched.isEmpty() ? null : matched.get(0);
    }

    private DatasourceTableSchemaDO findByKey(Long databaseId, String catalog, String db,
            String table) {
        return mapper.selectOne(new QueryWrapper<DatasourceTableSchemaDO>()
                .eq("database_id", databaseId).eq("catalog_name", normalize(catalog))
                .eq("db_name", db).eq("table_name", table));
    }

    private boolean matches(DatasourceTableSchemaDO entity, String keyword) {
        String lower = keyword.toLowerCase();
        return contains(entity.getTableName(), lower) || contains(entity.getDbName(), lower)
                || contains(entity.getCatalogName(), lower);
    }

    private boolean contains(String value, String lowerKeyword) {
        return value != null && value.toLowerCase().contains(lowerKeyword);
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private List<TableColumnSchema> convertColumns(List<DBColumn> columns) {
        List<TableColumnSchema> result = new ArrayList<>();
        for (DBColumn column : columns) {
            TableColumnSchema item = new TableColumnSchema();
            item.setColumnName(column.getColumnName());
            item.setDataType(column.getDataType());
            item.setComment(column.getComment());
            item.setFieldType(column.getFieldType() == null ? null : column.getFieldType().name());
            result.add(item);
        }
        return result;
    }

    private DatasourceTableSchemaResp toResp(DatasourceTableSchemaDO entity, boolean withColumns) {
        DatasourceTableSchemaResp resp = new DatasourceTableSchemaResp();
        resp.setId(entity.getId());
        resp.setDatabaseId(entity.getDatabaseId());
        resp.setDatabaseName(resolveDatabaseName(entity.getDatabaseId()));
        resp.setCatalog(entity.getCatalogName());
        resp.setDb(entity.getDbName());
        resp.setTableName(entity.getTableName());
        resp.setColumnCount(entity.getColumnCount());
        resp.setSyncedAt(entity.getSyncedAt());
        resp.setSyncedBy(entity.getSyncedBy());
        if (withColumns && StringUtils.isNotBlank(entity.getColumnDefs())) {
            try {
                List<TableColumnSchema> columns =
                        JSON.parseArray(entity.getColumnDefs(), TableColumnSchema.class);
                resp.setColumns(columns == null ? new ArrayList<>() : columns);
            } catch (Exception e) {
                log.warn("failed to parse column defs of table schema {}", entity.getId(), e);
            }
        }
        return resp;
    }

    private String resolveDatabaseName(Long databaseId) {
        try {
            DatabaseResp database = databaseService.getDatabase(databaseId);
            return database == null ? null : database.getName();
        } catch (Exception e) {
            return null;
        }
    }
}
