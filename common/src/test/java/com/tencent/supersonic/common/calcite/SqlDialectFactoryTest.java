package com.tencent.supersonic.common.calcite;

import com.tencent.supersonic.common.pojo.enums.EngineType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class SqlDialectFactoryTest {

    @Test
    public void testOracleDialectQuotesIdentifiersWithDoubleQuotes() {
        SemanticSqlDialect oracleDialect = SqlDialectFactory.getSqlDialect(EngineType.ORACLE);
        assertEquals("\"pv\"", oracleDialect.quoteIdentifier("pv"));
    }

    @Test
    public void testOracleDialectQuotesStringLiteralsWithSingleQuotes() {
        SemanticSqlDialect oracleDialect = SqlDialectFactory.getSqlDialect(EngineType.ORACLE);
        StringBuilder buf = new StringBuilder();
        oracleDialect.quoteStringLiteral(buf, null, "a'b");
        assertEquals("'a''b'", buf.toString());
    }
}
