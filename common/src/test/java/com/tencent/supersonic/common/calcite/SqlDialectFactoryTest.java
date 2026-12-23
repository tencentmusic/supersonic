package com.tencent.supersonic.common.calcite;

import com.tencent.supersonic.common.pojo.enums.EngineType;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.pretty.SqlPrettyWriter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlDialectFactoryTest {

    private String toSql(EngineType engineType, String sql) throws Exception {
        SqlParser.Config parserConfig = Configuration.getParserConfig(engineType);
        SqlNode sqlNode = SqlParser.create(sql, parserConfig).parseQuery();
        SqlPrettyWriter writer = new SqlPrettyWriter(Configuration.getSqlWriterConfig(engineType));
        writer.setNeedWhitespace(false);
        sqlNode.unparse(writer, 0, 0);
        return writer.toString();
    }

    @Test
    void oracleDialectShouldBeSemanticOracleDialect() {
        assertTrue(
                SqlDialectFactory.getSqlDialect(EngineType.ORACLE) instanceof SemanticOracleDialect);
    }

    @Test
    void oracleGeneratedSqlShouldNotContainBacktickOrLimit() throws Exception {
        String sql = toSql(EngineType.ORACLE,
                "SELECT field_a, COUNT(1) AS impressions FROM t_1 WHERE field_a = 'x' "
                        + "GROUP BY field_a ORDER BY impressions DESC LIMIT 10");
        assertFalse(sql.contains("`"), "Oracle SQL must not contain backticks: " + sql);
        assertFalse(sql.toUpperCase().contains("LIMIT"),
                "Oracle SQL must not use LIMIT: " + sql);
        assertTrue(sql.toUpperCase().contains("FETCH"), sql);
        assertTrue(sql.toUpperCase().contains("ROWS ONLY"), sql);
    }

    @Test
    void oracleGeneratedSqlShouldKeepPlainIdentifiersUnquoted() throws Exception {
        String sql = toSql(EngineType.ORACLE,
                "SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a");
        assertTrue(sql.contains("SELECT field_a, COUNT(1)"), sql);
        assertTrue(sql.contains("t_1"), sql);
    }

    @Test
    void oracleGeneratedSqlShouldNotContainBacktick() throws Exception {
        String sql = toSql(EngineType.ORACLE,
                "SELECT field_a FROM t_1 WHERE field_a = 'x'");
        assertFalse(sql.contains("`"), sql);
    }

    @Test
    void mysqlGeneratedSqlUnchanged() throws Exception {
        String sql = toSql(EngineType.MYSQL,
                "SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a LIMIT 10");
        assertTrue(sql.toUpperCase().contains("LIMIT 10"), sql);
        assertFalse(sql.contains("\""), sql);
    }
}
