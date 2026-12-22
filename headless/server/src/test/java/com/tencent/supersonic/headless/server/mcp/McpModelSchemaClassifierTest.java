package com.tencent.supersonic.headless.server.mcp;

import com.alibaba.fastjson.JSONObject;
import com.tencent.supersonic.common.pojo.enums.AggOperatorEnum;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the MCP tool layer auto-build classification rules. */
public class McpModelSchemaClassifierTest {

    private static final McpModelSchemaClassifier.McpModelBuildOptions EMPTY =
            McpModelSchemaClassifier.McpModelBuildOptions.empty();

    private SemanticColumn column(String name, String dataType) {
        SemanticColumn column = new SemanticColumn();
        column.setColumnName(name);
        column.setName(name);
        column.setExpr(name);
        column.setDataType(dataType);
        return column;
    }

    private ModelSchema schema(SemanticColumn... columns) {
        ModelSchema schema = new ModelSchema();
        schema.setName("t_order");
        schema.setBizName("t_order");
        List<SemanticColumn> semanticColumns = new ArrayList<>();
        for (SemanticColumn column : columns) {
            semanticColumns.add(column);
        }
        schema.setSemanticColumns(semanticColumns);
        return schema;
    }

    private SemanticColumn classified(ModelSchema schema, String columnName) {
        for (SemanticColumn column : schema.getSemanticColumns()) {
            if (column.getColumnName().equalsIgnoreCase(columnName)) {
                return column;
            }
        }
        return null;
    }

    @Test
    public void testIdentifierColumnsBecomeCategoricalDimensions() {
        ModelSchema classified = McpModelSchemaClassifier.classify(
                schema(column("id", "BIGINT"), column("agent_id", "bigint"),
                        column("model_config_id", "BIGINT"), column("amount", "DECIMAL(10,2)")),
                "t_order", EMPTY, true);

        for (String identifier : List.of("id", "agent_id", "model_config_id")) {
            SemanticColumn column = classified(classified, identifier);
            assertEquals(FieldType.categorical, column.getFiledType(), identifier);
            assertEquals(AggOperatorEnum.NONE, column.getAgg(), identifier);
        }
        SemanticColumn amount = classified(classified, "amount");
        assertEquals(FieldType.measure, amount.getFiledType());
        assertEquals(AggOperatorEnum.SUM, amount.getAgg());
    }

    @Test
    public void testCamelCaseIdWithoutUnderscoreStaysMeasure() {
        // 规则仅匹配 id 或以 _id 结尾；驼峰 ModelConfigId 不以 _id 结尾，保持数值度量
        ModelSchema classified = McpModelSchemaClassifier
                .classify(schema(column("ModelConfigId", "BIGINT")), "t_order", EMPTY, true);
        assertEquals(FieldType.measure, classified(classified, "ModelConfigId").getFiledType());
        assertEquals(AggOperatorEnum.SUM, classified(classified, "ModelConfigId").getAgg());
    }

    @Test
    public void testPrimaryTimeColumnSelectedByNamingPriority() {
        ModelSchema byPriority = McpModelSchemaClassifier.classify(
                schema(column("id", "BIGINT"), column("updated_at", "DATETIME"),
                        column("created_at", "TIMESTAMP"), column("ts", "DATETIME")),
                "t_order", EMPTY, true);
        assertEquals(FieldType.partition_time, classified(byPriority, "created_at").getFiledType());
        assertEquals(FieldType.categorical, classified(byPriority, "ts").getFiledType());
        assertEquals(FieldType.categorical, classified(byPriority, "updated_at").getFiledType());

        ModelSchema secondPriority = McpModelSchemaClassifier.classify(
                schema(column("ts", "DATETIME"), column("updated_at", "TIMESTAMP")), "t_order",
                EMPTY, true);
        assertEquals(FieldType.partition_time, classified(secondPriority, "ts").getFiledType());

        // 无优先命名时回退到列序第一个时间列
        ModelSchema fallback = McpModelSchemaClassifier.classify(
                schema(column("login_time", "DATETIME"), column("logout_time", "DATETIME")),
                "t_order", EMPTY, true);
        assertEquals(FieldType.partition_time, classified(fallback, "login_time").getFiledType());
        assertEquals(FieldType.categorical, classified(fallback, "logout_time").getFiledType());

        // 完全没有时间列时保持原样，不抛错
        ModelSchema noTime = McpModelSchemaClassifier.classify(schema(column("id", "BIGINT")),
                "t_order", EMPTY, true);
        assertEquals(FieldType.categorical, classified(noTime, "id").getFiledType());
    }

    @Test
    public void testLongTextAndBlobColumnsExcluded() {
        ModelSchema classified = McpModelSchemaClassifier.classify(
                schema(column("id", "BIGINT"), column("content", "CHARACTER LARGE OBJECT"),
                        column("payload", "BLOB"), column("summary", "LONGTEXT"),
                        column("remark", "TEXT"), column("user_name", "VARCHAR(64)")),
                "t_order", EMPTY, true);

        assertNull(classified(classified, "content"));
        assertNull(classified(classified, "payload"));
        assertNull(classified(classified, "summary"));
        assertNull(classified(classified, "remark"));
        assertEquals(FieldType.categorical, classified(classified, "user_name").getFiledType());
        assertEquals(2, classified.getSemanticColumns().size());
    }

    @Test
    public void testNumericColumnsDefaultToSumMeasureAndOthersToCategorical() {
        ModelSchema classified = McpModelSchemaClassifier.classify(
                schema(column("latency", "INT"), column("ratio", "DOUBLE"),
                        column("status", "VARCHAR(16)"), column("created_at", "DATETIME")),
                "t_order", EMPTY, true);

        assertEquals(FieldType.measure, classified(classified, "latency").getFiledType());
        assertEquals(AggOperatorEnum.SUM, classified(classified, "latency").getAgg());
        assertEquals(FieldType.measure, classified(classified, "ratio").getFiledType());
        assertEquals(FieldType.categorical, classified(classified, "status").getFiledType());
    }

    @Test
    public void testColumnNameAndAggOverrides() {
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(JSONObject
                        .parseObject("{\"columnNames\":{\"user_name\":\"用户名\",\"latency\":\"耗时\"},"
                                + "\"columnAggs\":{\"latency\":\"AVG\"}}"));

        ModelSchema classified = McpModelSchemaClassifier
                .classify(schema(column("user_name", "VARCHAR(64)"), column("latency", "INT"),
                        column("agent_id", "BIGINT")), "t_order", options, true);

        assertEquals("用户名", classified(classified, "user_name").getName());
        assertEquals("耗时", classified(classified, "latency").getName());
        assertEquals(AggOperatorEnum.AVG, classified(classified, "latency").getAgg());
        // 非数值维度列上的聚合覆盖不生效
        assertEquals(AggOperatorEnum.NONE, classified(classified, "agent_id").getAgg());
    }

    @Test
    public void testUnknownAggOverrideRejected() {
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(
                        JSONObject.parseObject("{\"columnAggs\":{\"latency\":\"MEDIAN\"}}"));
        assertThrows(InvalidArgumentException.class, () -> McpModelSchemaClassifier
                .classify(schema(column("latency", "INT")), "t_order", options, true));
    }

    @Test
    public void testEditedOverlayMergesByColumnName() {
        JSONObject models = JSONObject
                .parseObject("{\"models\":{\"t_order\":{\"name\":\"订单表\",\"semanticColumns\":"
                        + "[{\"columnName\":\"latency\",\"name\":\"延迟\",\"agg\":\"AVG\"},"
                        + "{\"columnName\":\"amount\",\"filedType\":\"categorical\"}]}}}");
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(models);

        ModelSchema classified = McpModelSchemaClassifier.classify(
                schema(column("latency", "INT"), column("amount", "DECIMAL(10,2)")), "t_order",
                options, true);

        assertEquals("订单表", classified.getName());
        assertEquals("延迟", classified(classified, "latency").getName());
        assertEquals(AggOperatorEnum.AVG, classified(classified, "latency").getAgg());
        assertEquals(FieldType.measure, classified(classified, "latency").getFiledType());
        // 数值列覆盖为 categorical 时聚合同步归零
        assertEquals(FieldType.categorical, classified(classified, "amount").getFiledType());
        assertEquals(AggOperatorEnum.NONE, classified(classified, "amount").getAgg());
    }

    @Test
    public void testEditedOverlayRejectsUnknownColumn() {
        JSONObject models = JSONObject.parseObject("{\"models\":{\"t_order\":"
                + "{\"semanticColumns\":[{\"columnName\":\"ghost_column\",\"name\":\"不存在\"}]}}}");
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(models);

        assertThrows(InvalidArgumentException.class, () -> McpModelSchemaClassifier
                .classify(schema(column("latency", "INT")), "t_order", options, true));
    }

    @Test
    public void testOverlayEchoedNameDoesNotOverrideNameMapping() {
        // 预览回传场景：models 里的列 name 等于列名（未改名），不应覆盖 columnNames 的中文名映射
        McpModelSchemaClassifier.McpModelBuildOptions merged =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(JSONObject.parseObject(
                        "{\"columnNames\":{\"user_name\":\"用户名\"},\"models\":{\"t_order\":"
                                + "{\"semanticColumns\":[{\"columnName\":\"user_name\","
                                + "\"name\":\"user_name\"}]}}}"));

        ModelSchema classified = McpModelSchemaClassifier
                .classify(schema(column("user_name", "VARCHAR(64)")), "t_order", merged, true);

        assertEquals("用户名", classified(classified, "user_name").getName());
    }

    @Test
    public void testEmptySchemaRejected() {
        ModelSchema empty = new ModelSchema();
        empty.setSemanticColumns(new ArrayList<>());
        assertThrows(InvalidArgumentException.class,
                () -> McpModelSchemaClassifier.classify(empty, "missing_table", EMPTY, true));
    }

    @Test
    public void testOverlayPromotingDimensionToMeasureDefaultsToSum() {
        JSONObject models = JSONObject.parseObject("{\"models\":{\"t_order\":"
                + "{\"semanticColumns\":[{\"columnName\":\"status\",\"filedType\":\"measure\"}]}}}");
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(models);

        ModelSchema classified = McpModelSchemaClassifier
                .classify(schema(column("status", "VARCHAR(16)")), "t_order", options, true);

        assertEquals(FieldType.measure, classified(classified, "status").getFiledType());
        assertEquals(AggOperatorEnum.SUM, classified(classified, "status").getAgg());
    }

    @Test
    public void testRulesSkippedForLlmBuildsButOverridesStillApply() {
        McpModelSchemaClassifier.McpModelBuildOptions options =
                McpModelSchemaClassifier.McpModelBuildOptions.fromJson(
                        JSONObject.parseObject("{\"columnNames\":{\"user_name\":\"用户\"}}"));

        ModelSchema llmSchema = schema(column("user_name", "VARCHAR(64)"));
        llmSchema.getSemanticColumns().get(0).setFiledType(FieldType.measure);
        llmSchema.getSemanticColumns().get(0).setAgg(AggOperatorEnum.AVG);

        ModelSchema classified =
                McpModelSchemaClassifier.classify(llmSchema, "t_order", options, false);

        // LLM 构建时保留上游分类，仅应用名称覆盖
        assertEquals(FieldType.measure, classified(classified, "user_name").getFiledType());
        assertEquals(AggOperatorEnum.AVG, classified(classified, "user_name").getAgg());
        assertEquals("用户", classified(classified, "user_name").getName());
    }

    @Test
    public void testMalformedOptionsRejected() {
        assertThrows(InvalidArgumentException.class,
                () -> McpModelSchemaClassifier.McpModelBuildOptions
                        .fromJson(JSONObject.parseObject("{\"columnNames\":[\"a\"]}")));
        assertThrows(InvalidArgumentException.class,
                () -> McpModelSchemaClassifier.McpModelBuildOptions
                        .fromJson(JSONObject.parseObject("{\"models\":[\"a\"]}")));
    }

    @Test
    public void testTimeColumnsKeepOriginalOrderAfterClassification() {
        ModelSchema classified = McpModelSchemaClassifier.classify(
                schema(column("id", "BIGINT"), column("created_at", "DATETIME"),
                        column("user_name", "VARCHAR(64)"), column("updated_at", "TIMESTAMP")),
                "t_order", EMPTY, true);

        List<String> order = classified.getSemanticColumns().stream()
                .map(SemanticColumn::getColumnName).toList();
        assertEquals(List.of("id", "created_at", "user_name", "updated_at"), order);
        Map<String, FieldType> types = new java.util.LinkedHashMap<>();
        for (SemanticColumn column : classified.getSemanticColumns()) {
            types.put(column.getColumnName(), column.getFiledType());
        }
        assertEquals(FieldType.partition_time, types.get("created_at"));
        assertEquals(FieldType.categorical, types.get("updated_at"));
        assertFalse(types.containsValue(FieldType.measure));
        assertTrue(types.containsKey("user_name"));
    }
}
