package com.tencent.supersonic.headless;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tencent.supersonic.BaseApplication;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class DatabaseParametersTest extends BaseApplication {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TokenService tokenService;

    private String adminJwt() {
        UserWithPassword admin = UserWithPassword.get(1L, "admin", "admin", "admin@email", "", 1);
        return tokenService.generateToken(UserWithPassword.convert(admin), 3600_000L);
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<Map<String, Object>>> getDatabaseParameters() throws Exception {
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port
                        + "/api/semantic/database/getDatabaseParameters"))
                .header("Authorization", "Bearer " + adminJwt()).GET().build();
        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        Map<String, Object> body =
                objectMapper.readValue(response.body(), new TypeReference<>() {});
        assertEquals(200, ((Number) body.get("code")).intValue(), String.valueOf(body.get("msg")));
        return (Map<String, List<Map<String, Object>>>) body.get("data");
    }

    @Test
    public void testGetDatabaseParametersContainsOracle() throws Exception {
        Map<String, List<Map<String, Object>>> parameters = getDatabaseParameters();

        assertTrue(parameters.containsKey("ORACLE"), "ORACLE should be selectable");
        List<String> oracleParamNames = parameters.get("ORACLE").stream()
                .map(param -> String.valueOf(param.get("name"))).collect(Collectors.toList());
        assertTrue(oracleParamNames.contains("url"), "missing url param: " + oracleParamNames);
        assertTrue(oracleParamNames.contains("username"),
                "missing username param: " + oracleParamNames);
        assertTrue(oracleParamNames.contains("password"),
                "missing password param: " + oracleParamNames);
        Map<String, Object> urlParam = parameters.get("ORACLE").stream()
                .filter(param -> "url".equals(param.get("name"))).findFirst().orElseThrow();
        assertTrue(String.valueOf(urlParam.get("value")).startsWith("jdbc:oracle:thin:@"),
                "unexpected oracle url hint: " + urlParam.get("value"));
    }

    @Test
    public void testGetDatabaseParametersKeepsExistingTypesAndOtherLast() throws Exception {
        Map<String, List<Map<String, Object>>> parameters = getDatabaseParameters();
        List<String> types = List.copyOf(parameters.keySet());

        assertTrue(
                types.containsAll(List.of("H2", "CLICKHOUSE", "MYSQL", "POSTGRESQL", "HANADB",
                        "STARROCKS", "KYUUBI", "PRESTO", "TRINO", "ORACLE", "OTHER")),
                "unexpected database types: " + types);
        assertEquals("OTHER", types.get(types.size() - 1), "OTHER should stay last: " + types);
    }
}
