package com.tencent.supersonic.headless.core.adaptor.db;

import com.tencent.supersonic.headless.api.pojo.DBColumn;
import com.tencent.supersonic.headless.api.pojo.enums.FieldType;
import com.tencent.supersonic.headless.core.pojo.ConnectInfo;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * 规则建模路径主键/外键识别单测：用内存 H2 验证列元数据适配层接入 DatabaseMetaData.getPrimaryKeys/getImportedKeys
 * 后的列分类，以及无主外键库行为不变。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BaseDbAdaptorTest {

    private static final String DB_NAME = "rule_pk_fk";
    private static final String JDBC_URL =
            "jdbc:h2:mem:" + DB_NAME + ";DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";

    private final H2Adaptor adaptor = new H2Adaptor();

    @BeforeAll
    void initDatabase() throws SQLException {
        try (Connection connection = DriverManager.getConnection(JDBC_URL, "root", "");
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE t_rule_dept ("
                    + "dept_id INT PRIMARY KEY, dept_name VARCHAR(100))");
            statement.execute("CREATE TABLE t_rule_emp ("
                    + "emp_id BIGINT PRIMARY KEY, emp_name VARCHAR(100), dept_id INT, "
                    + "CONSTRAINT fk_emp_dept FOREIGN KEY (dept_id) REFERENCES t_rule_dept(dept_id))");
            statement.execute("CREATE TABLE t_rule_nokey (" + "visit_date DATE, visit_cnt INT)");
        }
    }

    private ConnectInfo connectInfo() {
        ConnectInfo connectInfo = new ConnectInfo();
        connectInfo.setUrl(JDBC_URL);
        connectInfo.setUserName("root");
        return connectInfo;
    }

    @Test
    void getColumnsMarksPrimaryKeyColumns() throws SQLException {
        List<DBColumn> columns = adaptor.getColumns(connectInfo(), DB_NAME, DB_NAME, "t_rule_dept");

        Assertions.assertEquals(FieldType.primary_key, fieldType(columns, "dept_id"));
        Assertions.assertEquals(FieldType.categorical, fieldType(columns, "dept_name"));
    }

    @Test
    void getColumnsMarksPrimaryKeyAndForeignKeyColumns() throws SQLException {
        List<DBColumn> columns = adaptor.getColumns(connectInfo(), DB_NAME, DB_NAME, "t_rule_emp");

        Assertions.assertEquals(FieldType.primary_key, fieldType(columns, "emp_id"));
        Assertions.assertEquals(FieldType.foreign_key, fieldType(columns, "dept_id"));
        Assertions.assertEquals(FieldType.categorical, fieldType(columns, "emp_name"));
    }

    @Test
    void getColumnsKeepsTypeClassificationForTableWithoutKeys() throws SQLException {
        List<DBColumn> columns =
                adaptor.getColumns(connectInfo(), DB_NAME, DB_NAME, "t_rule_nokey");

        Assertions.assertEquals(FieldType.time, fieldType(columns, "visit_date"));
        Assertions.assertEquals(FieldType.measure, fieldType(columns, "visit_cnt"));
    }

    private FieldType fieldType(List<DBColumn> columns, String columnName) {
        return columns.stream().filter(c -> columnName.equalsIgnoreCase(c.getColumnName()))
                .findFirst().map(DBColumn::getFieldType)
                .orElseThrow(() -> new AssertionError("column not found: " + columnName));
    }

}
