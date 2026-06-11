package com.hrms.employee;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for EmployeeValidator — verifies parity with legacy validation from
 * HRMS_VALIDATION_LIB.pll, PKG_VALIDATION, and HRMS_EMPLOYEE WHEN-VALIDATE-ITEM triggers.
 */
class EmployeeValidatorTest {

    private EmployeeValidator validator;

    @BeforeEach
    void setUp() {
        validator = new EmployeeValidator();
    }

    // --- Email validation (fixes PLL subdomain bug) ---

    @Test
    void validEmail_simple() {
        assertTrue(validator.isValidEmail("user@example.com"));
    }

    @Test
    void validEmail_withSubdomain() {
        // PLL rejected this (bug), server accepted — now unified to accept
        assertTrue(validator.isValidEmail("user@mail.company.com"));
    }

    @Test
    void validEmail_withPlus() {
        assertTrue(validator.isValidEmail("user+tag@example.com"));
    }

    @Test
    void invalidEmail_noAt() {
        assertFalse(validator.isValidEmail("userexample.com"));
    }

    @Test
    void invalidEmail_noDomain() {
        assertFalse(validator.isValidEmail("user@"));
    }

    @Test
    void invalidEmail_noLocalPart() {
        assertFalse(validator.isValidEmail("@example.com"));
    }

    @Test
    void nullEmail_isValid() {
        assertTrue(validator.isValidEmail(null));
    }

    @Test
    void blankEmail_isValid() {
        assertTrue(validator.isValidEmail(""));
    }

    // --- Phone validation (matches HRMS_VALIDATION_LIB.validate_phone) ---

    @Test
    void validPhone_tenDigits() {
        assertTrue(validator.isValidPhone("(555) 123-4567"));
    }

    @Test
    void validPhone_elevenDigits() {
        assertTrue(validator.isValidPhone("1-555-123-4567"));
    }

    @Test
    void invalidPhone_tooShort() {
        assertFalse(validator.isValidPhone("555-1234"));
    }

    @Test
    void invalidPhone_tooLong() {
        assertFalse(validator.isValidPhone("11-555-123-4567-99"));
    }

    @Test
    void nullPhone_isValid() {
        assertTrue(validator.isValidPhone(null));
    }

    // --- SSN validation (matches HRMS_VALIDATION_LIB.validate_ssn) ---

    @Test
    void validSsn_withDashes() {
        assertTrue(validator.isValidSsn("123-45-6789"));
    }

    @Test
    void validSsn_noDashes() {
        assertTrue(validator.isValidSsn("123456789"));
    }

    @Test
    void invalidSsn_areaAllZeros() {
        assertFalse(validator.isValidSsn("000-45-6789"));
    }

    @Test
    void invalidSsn_groupAllZeros() {
        assertFalse(validator.isValidSsn("123-00-6789"));
    }

    @Test
    void invalidSsn_serialAllZeros() {
        assertFalse(validator.isValidSsn("123-45-0000"));
    }

    @Test
    void invalidSsn_wrongLength() {
        assertFalse(validator.isValidSsn("12345"));
    }

    @Test
    void nullSsn_isValid() {
        assertTrue(validator.isValidSsn(null));
    }

    // --- Hire date validation (matches HRMS_EMPLOYEE WHEN-VALIDATE-ITEM) ---

    @Test
    void validHireDate_today() {
        assertTrue(validator.isValidHireDate(LocalDate.now()));
    }

    @Test
    void validHireDate_within90Days() {
        assertTrue(validator.isValidHireDate(LocalDate.now().plusDays(89)));
    }

    @Test
    void invalidHireDate_beyond90Days() {
        assertFalse(validator.isValidHireDate(LocalDate.now().plusDays(91)));
    }

    @Test
    void validHireDate_past() {
        assertTrue(validator.isValidHireDate(LocalDate.now().minusDays(30)));
    }

    @Test
    void nullHireDate_isValid() {
        assertTrue(validator.isValidHireDate(null));
    }

    // --- Salary range validation (matches HRMS_VALIDATION_LIB.validate_salary_range) ---

    @Test
    void validSalary_withinRange() {
        assertNull(validator.validateSalaryRange(
                new BigDecimal("75000"), new BigDecimal("50000"), new BigDecimal("100000")));
    }

    @Test
    void validSalary_atMinimum() {
        assertNull(validator.validateSalaryRange(
                new BigDecimal("50000"), new BigDecimal("50000"), new BigDecimal("100000")));
    }

    @Test
    void validSalary_atMaximum() {
        assertNull(validator.validateSalaryRange(
                new BigDecimal("100000"), new BigDecimal("50000"), new BigDecimal("100000")));
    }

    @Test
    void invalidSalary_belowMinimum() {
        String error = validator.validateSalaryRange(
                new BigDecimal("40000"), new BigDecimal("50000"), new BigDecimal("100000"));
        assertNotNull(error);
        assertTrue(error.contains("below minimum"));
    }

    @Test
    void invalidSalary_aboveMaximum() {
        String error = validator.validateSalaryRange(
                new BigDecimal("150000"), new BigDecimal("50000"), new BigDecimal("100000"));
        assertNotNull(error);
        assertTrue(error.contains("exceeds maximum"));
    }

    @Test
    void nullSalary_isValid() {
        assertNull(validator.validateSalaryRange(null, new BigDecimal("50000"), new BigDecimal("100000")));
    }

    // --- Create request validation ---

    @Test
    void validateCreateRequest_valid() {
        CreateEmployeeRequest request = new CreateEmployeeRequest(
                "John", "Doe", "john@example.com", null, null,
                LocalDate.now(), 1L, 1L, null, null, null, null, null, null,
                new BigDecimal("75000"));
        assertTrue(validator.validateCreateRequest(request).isEmpty());
    }

    @Test
    void validateCreateRequest_missingRequiredFields() {
        CreateEmployeeRequest request = new CreateEmployeeRequest(
                null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        var errors = validator.validateCreateRequest(request);
        assertTrue(errors.size() >= 4);
    }

    @Test
    void validateCreateRequest_invalidEmail() {
        CreateEmployeeRequest request = new CreateEmployeeRequest(
                "John", "Doe", "not-an-email", null, null,
                LocalDate.now(), 1L, 1L, null, null, null, null, null, null,
                new BigDecimal("75000"));
        var errors = validator.validateCreateRequest(request);
        assertTrue(errors.stream().anyMatch(e -> e.contains("email")));
    }

    // --- Transfer request validation ---

    @Test
    void validateTransferRequest_valid() {
        TransferRequest request = new TransferRequest(2L, null, null, LocalDate.now(), "RELOCATION");
        assertTrue(validator.validateTransferRequest(request).isEmpty());
    }

    @Test
    void validateTransferRequest_missingDept() {
        TransferRequest request = new TransferRequest(null, null, null, LocalDate.now(), null);
        var errors = validator.validateTransferRequest(request);
        assertTrue(errors.stream().anyMatch(e -> e.contains("department")));
    }
}
