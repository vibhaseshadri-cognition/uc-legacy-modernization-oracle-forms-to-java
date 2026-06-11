# Migration Notes: PKG_EMPLOYEE → Java Spring Boot

## Overview

This document captures the migration of the **Oracle Forms/PL/SQL HRMS Employee Management** module
to a **Java 17 / Spring Boot 3** application. The migration covers:

| Legacy Source | Java Target |
|---|---|
| `PKG_EMPLOYEE.pks` / `.pkb` (966 lines PL/SQL) | `EmployeeServiceImpl.java` |
| `HRMS_EMPLOYEE.xml` (Forms block, triggers, LOVs) | `EmployeeController.java` + JPA entities |
| `HRMS_VALIDATION_LIB.pll.sql` (client-side) | `EmployeeValidator.java` |
| `PKG_VALIDATION` (server-side) | Jakarta Bean Validation annotations + `EmployeeValidator` |
| `01_core_tables.sql` (EMPLOYEES, DEPARTMENTS, etc.) | JPA `@Entity` classes |

---

## Component Mapping

### PKG_EMPLOYEE Procedures → Java Methods

| PL/SQL (PKG_EMPLOYEE) | Java (EmployeeServiceImpl) | Notes |
|---|---|---|
| `create_employee()` → `RETURN NUMBER` | `create(CreateEmployeeRequest)` → `Employee` | Sequence-backed emp number (fixes race condition) |
| `update_employee()` | `update(Long, UpdateEmployeeRequest)` | Partial-update NVL pattern replaced with null-checks |
| `get_employee()` → `t_emp_rec` | `findById(Long)` → `Optional<Employee>` | JPA fetch replaces manual SELECT INTO |
| `get_employee_by_number()` | `findByEmpNumber(String)` | Spring Data derived query |
| `search_employees()` → `t_emp_cursor` | `search(EmployeeSearchCriteria)` | **FIX: SQL injection** — Specifications replace string concat |
| `transfer_employee()` | `transfer(Long, TransferRequest)` | Pessimistic lock via `@Lock` |
| `promote_employee()` | `promote(Long, PromoteRequest)` | Event-driven salary record creation |
| `terminate_employee()` | `terminate(Long, TerminationRequest)` | Pessimistic lock; salary/leave cleanup delegated to listeners |
| `rehire_employee()` | `rehire(Long, RehireRequest)` | Status reset + new salary via event |
| `get_org_chart()` → `t_emp_cursor` | `getOrgChart(Long)` → `OrgChartNode` | **FIX:** Recursive CTE replaces `CONNECT BY PRIOR` |
| `get_direct_reports()` → `t_emp_id_table` | `getDirectReports(Long)` → `List<Employee>` | Repository method |
| `get_headcount_by_dept()` | `getHeadcount(Long, LocalDate)` | JPQL `COUNT` query |
| `get_tenure_years()` | `getTenureYears(Long)` | `ChronoUnit.MONTHS` replaces `MONTHS_BETWEEN` |
| `is_active()` | `isActive(Long)` → `boolean` | Direct status check |
| `validate_employee()` | Jakarta Bean Validation on entity | `@NotBlank`, `@NotNull`, `@Email` |
| `generate_emp_number()` | Inline in `create()` — `EMP-` + zero-padded ID | **FIX: Race condition** |
| `set_session_context()` | Spring Security context (stateless JWT) | No global package state |

### Forms Triggers → JPA/Spring Equivalents

| Forms Trigger | Java Equivalent |
|---|---|
| `PRE-INSERT` (set EMP_ID, EMP_NUMBER, audit cols) | `@PrePersist` + sequence generator |
| `PRE-UPDATE` (set MODIFIED_BY/DATE) | `@PreUpdate` lifecycle hook |
| `POST-QUERY` (populate display items) | N/A — frontend resolves via API joins |
| `WHEN-VALIDATE-ITEM` on EMAIL | `@Email` annotation + `EmployeeValidator.isValidEmail()` |
| `WHEN-VALIDATE-ITEM` on HIRE_DATE | `EmployeeValidator.isValidHireDate()` |
| `WHEN-VALIDATE-ITEM` on DEPT_ID/JOB_ID | Service-layer existence check against active records |
| `ON-ERROR` (suppress/translate form errors) | `@ControllerAdvice` global exception handler |
| `KEY-EXIT` (unsaved changes prompt) | Client-side concern (frontend responsibility) |

---

## Security Fixes

### 1. SQL Injection in `search_employees` (CRITICAL)

**Legacy code** (`PKG_EMPLOYEE.pkb:465-484`):
```sql
v_sql := v_sql || 'AND UPPER(e.LAST_NAME) LIKE UPPER(''' || p_last_name || '%'') ';
```
String concatenation allowed injection via `p_last_name` parameter.

**Fix**: `EmployeeSpecifications.java` uses JPA Criteria API — all values are bound as parameters:
```java
cb.like(cb.upper(root.get("lastName")), "%" + name.toUpperCase() + "%")
```
Spring Data's `Specification<Employee>` generates parameterized SQL.

### 2. Race Condition in `generate_emp_number` (HIGH)

**Legacy code** (`PKG_EMPLOYEE.pkb:39-55`):
```sql
SELECT NVL(MAX(TO_NUMBER(SUBSTR(EMP_NUMBER, 5))), 0) + 1 INTO v_max_num
FROM EMPLOYEES WHERE EMP_NUMBER LIKE 'EMP-%';
```
No `FOR UPDATE` — concurrent inserts could generate duplicates.

**Fix**: Employee number is derived from the database-generated `EMP_ID` (sequence-backed):
```java
saved.setEmpNumber("EMP-" + String.format("%06d", saved.getEmpId()));
```
The `SEQ_EMPLOYEE` sequence guarantees uniqueness via `@SequenceGenerator(allocationSize = 1)`.

### 3. Circular Dependency: PKG_EMPLOYEE ↔ PKG_PAYROLL (MEDIUM)

**Legacy**: `create_employee` called `PKG_PAYROLL.create_salary_record`, which called
`PKG_EMPLOYEE.is_active` — creating a compile-time circular package dependency.

**Fix**: `EmployeeServiceImpl` publishes domain events (`EmployeeCreatedEvent`,
`EmployeePromotedEvent`) via Spring's `ApplicationEventPublisher`. A future
`PayrollEventListener` subscribes to these events without any direct dependency.

---

## Validation Consolidation

Three separate validation layers in legacy — now unified in `EmployeeValidator.java`:

| Validation | PLL (Client) | PKG_VALIDATION (Server) | Forms Trigger | Unified Java |
|---|---|---|---|---|
| Email format | `validate_email` — **BUG: rejected subdomains** | `REGEXP_LIKE` — more permissive | `WHEN-VALIDATE-ITEM` calls PKG_VALIDATION | `isValidEmail()` — RFC-compliant regex supports subdomains |
| Phone format | `validate_phone` — 10-11 digits | Not checked server-side | N/A | `isValidPhone()` — same 10-11 digit rule |
| SSN format | `validate_ssn` — 9 digits, no all-zero groups | Not checked server-side | N/A | `isValidSsn()` — same logic |
| Hire date | Not checked client-side | N/A | ≤ SYSDATE + 90 | `isValidHireDate()` — ≤ today + 90 days |
| Salary range | `validate_salary_range` — hard check | Soft warning in `create_employee` | `WHEN-VALIDATE-ITEM` showed warning | `validateSalaryRange()` — hard error |
| Name required | N/A | `create_employee` null check | Form `Required="Yes"` | `@NotBlank` + validator |
| Dept active | N/A | `validate_dept` | `WHEN-VALIDATE-ITEM` | Service-layer `findByDeptIdAndActiveFlag` |

### Email Subdomain Bug Fix (TD-026)
The PLL `validate_email` only checked for one dot after `@`, rejecting valid addresses like
`user@mail.company.com`. The server-side `PKG_VALIDATION.validate_email_format` used a more
permissive `REGEXP_LIKE`. The unified `EmployeeValidator.isValidEmail()` uses an RFC-compliant
pattern that supports subdomains.

---

## Data Type Mapping

| Oracle Type | Java Type | Notes |
|---|---|---|
| `NUMBER(10)` | `Long` | IDs, foreign keys |
| `NUMBER(12,2)` | `BigDecimal` | Salary, monetary values |
| `NUMBER(5)` | `Long` | Grade IDs |
| `VARCHAR2(n)` | `String` | With `@Column(length = n)` |
| `CHAR(1)` | `String` | Flags (Y/N, M/F/O) |
| `DATE` (date only) | `LocalDate` | Hire date, termination date, DOB |
| `DATE` (timestamp) | `LocalDateTime` | Audit columns (CREATED_DATE, MODIFIED_DATE) |
| `CLOB` | `String` + `@Lob` | Notes field |
| `BLOB` | `byte[]` | Photo (not mapped — future work) |
| `REF CURSOR` | `List<T>` / method return | Repository methods |
| `t_emp_rec` (record) | `Employee` entity | JPA entity replaces PL/SQL record type |
| `t_emp_id_table` | `List<Long>` | Collection types |
| `BOOLEAN` | `boolean` | PL/SQL BOOLEAN → Java primitive |

---

## Behavioral Changes

| Aspect | Legacy | Modern |
|---|---|---|
| Transaction scope | `AUTONOMOUS_TRANSACTION` for history logging | Same transaction (JPA) — history log is atomic with the change |
| Audit columns | Forms PRE-INSERT/PRE-UPDATE triggers | `@PrePersist` / `@PreUpdate` JPA lifecycle hooks |
| Soft delete | `ACTIVE_FLAG = 'N'` | Preserved — same column and semantics |
| Employee number | `MAX()+1` with race condition risk | Sequence-backed, derived from `EMP_ID` |
| Session state | `g_current_user` package global variable | Spring Security `SecurityContextHolder` (stateless JWT) |
| Error handling | `RAISE_APPLICATION_ERROR(-20xxx, msg)` | `EntityNotFoundException`, `IllegalArgumentException`, `IllegalStateException` |
| Org chart query | `CONNECT BY PRIOR` (Oracle-specific, times out at >500 employees) | Recursive CTE (standard SQL, depth-limited) |
| Salary creation | Direct call to `PKG_PAYROLL.create_salary_record` | `EmployeeCreatedEvent` / `EmployeePromotedEvent` (event-driven) |
| Search | Dynamic SQL string concatenation | JPA Specifications (parameterized, type-safe) |

---

## REST API Endpoints

| Method | Path | Replaces |
|---|---|---|
| `POST /api/employees` | Create employee | `PKG_EMPLOYEE.create_employee` |
| `PUT /api/employees/{id}` | Update employee | `PKG_EMPLOYEE.update_employee` |
| `GET /api/employees/{id}` | Get by ID | `PKG_EMPLOYEE.get_employee` |
| `GET /api/employees/by-number/{num}` | Get by number | `PKG_EMPLOYEE.get_employee_by_number` |
| `GET /api/employees/search` | Search | `PKG_EMPLOYEE.search_employees` |
| `POST /api/employees/{id}/transfer` | Transfer | `PKG_EMPLOYEE.transfer_employee` |
| `POST /api/employees/{id}/promote` | Promote | `PKG_EMPLOYEE.promote_employee` |
| `POST /api/employees/{id}/terminate` | Terminate | `PKG_EMPLOYEE.terminate_employee` |
| `POST /api/employees/{id}/rehire` | Rehire | `PKG_EMPLOYEE.rehire_employee` |
| `GET /api/employees/{id}/org-chart` | Org chart | `PKG_EMPLOYEE.get_org_chart` |
| `GET /api/employees/{id}/direct-reports` | Direct reports | `PKG_EMPLOYEE.get_direct_reports` |
| `GET /api/employees/headcount` | Headcount | `PKG_EMPLOYEE.get_headcount_by_dept` |
| `GET /api/employees/{id}/tenure` | Tenure years | `PKG_EMPLOYEE.get_tenure_years` |
| `GET /api/employees/{id}/active` | Is active | `PKG_EMPLOYEE.is_active` |

---

## Testing Strategy

- **Unit tests**: `EmployeeValidatorTest` (28 tests) covers all validation methods with parity
  against legacy PLL/PKG_VALIDATION behavior.
- **Service tests**: `EmployeeServiceImplTest` (20+ tests) verifies CRUD, transfer, promote,
  terminate, rehire, org chart, circular dependency detection — all using mocked repositories.
- **Integration tests** (future): Full Spring context with H2 in-memory database to verify
  JPA mappings, repository queries, and transaction behavior.

---

## Known Limitations / Future Work

1. **Photo BLOB**: Not mapped (Employee.photoBlob) — requires separate file upload endpoint.
2. **Leave request cancellation on termination**: Legacy auto-cancelled pending leave requests
   in `terminate_employee`. Delegated to a future `LeaveEventListener`.
3. **Salary record end-dating on termination**: Legacy updated SALARY_RECORDS and
   EMPLOYEE_PAY_ELEMENTS. Delegated to PayrollService event listener.
4. **Notification sending**: Legacy called `PKG_NOTIFICATION.send_notification` inline.
   Should be handled by a `NotificationEventListener`.
5. **COBRA/benefits integration**: Marked as TODO in legacy; not implemented.
6. **System access revocation**: Marked as TODO in legacy; not implemented.
