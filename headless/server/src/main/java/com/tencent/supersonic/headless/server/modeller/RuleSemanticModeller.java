package com.tencent.supersonic.headless.server.modeller;

import com.tencent.supersonic.common.pojo.enums.AggOperatorEnum;
import com.tencent.supersonic.headless.api.pojo.DBColumn;
import com.tencent.supersonic.headless.api.pojo.DbSchema;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.SemanticColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
public class RuleSemanticModeller implements SemanticModeller {

    @Override
    public void build(DbSchema dbSchema, List<DbSchema> dbSchemas, ModelSchema modelSchema,
            ModelBuildReq modelBuildReq) {
        List<SemanticColumn> semanticColumns =
                dbSchema.getDbColumns().stream().map(this::convert).collect(Collectors.toList());
        modelSchema.setSemanticColumns(semanticColumns);
    }

    private SemanticColumn convert(DBColumn dbColumn) {
        SemanticColumn semanticColumn = new SemanticColumn();
        semanticColumn.setName(dbColumn.getColumnName());
        semanticColumn.setColumnName(dbColumn.getColumnName());
        semanticColumn.setExpr(dbColumn.getColumnName());
        semanticColumn.setComment(dbColumn.getComment());
        semanticColumn.setDataType(dbColumn.getDataType());
        semanticColumn.setFiledType(dbColumn.getFieldType());
        if (isKeyColumn(dbColumn)) {
            // 主键/外键默认归为维度：不参与聚合，由 ModelConverter 的 primary_key/foreign_key
            // 映射管道转成 Identify
            semanticColumn.setAgg(AggOperatorEnum.NONE);
        } else if (FieldType.measure.equals(dbColumn.getFieldType())) {
            semanticColumn.setAgg(AggOperatorEnum.SUM);
        }
        return semanticColumn;
    }

    private boolean isKeyColumn(DBColumn dbColumn) {
        return FieldType.primary_key.equals(dbColumn.getFieldType())
                || FieldType.foreign_key.equals(dbColumn.getFieldType());
    }

}
