package com.hrms.employee;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Domain event published on promotion — decouples salary record creation
 * from the employee service (breaks circular dep with payroll).
 */
public record EmployeePromotedEvent(
    Long empId,
    LocalDate effectiveDate,
    BigDecimal newSalary,
    BigDecimal oldSalary,
    String changeReason,
    String createdBy
) {}
