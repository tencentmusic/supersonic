package com.tencent.supersonic.common.calcite;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Semantic dialect for MySQL. Plain identifiers stay unquoted; MySQL-reserved words are
 * backtick-quoted so generated SQL parses.
 */
public class SemanticMysqlDialect extends SemanticSqlDialect {

    /** Reserved by MySQL but not by Calcite's parser, so the parse probe alone misses them. */
    private static final Set<String> MYSQL_RESERVED =
            new HashSet<>(Arrays.asList("KEY", "RANGE", "ROWS", "STATUS", "TRUNCATE"));

    public SemanticMysqlDialect(Context context) {
        super(context);
    }

    @Override
    protected boolean identifierNeedsQuote(String name) {
        return DialectIdentifierQuoting.identifierNeedsQuoting(name, MYSQL_RESERVED);
    }
}
