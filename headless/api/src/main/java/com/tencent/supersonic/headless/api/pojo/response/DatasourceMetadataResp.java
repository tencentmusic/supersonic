package com.tencent.supersonic.headless.api.pojo.response;

import com.google.common.collect.Lists;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Unified, datasource-scoped view of semantic metadata (models with their metrics and dimensions,
 * plus model relations).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceMetadataResp {

    private Long databaseId;

    private String databaseName;

    @Builder.Default
    private List<DatasourceModelMetadata> models = Lists.newArrayList();

    @Builder.Default
    private List<DatasourceRelationMetadata> relations = Lists.newArrayList();
}
