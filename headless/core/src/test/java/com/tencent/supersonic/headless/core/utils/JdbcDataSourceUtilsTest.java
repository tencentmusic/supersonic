package com.tencent.supersonic.headless.core.utils;

import com.tencent.supersonic.headless.api.pojo.enums.DataType;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class JdbcDataSourceUtilsTest {

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//localhost:1521/ORCL";
    private static final Set<String> ORACLE_DRIVER_CLASSES =
            Set.of("oracle.jdbc.OracleDriver", DataType.ORACLE.getDriver());

    @Test
    public void testIsSupportedDatasource_forOracleUrl() {
        assertEquals("oracle", JdbcDataSourceUtils.isSupportedDatasource(ORACLE_URL));
    }

    @Test
    public void testGetDriverClassName_forOracleUrl() throws Exception {
        String driverClassName = JdbcDataSourceUtils.getDriverClassName(ORACLE_URL);
        assertTrue(ORACLE_DRIVER_CLASSES.contains(driverClassName),
                "unexpected oracle driver class: " + driverClassName);
        assertNotNull(Class.forName(driverClassName));
    }

    @Test
    public void testOracleDriverClassLoadableFromClasspath() throws Exception {
        assertNotNull(Class.forName(DataType.ORACLE.getDriver()));
    }
}
