package com.tencent.supersonic.headless.core.adaptor.db;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 系统库过滤口径单测：MySQL 四系统库、PG 模板库与系统 schema、postgres 保留 */
public class SystemDbFilterTest {

    @Test
    public void filterMysqlRemovesAllFourSystemDbs() {
        List<String> dbs = Arrays.asList("toistai", "information_schema", "toistai_test", "mysql",
                "performance_schema", "sys");
        assertEquals(Arrays.asList("toistai", "toistai_test"), SystemDbFilter.filterMysql(dbs));
    }

    @Test
    public void filterMysqlIsCaseInsensitiveAndKeepsOrder() {
        List<String> dbs =
                Arrays.asList("INFORMATION_SCHEMA", "Business", "SYS", "MySQL", "PERFORMANCE_SCHEMA");
        assertEquals(Collections.singletonList("Business"), SystemDbFilter.filterMysql(dbs));
    }

    @Test
    public void filterMysqlKeepsNamesContainingSystemWords() {
        // 前缀/包含系统库名称的业务库不能被误删
        List<String> dbs = Arrays.asList("mysql_backup", "syslog", "sys_data", "mysqlsys");
        assertEquals(dbs, SystemDbFilter.filterMysql(dbs));
    }

    @Test
    public void filterPostgresKeepsPostgresAndBusinessDbs() {
        List<String> schemas = Arrays.asList("pg_catalog", "public", "information_schema",
                "postgres", "template0", "template1", "supersonic_user");
        List<String> filtered = SystemDbFilter.filterPostgres(schemas);
        assertEquals(Arrays.asList("public", "postgres", "supersonic_user"), filtered);
        assertTrue(filtered.contains("postgres"), "postgres 不能被排除");
    }

    @Test
    public void filterPostgresDropsRuntimeTemplateDbs() {
        Set<String> templates = new HashSet<>(Arrays.asList("template0", "template1", "app_tpl"));
        List<String> dbs = Arrays.asList("postgres", "app_tpl", "supersonic_user");
        assertEquals(Arrays.asList("postgres", "supersonic_user"),
                SystemDbFilter.filterPostgres(dbs, templates));
    }

    @Test
    public void filterPostgresKeepsNamesContainingTemplateWord() {
        List<String> dbs = Arrays.asList("postgres", "template_data", "templates");
        assertEquals(dbs, SystemDbFilter.filterPostgres(dbs));
    }

    @Test
    public void filterH2RemovesInformationSchema() {
        List<String> schemas = new ArrayList<>(Arrays.asList("INFORMATION_SCHEMA", "PUBLIC", "DEMO"));
        assertEquals(Arrays.asList("PUBLIC", "DEMO"), SystemDbFilter.filterH2(schemas));
    }

    @Test
    public void filterHandlesNullAndEmptyAndNullEntries() {
        assertTrue(SystemDbFilter.filterMysql(null).isEmpty());
        assertTrue(SystemDbFilter.filterMysql(Collections.emptyList()).isEmpty());
        assertTrue(SystemDbFilter.filterPostgres(null).isEmpty());
        assertTrue(SystemDbFilter.filterH2(null).isEmpty());
        List<String> withNull = Arrays.asList("toistai", null, "sys");
        assertEquals(Collections.singletonList("toistai"), SystemDbFilter.filterMysql(withNull));
    }
}
