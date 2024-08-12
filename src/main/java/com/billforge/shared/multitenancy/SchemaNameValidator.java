package com.billforge.shared.multitenancy;

import com.billforge.shared.constant.SchemaConstants;

import java.util.regex.Pattern;

/**
 * Validates PostgreSQL schema names before they are interpolated into SQL.
 *
 * <p>Schema names cannot be passed as JDBC bind parameters in a
 * {@code SET search_path} statement or a {@code CREATE SCHEMA} statement, so
 * every name that reaches raw SQL must be checked against the application's
 * naming contract first. This is defence in depth: the names normally come
 * from {@code tenants.schema_name}, but a compromised row or a super-admin
 * request must not become SQL injection.</p>
 *
 * <p>Valid names are lowercase ASCII letters, digits and underscores, start
 * with a letter or underscore and are at most 63 characters (PostgreSQL's
 * identifier limit).</p>
 */
public final class SchemaNameValidator {

    private static final Pattern VALID_SCHEMA =
            Pattern.compile(SchemaConstants.SCHEMA_NAME_PATTERN);

    private SchemaNameValidator() {
    }

    /**
     * @return {@code true} when the name is a safe PostgreSQL identifier.
     */
    public static boolean isValid(String schemaName) {
        return schemaName != null
                && !schemaName.isBlank()
                && schemaName.length() <= SchemaConstants.MAX_SCHEMA_NAME_LENGTH
                && VALID_SCHEMA.matcher(schemaName).matches();
    }

    /**
     * @return the same schema name when it is valid.
     * @throws IllegalArgumentException when the name is missing or unsafe.
     */
    public static String requireValid(String schemaName) {
        if (!isValid(schemaName)) {
            throw new IllegalArgumentException(
                    "Invalid schema name: must match " + SchemaConstants.SCHEMA_NAME_PATTERN
                            + " and be at most " + SchemaConstants.MAX_SCHEMA_NAME_LENGTH
                            + " characters");
        }
        return schemaName;
    }
}
