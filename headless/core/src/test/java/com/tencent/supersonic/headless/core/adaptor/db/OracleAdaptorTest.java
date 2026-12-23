package com.tencent.supersonic.headless.core.adaptor.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
