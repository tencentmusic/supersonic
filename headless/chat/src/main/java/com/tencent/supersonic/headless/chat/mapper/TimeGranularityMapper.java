package com.tencent.supersonic.headless.chat.mapper;

import com.tencent.supersonic.common.pojo.enums.Text2SQLType;
import com.tencent.supersonic.headless.api.pojo.DataSetSchema;
import com.tencent.supersonic.headless.api.pojo.SchemaElement;
import com.tencent.supersonic.headless.api.pojo.SchemaElementMatch;
import com.tencent.supersonic.headless.chat.ChatQueryContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Force-recall time dimensions (including derived date dimensions such as expr=date(col)) when the
 * query text carries time granularity words like 每天/按天/每日/每周/按周/每月/按月. Those words describe
 * aggregation granularity rather than a field name, so name/keyword based recall cannot map them to
 * any dimension and the LLM is left with raw timestamp columns only (issue #25).
 */
@Slf4j
public class TimeGranularityMapper extends BaseMapper {

    private static final Pattern TIME_GRANULARITY_PATTERN = Pattern.compile(
            "每天|每日|按天|按日|逐日|日粒度|天粒度|按小时|每小时|小时粒度" + "|每周|按周|逐周|周粒度|每月|按月|逐月|月粒度|每季度|按季度|季度粒度"
                    + "|每年|按年|逐年|年粒度"
                    + "|by\\s+day|per\\s+day|group\\s+by\\s+(day|week|month|year)|daily|weekly|monthly|yearly|hourly",
            Pattern.CASE_INSENSITIVE);

    @Override
    public boolean accept(ChatQueryContext chatQueryContext) {
        return !(chatQueryContext.getRequest().getText2SQLType().equals(Text2SQLType.ONLY_RULE)
                || chatQueryContext.getMapInfo().isEmpty());
    }

    @Override
    public void doMap(ChatQueryContext chatQueryContext) {
        String queryText = chatQueryContext.getRequest().getQueryText();
        if (StringUtils.isBlank(queryText) || !TIME_GRANULARITY_PATTERN.matcher(queryText).find()) {
            return;
        }
        Map<Long, DataSetSchema> schemaMap =
                chatQueryContext.getSemanticSchema().getDataSetSchemaMap();
        Map<Long, List<SchemaElementMatch>> matchedDataSetMap =
                chatQueryContext.getMapInfo().getDataSetElementMatches();
        for (Long dataSetId : matchedDataSetMap.keySet()) {
            DataSetSchema dataSetSchema = schemaMap.get(dataSetId);
            if (Objects.isNull(dataSetSchema)) {
                continue;
            }
            List<SchemaElement> timeDims = dataSetSchema.getDimensions().stream()
                    .filter(SchemaElement::isTimeDimension).toList();
            for (SchemaElement schemaElement : timeDims) {
                addToSchemaMap(chatQueryContext.getMapInfo(), dataSetId,
                        SchemaElementMatch.builder().word(schemaElement.getName())
                                .element(schemaElement).detectWord(schemaElement.getName())
                                .similarity(1.0).build());
            }
        }
    }
}
