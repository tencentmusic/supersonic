package com.tencent.supersonic.headless.core.adaptor.db;

import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.Select;
import org.apache.commons.lang3.StringUtils;

/**
 * Oracle dialect adaptor. SQL generated elsewhere may still carry MySQL-style backtick-quoted
 * identifiers (Oracle only accepts double quotes); replace them as a safety net. Oracle also has no
 * MySQL-style LIMIT syntax (ORA-00933), so MySQL-style row caps in the final SQL are rewritten to
 * an ANSI "OFFSET n ROWS FETCH FIRST m ROWS ONLY" clause (Oracle 12c+).
 */
@Slf4j
public class OracleAdaptor extends DefaultDbAdaptor {

    private String normalize(String sql) {
        return sql == null ? null : sql.replace("`", "\"");
    }

    @Override
    public String rewriteSql(String sql) {
        // cap <= 0: only convert an existing top-level LIMIT, do not add one
        return capRows(normalize(sql), 0);
    }

    @Override
    public String wrapLimit(String sql, long limit) {
        return capRows(normalize(sql), limit);
    }

    @Override
    public String appendLimit(String sql, long limit) {
        return capRows(normalize(sql), limit);
    }

    /**
     * Caps the result rows of a SELECT (WITH queries included) without emitting Oracle-invalid
     * MySQL-style LIMIT: a top-level LIMIT/OFFSET, if any, is stripped (the effective row count is
     * the smaller of the existing LIMIT and cap when cap > 0) and an ANSI "OFFSET n ROWS FETCH
     * FIRST m ROWS ONLY" clause is appended. Falls back to the raw SQL when the statement cannot be
     * parsed.
     */
    private String capRows(String sql, long cap) {
        if (cap < 0 || StringUtils.isBlank(sql)) {
            return sql;
        }
        String trimmed = StringUtils.removeEnd(sql.trim(), ";");
        try {
            Statement stmt = CCJSqlParserUtil.parse(trimmed);
            if (!(stmt instanceof Select)) {
                return sql;
            }
            Select select =
                    stmt instanceof ParenthesedSelect ? ((ParenthesedSelect) stmt).getSelect()
                            : (Select) stmt;
            if (select.getFetch() != null) {
                // already capped with FETCH FIRST n ROWS ONLY
                return select.toString();
            }
            Limit limitClause = select.getLimit();
            if (limitClause == null && cap <= 0) {
                return sql;
            }
            long rowCount = cap;
            if (limitClause != null && limitClause.getRowCount() instanceof LongValue) {
                long existing = ((LongValue) limitClause.getRowCount()).getValue();
                rowCount = cap > 0 ? Math.min(cap, existing) : existing;
            }
            long offsetValue = 0;
            if (limitClause != null && limitClause.getOffset() instanceof LongValue) {
                offsetValue = ((LongValue) limitClause.getOffset()).getValue();
            } else if (select.getOffset() != null
                    && select.getOffset().getOffset() instanceof LongValue) {
                offsetValue = ((LongValue) select.getOffset().getOffset()).getValue();
            }
            // strip the MySQL-style clause and rebuild it as an ANSI one
            select.setLimit(null);
            select.setOffset(null);
            StringBuilder capped = new StringBuilder(select.toString());
            if (offsetValue > 0) {
                capped.append(" OFFSET ").append(offsetValue).append(" ROWS");
            }
            capped.append(" FETCH FIRST ").append(rowCount).append(" ROWS ONLY");
            return capped.toString();
        } catch (Exception e) {
            log.warn("failed to cap rows for Oracle, keep the original SQL: {}", sql, e);
            return sql;
        }
    }
}
