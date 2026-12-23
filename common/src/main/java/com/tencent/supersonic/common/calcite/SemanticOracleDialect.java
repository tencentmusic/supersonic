package com.tencent.supersonic.common.calcite;

import org.apache.calcite.sql.SqlDialect;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlWriter;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Semantic dialect for Oracle. Oracle does not support MySQL-style "LIMIT"; pagination must be
 * emitted as ANSI "OFFSET n ROWS FETCH NEXT m ROWS ONLY" (Oracle 12c+).
 */
public class SemanticOracleDialect extends SemanticSqlDialect {

    public SemanticOracleDialect(Context context) {
        super(context);
    }

    @Override
    public void unparseOffsetFetch(SqlWriter writer, @Nullable SqlNode offset,
            @Nullable SqlNode fetch) {
        SqlDialect.unparseFetchUsingAnsi(writer, offset, fetch);
    }
}
