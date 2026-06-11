package com.hrms.employee;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Domain event published when a new employee is created.
 * Breaks the circular dependency between PKG_EMPLOYEE and PKG_PAYROLL:
 * instead of EmployeeService calling PayrollService directly, it publishes
 * this event — PayrollService listens and creates the initial salary record.
 */
public record EmployeeCreatedEvent(
    Long empId,
    LocalDate hireDate,
    BigDecimal startingSalary,
    String createdBy
) {}
