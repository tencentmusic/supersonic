package com.tencent.supersonic.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regression test for #2460: the standalone H2 schema capped
 * {@code s2_agent.chat_model_config} at varchar(6000), so an agent whose
 * serialized planner configuration (custom prompt with a data catalog and
 * worked examples) exceeded 6,000 characters failed to save with SQLSTATE
 * 22001, while the MySQL/PostgreSQL schemas already use text columns.
 */
public class H2SchemaTest {

    @Test
    public void agentConfigColumnsAreNotLengthCapped() throws Exception {
        String schema;
        try (InputStream in = getClass().getResourceAsStream("/db/schema-h2.sql")) {
            Assertions.assertNotNull(in, "db/schema-h2.sql must be on the classpath");
            schema = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String agentTable = extractCreateTable(schema, "s2_agent");
        for (String column : new String[] {"tool_config", "llm_config", "chat_model_config",
                "visual_config"}) {
            Matcher matcher = Pattern.compile("(?im)^\\s*" + column + "\\s+(\\w+)(\\(\\d+\\))?")
                    .matcher(agentTable);
            Assertions.assertTrue(matcher.find(), column + " missing from s2_agent");
            String type = matcher.group(1).toLowerCase(Locale.ROOT);
            Assertions.assertTrue(
                    type.equals("longvarchar") || type.equals("text") || type.equals("clob"),
                    column + " must use a text type like the MySQL/PostgreSQL schemas, not "
                            + matcher.group(0).trim());
        }
    }

    private static String extractCreateTable(String schema, String table) {
        Matcher matcher = Pattern.compile("(?is)create table if not exists\\s+`?" + table
                + "`?\\s*\\((.*?)\\)\\s*;").matcher(schema);
        Assertions.assertTrue(matcher.find(), table + " table definition not found");
        return matcher.group(1);
    }
}
