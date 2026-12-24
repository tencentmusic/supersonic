package com.tencent.supersonic.common.calcite;

import com.tencent.supersonic.common.jsqlparser.OracleSqlRewriteUtil;
import com.tencent.supersonic.common.pojo.enums.EngineType;
import org.apache.calcite.sql.SqlBasicCall;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.fun.SqlStdOperatorTable;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.parser.SqlParserPos;
import org.apache.calcite.sql.pretty.SqlPrettyWriter;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        assertTrue(SqlDialectFactory
                .getSqlDialect(EngineType.ORACLE) instanceof SemanticOracleDialect);
    }

    @Test
    void oracleGeneratedSqlShouldNotContainBacktickOrLimit() throws Exception {
        String sql = toSql(EngineType.ORACLE,
                "SELECT field_a, COUNT(1) AS impressions FROM t_1 WHERE field_a = 'x' "
                        + "GROUP BY field_a ORDER BY impressions DESC LIMIT 10");
        assertFalse(sql.contains("`"), "Oracle SQL must not contain backticks: " + sql);
        // the dialect layer emits the LIMIT form (older Oracle releases have no ANSI OFFSET/FETCH);
        // after the Oracle row-cap rewrite the SQL must use ROWNUM only
        String rewritten = OracleSqlRewriteUtil.rewriteRowLimit(sql, 0);
        String upper = rewritten.toUpperCase();
        assertFalse(upper.contains("LIMIT"), rewritten);
        assertFalse(upper.contains("FETCH"), rewritten);
        assertFalse(upper.contains("OFFSET"), rewritten);
        assertTrue(upper.contains("ROWNUM <= 10"), rewritten);
    }

    @Test
    void oracleGeneratedSqlShouldKeepPlainIdentifiersUnquoted() throws Exception {
        String sql = toSql(EngineType.ORACLE, "SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a");
        assertTrue(sql.contains("SELECT field_a, COUNT(1)"), sql);
        assertTrue(sql.contains("t_1"), sql);
    }

    @Test
    void oracleGeneratedSqlShouldNotContainBacktick() throws Exception {
        String sql = toSql(EngineType.ORACLE, "SELECT field_a FROM t_1 WHERE field_a = 'x'");
        assertFalse(sql.contains("`"), sql);
    }

    private String unparseNode(EngineType engineType, SqlNode node) {
        SqlPrettyWriter writer = new SqlPrettyWriter(Configuration.getSqlWriterConfig(engineType));
        writer.setNeedWhitespace(false);
        node.unparse(writer, 0, 0);
        return writer.toString();
    }

    private String renderIdentifier(EngineType engineType, String name) {
        SqlPrettyWriter writer = new SqlPrettyWriter(Configuration.getSqlWriterConfig(engineType));
        writer.setNeedWhitespace(false);
        writer.identifier(name, false);
        return writer.toString();
    }

    private String renderAlias(EngineType engineType, String alias) {
        SqlParserPos pos = SqlParserPos.ZERO;
        SqlBasicCall aliased = new SqlBasicCall(
                SqlStdOperatorTable.AS, new java.util.ArrayList<>(java.util.Arrays
                        .asList(new SqlIdentifier("field_a", pos), new SqlIdentifier(alias, pos))),
                pos, null);
        return unparseNode(engineType, aliased);
    }

    @Test
    void oracleShouldQuoteReservedWordIdentifiersWithDoubleQuote() {
        assertEquals("\"order\"", renderIdentifier(EngineType.ORACLE, "order"));
        assertEquals("\"level\"", renderIdentifier(EngineType.ORACLE, "level"));
    }

    @Test
    void oracleShouldKeepPlainIdentifiersUnquoted() {
        assertEquals("field_a", renderIdentifier(EngineType.ORACLE, "field_a"));
        assertEquals("t_1", renderIdentifier(EngineType.ORACLE, "t_1"));
    }

    @Test
    void mysqlShouldQuoteReservedWordIdentifiersWithBacktick() {
        assertEquals("`order`", renderIdentifier(EngineType.MYSQL, "order"));
        assertEquals("`key`", renderIdentifier(EngineType.MYSQL, "key"));
        assertEquals("field_a", renderIdentifier(EngineType.MYSQL, "field_a"));
    }

    @Test
    void oracleShouldQuoteReservedWordAlias() {
        assertTrue(renderAlias(EngineType.ORACLE, "level").contains("\"level\""),
                renderAlias(EngineType.ORACLE, "level"));
        assertFalse(renderAlias(EngineType.ORACLE, "level").contains("`"),
                renderAlias(EngineType.ORACLE, "level"));
    }

    @Test
    void mysqlShouldQuoteReservedWordAlias() {
        assertTrue(renderAlias(EngineType.MYSQL, "key").contains("`key`"),
                renderAlias(EngineType.MYSQL, "key"));
    }
}
