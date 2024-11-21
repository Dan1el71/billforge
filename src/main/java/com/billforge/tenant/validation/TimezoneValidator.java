package com.billforge.tenant.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.time.ZoneId;

/**
 * IANA time zone validator. Kept dependency-free so it can be used from DTO
 * validation without injecting a service.
 */
public class TimezoneValidator implements ConstraintValidator<ValidTimezone, String> {

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null || value.isBlank()) {
            return true;
        }
        try {
            ZoneId.of(value.trim());
            return true;
        } catch (java.time.DateTimeException e) {
            return false;
        }
    }
}
