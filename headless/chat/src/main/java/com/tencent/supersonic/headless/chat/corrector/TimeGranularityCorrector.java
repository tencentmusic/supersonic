package com.tencent.supersonic.headless.chat.corrector;

import com.tencent.supersonic.common.jsqlparser.SqlSelectHelper;
import com.tencent.supersonic.common.jsqlparser.SqlValidHelper;
import com.tencent.supersonic.common.pojo.enums.EngineType;
import com.tencent.supersonic.headless.api.pojo.DataSetSchema;
import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.CollectionUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Wrap grouping fields that reference a time dimension with a dialect-specific date truncation
 * expression, so that aggregation on a raw time/timestamp column groups by the granularity declared
 * on the dimension (dateFormat), e.g. by day, instead of by the raw column value (issue #25).
 *
 * <p>
 * Only dimensions of type {@code time}/{@code partition_time} that declare a dateFormat are
 * rewritten, and only the bare field occurrences in SELECT (outside aggregate functions), GROUP BY
 * and ORDER BY are wrapped, so the partition time filters in WHERE are kept untouched.
 */
@Slf4j
public class TimeGranularityCorrector extends BaseSemanticCorrector {

    private static final String MONTH_PATTERN = "yyyy-MM";

    @Override
    public void doCorrect(ChatQueryContext chatQueryContext, SemanticParseInfo semanticParseInfo) {
        String correctS2SQL = semanticParseInfo.getSqlInfo().getCorrectedS2SQL();
        if (StringUtils.isBlank(correctS2SQL) || SqlValidHelper.isComplexSQL(correctS2SQL)
                || !SqlSelectHelper.hasGroupBy(correctS2SQL)) {
            return;
        }
        Long dataSetId = semanticParseInfo.getDataSetId();
        DataSetSchema dataSetSchema =
                chatQueryContext.getSemanticSchema().getDataSetSchemaMap().get(dataSetId);
        if (Objects.isNull(dataSetSchema)) {
            return;
        }
        Map<String, Expression> fieldToTruncExpr =
                buildTimeTruncationMap(dataSetSchema, correctS2SQL);
        if (fieldToTruncExpr.isEmpty()) {
            return;
        }
        String wrappedSql = wrapTimeFields(correctS2SQL, fieldToTruncExpr);
        if (!StringUtils.equals(wrappedSql, correctS2SQL)) {
            log.info("TimeGranularityCorrector wrap time fields, before:{}, after:{}",
                    StringUtils.normalizeSpace(correctS2SQL),
                    StringUtils.normalizeSpace(wrappedSql));
            semanticParseInfo.getSqlInfo().setCorrectedS2SQL(wrappedSql);
        }
    }

    private Map<String, Expression> buildTimeTruncationMap(DataSetSchema dataSetSchema,
            String sql) {
        Set<String> queryFields = new HashSet<>(SqlSelectHelper.getAllSelectFields(sql));
        Map<String, Expression> fieldToTruncExpr = new HashMap<>();
        for (SchemaElement dimension : dataSetSchema.getDimensions()) {
            if (!isTimeDimension(dimension)) {
                continue;
            }
            String timeFormat = getTimeFormat(dimension);
            if (StringUtils.isBlank(timeFormat)) {
                continue;
            }
            for (String field : new String[] {dimension.getName(), dimension.getBizName()}) {
                if (StringUtils.isBlank(field) || !containsIgnoreCase(queryFields, field)
                        || fieldToTruncExpr.containsKey(field.toLowerCase())) {
                    continue;
                }
                String truncExpr =
                        getTruncationExpression(dataSetSchema.getDatabaseType(), timeFormat, field);
                if (StringUtils.isBlank(truncExpr)) {
                    continue;
                }
                try {
                    fieldToTruncExpr.put(field.toLowerCase(),
                            CCJSqlParserUtil.parseExpression(truncExpr));
                } catch (Exception e) {
                    log.warn("parse truncation expression failed:{}", truncExpr, e);
                }
            }
        }
        return fieldToTruncExpr;
    }

    private String wrapTimeFields(String sql, Map<String, Expression> fieldToTruncExpr) {
        try {
            Select selectStatement = SqlSelectHelper.getSelect(sql);
            if (!(selectStatement instanceof PlainSelect)) {
                return sql;
            }
            PlainSelect plainSelect = (PlainSelect) selectStatement;
            boolean changed = false;
            // 1. wrap bare select fields (skip aggregate/wrapped ones)
            for (SelectItem<?> selectItem : plainSelect.getSelectItems()) {
                Expression expression = selectItem.getExpression();
                if (expression instanceof Column) {
                    Expression replacement = getReplacement((Column) expression, fieldToTruncExpr);
                    if (Objects.nonNull(replacement)) {
                        ((SelectItem<Expression>) selectItem).setExpression(replacement);
                        changed = true;
                    }
                }
            }
            // 2. wrap group by fields
            if (Objects.nonNull(plainSelect.getGroupBy())
                    && Objects.nonNull(plainSelect.getGroupBy().getGroupByExpressionList())) {
                List<Expression> groupByExpressions = (List<Expression>) (List<?>) plainSelect
                        .getGroupBy().getGroupByExpressionList().getExpressions();
                for (int i = 0; i < groupByExpressions.size(); i++) {
                    Expression expression = groupByExpressions.get(i);
                    if (expression instanceof Column) {
                        Expression replacement =
                                getReplacement((Column) expression, fieldToTruncExpr);
                        if (Objects.nonNull(replacement)) {
                            groupByExpressions.set(i, replacement);
                            changed = true;
                        }
                    }
                }
            }
            // 3. wrap order by fields
            List<OrderByElement> orderByElements = plainSelect.getOrderByElements();
            if (!CollectionUtils.isEmpty(orderByElements)) {
                for (OrderByElement orderByElement : orderByElements) {
                    Expression expression = orderByElement.getExpression();
                    if (expression instanceof Column) {
                        Expression replacement =
                                getReplacement((Column) expression, fieldToTruncExpr);
                        if (Objects.nonNull(replacement)) {
                            orderByElement.setExpression(replacement);
                            changed = true;
                        }
                    }
                }
            }
            return changed ? selectStatement.toString() : sql;
        } catch (Exception e) {
            log.warn("wrap time granularity fields failed:{}", StringUtils.normalizeSpace(sql), e);
            return sql;
        }
    }

    private Expression getReplacement(Column column, Map<String, Expression> fieldToTruncExpr) {
        String columnName = column.getColumnName();
        if (StringUtils.isBlank(columnName)) {
            return null;
        }
        Expression replacement = fieldToTruncExpr.get(columnName.toLowerCase());
        if (Objects.isNull(replacement)) {
            return null;
        }
        // a fresh expression instance per occurrence, so one SQL tree does not share nodes
        try {
            return CCJSqlParserUtil.parseExpression(replacement.toString());
        } catch (Exception e) {
            log.warn("parse truncation expression failed:{}", replacement, e);
            return null;
        }
    }

    private boolean isTimeDimension(SchemaElement dimension) {
        return dimension.isTimeDimension();
    }

    private String getTimeFormat(SchemaElement dimension) {
        String timeFormat = dimension.getTimeFormat();
        if (StringUtils.isBlank(timeFormat) || "null".equalsIgnoreCase(timeFormat)) {
            return null;
        }
        return timeFormat;
    }

    private boolean containsIgnoreCase(Set<String> fields, String field) {
        return fields.stream().anyMatch(candidate -> candidate.equalsIgnoreCase(field));
    }

    /**
     * Build the dialect-specific date truncation expression for the declared granularity: day
     * (yyyy-MM-dd or yyyyMMdd) or month (yyyy-MM). Unknown engines are left untouched to avoid
     * breaking queries on dialects that are not covered here.
     */
    private String getTruncationExpression(String engineType, String timeFormat, String column) {
        boolean month = MONTH_PATTERN.equalsIgnoreCase(timeFormat);
        EngineType engine = parseEngine(engineType);
        if (Objects.isNull(engine)) {
            return null;
        }
        switch (engine) {
            case MYSQL:
            case STARROCKS:
                return String.format(
                        month ? "DATE_FORMAT(%s, '%%Y-%%m')" : "DATE_FORMAT(%s, '%%Y-%%m-%%d')",
                        column);
            case CLICKHOUSE:
                return String.format(month ? "formatDateTime(toDate(%s), '%%Y-%%m')"
                        : "formatDateTime(toDate(%s), '%%Y-%%m-%%d')", column);
            case POSTGRESQL:
                return String.format(month ? "to_char(%s, 'yyyy-mm')" : "to_char(%s, 'yyyy-mm-dd')",
                        column);
            case H2:
                // H2 (2.x) FORMATDATETIME only accepts a temporal value: date columns are often
                // declared as varchar (demo schema does), so cast explicitly before formatting
                // (issue #39 integration test caught the raw-column form failing on H2).
                return String.format(month ? "FORMATDATETIME(CAST(%s AS TIMESTAMP), 'yyyy-MM')"
                        : "FORMATDATETIME(CAST(%s AS TIMESTAMP), 'yyyy-MM-dd')", column);
            case PRESTO:
            case TRINO:
                return String.format(
                        month ? "date_format(%s, '%%Y-%%m')" : "date_format(%s, '%%Y-%%m-%%d')",
                        column);
            case KYUUBI:
            case HIVE:
                return String.format(
                        month ? "date_format(%s, 'yyyy-MM')" : "date_format(%s, 'yyyy-MM-dd')",
                        column);
            case DUCKDB:
                return String.format(month ? "strftime(%s, '%Y-%m')" : "strftime(%s, '%Y-%m-%d')",
                        column);
            default:
                return null;
        }
    }

    private EngineType parseEngine(String engineType) {
        if (StringUtils.isBlank(engineType)) {
            return null;
        }
        try {
            return EngineType.valueOf(engineType.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
