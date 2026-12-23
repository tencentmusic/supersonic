package com.tencent.supersonic.headless.core.adaptor.db;

/**
 * Oracle dialect adaptor. SQL generated elsewhere may still carry MySQL-style backtick-quoted
 * identifiers (Oracle only accepts double quotes); replace them as a safety net.
 */
public class OracleAdaptor extends DefaultDbAdaptor {

    @Override
    public String rewriteSql(String sql) {
        return sql.replace("`", "\"");
    }
}
