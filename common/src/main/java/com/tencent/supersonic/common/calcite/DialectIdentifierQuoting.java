package com.tencent.supersonic.common.calcite;

import com.tencent.supersonic.common.pojo.enums.EngineType;
import org.apache.calcite.sql.parser.SqlParser;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared helpers for dialects that must keep reserved-word identifiers quoted while leaving
 * plain identifiers unquoted. Calcite's SqlDialect quotes either nothing or everything;
 * these engines accept unquoted plain identifiers and require quotes around reserved words.
 */
final class DialectIdentifierQuoting {

    private static final Map<String, Boolean> RESERVED_LOOKUP = new ConcurrentHashMap<>();

    private DialectIdentifierQuoting() {
    }

    static boolean identifierNeedsQuoting(String name, Set<String> engineReservedWords) {
        if (name == null || !name.matches("[A-Za-z_$#][A-Za-z0-9_$#]*")) {
            return true;
        }
        String upper = name.toUpperCase(Locale.ROOT);
        return RESERVED_LOOKUP.computeIfAbsent(upper,
                key -> engineReservedWords.contains(key) || failsToParseUnquoted(key));
    }

    private static boolean failsToParseUnquoted(String upperName) {
        try {
            SqlParser parser = SqlParser.create("SELECT " + upperName.toLowerCase(Locale.ROOT)
                            + " FROM t",
                    Configuration.getParserConfig(EngineType.MYSQL));
            parser.parseQuery();
            return false;
        } catch (Exception e) {
            return true;
        }
    }
}
