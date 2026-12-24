package com.tencent.supersonic.headless.api.pojo.response;

import com.google.common.collect.Lists;
import com.tencent.supersonic.common.pojo.JoinCondition;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DatasourceRelationMetadata {

    private Long id;

    private Long domainId;

    private Long fromModelId;

    private String fromModelName;

    private Long toModelId;

    private String toModelName;

    private String joinType;

    @Builder.Default
    private List<JoinCondition> joinConditions = Lists.newArrayList();
}
