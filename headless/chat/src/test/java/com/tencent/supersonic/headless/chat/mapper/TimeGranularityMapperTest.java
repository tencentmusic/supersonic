package com.tencent.supersonic.headless.chat.mapper;

import com.tencent.supersonic.common.pojo.DimensionConstants;
import com.tencent.supersonic.common.pojo.enums.Text2SQLType;
import com.tencent.supersonic.headless.api.pojo.DataSetSchema;
import com.tencent.supersonic.headless.api.pojo.QueryConfig;
import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SchemaElementMatch;
import com.tencent.supersonic.headless.api.pojo.SchemaElementType;
import com.tencent.supersonic.headless.api.pojo.SemanticSchema;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import com.tencent.supersonic.headless.chat.query.llm.s2sql.LLMSqlQuery;
import org.junit.Assert;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

class TimeGranularityMapperTest {

    @Test
    void testRecallTimeDimsWithGranularityWord() {
        ChatQueryContext chatQueryContext = buildQueryContext("最近7天每天有多少会话");
        new TimeGranularityMapper().map(chatQueryContext);

        List<SchemaElementMatch> matches = chatQueryContext.getMapInfo().getMatchedElements(1L);
        Assert.assertTrue(containsDimensionBizName(matches, "created_at"));
        // derived date dimension (expr=date(created_at), type=time) is recalled as well
        Assert.assertTrue(containsDimensionBizName(matches, "event_day"));
        // categorical dimension is not force-recalled
        Assert.assertFalse(containsDimensionBizName(matches, "singer_name"));
    }

    @Test
    void testNoRecallWithoutGranularityWord() {
        ChatQueryContext chatQueryContext = buildQueryContext("张三的会话有多少");
        new TimeGranularityMapper().map(chatQueryContext);

        List<SchemaElementMatch> matches = chatQueryContext.getMapInfo().getMatchedElements(1L);
        Assert.assertFalse(containsDimensionBizName(matches, "created_at"));
        Assert.assertFalse(containsDimensionBizName(matches, "event_day"));
    }

    @Test
    void testDedupWithKeywordMatchedDimension() {
        ChatQueryContext chatQueryContext = buildQueryContext("按天统计");
        // keyword mapper already matched the partition time dimension
        SchemaElementMatch existing =
                SchemaElementMatch.builder().element(getDimension(chatQueryContext, "created_at"))
                        .word("发生时间").detectWord("发生时间").similarity(1.0).build();
        chatQueryContext.getMapInfo().setMatchedElements(1L, new ArrayList<>(List.of(existing)));

        new TimeGranularityMapper().map(chatQueryContext);

        List<SchemaElementMatch> matches = chatQueryContext.getMapInfo().getMatchedElements(1L);
        Assert.assertEquals(1, countByBizName(matches, "created_at"));
        Assert.assertTrue(containsDimensionBizName(matches, "event_day"));
    }

    private ChatQueryContext buildQueryContext(String queryText) {
        ChatQueryContext chatQueryContext = new ChatQueryContext();
        chatQueryContext.getRequest().setQueryText(queryText);
        chatQueryContext.getRequest().setText2SQLType(Text2SQLType.LLM_OR_RULE);

        Long dataSetId = 1L;
        DataSetSchema dataSetSchema = new DataSetSchema();
        SchemaElement dataSet = new SchemaElement();
        dataSet.setDataSetId(dataSetId);
        dataSetSchema.setDataSet(dataSet);
        dataSetSchema.setQueryConfig(new QueryConfig());

        Set<SchemaElement> dimensions = new HashSet<>();
        SchemaElement partitionTimeDim = SchemaElement.builder().name("发生时间").bizName("created_at")
                .dataSetId(dataSetId).type(SchemaElementType.DIMENSION).build();
        partitionTimeDim.getExtInfo().put(DimensionConstants.DIMENSION_TYPE, "partition_time");
        partitionTimeDim.getExtInfo().put(DimensionConstants.DIMENSION_TIME_FORMAT, "yyyy-MM-dd");
        dimensions.add(partitionTimeDim);

        SchemaElement derivedDayDim = SchemaElement.builder().name("发生日期").bizName("event_day")
                .dataSetId(dataSetId).type(SchemaElementType.DIMENSION).build();
        derivedDayDim.getExtInfo().put(DimensionConstants.DIMENSION_TYPE, "time");
        dimensions.add(derivedDayDim);

        SchemaElement categoryDim = SchemaElement.builder().name("歌手名").bizName("singer_name")
                .dataSetId(dataSetId).type(SchemaElementType.DIMENSION).build();
        categoryDim.getExtInfo().put(DimensionConstants.DIMENSION_TYPE, "categorical");
        dimensions.add(categoryDim);
        dataSetSchema.setDimensions(dimensions);

        SemanticSchema semanticSchema = new SemanticSchema(new ArrayList<>(List.of(dataSetSchema)));
        chatQueryContext.setSemanticSchema(semanticSchema);

        LLMSqlQuery sqlQuery = new LLMSqlQuery();
        chatQueryContext.getCandidateQueries().add(sqlQuery);
        // simulate a keyword match on the dataset so mapInfo is not empty
        SchemaElementMatch dataSetMatch = SchemaElementMatch.builder().element(dataSet).word("会话")
                .detectWord("会话").similarity(1.0).build();
        chatQueryContext.getMapInfo().setMatchedElements(dataSetId,
                new ArrayList<>(List.of(dataSetMatch)));
        return chatQueryContext;
    }

    private SchemaElement getDimension(ChatQueryContext chatQueryContext, String bizName) {
        return chatQueryContext.getSemanticSchema().getDataSetSchemaMap().get(1L).getDimensions()
                .stream().filter(dimension -> bizName.equals(dimension.getBizName())).findFirst()
                .orElse(null);
    }

    private boolean containsDimensionBizName(List<SchemaElementMatch> matches, String bizName) {
        return matches.stream()
                .anyMatch(match -> SchemaElementType.DIMENSION.equals(match.getElement().getType())
                        && bizName.equals(match.getElement().getBizName()));
    }

    private long countByBizName(List<SchemaElementMatch> matches, String bizName) {
        return matches.stream()
                .filter(match -> SchemaElementType.DIMENSION.equals(match.getElement().getType())
                        && bizName.equals(match.getElement().getBizName()))
                .count();
    }
}
