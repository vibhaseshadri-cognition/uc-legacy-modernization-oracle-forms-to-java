# Test Harness: Legacy ↔ Modern Equivalence Testing

## Purpose

This test harness validates that the modernized Java system produces functionally equivalent results to the legacy Oracle Forms/PL/SQL system. It captures the legacy system's behavior as executable specifications and runs them against both implementations.

## How It Works

1. **Scenario Definition** (YAML): Business scenarios describe inputs and expected outputs
2. **Legacy Execution**: Scenarios run against the PL/SQL packages (via SQL*Plus or JDBC)
3. **Modern Execution**: Same scenarios run against the Java REST API
4. **Comparison**: Results are compared field-by-field with configurable tolerances
5. **Reconciliation**: Cross-cutting business invariants are validated per module

## Running Tests

```bash
# Install dependencies
pip install -r requirements.txt

# Run all scenarios against legacy system (captures baseline)
python run_scenarios.py --target legacy --config config.yaml

# Run all scenarios against modern system
python run_scenarios.py --target modern --config config.yaml

# Compare results (default tolerance profile)
python comparators/result-comparator.py --legacy results/legacy/ --modern results/modern/

# Compare results (financial tolerance profile — recommended for payroll)
python comparators/result-comparator.py --legacy results/legacy/ --modern results/modern/ \
    --tolerance-profile financial

# Run reconciliation checks
python comparators/reconciliation.py --results results/modern/ --tolerance 0.01
```

## Scenario Structure

```yaml
name: employee-crud
description: Employee create, read, update, delete operations
module: employee
steps:
  - action: create_employee
    input:
      first_name: "TEST"
      last_name: "EMPLOYEE"
      email: "test.employee@company.com"
      hire_date: "2024-01-15"
      dept_id: 30
      job_id: 50
    expect:
      emp_number: "EMP-*"        # Wildcard: any valid emp number
      employment_status: "ACTIVE"
      active_flag: "Y"
```

## Scenarios

### Core Workflows
| Scenario | Module | Description |
|---|---|---|
| `employee-crud` | employee | Create, read, update, transfer, terminate lifecycle |
| `leave-workflow` | leave | Submit, approve, cancel leave requests |
| `payroll-calculation` | payroll | Create run, calculate, verify pay, approve |
| `security-auth` | security | Login, permissions, logout |

### Edge Cases
| Scenario | Module | Description |
|---|---|---|
| `terminated-employee-payroll-exclusion` | payroll | Terminated employees must be excluded from payroll runs |
| `overlapping-leave-requests` | leave | Overlapping dates must be rejected; boundary cases verified |
| `overtime-with-holidays` | payroll | Overtime on holidays compounds at holiday premium × OT multiplier |

## Comparison Tolerances

### Tolerance Profiles

The comparator supports named tolerance profiles via `--tolerance-profile`:

- **`default`**: Exact matching — no numeric tolerance, no date slack.
- **`financial`**: Tuned for payroll and monetary calculations:
  - Base: ±$0.01 absolute or ±0.01% relative (whichever is larger)
  - Tax fields (`*_tax`, `fica`, `medicare`): ±$0.01 / ±0.5%
  - Totals (`total_gross`, `total_net`): ±$0.05 / ±0.1%
  - Timestamps: ±1 second

### Per-Field Rules

Step-level `tolerance:` blocks in YAML override the profile for specific fields:

```yaml
tolerance:
  base_pay: 0.01          # plain float → absolute tolerance
  net_pay:                 # dict → full control
    numeric_abs: 0.02
    numeric_pct: 0.001
```

### Match Types

- **Exact match**: Status fields, codes, flags
- **Numeric tolerance**: Salary calculations (absolute and/or percentage-based)
- **Relational operators**: `"> 0"`, `">= 5"`, `"!= 0"` in expected values
- **Wildcard / glob**: `"EMP-*"`, `"*terminated*"` using `fnmatch` patterns
- **Date tolerance**: Timestamps (configurable seconds slack)

## Reconciliation Checks

The reconciliation module (`comparators/reconciliation.py`) validates domain-level
invariants that span multiple fields and steps.

### Payroll Module
| Rule | Description |
|---|---|
| `gross_total_balance` | `total_gross` = sum of all employee earnings components |
| `net_total_balance` | `total_net` = `total_gross` - sum of all deductions |
| `employee_count_match` | Reported count matches number of detail records |
| `no_terminated_employees` | No terminated employees appear in the payroll run |
| `per_employee_net_balance` | Each employee's `net_pay` = their gross - their deductions |

### Leave Module
| Rule | Description |
|---|---|
| `balance_sum_check` | `remaining` = `accrued` + `carryover` - `used` |
| `used_matches_approved_requests` | `used` equals sum of approved request days |
| `no_negative_balance` | Remaining balance is not negative (warn only) |
| `non_approved_no_impact` | Pending/rejected/cancelled requests do not affect balance |

### Employee Module
| Rule | Description |
|---|---|
| `total_active_count_match` | Active employee count matches between legacy and modern |
| `per_department_count_match` | Per-department counts match between systems |
| `per_status_count_match` | Per-status counts match between systems |
| `total_equals_status_sum` | Total count = sum of all per-status counts |
