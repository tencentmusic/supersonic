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

    private DbSchema dbSchema(String table, DBColumn... columns) {
        DbSchema dbSchema = new DbSchema();
        dbSchema.setTable(table);
        dbSchema.setDbColumns(Arrays.asList(columns));
        return dbSchema;
    }

    private SemanticColumn findColumn(List<SemanticColumn> columns, String columnName) {
        return columns.stream()
                .filter(c -> columnName.equals(c.getColumnName()))
                .findFirst()
                .orElseThrow();
    }

}
