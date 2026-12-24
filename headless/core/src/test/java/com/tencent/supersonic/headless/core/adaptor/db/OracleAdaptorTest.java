package com.tencent.supersonic.headless.core.adaptor.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OracleAdaptorTest {

    private final OracleAdaptor adaptor = new OracleAdaptor();

    @Test
    void rewriteSqlShouldReplaceBackticksWithDoubleQuotes() {
        String sql = "SELECT `field_a`, COUNT(1) FROM `t_1` GROUP BY `field_a`";
        assertEquals("SELECT \"field_a\", COUNT(1) FROM \"t_1\" GROUP BY \"field_a\"",
                adaptor.rewriteSql(sql));
    }

    @Test
    void rewriteSqlShouldLeaveDoubleQuotedSqlUnchanged() {
        String sql = "SELECT \"field_a\" FROM t_1";
        assertEquals(sql, adaptor.rewriteSql(sql));
    }

    @Test
    void rewriteSqlShouldConvertTopLevelLimitToFetchFirst() {
        String sql = "SELECT field_a FROM t_1 WHERE field_a = 'x' LIMIT 1000";
        String rewritten = adaptor.rewriteSql(sql);
        assertFalse(rewritten.toUpperCase().contains("LIMIT"), rewritten);
        assertTrue(rewritten.endsWith("FETCH FIRST 1000 ROWS ONLY"), rewritten);
        assertTrue(rewritten.contains("WHERE field_a = 'x'"), rewritten);
    }

    @Test
    void rewriteSqlShouldKeepOrderingBeforeFetchFirst() {
        String sql = "SELECT field_a FROM t_1 ORDER BY field_a DESC LIMIT 10";
        String rewritten = adaptor.rewriteSql(sql);
        assertEquals("SELECT field_a FROM t_1 ORDER BY field_a DESC FETCH FIRST 10 ROWS ONLY",
                rewritten);
    }

    @Test
    void rewriteSqlShouldConvertLimitWithZeroOffset() {
        String sql = "SELECT field_a FROM t_1 LIMIT 10 OFFSET 0";
        String rewritten = adaptor.rewriteSql(sql);
        assertEquals("SELECT field_a FROM t_1 FETCH FIRST 10 ROWS ONLY", rewritten);
    }

    @Test
    void rewriteSqlShouldConvertLimitWithOffsetToAnsiOffset() {
        String sql = "SELECT field_a FROM t_1 LIMIT 10 OFFSET 5";
        String rewritten = adaptor.rewriteSql(sql);
        assertEquals("SELECT field_a FROM t_1 OFFSET 5 ROWS FETCH FIRST 10 ROWS ONLY", rewritten);
    }

    @Test
    void rewriteSqlShouldHandleWithQueries() {
        String sql = "WITH t AS (SELECT field_a FROM t_1) SELECT field_a FROM t LIMIT 1000";
        String rewritten = adaptor.rewriteSql(sql);
        assertFalse(rewritten.toUpperCase().contains("LIMIT"), rewritten);
        assertTrue(rewritten.endsWith("FETCH FIRST 1000 ROWS ONLY"), rewritten);
        assertTrue(rewritten.toUpperCase().contains("WITH"), rewritten);
    }

    @Test
    void rewriteSqlShouldLeaveSqlWithoutLimitUnchanged() {
        String sql = "SELECT field_a FROM t_1 WHERE field_a = 'x'";
        assertEquals(sql, adaptor.rewriteSql(sql));
    }

    /** chain 1: DatabaseServiceImpl.executeSql(SqlExecuteReq) wraps the raw SQL with a cap. */
    @Test
    void wrapLimitShouldCapArbitrarySqlWithFetchFirst() {
        assertEquals("SELECT field_a FROM t_1 FETCH FIRST 1000 ROWS ONLY",
                adaptor.wrapLimit("SELECT field_a FROM t_1", 1000));
        // a top-level LIMIT already present in the wrapped SQL is stripped and merged
        assertEquals("SELECT field_a FROM t_1 FETCH FIRST 500 ROWS ONLY",
                adaptor.wrapLimit("SELECT field_a FROM t_1 LIMIT 500", 1000));
        // the injected cap wins over a larger inner LIMIT
        assertEquals("SELECT field_a FROM t_1 FETCH FIRST 1000 ROWS ONLY",
                adaptor.wrapLimit("SELECT field_a FROM t_1 LIMIT 5000", 1000));
        // the SQL inside the wrapper carries backticks generated elsewhere
        assertEquals("SELECT \"field_a\" FROM \"t_1\" FETCH FIRST 1000 ROWS ONLY",
                adaptor.wrapLimit("SELECT `field_a` FROM `t_1`", 1000));
    }

    /** chain 2: DatabaseServiceImpl.getColumns(id, sql) wraps with a row cap of 1. */
    @Test
    void wrapLimitShouldCapToOneRowForColumnPreview() {
        assertEquals("SELECT field_a FROM t_1 FETCH FIRST 1 ROWS ONLY",
                adaptor.wrapLimit("SELECT field_a FROM t_1", 1));
    }

    /** chain 3: ResultLimitOptimizer appends the cap to a SQL without top-level LIMIT. */
    @Test
    void appendLimitShouldAppendFetchFirst() {
        assertEquals(
                "SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a ORDER BY field_a DESC "
                        + "FETCH FIRST 1000 ROWS ONLY",
                adaptor.appendLimit("SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a "
                        + "ORDER BY field_a DESC", 1000));
        assertEquals(
                "WITH t AS (SELECT field_a FROM t_1) SELECT field_a FROM t "
                        + "FETCH FIRST 1000 ROWS ONLY",
                adaptor.appendLimit("WITH t AS (SELECT field_a FROM t_1) SELECT field_a FROM t",
                        1000));
    }

    @Test
    void wrapLimitShouldNotDoubleWrapFetchFirst() {
        String sql = "SELECT field_a FROM t_1 FETCH FIRST 500 ROWS ONLY";
        assertEquals(sql, adaptor.wrapLimit(sql, 1000));
    }

    @Test
    void wrapLimitShouldFallBackToRawSqlWhenUnparsable() {
        String sql = "not a valid sql statement !!!";
        assertEquals(sql, adaptor.wrapLimit(sql, 1000));
    }

    @Test
    void wrapLimitShouldReturnRawSqlForNonPositiveCap() {
        String sql = "SELECT field_a FROM t_1";
        assertEquals(sql, adaptor.wrapLimit(sql, 0));
    }
}
