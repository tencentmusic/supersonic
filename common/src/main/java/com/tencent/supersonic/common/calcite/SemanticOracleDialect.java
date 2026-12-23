package com.tencent.supersonic.common.calcite;

import org.apache.calcite.sql.SqlDialect;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlWriter;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Semantic dialect for Oracle. Oracle does not support MySQL-style "LIMIT"; pagination must be
 * emitted as ANSI "OFFSET n ROWS FETCH NEXT m ROWS ONLY" (Oracle 12c+).
 */
public class SemanticOracleDialect extends SemanticSqlDialect {

    /** Reserved by Oracle but not by Calcite's parser, so the parse probe alone misses them. */
    private static final Set<String> ORACLE_RESERVED =
            new HashSet<>(Arrays.asList("LEVEL", "COMMENT", "SHARE", "MAXEXTENTS", "UPDATE"));

    public SemanticOracleDialect(Context context) {
        super(context);
    }

    @Override
    protected boolean identifierNeedsQuote(String name) {
        return DialectIdentifierQuoting.identifierNeedsQuoting(name, ORACLE_RESERVED);
    }

    @Override
    public void unparseOffsetFetch(SqlWriter writer, @Nullable SqlNode offset,
            @Nullable SqlNode fetch) {
        SqlDialect.unparseFetchUsingAnsi(writer, offset, fetch);
    }
}
