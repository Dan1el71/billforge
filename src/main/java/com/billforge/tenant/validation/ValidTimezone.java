package com.billforge.tenant.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Validates that a value is a valid IANA time zone identifier
 * (for example {@code America/New_York} or {@code Europe/Madrid}).
 *
 * Null and blank values are accepted: the tenant timezone is optional and
 * consumers fall back to UTC when it is not configured.
 */
@Documented
@Constraint(validatedBy = TimezoneValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidTimezone {

    String message() default "must be a valid IANA time zone (e.g. Europe/Madrid)";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
