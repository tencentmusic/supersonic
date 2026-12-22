package com.tencent.supersonic.headless.core.adaptor.db;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 库/catalog/schema 列表的系统库过滤口径，对齐数据库客户端（dbx 等）惯例：
 * 系统库/模板库/系统 schema 不出现在可同步、可选库的列表里。
 * 过滤只按名称比对（忽略大小写），业务库一律保留（如 postgres、toistai）。
 */
public final class SystemDbFilter {

    /** MySQL 系统库 */
    private static final Set<String> MYSQL_SYSTEM_DBS =
            Set.of("information_schema", "mysql", "performance_schema", "sys");

    /** PostgreSQL schema 级系统 schema 与标准模板库（datistemplate=true 的标准命名兜底） */
    private static final Set<String> POSTGRESQL_SYSTEM_NAMES = Set.of("pg_catalog",
            "information_schema", "template0", "template1");

    /** H2 系统 schema */
    private static final Set<String> H2_SYSTEM_SCHEMAS = Set.of("information_schema");

    private SystemDbFilter() {
    }

    /** MySQL 库列表过滤 */
    public static List<String> filterMysql(List<String> dbs) {
        return exclude(dbs, MYSQL_SYSTEM_DBS);
    }

    /** PostgreSQL 库/schema 列表过滤，仅按名称兜底 */
    public static List<String> filterPostgres(List<String> dbs) {
        return filterPostgres(dbs, Set.of());
    }

    /**
     * PostgreSQL 库/schema 列表过滤。extraTemplates 为运行时按 datistemplate=true
     * 查询到的模板库名，覆盖标准命名之外的自定义模板库。
     */
    public static List<String> filterPostgres(List<String> dbs, Set<String> extraTemplates) {
        Set<String> excluded = new HashSet<>(POSTGRESQL_SYSTEM_NAMES);
        if (extraTemplates != null) {
            excluded.addAll(extraTemplates);
        }
        return exclude(dbs, excluded);
    }

    /** H2 schema 列表过滤 */
    public static List<String> filterH2(List<String> schemas) {
        return exclude(schemas, H2_SYSTEM_SCHEMAS);
    }

    private static List<String> exclude(List<String> names, Set<String> excluded) {
        List<String> result = new ArrayList<>();
        if (names == null || names.isEmpty()) {
            return result;
        }
        for (String name : names) {
            if (name == null || isExcluded(name, excluded)) {
                continue;
            }
            result.add(name);
        }
        return result;
    }

    private static boolean isExcluded(String name, Set<String> excluded) {
        return excluded.contains(name.trim().toLowerCase(Locale.ROOT));
    }
}
