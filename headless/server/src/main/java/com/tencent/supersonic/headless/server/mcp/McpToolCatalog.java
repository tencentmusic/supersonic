package com.tencent.supersonic.headless.server.mcp;

import io.modelcontextprotocol.spec.McpSchema.JsonSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tool definitions exposed by the MCP server. */
public final class McpToolCatalog {

    public record ToolDef(String name, String description, JsonSchema inputSchema) {}

    private static final Map<String, Object> DB_PROP =
            Map.of("type", "integer", "description", "数据源/数据库连接 ID");

    private static final Map<String, Object> PAYLOAD_PROP = Map.of("type", "object", "description",
            "请求载荷，字段与 Headless BI 对应的模型/指标/维度/关系定义一致", "additionalProperties", true);

    private static final Map<String, Object> CHANGES_PROP =
            Map.of("type", "object", "description", "需要更新的字段集合", "additionalProperties", true);

    private static final Map<String, Object> MODEL_ID_PROP =
            Map.of("type", "integer", "description", "模型 ID");

    private static final Map<String, Object> METRIC_ID_PROP =
            Map.of("type", "integer", "description", "指标 ID");

    private static final Map<String, Object> DIMENSION_ID_PROP =
            Map.of("type", "integer", "description", "维度 ID");

    private static final Map<String, Object> RELATION_ID_PROP =
            Map.of("type", "integer", "description", "模型关系 ID");

    private static final Map<String, Object> DOMAIN_ID_PROP =
            Map.of("type", "integer", "description", "主题域 ID");

    private static final Map<String, Object> DATASET_ID_PROP =
            Map.of("type", "integer", "description", "数据集 ID（s2_data_set.id）");

    private static final Map<String, Object> DATASET_NAME_PROP =
            Map.of("type", "string", "description", "数据集名称");

    private static final Map<String, Object> DATASET_BIZ_NAME_PROP =
            Map.of("type", "string", "description", "可选，数据集英文名；缺省与 name 相同");

    private static final Map<String, Object> DATASET_DESCRIPTION_PROP =
            Map.of("type", "string", "description", "可选，数据集描述");

    private static final Map<String, Object> DATASET_CONFIGS_PROP =
            Map.of("type", "array", "description",
                    "模型覆盖配置 [{id: 模型 id, includesAll, dimensions?, metrics?}]；"
                            + "includesAll=true 覆盖该模型全部维度/指标，否则用 dimensions/metrics 指定纳入的字段 id",
                    "items", Map.of("type", "object", "additionalProperties", true));

    private static final Map<String, Object> DOMAIN_PARENT_PROP =
            Map.of("type", "integer", "description", "可选，父级主题域 ID；0 表示顶层主题域");

    private static final Map<String, Object> STATUS_PROP =
            Map.of("type", List.of("integer", "string"), "description", "状态：ONLINE/OFFLINE 或 1/2");

    private McpToolCatalog() {}

    public static List<ToolDef> tools() {
        List<ToolDef> tools = new ArrayList<>();
        tools.add(new ToolDef("list_datasources", "列出当前 token 可访问的数据源（数据库连接）",
                schema(Map.of(), List.of())));
        tools.add(new ToolDef("get_datasource_metadata", "查看数据源下的语义元数据：模型（含字段/指标/维度）、指标、维度或模型关系。"
                + "过滤参数真实生效：keyword 对 name/bizName/description 做大小写不敏感的子串匹配；"
                + "name 按名称或英文名精确或子串匹配；entity（MODEL/METRIC/DIMENSION/MODEL_RELA）"
                + "、modelId、keyword、name 可单独或组合使用；未传 entity 时按模型级过滤并保留命中模型间的关系；" + "无匹配时返回空集合",
                schema(mapOf("databaseId", DB_PROP, "entity",
                        Map.of("type", "string", "enum",
                                List.of("MODEL", "METRIC", "DIMENSION", "MODEL_RELA"),
                                "description", "可选，元数据类型"),
                        "name", Map.of("type", "string", "description", "可选，按名称或 bizName 过滤"),
                        "keyword",
                        Map.of("type", "string", "description",
                                "可选，对 name/bizName/description 做大小写不敏感子串匹配"),
                        "modelId",
                        Map.of("type", "integer", "description", "可选，仅查看某个模型（或其下指标/维度）")),
                        List.of("databaseId"))));
        tools.add(new ToolDef("preview_model_build", "按表或 SQL 预览自动建模结果（只读、不落库）。payload 权威形状："
                + "{db?, table | tables(数组) | sql, name?, bizName?, "
                + "columnNames?: {列名: 显示名}, columnAggs?: {列名: 聚合}, " + "models?: {表名: 调整后的模型结构}}。"
                + "返回 {…payload 原字段, models: {表名: {name, bizName, description, "
                + "semanticColumns: [{columnName, name(显示名), dataType, comment, "
                + "filedType, agg, expr}]}}}（每列只保留一条语义定义，重复列已去重），"
                + "整体可直接作为 create_model 的 payload。" + "自动分类规则（与 create_model 完全一致）："
                + "列名为 id 或以 _id 结尾 → categorical 维度(agg NONE)；"
                + "DATE/DATETIME/TIMESTAMP/TIME 列 → 按命名优先级 "
                + "created_at > ts > create_time > updated_at > 列序选一个主时间列置 partition_time，"
                + "其余时间列归为 categorical；BLOB/CLOB/TEXT 等长文本大字段不建模；"
                + "其余数值列 → measure，默认 agg=SUM（可用 columnAggs 或 models 覆盖为 AVG 等）",
                schema(mapOf("databaseId", DB_PROP, "payload", PAYLOAD_PROP),
                        List.of("databaseId", "payload"))));
        tools.add(new ToolDef("create_model", "创建语义模型。payload 权威形状三选一："
                + "① 自动建模 {db?, table | tables(数组) | sql, name?, bizName?, "
                + "domainId?, columnNames?: {列名: 显示名}, columnAggs?: {列名: 聚合}, "
                + "models?: {表名: 调整后的模型结构}}，分类规则同 preview_model_build "
                + "（id/_id 列 → 维度；主时间列 partition_time；长文本不建模；数值列默认 SUM）；"
                + "② 完整定义 {name, bizName, modelDetail: {queryType, tableQuery | sqlQuery, "
                + "dimensions[], metrics[], identifiers[]}}，dimensions 元素：{ name, bizName, expr, "
                + "fieldName?, type(categorical|time)?, dateFormat?, dataType?, description?, "
                + "isCreateDimension? }，metrics 元素支持直建并与 dimensions 一样落库："
                + "{ name, bizName, expr, agg, description? }；"
                + "③ 预览回传：把 preview_model_build 的返回整体作为 payload " + "（可先改 models 里的列名/类型/agg）。"
                + "创建成功后模型自动内置「记录数」指标（bizName=record_count, expr=count(1)）。"
                + "返回：单表或 SQL → 模型对象；tables 为多表时逐表返回 "
                + "[{table, modelId, name} | {table, error}]，单表失败不影响其余，"
                + "此时 name/bizName/description 被忽略（模型名默认表名）。" + "出现未知顶层字段会返回参数错误而不是静默忽略",
                schema(mapOf("databaseId", DB_PROP, "payload", PAYLOAD_PROP),
                        List.of("databaseId", "payload"))));
        tools.add(new ToolDef("update_model",
                "更新模型：changes 可包含 name/bizName/description/filterSql/modelDetail/fields/sql/table/status",
                schema(mapOf("databaseId", DB_PROP, "modelId", MODEL_ID_PROP, "changes",
                        CHANGES_PROP), List.of("databaseId", "modelId", "changes"))));
        tools.add(new ToolDef("delete_model", "删除模型（级联删除其下指标和维度）",
                schema(mapOf("databaseId", DB_PROP, "modelId", MODEL_ID_PROP),
                        List.of("databaseId", "modelId"))));
        tools.add(new ToolDef("update_model_status", "批量更新模型状态：status 支持 ONLINE/OFFLINE 或 1/2",
                schema(mapOf("databaseId", DB_PROP, "modelIds",
                        Map.of("type", "array", "items", Map.of("type", "integer")), "status",
                        STATUS_PROP), List.of("databaseId", "modelIds", "status"))));
        tools.add(new ToolDef("create_metric",
                "在指定模型下创建指标。payload 权威形状：{name, bizName, description?, "
                        + "metricDefineType: MEASURE|FIELD|METRIC, expr, defaultAgg?, alias/aliases?}。"
                        + "MEASURE：expr 为度量表达式，不可含聚合函数（如 expr=pv, defaultAgg=SUM）；"
                        + "FIELD：expr 必须含聚合函数，可直接写 count(1) 表达行数口径；"
                        + "METRIC：基于已有指标表达式。未传 domainId 时自动继承所属模型的 domainId，"
                        + "创建后 get_datasource_metadata(modelId) 立即可见。"
                        + "模型创建时已自动内置「记录数」（bizName=record_count），重复创建同名指标会报错",
                schema(mapOf("databaseId", DB_PROP, "modelId", MODEL_ID_PROP, "payload",
                        PAYLOAD_PROP), List.of("databaseId", "modelId", "payload"))));
        tools.add(new ToolDef("update_metric",
                "更新指标：changes 可包含 name/bizName/description/expr/defaultAgg/agg/alias 等",
                schema(mapOf("databaseId", DB_PROP, "metricId",
                        Map.of("type", "integer", "description", "指标 ID"), "changes", CHANGES_PROP),
                        List.of("databaseId", "metricId", "changes"))));
        tools.add(new ToolDef("delete_metric", "删除指标",
                schema(mapOf("databaseId", DB_PROP, "metricId", METRIC_ID_PROP),
                        List.of("databaseId", "metricId"))));
        tools.add(new ToolDef("update_metric_status", "更新指标状态（ONLINE/OFFLINE 或 1/2）",
                schema(mapOf("databaseId", DB_PROP, "metricIds",
                        Map.of("type", "array", "items", Map.of("type", "integer")), "status",
                        STATUS_PROP), List.of("databaseId", "metricIds", "status"))));
        tools.add(new ToolDef("create_dimension",
                "在指定模型下创建维度：payload 支持 name/bizName/expr/type/semanticType/dataType/alias/dimValueMaps 等",
                schema(mapOf("databaseId", DB_PROP, "modelId", MODEL_ID_PROP, "payload",
                        PAYLOAD_PROP), List.of("databaseId", "modelId", "payload"))));
        tools.add(new ToolDef("update_dimension",
                "更新维度：changes 可包含 name/bizName/description/expr/type/semanticType/alias/dimValueMaps 等",
                schema(mapOf("databaseId", DB_PROP, "dimensionId",
                        Map.of("type", "integer", "description", "维度 ID"), "changes", CHANGES_PROP),
                        List.of("databaseId", "dimensionId", "changes"))));
        tools.add(new ToolDef("delete_dimension", "删除维度",
                schema(mapOf("databaseId", DB_PROP, "dimensionId", DIMENSION_ID_PROP),
                        List.of("databaseId", "dimensionId"))));
        tools.add(new ToolDef("update_dimension_status", "更新维度状态（ONLINE/OFFLINE 或 1/2）",
                schema(mapOf("databaseId", DB_PROP, "dimensionIds",
                        Map.of("type", "array", "items", Map.of("type", "integer")), "status",
                        STATUS_PROP), List.of("databaseId", "dimensionIds", "status"))));
        tools.add(new ToolDef("create_model_relation",
                "创建模型关系：payload 包含 fromModelId/toModelId（或 fromModelName/toModelName）、joinType、joinConditions、domainId；"
                        + "joinType 权威取值 left join/inner join/right join（简写 left/inner/right 自动归一，其他值报错）；"
                        + "joinConditions 每项为 {leftField, rightField, operator}，operator 缺省按 =（EQUALS）处理且字段必须存在于对应模型；"
                        + "注意数据集内所有模型应至少被一条关系连通，孤立模型会导致语义图报 Graph must contain the sink vertex",
                schema(mapOf("databaseId", DB_PROP, "payload", PAYLOAD_PROP),
                        List.of("databaseId", "payload"))));
        tools.add(new ToolDef("update_model_relation",
                "更新模型关系：payload 包含 id 及需要修改的 joinType/joinConditions 等；joinType 仅接受 left join/inner join/right join（简写自动归一），"
                        + "joinConditions 每项为 {leftField, rightField, operator}（缺 operator 补 =）",
                schema(mapOf("databaseId", DB_PROP, "payload", PAYLOAD_PROP),
                        List.of("databaseId", "payload"))));
        tools.add(new ToolDef("delete_model_relation", "删除模型关系",
                schema(mapOf("databaseId", DB_PROP, "relationId", RELATION_ID_PROP),
                        List.of("databaseId", "relationId"))));
        tools.add(new ToolDef("list_table_schemas",
                "列出已同步到本地的数据源表结构摘要，可按数据源与关键词过滤；未同步的表不可见，"
                        + "请先用 sync_table_schemas 同步",
                schema(mapOf("databaseId",
                        Map.of("type", "integer", "description", "可选，数据源/数据库连接 ID"), "keyword",
                        Map.of("type", "string", "description", "可选，按库名或表名模糊过滤")), List.of())));
        tools.add(new ToolDef("get_table_schema", "查看某张已同步表的列结构（列名、数据类型、注释等）；"
                + "未同步的表返回提示，请先调用 sync_table_schemas 同步", schema(
                mapOf("databaseId", DB_PROP, "db", Map.of("type", "string", "description", "库名"),
                        "table", Map.of("type", "string", "description", "表名")),
                List.of("databaseId", "db", "table"))));
        tools.add(new ToolDef("sync_table_schemas",
                "同步数据源的表结构到本地（建模前置步骤：未同步的表无法查看列结构/无法作为已同步表引用）。"
                        + "参数 {databaseId, db?, catalog?, tables?}：tables 缺省同步该数据源全部库的全部表；"
                        + "tables 传表名数组时只同步指定表（可配合 db 指定库；不传 db 时自动在各库中定位表）。"
                        + "返回逐表同步结果 [{db, table, status: synced, columnCount, id}]"
                        + "，失败的表为 [{db, table, status: failed, error}]，单表失败不影响其余",
                schema(mapOf("databaseId", DB_PROP, "db",
                        Map.of("type", "string", "description", "可选，库名；缺省同步全部库"), "catalog",
                        Map.of("type", "string", "description", "可选，catalog（部分数据源需要）"),
                        "tables",
                        Map.of("type", "array", "description", "可选，表名数组；缺省同步全部表",
                                "items", Map.of("type", "string"))),
                        List.of("databaseId"))));
        tools.add(new ToolDef("delete_table_schema",
                "删除已同步的表结构记录（sync_table_schemas 同步产生的本地记录，id 见 list_table_schemas）："
                        + "仅删除同步记录本身，不影响数据源里的表，也不影响已基于该表创建的模型。"
                        + "参数 {databaseId, schemaId} 直接删，或 {databaseId, table}（可加 db 区分同名表）"
                        + "按表名定位后删，两者同时传入以 schemaId 为准。"
                        + "返回 {status: deleted, schemaId, databaseId, db, table}；"
                        + "记录不存在时返回 {status: not_found, message} 而非报错",
                schema(mapOf("databaseId", DB_PROP, "schemaId",
                        Map.of("type", "integer", "description",
                                "可选，表结构记录 id（list_table_schemas 返回的 id）"),
                        "table",
                        Map.of("type", "string", "description",
                                "可选，表名；与 schemaId 二选一，同时传入时以 schemaId 为准"),
                        "db", Map.of("type", "string", "description", "可选，库名；按表名删除且同名表分布多库时用于区分")),
                        List.of("databaseId"))));
        tools.add(new ToolDef("list_domains",
                "列出主题域（id、名称、英文名、描述、父级、完整路径），可按关键词模糊过滤名称/英文名/描述；主题域是全局语义分组，不受数据源绑定限制", schema(
                        mapOf("keyword",
                                Map.of("type", "string", "description", "可选，按名称、英文名或描述模糊过滤")),
                        List.of())));
        tools.add(new ToolDef("create_domain",
                "创建主题域：name、bizName 必填，description 可选，parentId 可选（默认 0 顶层）；主题域是全局语义分组，不受数据源绑定限制",
                schema(mapOf("name", Map.of("type", "string", "description", "主题域名称"), "bizName",
                        Map.of("type", "string", "description", "主题域英文名"), "description",
                        Map.of("type", "string", "description", "可选，主题域描述"), "parentId",
                        DOMAIN_PARENT_PROP), List.of("name", "bizName"))));
        tools.add(new ToolDef("update_domain",
                "按 domainId 修改主题域：只更新传入的 name/bizName/description/parentId，未传字段保持原值；主题域是全局语义分组，不受数据源绑定限制",
                schema(mapOf("domainId", DOMAIN_ID_PROP, "name",
                        Map.of("type", "string", "description", "可选，主题域名称"), "bizName",
                        Map.of("type", "string", "description", "可选，主题域英文名"), "description",
                        Map.of("type", "string", "description", "可选，主题域描述"), "parentId",
                        DOMAIN_PARENT_PROP), List.of("domainId"))));
        tools.add(new ToolDef("list_datasets",
                "列出数据集（id、名称、英文名、描述、所属主题域、覆盖的模型、状态），" + "可按关键词模糊过滤名称/英文名/描述；数据集是 chat 层查询的语义实体，"
                        + "与主题域一样是全局资源，不受数据源绑定限制",
                schema(mapOf("keyword",
                        Map.of("type", "string", "description", "可选，按名称、英文名或描述模糊过滤")), List.of())));
        tools.add(new ToolDef("create_dataset",
                "创建数据集：name、domainId、dataSetModelConfigs 必填，bizName/description 可选"
                        + "（bizName 缺省与 name 相同）；dataSetModelConfigs 为"
                        + " [{id: 模型 id, includesAll, dimensions?, metrics?}]，id 必须是既有模型 id"
                        + "（不存在会报错）。建模完成后必须 create_dataset 建数据集才能在 chat 使用："
                        + "create_agent/bind_agent_datasets 的 datasetIds 必须是此处返回的数据集 id"
                        + "（s2_data_set.id），模型 id 不能直接当数据集用；返回创建后的数据集（含 id）",
                schema(mapOf("name", DATASET_NAME_PROP, "bizName", DATASET_BIZ_NAME_PROP,
                        "description", DATASET_DESCRIPTION_PROP, "domainId", DOMAIN_ID_PROP,
                        "dataSetModelConfigs", DATASET_CONFIGS_PROP),
                        List.of("name", "domainId", "dataSetModelConfigs"))));
        tools.add(new ToolDef("update_dataset",
                "按 datasetId 更新数据集：只更新传入的 name/bizName/description/dataSetModelConfigs，"
                        + "未传字段保持原值；dataSetModelConfigs 形状同 create_dataset；" + "返回更新后的数据集",
                schema(mapOf("datasetId", DATASET_ID_PROP, "name", DATASET_NAME_PROP, "bizName",
                        DATASET_BIZ_NAME_PROP, "description", DATASET_DESCRIPTION_PROP,
                        "dataSetModelConfigs", DATASET_CONFIGS_PROP), List.of("datasetId"))));
        tools.add(new ToolDef("delete_dataset", "删除数据集（软删除，chat 侧立即不可解析）",
                schema(mapOf("datasetId", DATASET_ID_PROP), List.of("datasetId"))));
        return tools;
    }

    private static JsonSchema schema(Map<String, Object> properties, List<String> required) {
        return new JsonSchema("object", properties, required, true, null, null);
    }

    private static Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
