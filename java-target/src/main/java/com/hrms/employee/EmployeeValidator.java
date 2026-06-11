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
 * Consolidates validation from three legacy layers:
 * - HRMS_VALIDATION_LIB.pll (client-side Oracle Forms validation)
 * - PKG_VALIDATION (server-side PL/SQL)
 * - HRMS_EMPLOYEE.xml WHEN-VALIDATE-ITEM triggers
 *
 * Fixes:
 * - Email validation drift (TD-026): PLL rejected subdomains, server was more permissive.
 *   Now uses a single RFC-compliant regex.
 * - Salary range enforced as a hard error (was soft warning in legacy).
 */
@Component
public class EmployeeValidator {

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9]([a-zA-Z0-9.-]*[a-zA-Z0-9])?\\.[a-zA-Z]{2,}$"
    );

    private static final Pattern PHONE_DIGITS = Pattern.compile("[^0-9]");

    private static final int MAX_HIRE_DATE_FUTURE_DAYS = 90;

    public List<String> validateCreateRequest(CreateEmployeeRequest request) {
        List<String> errors = new ArrayList<>();

        if (request.firstName() == null || request.firstName().isBlank()) {
            errors.add("First name is required");
        }
        if (request.lastName() == null || request.lastName().isBlank()) {
            errors.add("Last name is required");
        }
        if (request.email() != null && !request.email().isBlank() && !isValidEmail(request.email())) {
            errors.add("Invalid email format");
        }
        if (request.phoneWork() != null && !request.phoneWork().isBlank() && !isValidPhone(request.phoneWork())) {
            errors.add("Invalid work phone format (expected 10-11 digit US number)");
        }
        if (request.phoneMobile() != null && !request.phoneMobile().isBlank() && !isValidPhone(request.phoneMobile())) {
            errors.add("Invalid mobile phone format (expected 10-11 digit US number)");
        }
        if (request.hireDate() == null) {
            errors.add("Hire date is required");
        } else if (!isValidHireDate(request.hireDate())) {
            errors.add("Hire date cannot be more than 90 days in the future");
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

    public List<String> validateUpdateRequest(UpdateEmployeeRequest request) {
        List<String> errors = new ArrayList<>();

        if (request.firstName() == null || request.firstName().isBlank()) {
            errors.add("First name is required");
        }
        if (request.lastName() == null || request.lastName().isBlank()) {
            errors.add("Last name is required");
        }
        if (request.email() != null && !request.email().isBlank() && !isValidEmail(request.email())) {
            errors.add("Invalid email format");
        }
        if (request.phoneWork() != null && !request.phoneWork().isBlank() && !isValidPhone(request.phoneWork())) {
            errors.add("Invalid work phone format (expected 10-11 digit US number)");
        }
        if (request.phoneMobile() != null && !request.phoneMobile().isBlank() && !isValidPhone(request.phoneMobile())) {
            errors.add("Invalid mobile phone format (expected 10-11 digit US number)");
        }
        if (request.deptId() == null) {
            errors.add("Department is required");
        }
        if (request.jobId() == null) {
            errors.add("Job title is required");
        }

        return errors;
    }

    public List<String> validateTransferRequest(TransferRequest request) {
        List<String> errors = new ArrayList<>();

        if (request.newDeptId() == null) {
            errors.add("New department is required");
        }
        if (request.effectiveDate() == null) {
            errors.add("Effective date is required");
        }

        return errors;
    }

    /**
     * RFC-compliant email validation supporting subdomains.
     * Fixes PLL bug that rejected user@mail.company.com.
     */
    public boolean isValidEmail(String email) {
        if (email == null || email.isBlank()) {
            return true;
        }
        return EMAIL_PATTERN.matcher(email).matches();
    }

    /**
     * US phone validation: 10-11 digits after stripping non-digit characters.
     * Migrated from HRMS_VALIDATION_LIB.validate_phone.
     */
    public boolean isValidPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return true;
        }
        String digits = PHONE_DIGITS.matcher(phone).replaceAll("");
        return digits.length() == 10 || digits.length() == 11;
    }

    /**
     * SSN validation: 9 digits, no all-zero groups.
     * Migrated from HRMS_VALIDATION_LIB.validate_ssn.
     */
    public boolean isValidSsn(String ssn) {
        if (ssn == null || ssn.isBlank()) {
            return true;
        }
        String digits = ssn.replaceAll("[^0-9]", "");
        if (digits.length() != 9) {
            return false;
        }
        String area = digits.substring(0, 3);
        String group = digits.substring(3, 5);
        String serial = digits.substring(5, 9);
        return !"000".equals(area) && !"00".equals(group) && !"0000".equals(serial);
    }

    /**
     * Hire date must not be more than 90 days in the future.
     * Migrated from HRMS_EMPLOYEE.xml WHEN-VALIDATE-ITEM on HIRE_DATE.
     */
    public boolean isValidHireDate(LocalDate hireDate) {
        if (hireDate == null) {
            return true;
        }
        return !hireDate.isAfter(LocalDate.now().plusDays(MAX_HIRE_DATE_FUTURE_DAYS));
    }

    /**
     * Validates salary is within the grade's min/max range.
     * Migrated from HRMS_VALIDATION_LIB.validate_salary_range.
     * Returns null if valid, error message if invalid.
     */
    public String validateSalaryRange(BigDecimal salary, BigDecimal minSalary, BigDecimal maxSalary) {
        if (salary == null || minSalary == null || maxSalary == null) {
            return null;
        }
        if (salary.compareTo(minSalary) < 0) {
            return "Salary below minimum (" + minSalary + ")";
        }
        if (salary.compareTo(maxSalary) > 0) {
            return "Salary exceeds maximum (" + maxSalary + ")";
        }
        return null;
    }
}
