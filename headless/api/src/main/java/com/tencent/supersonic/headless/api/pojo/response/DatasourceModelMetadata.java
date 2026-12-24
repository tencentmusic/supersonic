package com.tencent.supersonic.headless.api.pojo.response;

import com.google.common.collect.Lists;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceModelMetadata {

    private Long id;

    private Long databaseId;

    private Long domainId;

    private String name;

    private String bizName;

    private String description;

    private Integer status;

    private String filterSql;

    private String queryType;

    private String tableQuery;

    private String sqlQuery;

    @Builder.Default
    private List<String> fields = Lists.newArrayList();

    private Integer fieldCount;

    private Integer metricCount;

    private Integer dimensionCount;

    @Builder.Default
    private List<DatasourceMetricMetadata> metrics = Lists.newArrayList();

    @Builder.Default
    private List<DatasourceDimensionMetadata> dimensions = Lists.newArrayList();
}
