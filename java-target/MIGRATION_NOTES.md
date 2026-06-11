# HRMS Migration Notes

## Oracle Forms / PL/SQL → Java Spring Boot

> **Source system**: Oracle Forms 12c + Oracle Database 19c PL/SQL packages
> **Target system**: Spring Boot 3.2 + Java 17, Spring Data JPA, PostgreSQL (dual-run with Oracle XE during migration)

---

## 1. Overview

This project migrates the legacy Human Resources Management System (HRMS) from Oracle Forms/PL/SQL to a Java Spring Boot modular monolith using the **Strangler Fig** pattern. Legacy modules are replaced incrementally while both systems run side-by-side, sharing the same database during the transition.

Key drivers:
- **Security**: Fix critical vulnerabilities (SQL injection, MD5 hashing, hard-coded encryption keys)
- **Reliability**: Eliminate race conditions in employee number generation and payroll period checks
- **Maintainability**: Replace tightly-coupled PL/SQL packages and Forms triggers with a testable service layer
- **Validation consistency**: Unify client-side PLL, server-side PKG_VALIDATION, and Forms trigger rules into one layer

---

## 2. Component Mapping

### PL/SQL Packages → Java Services

| Legacy Component | Procedure / Function | Java Target | Notes |
|---|---|---|---|
| `PKG_EMPLOYEE` | `create_employee` | `EmployeeService.create(CreateEmployeeRequest)` | Race condition fix (see §3.2) |
| `PKG_EMPLOYEE` | `update_employee` | `EmployeeService.update(Long, UpdateEmployeeRequest)` | |
| `PKG_EMPLOYEE` | `get_employee` | `EmployeeService.findById(Long)` | |
| `PKG_EMPLOYEE` | `search_employees` | `EmployeeService.search(EmployeeSearchCriteria)` | SQL injection fix (see §3.1) |
| `PKG_EMPLOYEE` | `terminate_employee` | `EmployeeService.terminate(Long, TerminationRequest)` | Soft delete preserved |
| `PKG_EMPLOYEE` | `transfer_employee` | `EmployeeService.transfer(Long, TransferRequest)` | |
| `PKG_EMPLOYEE` | `get_org_chart` | `EmployeeService.getOrgChart(Long)` | Recursive CTE replaces CONNECT BY |
| `PKG_EMPLOYEE` | `get_direct_reports` | `EmployeeService.getDirectReports(Long)` | |
| `PKG_VALIDATION` | `validate_email_format` | `EmployeeValidator.isValidEmail(String)` | Email bug fix (see §4) |
| `PKG_VALIDATION` | `validate_phone` | `EmployeeValidator.isValidPhone(String)` | |
| `PKG_VALIDATION` | `validate_ssn` | `EmployeeValidator.isValidSsn(String)` | |
| `PKG_VALIDATION` | `validate_salary_range` | `EmployeeValidator.validateSalaryRange(BigDecimal, BigDecimal, BigDecimal)` | Now a hard error |

### Oracle Forms Triggers → JPA / Validation

| Forms Trigger | Source | Java Replacement |
|---|---|---|
| `PRE-INSERT` (audit cols) | `HRMS_EMPLOYEE.xml` | `@PrePersist` on `Employee.onCreate()` |
| `PRE-UPDATE` (audit cols) | `HRMS_EMPLOYEE.xml` | `@PreUpdate` on `Employee.onUpdate()` |
| `WHEN-VALIDATE-ITEM` EMAIL | `HRMS_EMPLOYEE.xml` | `EmployeeValidator.isValidEmail()` + `@Email` annotation |
| `WHEN-VALIDATE-ITEM` HIRE_DATE | `HRMS_EMPLOYEE.xml` | `EmployeeValidator.isValidHireDate()` (≤ SYSDATE+90) |
| `WHEN-VALIDATE-ITEM` DEPT_ID | `HRMS_EMPLOYEE.xml` | `EmployeeValidator.validateCreateRequest()` null check + service-layer existence check |
| `WHEN-VALIDATE-ITEM` JOB_ID | `HRMS_EMPLOYEE.xml` | `EmployeeValidator.validateCreateRequest()` null check + service-layer existence check |

### PLL Libraries → EmployeeValidator

| PLL Function | Library | Java Method | Changes |
|---|---|---|---|
| `validate_email` | `HRMS_VALIDATION_LIB.pll` | `EmployeeValidator.isValidEmail()` | **Bug fix**: now supports subdomains |
| `validate_phone` | `HRMS_VALIDATION_LIB.pll` | `EmployeeValidator.isValidPhone()` | Same logic (strip non-digits, 10-11 US digits) |
| `validate_ssn` | `HRMS_VALIDATION_LIB.pll` | `EmployeeValidator.isValidSsn()` | Same logic (9 digits, no all-zero groups) |
| `validate_date_not_future` | `HRMS_VALIDATION_LIB.pll` | `EmployeeValidator.isValidHireDate()` | Extended: allows up to 90 days future (per Forms trigger) |
| `validate_salary_range` | `HRMS_VALIDATION_LIB.pll` | `EmployeeValidator.validateSalaryRange()` | **Changed**: now a hard error, not a soft warning |

---

## 3. Security Fixes

### 3.1 SQL Injection (SEC-XX) — `search_employees`

**Legacy**: `PKG_EMPLOYEE.search_employees` built dynamic SQL via string concatenation:
```sql
-- PKG_EMPLOYEE.pkb
v_sql := 'SELECT * FROM employees WHERE 1=1';
IF p_last_name IS NOT NULL THEN
    v_sql := v_sql || ' AND last_name LIKE ''' || p_last_name || '%''';
END IF;
OPEN v_cursor FOR v_sql;
```

**Fix**: Replaced with Spring Data JPA `Specification<Employee>` using parameterized criteria:
```java
// EmployeeService.search(EmployeeSearchCriteria) uses Specifications
Specification<Employee> spec = (root, query, cb) -> {
    List<Predicate> predicates = new ArrayList<>();
    if (criteria.lastName() != null) {
        predicates.add(cb.like(root.get("lastName"), criteria.lastName() + "%"));
    }
    return cb.and(predicates.toArray(new Predicate[0]));
};
```
All user input is bound as parameters — no string interpolation reaches the SQL layer.

### 3.2 Race Condition (RACE-01) — `generate_emp_number`

**Legacy**: `PKG_EMPLOYEE.generate_emp_number` used `SELECT MAX(emp_number) + 1` without `FOR UPDATE`, causing duplicate employee numbers under concurrent inserts.

**Fix**: Employee ID generation now uses a database sequence directly:
```java
@Id
@GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "emp_seq")
@SequenceGenerator(name = "emp_seq", sequenceName = "SEQ_EMPLOYEE", allocationSize = 1)
private Long empId;
```
The sequence is atomic and eliminates the race condition entirely.

### 3.3 Circular Dependency (ARCH-XX) — `PKG_EMPLOYEE ↔ PKG_PAYROLL`

**Legacy**: `PKG_EMPLOYEE.create_employee` called `PKG_PAYROLL.create_salary_record`, which in turn called `PKG_EMPLOYEE.is_active`, creating a compile-time circular dependency between the two packages.

**Fix**: Decoupled using Spring application events:
```java
// EmployeeServiceImpl publishes:
applicationEventPublisher.publishEvent(new EmployeeCreatedEvent(savedEmployee));

// PayrollEventListener subscribes:
@EventListener
public void onEmployeeCreated(EmployeeCreatedEvent event) {
    payrollService.createSalaryRecord(event.getEmployee());
}
```
The employee module has no compile-time dependency on the payroll module.

---

## 4. Validation Consolidation

### Problem: Three-Way Validation Drift (TD-026)

The legacy system validated the same fields in three separate places with **different rules**:

| Field | PLL (client) | PKG_VALIDATION (server) | Forms Trigger |
|---|---|---|---|
| Email | Checked `@` position, single dot after `@` — **rejected subdomains** | `REGEXP_LIKE` — more permissive, **allowed subdomains** | Called `PKG_VALIDATION.validate_email_format` |
| Phone | Strip non-digits, 10-11 digits | Not validated server-side | — |
| Hire date | `validate_date_not_future` (≤ today) | — | ≤ SYSDATE + 90 days |
| Salary | Hard error if outside grade range | Soft warning only | — |

### Fix: Unified `EmployeeValidator`

All validation now lives in `EmployeeValidator` (a Spring `@Component`), plus Jakarta Bean Validation annotations on the DTOs for basic constraints (`@NotBlank`, `@NotNull`, `@Email`, `@Positive`).

**Email subdomain bug**: The PLL `validate_email` only looked for one `.` after `@`:
```
-- Legacy PLL pseudo-logic
dot_pos := INSTR(email, '.', at_pos);  -- finds first dot after @
IF dot_pos = 0 THEN error; END IF;
-- Never checks for additional dots → rejects user@mail.example.com
```
The unified validator uses an RFC-compliant regex that supports any number of subdomain labels:
```
^[A-Za-z0-9._%+\-]+@[A-Za-z0-9]([A-Za-z0-9\-]*[A-Za-z0-9])?
(\.[A-Za-z0-9]([A-Za-z0-9\-]*[A-Za-z0-9])?)*\.[A-Za-z]{2,}$
```

**Hire date**: Unified to allow up to 90 days in the future (matching the Forms trigger, which was more permissive than the PLL rule).

**Salary range**: Enforced as a hard error rather than the legacy soft warning from PKG_VALIDATION.

---

## 5. Data Type Mapping

| Oracle Type | Java Type | Notes |
|---|---|---|
| `NUMBER(10)` | `Long` | Primary keys, foreign keys |
| `NUMBER(12,2)` | `BigDecimal` | Salary, monetary amounts — avoids floating-point rounding |
| `VARCHAR2(n)` | `String` | JPA `@Column(length = n)` preserves max length |
| `DATE` | `LocalDate` | Date-only fields (hire date, termination date, DOB) |
| `DATE` (with time) | `LocalDateTime` | Audit timestamps (created_date, modified_date) |
| `CLOB` | `String` | Notes, comments — JPA `@Lob` annotation |
| `BLOB` | `byte[]` | Binary data — JPA `@Lob` annotation |
| `CHAR(1)` flags | `String` | `activeFlag` (`Y`/`N`) — kept as String for DB compatibility |

---

## 6. Behavioral Changes

### 6.1 Soft Delete Preserved

Legacy used `ACTIVE_FLAG = 'N'` for logical deletes. This is preserved in the Java entity:
```java
@Column(name = "ACTIVE_FLAG", length = 1)
private String activeFlag = "Y";
```
The `terminate()` method sets `activeFlag = "N"` and populates `terminationDate` / `terminationReason`.

### 6.2 Audit Columns

| Legacy | Java |
|---|---|
| `PRE-INSERT` Forms trigger sets `CREATED_BY`, `CREATED_DATE` | `@PrePersist` callback `onCreate()` |
| `PRE-UPDATE` Forms trigger sets `MODIFIED_BY`, `MODIFIED_DATE` | `@PreUpdate` callback `onUpdate()` |

### 6.3 History Logging

Legacy used `PRAGMA AUTONOMOUS_TRANSACTION` in PL/SQL to write history records in a separate transaction, so history was persisted even if the main transaction rolled back.

In the Java implementation, history is logged within the **same transaction** as the main operation. This means if the main operation fails, no orphaned history records are created. This is a deliberate behavioral change — audit consistency is preferred over write-on-failure semantics.

### 6.4 Employee Number Generation

| Legacy | Java |
|---|---|
| `SELECT MAX(emp_number) + 1 FROM employees` (no lock) | `@SequenceGenerator` using `SEQ_EMPLOYEE` |
| Race condition under concurrent inserts (RACE-01) | Atomic sequence — no duplicates possible |

---

## 7. API Design

REST endpoints replace Oracle Forms block operations:

| HTTP Method | Endpoint | Replaces |
|---|---|---|
| `POST` | `/api/employees` | Forms INSERT mode + `PKG_EMPLOYEE.create_employee` |
| `PUT` | `/api/employees/{id}` | Forms UPDATE mode + `PKG_EMPLOYEE.update_employee` |
| `GET` | `/api/employees/{id}` | Forms QUERY mode + `PKG_EMPLOYEE.get_employee` |
| `GET` | `/api/employees?search=...` | Forms ENTER-QUERY + `PKG_EMPLOYEE.search_employees` |
| `POST` | `/api/employees/{id}/terminate` | Custom Forms button + `PKG_EMPLOYEE.terminate_employee` |
| `POST` | `/api/employees/{id}/transfer` | Custom Forms button + `PKG_EMPLOYEE.transfer_employee` |
| `POST` | `/api/employees/{id}/promote` | Custom Forms button + promotion logic |
| `POST` | `/api/employees/{id}/rehire` | Custom Forms button + rehire logic |
| `GET` | `/api/employees/{id}/org-chart` | Forms LOV / separate report + `PKG_EMPLOYEE.get_org_chart` |
| `GET` | `/api/employees/{id}/direct-reports` | Forms detail block + `PKG_EMPLOYEE.get_direct_reports` |

Request/response DTOs:
- `CreateEmployeeRequest` — maps to Forms INSERT block fields
- `UpdateEmployeeRequest` — maps to Forms UPDATE block fields
- `TransferRequest` — department/manager/location change with effective date
- `TerminationRequest` — termination date + reason + notes
- `PromoteRequest` — new job, new salary, effective date, comments
- `RehireRequest` — rehire date, department, job, base salary

---

## 8. Testing Strategy

### Unit Tests

- **EmployeeValidator**: All validation methods tested with valid/invalid inputs, boundary conditions (90-day hire date limit, salary range edges, SSN all-zero groups, subdomain emails).
- **EmployeeService**: Mock repository and event publisher. Verify create/update/terminate/transfer flows, audit column population, and event emission.
- **DTOs**: Jakarta Bean Validation annotation tests using `Validator.validate()`.

### Integration Tests

- **Repository**: H2 in-memory database with Flyway migrations. Test CRUD operations, search specifications, and sequence-based ID generation.
- **Controller**: `@WebMvcTest` with `MockMvc` for endpoint routing, request validation, and error responses.
- **End-to-end**: `@SpringBootTest` with H2 for full request→service→repository→response flow.

### Functional Equivalence

The `test-harness/` directory contains a Python-based equivalence testing suite that compares legacy PL/SQL output against Java service output for the same inputs, ensuring behavioral parity during the migration.
