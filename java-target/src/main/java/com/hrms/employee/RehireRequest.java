package com.hrms.employee;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;

public record RehireRequest(
    @NotNull LocalDate rehireDate,
    @NotNull Long deptId,
    @NotNull Long jobId,
    @NotNull @Positive BigDecimal baseSalary
) {}
