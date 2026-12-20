package com.tencent.supersonic.headless.api.pojo.response;

import com.tencent.supersonic.headless.api.pojo.DimValueMap;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceDimensionMetadata {

    private Long id;

    private Long modelId;

    private String modelName;

    private String modelBizName;

    private String name;

    private String bizName;

    private String description;

    private Integer status;

    private String type;

    private String semanticType;

    private String expr;

    private String dataType;

    private String alias;

    private List<DimValueMap> dimValueMaps;
}
