package com.tencent.supersonic.common.jsqlparser;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OracleSqlRewriteUtilTest {

    private static String upper(String sql) {
        return sql.toUpperCase();
    }

    // ---------- rewriteRowLimit ----------

    @Test
    void limitShouldBecomeRownumTopN() {
        String rewritten = OracleSqlRewriteUtil
                .rewriteRowLimit("SELECT field_a FROM t_1 WHERE field_a = 'x' LIMIT 1000", 0);
        assertFalse(upper(rewritten).contains("LIMIT"), rewritten);
        assertTrue(upper(rewritten).contains("ROWNUM <= 1000"), rewritten);
        assertTrue(rewritten.startsWith("SELECT * FROM ("), rewritten);
        assertTrue(rewritten.contains("SELECT field_a FROM t_1"), rewritten);
    }

    /** PR #67 regression: an existing LIMIT 100 is kept, not upgraded to FETCH FIRST. */
    @Test
    void limit100StaysRownum100() {
        String rewritten = OracleSqlRewriteUtil
                .rewriteRowLimit("SELECT field_a FROM t_1 ORDER BY field_a DESC LIMIT 100", 0);
        String u = upper(rewritten);
        assertFalse(u.contains("LIMIT"), rewritten);
        assertFalse(u.contains("FETCH"), rewritten);
        assertFalse(u.contains("OFFSET"), rewritten);
        assertTrue(u.contains("ROWNUM <= 100"), rewritten);
        assertTrue(rewritten.contains("ORDER BY field_a DESC"), rewritten);
    }

    @Test
    void ansiOffsetFetchShouldBecomeRownum() {
        String rewritten = OracleSqlRewriteUtil.rewriteRowLimit(
                "SELECT field_a FROM t_1 OFFSET 0 ROWS FETCH FIRST 1000 ROWS ONLY", 0);
        String u = upper(rewritten);
        assertFalse(u.contains("FETCH"), rewritten);
        assertFalse(u.contains("OFFSET"), rewritten);
        assertTrue(u.contains("ROWNUM <= 1000"), rewritten);
    }

    @Test
    void ansiOffsetFetchWithOffsetShouldBecomeRowNumber() {
        String rewritten = OracleSqlRewriteUtil.rewriteRowLimit(
                "SELECT field_a FROM t_1 ORDER BY field_a OFFSET 20 ROWS FETCH NEXT 10 ROWS ONLY",
                0);
        String u = upper(rewritten);
        assertFalse(u.contains("FETCH"), rewritten);
        assertFalse(u.contains("OFFSET"), rewritten);
        assertTrue(rewritten.contains("ROW_NUMBER() OVER (ORDER BY field_a)"), rewritten);
        assertTrue(rewritten.contains("rn > 20"), rewritten);
        assertTrue(rewritten.contains("rn <= 30"), rewritten);
    }

    @Test
    void limitWithOffsetShouldBecomeRowNumber() {
        String rewritten = OracleSqlRewriteUtil.rewriteRowLimit(
                "SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a LIMIT 10 OFFSET 5", 0);
        String u = upper(rewritten);
        assertFalse(u.contains("LIMIT"), rewritten);
        assertFalse(u.contains("OFFSET"), rewritten);
        assertTrue(rewritten.contains("ROW_NUMBER()"), rewritten);
        assertTrue(rewritten.contains("rn > 5"), rewritten);
        assertTrue(rewritten.contains("rn <= 15"), rewritten);
        assertTrue(rewritten.contains("SELECT field_a, COUNT(1) FROM"), rewritten);
    }

    @Test
    void withQueriesShouldKeepWithAndAddRownum() {
        String rewritten = OracleSqlRewriteUtil.rewriteRowLimit(
                "WITH t AS (SELECT field_a FROM t_1) SELECT field_a FROM t LIMIT 1000", 0);
        String u = upper(rewritten);
        assertTrue(u.contains("WITH"), rewritten);
        assertFalse(u.contains("LIMIT"), rewritten);
        assertTrue(u.contains("ROWNUM <= 1000"), rewritten);
    }

    @Test
    void capShouldShrinkExistingLimit() {
        assertEquals("SELECT * FROM (SELECT field_a FROM t_1) WHERE ROWNUM <= 500",
                OracleSqlRewriteUtil.rewriteRowLimit("SELECT field_a FROM t_1 LIMIT 500", 1000));
    }

    @Test
    void capShouldAddRownumWhenNoLimitPresent() {
        assertEquals("SELECT * FROM (SELECT field_a FROM t_1) WHERE ROWNUM <= 1000",
                OracleSqlRewriteUtil.rewriteRowLimit("SELECT field_a FROM t_1", 1000));
    }

    @Test
    void existingRownumCapShouldNotGrowWithLargerCap() {
        String sql = "SELECT * FROM (SELECT field_a FROM t_1) WHERE ROWNUM <= 500";
        assertEquals(sql, OracleSqlRewriteUtil.rewriteRowLimit(sql, 1000));
        assertEquals("SELECT * FROM (SELECT field_a FROM t_1) WHERE ROWNUM <= 100",
                OracleSqlRewriteUtil.rewriteRowLimit(sql, 100));
    }

    @Test
    void noLimitAndNoCapShouldReturnSqlUnchanged() {
        String sql = "SELECT field_a FROM t_1 WHERE field_a = 'x'";
        assertEquals(sql, OracleSqlRewriteUtil.rewriteRowLimit(sql, 0));
    }

    @Test
    void unparsableSqlShouldFallBackToOriginal() {
        String sql = "not a valid sql statement !!!";
        assertEquals(sql, OracleSqlRewriteUtil.rewriteRowLimit(sql, 1000));
    }

    // ---------- rewriteDateLiterals ----------

    @Test
    void dateComparisonShouldUseToDate() {
        String rewritten = OracleSqlRewriteUtil
                .rewriteDateLiterals("SELECT COUNT(1) FROM t_1 WHERE CREATE_TIME >= '2026-12-01' "
                        + "AND CREATE_TIME <= '2026-12-24'");
        assertFalse(rewritten.contains(">= '2026-12-01'"), rewritten);
        assertTrue(rewritten.toUpperCase().contains("TO_DATE('2026-12-01', 'YYYY-MM-DD')"),
                rewritten);
        assertTrue(rewritten.toUpperCase().contains("TO_DATE('2026-12-24', 'YYYY-MM-DD')"),
                rewritten);
    }

    @Test
    void dateTimeComparisonShouldUseToTimestamp() {
        String rewritten = OracleSqlRewriteUtil.rewriteDateLiterals(
                "SELECT COUNT(1) FROM t_1 WHERE CREATE_TIME >= '2026-12-01 10:30:00'");
        assertTrue(rewritten.toUpperCase().contains("TO_TIMESTAMP"), rewritten);
        assertTrue(rewritten.toUpperCase().contains("'2026-12-01 10:30:00.000000'"), rewritten);
        assertTrue(rewritten.toUpperCase().contains("'YYYY-MM-DD HH24:MI:SS.FF6'"), rewritten);
    }

    @Test
    void equalityAndBetweenShouldBeRewritten() {
        String rewritten = OracleSqlRewriteUtil.rewriteDateLiterals(
                "SELECT * FROM t_1 WHERE d = '2026-12-01' AND d BETWEEN '2026-01-01' "
                        + "AND '2026-12-31'");
        assertTrue(rewritten.contains("BETWEEN TO_DATE"), rewritten);
        assertEquals(3, countOccurrences(upper(rewritten), "TO_DATE("), rewritten);
    }

    @Test
    void stringComparisonAgainstNonDateShapeShouldStayUnchanged() {
        String rewritten = OracleSqlRewriteUtil.rewriteDateLiterals(
                "SELECT * FROM t_1 WHERE name = 'hello world' AND status >= 'A'");
        assertFalse(upper(rewritten).contains("TO_DATE"), rewritten);
        assertFalse(upper(rewritten).contains("TO_TIMESTAMP"), rewritten);
        assertTrue(rewritten.contains("'hello world'"), rewritten);
    }

    @Test
    void dateRewriteShouldCoverSubqueries() {
        String rewritten = OracleSqlRewriteUtil
                .rewriteDateLiterals("WITH t AS (SELECT CREATE_TIME FROM MWEIS.MWEIS_CREDIT_APPLY) "
                        + "SELECT COUNT(1) FROM t WHERE CREATE_TIME >= '2026-12-01'");
        assertTrue(upper(rewritten).contains("TO_DATE('2026-12-01', 'YYYY-MM-DD')"), rewritten);
    }

    @Test
    void dateRewriteShouldFallBackToOriginalWhenUnparsable() {
        String sql = "not a valid sql statement !!!";
        assertEquals(sql, OracleSqlRewriteUtil.rewriteDateLiterals(sql));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
