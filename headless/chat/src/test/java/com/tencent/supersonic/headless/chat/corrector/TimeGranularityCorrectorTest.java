package com.tencent.supersonic.headless.chat.corrector;

import com.tencent.supersonic.common.pojo.DimensionConstants;
import com.tencent.supersonic.headless.api.pojo.DataSetSchema;
import com.tencent.supersonic.headless.api.pojo.QueryConfig;
import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SemanticParseInfo;
import com.tencent.supersonic.headless.api.pojo.SemanticSchema;
import com.tencent.supersonic.headless.api.pojo.SqlInfo;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import org.junit.Assert;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

class TimeGranularityCorrectorTest {

    @Test
    void testWrapDayGranularityOnMysql() {
        String sql = "SELECT 发生时间, COUNT(DISTINCT session_id) FROM t_1 "
                + "WHERE 发生时间 >= '2024-12-01' GROUP BY 发生时间";
        SqlInfo sqlInfo = doCorrect("MYSQL", sql);

        Assert.assertTrue(sqlInfo.getCorrectedS2SQL().contains("DATE_FORMAT(发生时间, '%Y-%m-%d')"));
        Assert.assertFalse(sqlInfo.getCorrectedS2SQL().contains("GROUP BY 发生时间"));
        Assert.assertFalse(sqlInfo.getCorrectedS2SQL().contains("SELECT 发生时间"));
        // partition filter in where clause must stay untouched
        Assert.assertTrue(sqlInfo.getCorrectedS2SQL().contains("发生时间 >= '2024-12-01'"));
    }

    @Test
    void testWrapDayGranularityOnH2() {
        String sql = "SELECT 发生时间, COUNT(1) FROM t_1 " + "WHERE 发生时间 >= '2024-12-01' GROUP BY 发生时间";
        SqlInfo sqlInfo = doCorrect("H2", sql);

        // H2 FORMATDATETIME needs a temporal value: date columns may be varchar, so the
        // correction must cast before formatting (regression anchor for issue #39 E2E finding)
        Assert.assertTrue(sqlInfo.getCorrectedS2SQL()
                .contains("FORMATDATETIME(CAST(发生时间 AS TIMESTAMP), 'yyyy-MM-dd')"));
        Assert.assertFalse(sqlInfo.getCorrectedS2SQL().contains("GROUP BY 发生时间"));
    }

    @Test
    void testWrapMonthGranularity() {
        String sql = "SELECT 发生时间, COUNT(1) FROM t_1 GROUP BY 发生时间";
        SqlInfo sqlInfo = doCorrect("MYSQL", sql, "yyyy-MM");
        Assert.assertTrue(sqlInfo.getCorrectedS2SQL().contains("DATE_FORMAT(发生时间, '%Y-%m')"));
    }

    @Test
    void testWrapOrderBy() {
        String sql = "SELECT 发生时间, SUM(次数) FROM t_1 GROUP BY 发生时间 ORDER BY 发生时间";
        SqlInfo sqlInfo = doCorrect("MYSQL", sql);
        String corrected = sqlInfo.getCorrectedS2SQL();
        Assert.assertTrue(corrected.contains("ORDER BY DATE_FORMAT(发生时间, '%Y-%m-%d')"));
        // bare field no longer appears outside the wrapped expression
        Assert.assertEquals(countOccurrences(corrected, "发生时间"),
                countOccurrences(corrected, "DATE_FORMAT(发生时间"));
    }

    @Test
    void testSkipWhenNoGroupBy() {
        String sql = "SELECT 发生时间 FROM t_1 WHERE 发生时间 >= '2024-12-01'";
        SqlInfo sqlInfo = doCorrect("MYSQL", sql);
        Assert.assertEquals(sql, sqlInfo.getCorrectedS2SQL());
    }

    @Test
    void testSkipOnUnknownEngine() {
        String sql = "SELECT 发生时间, COUNT(1) FROM t_1 GROUP BY 发生时间";
        SqlInfo sqlInfo = doCorrect("OTHER", sql);
        Assert.assertEquals(sql, sqlInfo.getCorrectedS2SQL());
    }

    @Test
    void testSkipWhenTimeDimensionHasNoDateFormat() {
        String sql = "SELECT 发生时间, COUNT(1) FROM t_1 GROUP BY 发生时间";
        SqlInfo sqlInfo = doCorrect("MYSQL", sql, null);
        Assert.assertEquals(sql, sqlInfo.getCorrectedS2SQL());
    }

    @Test
    void testSkipNonTimeDimension() {
        String sql = "SELECT 歌手名, COUNT(1) FROM t_1 GROUP BY 歌手名";
        SqlInfo sqlInfo = doCorrect("MYSQL", sql);
        Assert.assertEquals(sql, sqlInfo.getCorrectedS2SQL());
    }

    private SqlInfo doCorrect(String engineType, String sql) {
        return doCorrect(engineType, sql, "yyyy-MM-dd");
    }

    private SqlInfo doCorrect(String engineType, String sql, String dateFormat) {
        Long dataSetId = 1L;
        ChatQueryContext chatQueryContext = new ChatQueryContext();

        DataSetSchema dataSetSchema = new DataSetSchema();
        dataSetSchema.setDatabaseType(engineType);
        SchemaElement dataSet = new SchemaElement();
        dataSet.setDataSetId(dataSetId);
        dataSetSchema.setDataSet(dataSet);
        dataSetSchema.setQueryConfig(new QueryConfig());

        Set<SchemaElement> dimensions = new HashSet<>();
        SchemaElement timeDim = SchemaElement.builder().name("发生时间").bizName("created_at")
                .dataSetId(dataSetId).build();
        timeDim.getExtInfo().put(DimensionConstants.DIMENSION_TYPE, "partition_time");
        if (dateFormat != null) {
            timeDim.getExtInfo().put(DimensionConstants.DIMENSION_TIME_FORMAT, dateFormat);
        }
        dimensions.add(timeDim);
        SchemaElement categoryDim = SchemaElement.builder().name("歌手名").bizName("singer_name")
                .dataSetId(dataSetId).build();
        categoryDim.getExtInfo().put(DimensionConstants.DIMENSION_TYPE, "categorical");
        dimensions.add(categoryDim);
        dataSetSchema.setDimensions(dimensions);

        List<DataSetSchema> dataSetSchemaList = new ArrayList<>();
        dataSetSchemaList.add(dataSetSchema);
        SemanticSchema semanticSchema = new SemanticSchema(dataSetSchemaList);
        chatQueryContext.setSemanticSchema(semanticSchema);

        SemanticParseInfo semanticParseInfo = new SemanticParseInfo();
        SqlInfo sqlInfo = new SqlInfo();
        sqlInfo.setParsedS2SQL(sql);
        sqlInfo.setCorrectedS2SQL(sql);
        semanticParseInfo.setSqlInfo(sqlInfo);
        semanticParseInfo.setDataSet(dataSetSchema.getDataSet());

        TimeGranularityCorrector corrector = new TimeGranularityCorrector();
        corrector.correct(chatQueryContext, semanticParseInfo);
        return sqlInfo;
    }

    private int countOccurrences(String text, String sub) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(sub, index)) != -1) {
            count++;
            index += sub.length();
        }
        return count;
    }
}
