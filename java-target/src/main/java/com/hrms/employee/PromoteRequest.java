package com.hrms.employee;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;

public record PromoteRequest(
    @NotNull Long newJobId,
    @NotNull @Positive BigDecimal newSalary,
    @NotNull LocalDate effectiveDate,
    String comments
) {}
