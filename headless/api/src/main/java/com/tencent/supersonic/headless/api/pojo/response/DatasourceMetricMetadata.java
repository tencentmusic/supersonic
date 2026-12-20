package com.tencent.supersonic.headless.api.pojo.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceMetricMetadata {

    private Long id;

    private Long modelId;

    private String modelName;

    private String modelBizName;

    private String name;

    private String bizName;

    private String description;

    private Integer status;

    private String type;

    private String expr;

    private String defaultAgg;

    private String alias;
}
