package com.tencent.supersonic.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regression test for #2457: {@code s2_chat.last_question} and
 * {@code s2_chat_statistics.query_text} were varchar(200) in the H2,
 * PostgreSQL and MySQL schemas, while {@code s2_chat_parse.query_text}
 * accepts varchar(500). A parsed question of 201-500 characters therefore
 * failed with SQLSTATE 22001 when execution saved the chat state.
 */
public class ChatSchemaTest {

    @Test
    public void chatQuestionColumnsFitParseStorageLimit() throws Exception {
        for (String resource : new String[] {"/db/schema-h2.sql", "/db/schema-postgres.sql",
                "/db/schema-mysql.sql"}) {
            String schema = readResource(resource);
            assertColumnLengthAtLeast(schema, "s2_chat", "last_question", 500, resource);
            assertColumnLengthAtLeast(schema, "s2_chat_statistics", "query_text", 500, resource);
        }
    }

    private static String readResource(String resource) throws Exception {
        try (InputStream in = ChatSchemaTest.class.getResourceAsStream(resource)) {
            Assertions.assertNotNull(in, resource + " must be on the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void assertColumnLengthAtLeast(String schema, String table, String column,
            int minLength, String resource) {
        Matcher tableMatcher = Pattern
                .compile("(?is)create table if not exists\\s+`?" + table + "`?\\s*\\((.*?)\\)\\s*;")
                .matcher(schema);
        Assertions.assertTrue(tableMatcher.find(),
                table + " table definition not found in " + resource);
        Matcher columnMatcher = Pattern
                .compile("(?im)^\\s*`?" + column + "`?\\s+(\\w+)(?:\\((\\d+)\\))?")
                .matcher(tableMatcher.group(1));
        Assertions.assertTrue(columnMatcher.find(),
                column + " missing from " + table + " in " + resource);
        String type = columnMatcher.group(1).toLowerCase(Locale.ROOT);
        if (type.contains("text") || type.equals("longvarchar") || type.equals("clob")) {
            return;
        }
        Assertions.assertNotNull(columnMatcher.group(2),
                column + " in " + resource + " has no length: " + columnMatcher.group(0).trim());
        Assertions.assertTrue(Integer.parseInt(columnMatcher.group(2)) >= minLength,
                column + " in " + resource + " must fit the varchar(500) parse storage limit, not "
                        + columnMatcher.group(0).trim());
    }
}
