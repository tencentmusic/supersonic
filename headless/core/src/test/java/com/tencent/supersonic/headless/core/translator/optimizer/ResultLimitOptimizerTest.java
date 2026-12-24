package com.tencent.supersonic.headless.core.translator.optimizer;

import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.SemanticSchemaResp;
import com.tencent.supersonic.headless.core.pojo.QueryStatement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultLimitOptimizerTest {

    private final ResultLimitOptimizer optimizer = new ResultLimitOptimizer();

    private QueryStatement buildStatement(String sql, String databaseType, Integer limit) {
        QueryStatement queryStatement = new QueryStatement();
        queryStatement.setSql(sql);
        queryStatement.setLimit(limit);
        if (databaseType != null) {
            DatabaseResp database = new DatabaseResp();
            database.setType(databaseType);
            SemanticSchemaResp semanticSchema = new SemanticSchemaResp();
            semanticSchema.setDatabaseResp(database);
            queryStatement.setSemanticSchema(semanticSchema);
        }
        return queryStatement;
    }

    @Test
    void oracleShouldAppendFetchFirstInsteadOfLimit() {
        QueryStatement queryStatement = buildStatement(
                "SELECT field_a, COUNT(1) FROM t_1 GROUP BY field_a", "ORACLE", 1000);
        assertTrue(optimizer.accept(queryStatement));
        optimizer.rewrite(queryStatement);
        assertFalse(queryStatement.getSql().toUpperCase().contains("LIMIT"),
                queryStatement.getSql());
        assertTrue(queryStatement.getSql().endsWith("FETCH FIRST 1000 ROWS ONLY"),
                queryStatement.getSql());
    }

    @Test
    void mysqlShouldKeepLimitAppend() {
        QueryStatement queryStatement =
                buildStatement("SELECT field_a FROM t_1 GROUP BY field_a", "MYSQL", 1000);
        assertTrue(optimizer.accept(queryStatement));
        optimizer.rewrite(queryStatement);
        assertEquals("SELECT field_a FROM t_1 GROUP BY field_a LIMIT 1000",
                queryStatement.getSql());
    }

    @Test
    void unknownDatabaseShouldKeepLimitAppend() {
        QueryStatement queryStatement = buildStatement("SELECT field_a FROM t_1", null, 1000);
        assertTrue(optimizer.accept(queryStatement));
        optimizer.rewrite(queryStatement);
        assertEquals("SELECT field_a FROM t_1 LIMIT 1000", queryStatement.getSql());
    }

    @Test
    void shouldNotTouchSqlWithExistingLimit() {
        QueryStatement queryStatement =
                buildStatement("SELECT field_a FROM t_1 LIMIT 10", "ORACLE", 1000);
        assertFalse(optimizer.accept(queryStatement));
    }

    @Test
    void shouldNotAcceptNonPositiveLimit() {
        QueryStatement queryStatement = buildStatement("SELECT field_a FROM t_1", "ORACLE", 0);
        assertFalse(optimizer.accept(queryStatement));
    }
}
