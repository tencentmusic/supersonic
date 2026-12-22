package com.tencent.supersonic.headless.server.mcp;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.tencent.supersonic.common.pojo.enums.AggOperatorEnum;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import lombok.Getter;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MCP tool layer's automatic model-build classification rules, shared by preview_model_build and
 * create_model so that preview output equals create input.
 *
 * <p>
 * Rules (per table, column order preserved):
 * <ul>
 * <li>column named {@code id} or ending with {@code _id} (case-insensitive) → categorical dimension
 * with agg NONE (never a SUM measure)</li>
 * <li>DATE/DATETIME/TIMESTAMP/TIME columns → time-dimension candidates; one primary time column is
 * chosen by naming priority (created_at &gt; ts &gt; create_time &gt; updated_at &gt; first
 * candidate) and typed partition_time, the rest become categorical dimensions</li>
 * <li>BLOB/CLOB/TEXT-family long fields are excluded from the model</li>
 * <li>other numeric columns → measures with default agg SUM (overridable via columnAggs or a models
 * overlay)</li>
 * <li>everything else → categorical dimension</li>
 * </ul>
 *
 * <p>
 * This class lives in the MCP tool layer on purpose: the headless web auto-generate service keeps
 * its own behavior untouched.
 */
public final class McpModelSchemaClassifier {

    /** Primary time column naming priority; earlier entries win. */
    private static final List<String> TIME_NAME_PRIORITY =
            List.of("created_at", "ts", "create_time", "updated_at");

    private static final Set<String> NUMERIC_TYPES =
            Set.of("TINYINT", "SMALLINT", "MEDIUMINT", "INT", "INTEGER", "BIGINT", "FLOAT",
                    "DOUBLE", "REAL", "DECIMAL", "NUMERIC", "NUMBER", "BIT", "MONEY", "SMALLMONEY");

    private static final Set<String> TIME_TYPES =
            Set.of("DATE", "DATETIME", "DATETIME2", "SMALLDATETIME", "TIMESTAMP", "TIME",
                    "LOCALDATE", "LOCALDATETIME", "LOCALTIME", "DATETIMEOFFSET");

    /** Substrings that mark a column as long-text/binary and therefore not modeled. */
    private static final Set<String> EXCLUDED_TYPE_MARKERS =
            Set.of("BLOB", "CLOB", "LARGE OBJECT", "TEXT");

    private McpModelSchemaClassifier() {}

    /**
     * Classifies a generated model schema. When {@code classifyByRules} is false (LLM-enhanced
     * builds), the generated column types are kept and only name/agg overrides and the edited
     * overlay are applied.
     */
    public static ModelSchema classify(ModelSchema source, String tableName,
            McpModelBuildOptions options, boolean classifyByRules) {
        if (source.getSemanticColumns() == null || source.getSemanticColumns().isEmpty()) {
            throw new InvalidArgumentException(
                    String.format("表 %s 未获取到任何列，无法建模（表可能不存在，或所有列均为长文本大字段）", tableName));
        }
        List<SemanticColumn> columns = new ArrayList<>();
        for (SemanticColumn column : source.getSemanticColumns()) {
            columns.add(copyOf(column));
        }
        if (classifyByRules) {
            columns = applyRules(columns);
        }
        applyAggOverrides(columns, options.getColumnAggs());
        applyNameOverrides(columns, options.getColumnNames());

        ModelSchema schema = new ModelSchema();
        schema.setName(source.getName());
        schema.setBizName(source.getBizName());
        schema.setDescription(source.getDescription());
        schema.setSemanticColumns(columns);
        applyEditedOverlay(schema, tableName, options);
        return schema;
    }

    private static List<SemanticColumn> applyRules(List<SemanticColumn> columns) {
        List<SemanticColumn> kept = new ArrayList<>();
        List<SemanticColumn> timeCandidates = new ArrayList<>();
        for (SemanticColumn column : columns) {
            if (isExcludedType(column.getDataType())) {
                continue;
            }
            String lowerName =
                    StringUtils.defaultString(column.getColumnName()).toLowerCase(Locale.ROOT);
            if (isIdentifierName(lowerName)) {
                classifyAsDimension(column);
            } else if (isTimeColumn(column)) {
                timeCandidates.add(column);
                // default to categorical; the primary candidate is promoted below
                classifyAsDimension(column);
            } else if (isNumericColumn(column)) {
                classifyAsMeasure(column);
            } else {
                classifyAsDimension(column);
            }
            kept.add(column);
        }
        SemanticColumn primaryTime = primaryTimeColumn(timeCandidates);
        if (primaryTime != null) {
            primaryTime.setFiledType(FieldType.partition_time);
            primaryTime.setAgg(AggOperatorEnum.NONE);
        }
        return kept;
    }

    private static SemanticColumn primaryTimeColumn(List<SemanticColumn> timeCandidates) {
        if (timeCandidates.isEmpty()) {
            return null;
        }
        for (String priorityName : TIME_NAME_PRIORITY) {
            for (SemanticColumn candidate : timeCandidates) {
                if (priorityName.equals(StringUtils.defaultString(candidate.getColumnName())
                        .toLowerCase(Locale.ROOT))) {
                    return candidate;
                }
            }
        }
        return timeCandidates.get(0);
    }

    private static void classifyAsDimension(SemanticColumn column) {
        column.setFiledType(FieldType.categorical);
        column.setAgg(AggOperatorEnum.NONE);
    }

    private static void classifyAsMeasure(SemanticColumn column) {
        column.setFiledType(FieldType.measure);
        if (column.getAgg() == null || column.getAgg() == AggOperatorEnum.NONE) {
            column.setAgg(AggOperatorEnum.SUM);
        }
    }

    private static void applyAggOverrides(List<SemanticColumn> columns,
            Map<String, String> columnAggs) {
        if (columnAggs.isEmpty()) {
            return;
        }
        for (SemanticColumn column : columns) {
            if (!FieldType.measure.equals(column.getFiledType())) {
                continue;
            }
            String override = lookup(columnAggs, column.getColumnName());
            if (override == null) {
                continue;
            }
            column.setAgg(parseAgg(override));
        }
    }

    private static void applyNameOverrides(List<SemanticColumn> columns,
            Map<String, String> columnNames) {
        if (columnNames.isEmpty()) {
            return;
        }
        for (SemanticColumn column : columns) {
            String display = lookup(columnNames, column.getColumnName());
            if (StringUtils.isNotBlank(display)) {
                column.setName(display.trim());
            }
        }
    }

    /**
     * Merges caller-edited per-table schema (e.g. a modified preview result) over the classified
     * schema, matching columns by columnName. Unknown column names are rejected so that typos
     * surface at the tool boundary.
     */
    private static void applyEditedOverlay(ModelSchema schema, String tableName,
            McpModelBuildOptions options) {
        ModelSchema edited = options.editedFor(tableName);
        if (edited == null) {
            return;
        }
        if (StringUtils.isNotBlank(edited.getName())) {
            schema.setName(edited.getName());
        }
        if (StringUtils.isNotBlank(edited.getBizName())) {
            schema.setBizName(edited.getBizName());
        }
        if (StringUtils.isNotBlank(edited.getDescription())) {
            schema.setDescription(edited.getDescription());
        }
        if (edited.getSemanticColumns() == null) {
            return;
        }
        for (SemanticColumn provided : edited.getSemanticColumns()) {
            if (provided == null || StringUtils.isBlank(provided.getColumnName())) {
                continue;
            }
            SemanticColumn target = getColumnByName(schema, provided.getColumnName());
            if (target == null) {
                throw new InvalidArgumentException(String.format("表 %s 中不存在列 %s，无法按 models 覆盖",
                        tableName, provided.getColumnName()));
            }
            if (StringUtils.isNotBlank(provided.getName())
                    && !provided.getName().equalsIgnoreCase(provided.getColumnName())) {
                // 回传的 preview 结果中未改名的列（name == columnName）不算显式重命名，
                // 避免 columnNames 映射被回显值覆盖
                target.setName(provided.getName());
            }
            if (StringUtils.isNotBlank(provided.getExpr())) {
                target.setExpr(provided.getExpr());
            }
            if (StringUtils.isNotBlank(provided.getComment())) {
                target.setComment(provided.getComment());
            }
            if (StringUtils.isNotBlank(provided.getDataType())) {
                target.setDataType(provided.getDataType());
            }
            if (StringUtils.isNotBlank(provided.getUnit())) {
                target.setUnit(provided.getUnit());
            }
            if (provided.getFiledType() != null) {
                target.setFiledType(provided.getFiledType());
                if (!FieldType.measure.equals(provided.getFiledType())) {
                    target.setAgg(AggOperatorEnum.NONE);
                } else if (provided.getAgg() == null || provided.getAgg() == AggOperatorEnum.NONE) {
                    target.setAgg(AggOperatorEnum.SUM);
                }
            }
            if (provided.getAgg() != null && provided.getAgg() != AggOperatorEnum.NONE) {
                target.setAgg(provided.getAgg());
            }
        }
    }

    private static SemanticColumn getColumnByName(ModelSchema schema, String columnName) {
        for (SemanticColumn column : schema.getSemanticColumns()) {
            if (StringUtils.equalsIgnoreCase(column.getColumnName(), columnName)) {
                return column;
            }
        }
        return null;
    }

    private static AggOperatorEnum parseAgg(String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty() || "NONE".equals(normalized)) {
            return AggOperatorEnum.NONE;
        }
        AggOperatorEnum agg = AggOperatorEnum.of(normalized);
        if (agg == AggOperatorEnum.UNKNOWN) {
            throw new InvalidArgumentException(
                    "未知聚合函数: " + value + "，支持 MAX/MIN/AVG/SUM/COUNT/COUNT_DISTINCT");
        }
        return agg;
    }

    private static String lookup(Map<String, String> map, String key) {
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean isIdentifierName(String lowerColumnName) {
        return "id".equals(lowerColumnName) || lowerColumnName.endsWith("_id");
    }

    private static boolean isExcludedType(String dataType) {
        String upper = baseType(dataType);
        if (upper.isEmpty()) {
            return false;
        }
        for (String marker : EXCLUDED_TYPE_MARKERS) {
            if (upper.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTimeColumn(SemanticColumn column) {
        String upper = baseType(column.getDataType());
        if (!upper.isEmpty()) {
            return TIME_TYPES.contains(upper);
        }
        return FieldType.time.equals(column.getFiledType())
                || FieldType.partition_time.equals(column.getFiledType());
    }

    private static boolean isNumericColumn(SemanticColumn column) {
        String upper = baseType(column.getDataType());
        if (!upper.isEmpty()) {
            return NUMERIC_TYPES.contains(upper);
        }
        return FieldType.measure.equals(column.getFiledType());
    }

    /** Normalizes a raw type name, e.g. {@code decimal(10,2)} → {@code DECIMAL}. */
    private static String baseType(String dataType) {
        if (StringUtils.isBlank(dataType)) {
            return "";
        }
        String upper = dataType.trim().toUpperCase(Locale.ROOT);
        int paren = upper.indexOf('(');
        if (paren >= 0) {
            upper = upper.substring(0, paren);
        }
        return upper.trim();
    }

    private static SemanticColumn copyOf(SemanticColumn column) {
        SemanticColumn copy = new SemanticColumn();
        copy.setColumnName(column.getColumnName());
        copy.setDataType(column.getDataType());
        copy.setComment(column.getComment());
        copy.setFiledType(column.getFiledType());
        copy.setAgg(column.getAgg() == null ? AggOperatorEnum.NONE : column.getAgg());
        copy.setName(column.getName());
        copy.setExpr(column.getExpr());
        copy.setUnit(column.getUnit());
        return copy;
    }

    /** Caller-provided enrichment options for one preview/create call. */
    @Getter
    public static final class McpModelBuildOptions {

        public static final McpModelBuildOptions EMPTY = new McpModelBuildOptions(
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());

        private final Map<String, String> columnNames;
        private final Map<String, String> columnAggs;
        private final Map<String, ModelSchema> editedModels;

        /**
         * Legacy single-schema override (payload key modelSchema) applied to every table that has
         * no explicit entry in editedModels.
         */
        private final ModelSchema defaultEdited;

        private McpModelBuildOptions(Map<String, String> columnNames,
                Map<String, String> columnAggs, Map<String, ModelSchema> editedModels) {
            this(columnNames, columnAggs, editedModels, null);
        }

        private McpModelBuildOptions(Map<String, String> columnNames,
                Map<String, String> columnAggs, Map<String, ModelSchema> editedModels,
                ModelSchema defaultEdited) {
            this.columnNames = columnNames;
            this.columnAggs = columnAggs;
            this.editedModels = editedModels;
            this.defaultEdited = defaultEdited;
        }

        public ModelSchema editedFor(String tableName) {
            ModelSchema edited = editedModels.get(tableName);
            return edited != null ? edited : defaultEdited;
        }

        public static McpModelBuildOptions empty() {
            return EMPTY;
        }

        /** Extracts columnNames / columnAggs / models from a create or preview payload. */
        public static McpModelBuildOptions fromJson(JSONObject json) {
            if (json == null) {
                return EMPTY;
            }
            Map<String, String> columnNames = toStringMap(json, "columnNames");
            Map<String, String> columnAggs = toStringMap(json, "columnAggs");
            Map<String, ModelSchema> editedModels = new LinkedHashMap<>();
            ModelSchema defaultEdited = null;
            Object models = json.get("models");
            if (models != null) {
                if (!(models instanceof JSONObject modelsJson)) {
                    throw new InvalidArgumentException("models 必须为对象映射 (表名 → 调整后的模型结构)");
                }
                for (Map.Entry<String, Object> entry : modelsJson.entrySet()) {
                    if (!(entry.getValue() instanceof JSONObject)) {
                        throw new InvalidArgumentException(
                                String.format("models.%s 必须为对象映射 (表名 → 调整后的模型结构)", entry.getKey()));
                    }
                    editedModels.put(entry.getKey(), JSON.parseObject(
                            ((JSONObject) entry.getValue()).toJSONString(), ModelSchema.class));
                }
            }
            Object legacySchema = json.get("modelSchema");
            if (legacySchema instanceof JSONObject) {
                defaultEdited = JSON.parseObject(((JSONObject) legacySchema).toJSONString(),
                        ModelSchema.class);
            }
            return new McpModelBuildOptions(columnNames, columnAggs, editedModels, defaultEdited);
        }

        private static Map<String, String> toStringMap(JSONObject json, String key) {
            Object value = json.get(key);
            Map<String, String> result = new LinkedHashMap<>();
            if (value == null) {
                return result;
            }
            if (!(value instanceof JSONObject objectValue)) {
                throw new InvalidArgumentException(key + " 必须为对象映射 (列名 → "
                        + ("columnNames".equals(key) ? "显示名" : "聚合函数") + ")");
            }
            for (Map.Entry<String, Object> entry : objectValue.entrySet()) {
                if (entry.getValue() == null) {
                    continue;
                }
                result.put(entry.getKey(), String.valueOf(entry.getValue()));
            }
            return result;
        }
    }
}
