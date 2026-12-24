package com.tencent.supersonic.headless.api.pojo.request;

import com.tencent.supersonic.headless.api.pojo.SqlVariable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

@Data
public class SqlExecuteReq {
    public static final String LIMIT_WRAPPER = " SELECT * FROM ( %s ) a LIMIT %d ";

    @NotNull(message = "databaseId can not be null")
    private Long id;

    @NotBlank(message = "sql can not be blank")
    private String sql;

    private List<SqlVariable> sqlVariables;

    private Integer limit = 1000;

    /**
     * Returns the cleaned raw SQL: leading/trailing newlines and trailing semicolon removed. The
     * row-count cap is applied by the caller via DbAdaptor.wrapLimit, which is dialect-aware (e.g.
     * Oracle has no MySQL-style LIMIT).
     */
    public String getSql() {
        if (StringUtils.isNotBlank(sql)) {
            sql = sql.replaceAll("^[\\n]+|[\\n]+$", "");
            sql = StringUtils.removeEnd(sql, ";");
        }

        return sql;
    }
}
