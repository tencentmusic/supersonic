package com.tencent.supersonic.headless.core.adaptor.db;

import com.tencent.supersonic.common.jsqlparser.OracleSqlRewriteUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

/**
 * Oracle dialect adaptor. SQL generated elsewhere may still carry MySQL-style backtick-quoted
 * identifiers (Oracle only accepts double quotes); replace them as a safety net. Row caps and
 * existing LIMIT / OFFSET / FETCH clauses are converted to ROWNUM / ROW_NUMBER() pagination
 * (compatible with Oracle 11g and later), and date-shaped string literals in comparisons are
 * rewritten to explicit TO_DATE / TO_TIMESTAMP so they no longer depend on the session's
 * NLS_DATE_FORMAT (ORA-01861).
 */
@Slf4j
public class OracleAdaptor extends DefaultDbAdaptor {

    private String normalize(String sql) {
        return sql == null ? null : sql.replace("`", "\"");
    }

    @Override
    public String rewriteSql(String sql) {
        // cap <= 0: only normalize an existing top-level LIMIT/OFFSET/FETCH, do not add one
        String normalized = normalize(sql);
        if (StringUtils.isBlank(normalized)) {
            return normalized;
        }
        return OracleSqlRewriteUtil
                .rewriteRowLimit(OracleSqlRewriteUtil.rewriteDateLiterals(normalized), 0);
    }

    @Override
    public String wrapLimit(String sql, long limit) {
        return capRows(normalize(sql), limit);
    }

    @Override
    public String appendLimit(String sql, long limit) {
        return capRows(normalize(sql), limit);
    }

    private String capRows(String sql, long cap) {
        if (StringUtils.isBlank(sql)) {
            return sql;
        }
        return OracleSqlRewriteUtil.rewriteRowLimit(OracleSqlRewriteUtil.rewriteDateLiterals(sql),
                cap);
    }
}
