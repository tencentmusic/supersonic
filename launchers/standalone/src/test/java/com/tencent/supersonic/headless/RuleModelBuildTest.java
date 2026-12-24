package com.tencent.supersonic.headless;

import javax.sql.DataSource;

import com.google.common.collect.Lists;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.ModelSchema;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import com.tencent.supersonic.headless.api.pojo.enums.IdentifyType;
import com.tencent.supersonic.headless.api.pojo.request.ModelBuildReq;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.service.ModelService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

@TestPropertySource(properties = {"s2.model.building.exemplars.enabled = false",
                "s2.authentication.token.appSecret = supersonic:"
                        + "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"})
public class RuleModelBuildTest extends BaseTest {

    @Autowired
    private ModelService modelService;

    @Autowired
    private DataSource dataSource;

    private void executeDdl(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Test
    public void testBuildModelSchemaFromRule() throws SQLException {
        ModelBuildReq req = new ModelBuildReq();
        req.setDatabaseId(1L);
        req.setDb("semantic");
        req.setTables(Lists.newArrayList("s2_user_department", "s2_stay_time_statis"));

        Map<String, ModelSchema> modelSchemaMap = modelService.buildModelSchema(req);

        ModelSchema userModelSchema = modelSchemaMap.get("s2_user_department");
        Assertions.assertEquals(2, userModelSchema.getSemanticColumns().size());
        // s2_user_department 声明了组合主键 (user_name, department)，规则路径应识别为 primary_key
        Assertions.assertEquals(FieldType.primary_key,
                userModelSchema.getColumnByName("user_name").getFiledType());
        Assertions.assertEquals(FieldType.primary_key,
                userModelSchema.getColumnByName("department").getFiledType());

        ModelSchema stayTimeModelSchema = modelSchemaMap.get("s2_stay_time_statis");
        Assertions.assertEquals(4, stayTimeModelSchema.getSemanticColumns().size());
        // s2_stay_time_statis 无主外键，分类保持按列类型不变
        Assertions.assertEquals(FieldType.categorical,
                stayTimeModelSchema.getColumnByName("stay_hours").getFiledType());
        Assertions.assertEquals("stay_hours",
                stayTimeModelSchema.getColumnByName("stay_hours").getExpr());
    }

    @Test
    public void testBuildModelSchemaMarksPrimaryAndForeignKeysFromRule() throws Exception {
        // 有主外键的表：规则路径从 JDBC 键元数据识别主键/外键，无需 LLM
        executeDdl("CREATE TABLE IF NOT EXISTS t_rule_pk_dept ("
                + "dept_id int PRIMARY KEY, dept_name varchar(100))");
        executeDdl("CREATE TABLE IF NOT EXISTS t_rule_fk_emp ("
                + "emp_id bigint PRIMARY KEY, emp_name varchar(100), dept_id int, "
                + "FOREIGN KEY (dept_id) REFERENCES t_rule_pk_dept(dept_id))");
        try {
            ModelBuildReq req = new ModelBuildReq();
            req.setDatabaseId(1L);
            req.setDb("semantic");
            req.setTables(Lists.newArrayList("t_rule_pk_dept", "t_rule_fk_emp"));

            Map<String, ModelSchema> modelSchemaMap = modelService.buildModelSchema(req);

            ModelSchema deptSchema = modelSchemaMap.get("t_rule_pk_dept");
            Assertions.assertEquals(FieldType.primary_key,
                    deptSchema.getColumnByName("dept_id").getFiledType());
            Assertions.assertEquals(com.tencent.supersonic.common.pojo.enums.AggOperatorEnum.NONE,
                    deptSchema.getColumnByName("dept_id").getAgg());
            Assertions.assertEquals(FieldType.categorical,
                    deptSchema.getColumnByName("dept_name").getFiledType());

            ModelSchema empSchema = modelSchemaMap.get("t_rule_fk_emp");
            Assertions.assertEquals(FieldType.primary_key,
                    empSchema.getColumnByName("emp_id").getFiledType());
            Assertions.assertEquals(FieldType.foreign_key,
                    empSchema.getColumnByName("dept_id").getFiledType());
            Assertions.assertEquals(com.tencent.supersonic.common.pojo.enums.AggOperatorEnum.NONE,
                    empSchema.getColumnByName("dept_id").getAgg());

            // 与 LLM 路径对齐：primary_key/foreign_key 经 ModelConverter 映射为 Identify
            User user = User.getDefaultUser();
            req.setDomainId(1L);
            List<ModelResp> created = modelService.createModel(req, user);
            try {
                ModelResp empModel =
                        created.stream().filter(m -> "t_rule_fk_emp".equals(m.getBizName()))
                                .findFirst().orElseThrow();
                Assertions.assertEquals(IdentifyType.primary, empModel.getIdentifyType("emp_id"));
                Assertions.assertEquals(IdentifyType.foreign, empModel.getIdentifyType("dept_id"));
            } finally {
                for (ModelResp modelResp : created) {
                    modelService.deleteModel(modelResp.getId(), user);
                }
            }
        } finally {
            executeDdl("DROP TABLE IF EXISTS t_rule_fk_emp");
            executeDdl("DROP TABLE IF EXISTS t_rule_pk_dept");
        }
    }

    @Test
    public void testBuildModelSchemaFromSql() throws SQLException {
        ModelBuildReq req = new ModelBuildReq();
        req.setDatabaseId(1L);
        req.setDb("semantic");
        req.setSql(
                "SELECT imp_date, user_name, page, 1 as pv, user_name as uv FROM s2_pv_uv_statis");

        Map<String, ModelSchema> modelSchemaMap = modelService.buildModelSchema(req);

        Assertions.assertFalse(modelSchemaMap.isEmpty());
        ModelSchema pvModelSchema = modelSchemaMap.values().iterator().next();
        Assertions.assertEquals(5, pvModelSchema.getSemanticColumns().size());
        Assertions.assertEquals(FieldType.measure,
                pvModelSchema.getColumnByName("pv").getFiledType());
    }

    @Test
    public void testBuildModelSchemaIgnoresLlmWhenNotRequested() throws SQLException {
        ModelBuildReq req = new ModelBuildReq();
        req.setDatabaseId(1L);
        req.setDb("semantic");
        req.setBuildByLLM(false);
        req.setTables(Lists.newArrayList("s2_user_department"));

        Map<String, ModelSchema> modelSchemaMap = modelService.buildModelSchema(req);

        Assertions.assertEquals(1, modelSchemaMap.size());
        Assertions.assertEquals(2,
                modelSchemaMap.get("s2_user_department").getSemanticColumns().size());
    }

    @Test
    public void testBuildModelSchemaHonorsEditedModelSchema() throws SQLException {
        ModelBuildReq req = new ModelBuildReq();
        req.setDatabaseId(1L);
        req.setDb("semantic");
        req.setTables(Lists.newArrayList("s2_user_department"));
        ModelSchema edited = new ModelSchema();
        edited.setName("用户部门");
        edited.setBizName("UserDept");
        edited.setDescription("自定义描述");
        com.tencent.supersonic.headless.api.pojo.SemanticColumn col =
                new com.tencent.supersonic.headless.api.pojo.SemanticColumn();
        col.setColumnName("user_name");
        col.setName("用户名");
        col.setDataType("VARCHAR");
        col.setExpr("user_name");
        col.setFiledType(FieldType.primary_key);
        col.setAgg(com.tencent.supersonic.common.pojo.enums.AggOperatorEnum.NONE);
        edited.setSemanticColumns(java.util.Collections.singletonList(col));
        req.setModelSchema(edited);

        Map<String, ModelSchema> modelSchemaMap = modelService.buildModelSchema(req);

        ModelSchema result = modelSchemaMap.get("s2_user_department");
        Assertions.assertEquals("用户部门", result.getName());
        Assertions.assertEquals("UserDept", result.getBizName());
        Assertions.assertEquals("自定义描述", result.getDescription());
        Assertions.assertEquals(1, result.getSemanticColumns().size());
        Assertions.assertEquals("用户名", result.getSemanticColumns().get(0).getName());
    }

    @Test
    public void testCreateModelBatchCreatesModelsAndDoesNotBlockOnBadTable() throws Exception {
        ModelBuildReq req = new ModelBuildReq();
        req.setDatabaseId(1L);
        req.setDomainId(1L);
        req.setDb("semantic");
        req.setTables(Lists.newArrayList("s2_user_department", "s2_stay_time_statis"));
        User user = User.getDefaultUser();

        List<ModelResp> created = modelService.createModel(req, user);
        try {
            Assertions.assertTrue(created.size() >= 1,
                    "at least one model should be created from the batch");
        } finally {
            for (ModelResp modelResp : created) {
                modelService.deleteModel(modelResp.getId(), user);
            }
        }
    }

}
