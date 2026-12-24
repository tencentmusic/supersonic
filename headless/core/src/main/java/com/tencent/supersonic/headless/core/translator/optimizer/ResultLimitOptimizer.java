package com.tencent.supersonic.headless.core.translator.optimizer;

import com.tencent.supersonic.common.jsqlparser.SqlSelectHelper;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.SemanticSchemaResp;
import com.tencent.supersonic.headless.core.adaptor.db.DbAdaptor;
import com.tencent.supersonic.headless.core.adaptor.db.DbAdaptorFactory;
import com.tencent.supersonic.headless.core.pojo.QueryStatement;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Slf4j
@Component("ResultLimitOptimizer")
public class ResultLimitOptimizer implements QueryOptimizer {

    @Override
    public boolean accept(QueryStatement queryStatement) {
        return Objects.nonNull(queryStatement.getLimit()) && queryStatement.getLimit() > 0
                && !SqlSelectHelper.hasLimit(queryStatement.getSql());
    }

    @Override
    public void rewrite(QueryStatement queryStatement) {
        DbAdaptor engineAdaptor = getEngineAdaptor(queryStatement);
        if (Objects.nonNull(engineAdaptor)) {
            // dialect-aware cap (e.g. Oracle has no MySQL-style LIMIT)
            queryStatement.setSql(
                    engineAdaptor.appendLimit(queryStatement.getSql(), queryStatement.getLimit()));
        } else {
            queryStatement.setSql(queryStatement.getSql() + " LIMIT " + queryStatement.getLimit());
        }
    }

    private DbAdaptor getEngineAdaptor(QueryStatement queryStatement) {
        SemanticSchemaResp semanticSchemaResp = queryStatement.getSemanticSchema();
        if (Objects.isNull(semanticSchemaResp)
                || Objects.isNull(semanticSchemaResp.getDatabaseResp())) {
            return null;
        }
        DatabaseResp database = semanticSchemaResp.getDatabaseResp();
        if (StringUtils.isBlank(database.getType())) {
            return null;
        }
        return DbAdaptorFactory.getEngineAdaptor(database.getType());
    }
}
