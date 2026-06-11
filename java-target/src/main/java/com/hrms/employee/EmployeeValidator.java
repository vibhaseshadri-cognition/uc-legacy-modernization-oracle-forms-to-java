package com.hrms.employee;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Unified validation for employee operations.
 *
 * Consolidates validation from three legacy sources:
 * - HRMS_VALIDATION_LIB.pll (client-side Forms validation)
 * - PKG_VALIDATION (server-side PL/SQL validation)
 * - HRMS_EMPLOYEE.xml WHEN-VALIDATE-ITEM triggers
 *
 * Fixes:
 * - Email validation drift (TD-026): PLL rejected subdomains, server was permissive.
 *   Now uses RFC-compliant regex consistently.
 * - Salary range is enforced as an error, not a soft warning.
 */
@Component
public class EmployeeValidator {

    private static final int MAX_HIRE_DATE_FUTURE_DAYS = 90;

    /**
     * RFC 5322 simplified email pattern that supports subdomains.
     * Fixes the legacy PLL bug where validate_email only checked for one dot
     * after '@', rejecting valid addresses like user@mail.example.com.
     */
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9]([A-Za-z0-9\\-]*[A-Za-z0-9])?" +
            "(\\.[A-Za-z0-9]([A-Za-z0-9\\-]*[A-Za-z0-9])?)*\\.[A-Za-z]{2,}$"
    );

    /**
     * US phone: after stripping non-digits, must be 10 or 11 digits.
     * 11-digit form must start with '1' (country code).
     * Mirrors HRMS_VALIDATION_LIB.validate_phone logic.
     */
    private static final Pattern DIGITS_ONLY = Pattern.compile("\\D");

    /**
     * SSN pattern: 9 digits, no group of all zeros.
     * Groups: area (3), group (2), serial (4).
     * Mirrors HRMS_VALIDATION_LIB.validate_ssn with the all-zeros check.
     */
    private static final Pattern SSN_PATTERN = Pattern.compile(
            "^(?!000)(?!9\\d{2})\\d{3}(?!00)\\d{2}(?!0000)\\d{4}$"
    );

    // ------------------------------------------------------------------ //
    //  Composite request validators                                       //
    // ------------------------------------------------------------------ //

    /**
     * Validate a create-employee request.
     * Returns an empty list when valid; otherwise contains one message per violation.
     */
    public List<String> validateCreateRequest(CreateEmployeeRequest request) {
        List<String> errors = new ArrayList<>();

        if (isBlank(request.firstName())) {
            errors.add("First name is required");
        }
        if (isBlank(request.lastName())) {
            errors.add("Last name is required");
        }
        if (request.email() != null && !isValidEmail(request.email())) {
            errors.add("Invalid email format");
        }
        if (request.phoneWork() != null && !isValidPhone(request.phoneWork())) {
            errors.add("Invalid work phone number (expected US 10-11 digits)");
        }
        if (request.phoneMobile() != null && !isValidPhone(request.phoneMobile())) {
            errors.add("Invalid mobile phone number (expected US 10-11 digits)");
        }
        if (request.hireDate() == null) {
            errors.add("Hire date is required");
        } else if (!isValidHireDate(request.hireDate())) {
            errors.add("Hire date cannot be more than " + MAX_HIRE_DATE_FUTURE_DAYS + " days in the future");
        }
        if (request.deptId() == null) {
            errors.add("Department is required");
        }
        if (request.jobId() == null) {
            errors.add("Job title is required");
        }
        if (request.startingSalary() == null) {
            errors.add("Starting salary is required");
        } else if (request.startingSalary().compareTo(BigDecimal.ZERO) <= 0) {
            errors.add("Salary must be positive");
        }

        return errors;
    }

    /**
     * Validate an update-employee request.
     * Returns an empty list when valid; otherwise contains one message per violation.
     */
    public List<String> validateUpdateRequest(UpdateEmployeeRequest request) {
        List<String> errors = new ArrayList<>();

        if (isBlank(request.firstName())) {
            errors.add("First name is required");
        }
        if (isBlank(request.lastName())) {
            errors.add("Last name is required");
        }
        if (request.email() != null && !isValidEmail(request.email())) {
            errors.add("Invalid email format");
        }
        if (request.phoneWork() != null && !isValidPhone(request.phoneWork())) {
            errors.add("Invalid work phone number (expected US 10-11 digits)");
        }
        if (request.phoneMobile() != null && !isValidPhone(request.phoneMobile())) {
            errors.add("Invalid mobile phone number (expected US 10-11 digits)");
        }
        if (request.deptId() == null) {
            errors.add("Department is required");
        }
        if (request.jobId() == null) {
            errors.add("Job title is required");
        }

        return errors;
    }

    /**
     * Validate a transfer request.
     * Returns an empty list when valid; otherwise contains one message per violation.
     */
    public List<String> validateTransferRequest(TransferRequest request) {
        List<String> errors = new ArrayList<>();

        if (request.newDeptId() == null) {
            errors.add("New department is required for transfer");
        }
        if (request.effectiveDate() == null) {
            errors.add("Effective date is required for transfer");
        } else if (request.effectiveDate().isBefore(LocalDate.now())) {
            errors.add("Transfer effective date cannot be in the past");
        }

        return errors;
    }

    // ------------------------------------------------------------------ //
    //  Individual field validators                                        //
    // ------------------------------------------------------------------ //

    /**
     * RFC-compliant email validation that supports subdomains.
     * Fixes TD-026: legacy PLL validate_email only checked for a single dot
     * after '@', incorrectly rejecting addresses like user@mail.corp.example.com.
     */
    public boolean isValidEmail(String email) {
        if (email == null || email.isBlank()) {
            return false;
        }
        return EMAIL_PATTERN.matcher(email.trim()).matches();
    }

    /**
     * US phone validation. Strips all non-digit characters, then checks length.
     * Accepts 10 digits (local) or 11 digits starting with '1' (with country code).
     * Mirrors HRMS_VALIDATION_LIB.validate_phone.
     */
    public boolean isValidPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return false;
        }
        String digits = DIGITS_ONLY.matcher(phone).replaceAll("");
        if (digits.length() == 10) {
            return true;
        }
        return digits.length() == 11 && digits.charAt(0) == '1';
    }

    /**
     * SSN validation. Strips non-digits, checks for exactly 9 digits,
     * and rejects SSNs where the area, group, or serial portion is all zeros.
     * Mirrors HRMS_VALIDATION_LIB.validate_ssn.
     */
    public boolean isValidSsn(String ssn) {
        if (ssn == null || ssn.isBlank()) {
            return false;
        }
        String digits = DIGITS_ONLY.matcher(ssn).replaceAll("");
        return SSN_PATTERN.matcher(digits).matches();
    }

    /**
     * Hire-date validation. The date must not be more than 90 days in the future.
     * Past dates are allowed (back-dated hires).
     * Mirrors HRMS_EMPLOYEE.xml WHEN-VALIDATE-ITEM on HIRE_DATE
     * (hire_date <= SYSDATE + 90).
     */
    public boolean isValidHireDate(LocalDate hireDate) {
        if (hireDate == null) {
            return false;
        }
        return !hireDate.isAfter(LocalDate.now().plusDays(MAX_HIRE_DATE_FUTURE_DAYS));
    }

    /**
     * Salary-range validation. Returns null when valid, or an error message
     * describing the violation.
     * Replaces the soft warning from PKG_VALIDATION with a hard error.
     * Mirrors HRMS_VALIDATION_LIB.validate_salary_range against JOB_GRADES.
     */
    public String validateSalaryRange(BigDecimal salary, BigDecimal minSalary, BigDecimal maxSalary) {
        if (salary == null) {
            return "Salary is required";
        }
        if (minSalary != null && salary.compareTo(minSalary) < 0) {
            return "Salary " + salary + " is below the minimum " + minSalary + " for this grade";
        }
        if (maxSalary != null && salary.compareTo(maxSalary) > 0) {
            return "Salary " + salary + " exceeds the maximum " + maxSalary + " for this grade";
        }
        return null;
    }

    // ------------------------------------------------------------------ //
    //  Helpers                                                            //
    // ------------------------------------------------------------------ //

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
