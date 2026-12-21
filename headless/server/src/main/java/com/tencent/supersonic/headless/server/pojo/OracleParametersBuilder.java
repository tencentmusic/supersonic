package com.tencent.supersonic.headless.server.pojo;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Slf4j
public class OracleParametersBuilder extends DefaultParametersBuilder {

    private static final String DEFAULT_JDBC_URL = "jdbc:oracle:thin:@localhost:1521:ORCL";

    @Override
    public List<DatabaseParameter> build() {
        List<DatabaseParameter> databaseParameters = super.build();
        databaseParameters.stream().filter(param -> "url".equals(param.getName())).findFirst()
                .ifPresent(param -> param.setValue(DEFAULT_JDBC_URL));
        return databaseParameters;
    }
}
