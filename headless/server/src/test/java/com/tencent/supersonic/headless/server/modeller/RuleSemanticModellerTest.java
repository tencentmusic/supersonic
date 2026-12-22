package com.tencent.supersonic.headless.server.modeller;

import com.tencent.supersonic.common.pojo.enums.AggOperatorEnum;
import com.tencent.supersonic.headless.api.pojo.DBColumn;
import com.tencent.supersonic.headless.api.pojo.DbSchema;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

class RuleSemanticModellerTest {

    private final RuleSemanticModeller modeller = new RuleSemanticModeller();

    @Test
    void buildCopiesColumnMetadataIntoOneSemanticColumnPerTableColumn() {
        DbSchema dbSchema = dbSchema("s2_stay_time_statis",
                new DBColumn("imp_date", "VARCHAR", "导入日期", FieldType.time),
                new DBColumn("stay_hours", "DOUBLE", "停留时长", FieldType.measure));

        ModelSchema modelSchema = new ModelSchema();
        modeller.build(dbSchema, Collections.emptyList(), modelSchema, new ModelBuildReq());

        List<SemanticColumn> columns = modelSchema.getSemanticColumns();
        Assertions.assertEquals(2, columns.size());

        SemanticColumn impDate = findColumn(columns, "imp_date");
        Assertions.assertEquals("imp_date", impDate.getColumnName());
        Assertions.assertEquals("imp_date", impDate.getExpr());
        Assertions.assertEquals("VARCHAR", impDate.getDataType());
        Assertions.assertEquals("导入日期", impDate.getComment());
        Assertions.assertEquals(FieldType.time, impDate.getFiledType());

        SemanticColumn stayHours = findColumn(columns, "stay_hours");
        Assertions.assertEquals("stay_hours", stayHours.getColumnName());
        Assertions.assertEquals("stay_hours", stayHours.getExpr());
        Assertions.assertEquals("DOUBLE", stayHours.getDataType());
        Assertions.assertEquals("停留时长", stayHours.getComment());
        Assertions.assertEquals(FieldType.measure, stayHours.getFiledType());
    }

    @Test
    void buildInfersSumAggregateForMeasureColumns() {
        DbSchema dbSchema = dbSchema("s2_user_department",
                new DBColumn("user_name", "VARCHAR", "", FieldType.categorical),
                new DBColumn("visit_cnt", "BIGINT", "", FieldType.measure));

        ModelSchema modelSchema = new ModelSchema();
        modeller.build(dbSchema, Collections.emptyList(), modelSchema, new ModelBuildReq());

        Assertions.assertEquals(AggOperatorEnum.SUM,
                findColumn(modelSchema.getSemanticColumns(), "visit_cnt").getAgg());
        Assertions.assertEquals(AggOperatorEnum.NONE,
                findColumn(modelSchema.getSemanticColumns(), "user_name").getAgg());
    }

    @Test
    void buildKeepsPrimaryAndForeignKeyColumnsAsDimensionsWithoutAggregation() {
        DbSchema dbSchema = dbSchema("singer",
                new DBColumn("singer_name", "VARCHAR", "歌手名", FieldType.primary_key),
                new DBColumn("country", "VARCHAR", "国家", FieldType.categorical),
                new DBColumn("song_id", "BIGINT", "歌曲id", FieldType.foreign_key),
                new DBColumn("js_play_cnt", "BIGINT", "播放数", FieldType.measure));

        ModelSchema modelSchema = new ModelSchema();
        modeller.build(dbSchema, Collections.emptyList(), modelSchema, new ModelBuildReq());

        SemanticColumn singerName = findColumn(modelSchema.getSemanticColumns(), "singer_name");
        Assertions.assertEquals(FieldType.primary_key, singerName.getFiledType());
        Assertions.assertEquals(AggOperatorEnum.NONE, singerName.getAgg());
        Assertions.assertEquals("singer_name", singerName.getExpr());

        SemanticColumn songId = findColumn(modelSchema.getSemanticColumns(), "song_id");
        Assertions.assertEquals(FieldType.foreign_key, songId.getFiledType());
        Assertions.assertEquals(AggOperatorEnum.NONE, songId.getAgg());

        Assertions.assertEquals(AggOperatorEnum.SUM,
                findColumn(modelSchema.getSemanticColumns(), "js_play_cnt").getAgg());
    }

    @Test
    void buildWithoutKeyColumnsProducesNoKeySemantics() {
        // 无主外键的库：分类完全按列类型，不产生 primary_key/foreign_key 语义
        DbSchema dbSchema = dbSchema("s2_stay_time_statis",
                new DBColumn("imp_date", "VARCHAR", "导入日期", FieldType.time),
                new DBColumn("user_name", "VARCHAR", "用户名", FieldType.categorical),
                new DBColumn("stay_hours", "DOUBLE", "停留时长", FieldType.measure));

        ModelSchema modelSchema = new ModelSchema();
        modeller.build(dbSchema, Collections.emptyList(), modelSchema, new ModelBuildReq());

        Assertions.assertEquals(3, modelSchema.getSemanticColumns().size());
        modelSchema.getSemanticColumns()
                .forEach(column -> Assertions.assertFalse(
                        FieldType.primary_key.equals(column.getFiledType())
                                || FieldType.foreign_key.equals(column.getFiledType()),
                        "unexpected key semantics on " + column.getColumnName()));
        Assertions.assertEquals(FieldType.time,
                findColumn(modelSchema.getSemanticColumns(), "imp_date").getFiledType());
        Assertions.assertEquals(AggOperatorEnum.SUM,
                findColumn(modelSchema.getSemanticColumns(), "stay_hours").getAgg());
    }

    private DbSchema dbSchema(String table, DBColumn... columns) {
        DbSchema dbSchema = new DbSchema();
        dbSchema.setTable(table);
        dbSchema.setDbColumns(Arrays.asList(columns));
        return dbSchema;
    }

    private SemanticColumn findColumn(List<SemanticColumn> columns, String columnName) {
        return columns.stream().filter(c -> columnName.equals(c.getColumnName())).findFirst()
                .orElseThrow();
    }

}
