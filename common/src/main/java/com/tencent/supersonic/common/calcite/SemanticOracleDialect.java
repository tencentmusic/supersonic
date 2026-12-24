package com.tencent.supersonic.common.calcite;

import org.apache.calcite.sql.SqlDialect;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlWriter;
import org.checkerframework.checker.nullness.qual.Nullable;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Semantic dialect for Oracle. Oracle has no MySQL-style LIMIT, so the OFFSET/FETCH clause is
 * unparsed in the LIMIT form shared by the other semantic dialects here; the final SQL is converted
 * to ROWNUM / ROW_NUMBER() pagination (compatible with Oracle 11g and later, and free of
 * NLS-dependent implicit date conversions) by OracleSqlRewriteUtil before execution.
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
        // Never emit ANSI "OFFSET n ROWS FETCH NEXT/FIRST m ROWS ONLY": older Oracle releases do
        // not support it. Emit the dialect-neutral LIMIT form; OracleAdaptor.rewriteSql (via
        // OracleSqlRewriteUtil) converts it to ROWNUM / ROW_NUMBER() before execution.
        unparseFetchUsingAnsi(writer, offset, fetch);
    }
}
