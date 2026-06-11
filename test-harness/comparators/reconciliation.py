#!/usr/bin/env python3
"""
Per-Module Reconciliation Checks

Validates cross-cutting business invariants that span multiple steps
within a scenario result set. These go beyond field-level comparison
and enforce domain-level consistency rules:

  - Payroll totals must balance (gross = sum of components)
  - Leave balances must sum correctly (accrued - used = remaining)
  - Employee counts must match between legacy and modern runs

Usage:
    python reconciliation.py --results results/modern/ --scenarios scenarios/
    python reconciliation.py --results results/modern/ --scenarios scenarios/ \
        --tolerance 0.01
"""

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any


# ---------------------------------------------------------------------------
# Data classes
# ---------------------------------------------------------------------------

@dataclass
class ReconciliationResult:
    module: str
    rule: str
    description: str
    status: str  # PASS, FAIL, WARN, SKIP
    expected: Any = None
    actual: Any = None
    difference: float = 0.0
    detail: str = ""


# ---------------------------------------------------------------------------
# Payroll reconciliation
# ---------------------------------------------------------------------------

def reconcile_payroll_totals(
    run_data: dict,
    tolerance: float = 0.01,
) -> list[ReconciliationResult]:
    """Verify payroll run totals balance against the sum of components.

    Rules:
      1. total_gross == sum(employee base_pay + overtime + holiday + other)
      2. total_net == total_gross - total_deductions
      3. total_deductions == sum(federal_tax + state_tax + fica + medicare + other_ded)
      4. employee_count matches number of detail records
    """
    results: list[ReconciliationResult] = []
    employees = run_data.get("employees", [])
    summary = run_data.get("summary", {})

    # --- Rule 1: Gross total = sum of all employee gross ---
    reported_gross = summary.get("total_gross", 0)
    computed_gross = 0.0
    for emp in employees:
        computed_gross += (
            _f(emp.get("base_pay", 0))
            + _f(emp.get("regular_overtime_pay", 0))
            + _f(emp.get("holiday_pay", 0))
            + _f(emp.get("holiday_overtime_pay", 0))
            + _f(emp.get("other_earnings", 0))
        )

    diff = abs(_f(reported_gross) - computed_gross)
    per_emp_tolerance = tolerance * max(len(employees), 1)
    results.append(ReconciliationResult(
        module="payroll",
        rule="gross_total_balance",
        description="total_gross must equal sum of all employee earnings components",
        status="PASS" if diff <= per_emp_tolerance else "FAIL",
        expected=computed_gross,
        actual=_f(reported_gross),
        difference=diff,
        detail=f"tolerance={per_emp_tolerance:.4f} (${tolerance}/emp × {len(employees)} employees)",
    ))

    # --- Rule 2: Net total = gross - deductions ---
    reported_net = summary.get("total_net", 0)
    total_deductions = 0.0
    for emp in employees:
        total_deductions += (
            _f(emp.get("federal_tax", 0))
            + _f(emp.get("state_tax", 0))
            + _f(emp.get("fica", 0))
            + _f(emp.get("medicare", 0))
            + _f(emp.get("other_deductions", 0))
        )
    expected_net = computed_gross - total_deductions
    diff_net = abs(_f(reported_net) - expected_net)

    results.append(ReconciliationResult(
        module="payroll",
        rule="net_total_balance",
        description="total_net must equal total_gross minus sum of all deductions",
        status="PASS" if diff_net <= per_emp_tolerance else "FAIL",
        expected=expected_net,
        actual=_f(reported_net),
        difference=diff_net,
        detail=f"gross={computed_gross:.2f} - deductions={total_deductions:.2f} = expected_net={expected_net:.2f}",
    ))

    # --- Rule 3: Employee count matches detail records ---
    reported_count = summary.get("employee_count", 0)
    actual_count = len(employees)
    results.append(ReconciliationResult(
        module="payroll",
        rule="employee_count_match",
        description="Reported employee_count must match number of detail records",
        status="PASS" if int(reported_count) == actual_count else "FAIL",
        expected=actual_count,
        actual=int(reported_count),
        difference=abs(int(reported_count) - actual_count),
    ))

    # --- Rule 4: No terminated employees in the run ---
    terminated_in_run = [
        emp for emp in employees
        if emp.get("employment_status") == "TERMINATED"
    ]
    results.append(ReconciliationResult(
        module="payroll",
        rule="no_terminated_employees",
        description="Payroll run must not include employees with TERMINATED status",
        status="PASS" if len(terminated_in_run) == 0 else "FAIL",
        expected=0,
        actual=len(terminated_in_run),
        detail=", ".join(str(e.get("emp_id")) for e in terminated_in_run) if terminated_in_run else "",
    ))

    # --- Rule 5: Per-employee net = gross - deductions ---
    emp_failures = []
    for emp in employees:
        emp_gross = (
            _f(emp.get("base_pay", 0))
            + _f(emp.get("regular_overtime_pay", 0))
            + _f(emp.get("holiday_pay", 0))
            + _f(emp.get("holiday_overtime_pay", 0))
            + _f(emp.get("other_earnings", 0))
        )
        emp_ded = (
            _f(emp.get("federal_tax", 0))
            + _f(emp.get("state_tax", 0))
            + _f(emp.get("fica", 0))
            + _f(emp.get("medicare", 0))
            + _f(emp.get("other_deductions", 0))
        )
        emp_net = _f(emp.get("net_pay", 0))
        expected_emp_net = emp_gross - emp_ded
        if abs(emp_net - expected_emp_net) > tolerance:
            emp_failures.append(
                f"emp_id={emp.get('emp_id')}: net={emp_net:.2f} != "
                f"gross({emp_gross:.2f})-ded({emp_ded:.2f})={expected_emp_net:.2f}"
            )

    results.append(ReconciliationResult(
        module="payroll",
        rule="per_employee_net_balance",
        description="Each employee's net_pay must equal their gross minus deductions",
        status="PASS" if not emp_failures else "FAIL",
        expected="all balanced",
        actual=f"{len(emp_failures)} failures",
        detail="; ".join(emp_failures[:5]),  # cap output
    ))

    return results


# ---------------------------------------------------------------------------
# Leave reconciliation
# ---------------------------------------------------------------------------

def reconcile_leave_balances(
    balance_data: dict,
    requests_data: list[dict],
) -> list[ReconciliationResult]:
    """Verify leave balances sum correctly.

    Rules:
      1. remaining = accrued + carryover - used
      2. used == sum of approved leave request days
      3. No negative remaining balance (unless policy allows)
      4. Balance changes only from approved/cancelled requests
    """
    results: list[ReconciliationResult] = []

    accrued = _f(balance_data.get("accrued", 0))
    carryover = _f(balance_data.get("carryover", 0))
    used = _f(balance_data.get("used", 0))
    remaining = _f(balance_data.get("remaining", 0))

    # --- Rule 1: remaining = accrued + carryover - used ---
    expected_remaining = accrued + carryover - used
    diff = abs(remaining - expected_remaining)
    results.append(ReconciliationResult(
        module="leave",
        rule="balance_sum_check",
        description="remaining must equal accrued + carryover - used",
        status="PASS" if diff < 0.01 else "FAIL",
        expected=expected_remaining,
        actual=remaining,
        difference=diff,
        detail=f"accrued={accrued} + carryover={carryover} - used={used} = {expected_remaining}",
    ))

    # --- Rule 2: used == sum of approved request days ---
    approved_days = sum(
        _f(r.get("total_days", 0))
        for r in requests_data
        if r.get("status") == "APPROVED"
    )
    diff_used = abs(used - approved_days)
    results.append(ReconciliationResult(
        module="leave",
        rule="used_matches_approved_requests",
        description="used balance must equal sum of all approved request days",
        status="PASS" if diff_used < 0.01 else "FAIL",
        expected=approved_days,
        actual=used,
        difference=diff_used,
        detail=f"approved_requests_total_days={approved_days}",
    ))

    # --- Rule 3: No negative remaining (warn only) ---
    results.append(ReconciliationResult(
        module="leave",
        rule="no_negative_balance",
        description="Remaining leave balance should not be negative",
        status="PASS" if remaining >= 0 else "WARN",
        expected=">= 0",
        actual=remaining,
        detail="Negative balances may be valid if policy allows leave advance",
    ))

    # --- Rule 4: Rejected/pending requests do not affect balance ---
    non_approved_with_deduction = [
        r for r in requests_data
        if r.get("status") in ("PENDING", "REJECTED", "CANCELLED")
        and _f(r.get("balance_impact", 0)) != 0
    ]
    results.append(ReconciliationResult(
        module="leave",
        rule="non_approved_no_impact",
        description="Pending/rejected/cancelled requests must not affect leave balance",
        status="PASS" if not non_approved_with_deduction else "FAIL",
        expected=0,
        actual=len(non_approved_with_deduction),
        detail=", ".join(
            f"req_id={r.get('request_id')} status={r.get('status')}"
            for r in non_approved_with_deduction[:5]
        ),
    ))

    return results


# ---------------------------------------------------------------------------
# Employee count reconciliation
# ---------------------------------------------------------------------------

def reconcile_employee_counts(
    legacy_data: dict,
    modern_data: dict,
) -> list[ReconciliationResult]:
    """Verify employee counts match between legacy and modern systems.

    Rules:
      1. Total active employee count must match
      2. Per-department counts must match
      3. Per-status counts must match (ACTIVE, TERMINATED, ON_LEAVE, etc.)
    """
    results: list[ReconciliationResult] = []

    # --- Rule 1: Total active count ---
    legacy_active = _i(legacy_data.get("active_count", 0))
    modern_active = _i(modern_data.get("active_count", 0))
    results.append(ReconciliationResult(
        module="employee",
        rule="total_active_count_match",
        description="Total active employee count must match between legacy and modern",
        status="PASS" if legacy_active == modern_active else "FAIL",
        expected=legacy_active,
        actual=modern_active,
        difference=abs(legacy_active - modern_active),
    ))

    # --- Rule 2: Per-department counts ---
    legacy_depts = legacy_data.get("by_department", {})
    modern_depts = modern_data.get("by_department", {})
    all_depts = sorted(set(legacy_depts.keys()) | set(modern_depts.keys()))
    dept_mismatches = []
    for dept in all_depts:
        l_count = _i(legacy_depts.get(dept, 0))
        m_count = _i(modern_depts.get(dept, 0))
        if l_count != m_count:
            dept_mismatches.append(f"dept={dept}: legacy={l_count} modern={m_count}")

    results.append(ReconciliationResult(
        module="employee",
        rule="per_department_count_match",
        description="Employee counts per department must match between systems",
        status="PASS" if not dept_mismatches else "FAIL",
        expected="all departments equal",
        actual=f"{len(dept_mismatches)} mismatches",
        detail="; ".join(dept_mismatches[:10]),
    ))

    # --- Rule 3: Per-status counts ---
    legacy_statuses = legacy_data.get("by_status", {})
    modern_statuses = modern_data.get("by_status", {})
    all_statuses = sorted(set(legacy_statuses.keys()) | set(modern_statuses.keys()))
    status_mismatches = []
    for status in all_statuses:
        l_count = _i(legacy_statuses.get(status, 0))
        m_count = _i(modern_statuses.get(status, 0))
        if l_count != m_count:
            status_mismatches.append(f"{status}: legacy={l_count} modern={m_count}")

    results.append(ReconciliationResult(
        module="employee",
        rule="per_status_count_match",
        description="Employee counts per status must match between systems",
        status="PASS" if not status_mismatches else "FAIL",
        expected="all statuses equal",
        actual=f"{len(status_mismatches)} mismatches",
        detail="; ".join(status_mismatches[:10]),
    ))

    # --- Rule 4: Total count = sum of per-status counts ---
    legacy_total = _i(legacy_data.get("total_count", 0))
    legacy_status_sum = sum(_i(v) for v in legacy_statuses.values())
    modern_total = _i(modern_data.get("total_count", 0))
    modern_status_sum = sum(_i(v) for v in modern_statuses.values())

    results.append(ReconciliationResult(
        module="employee",
        rule="total_equals_status_sum",
        description="Total count must equal sum of all per-status counts in each system",
        status="PASS" if (
            legacy_total == legacy_status_sum and modern_total == modern_status_sum
        ) else "FAIL",
        expected=f"legacy: {legacy_total}=={legacy_status_sum}, modern: {modern_total}=={modern_status_sum}",
        actual=f"legacy: {'OK' if legacy_total == legacy_status_sum else 'MISMATCH'}, "
               f"modern: {'OK' if modern_total == modern_status_sum else 'MISMATCH'}",
    ))

    return results


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def _f(value: Any) -> float:
    try:
        return float(value)
    except (TypeError, ValueError):
        return 0.0


def _i(value: Any) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return 0


# ---------------------------------------------------------------------------
# Runner
# ---------------------------------------------------------------------------

def run_reconciliation(
    results_dir: Path,
    tolerance: float = 0.01,
) -> list[ReconciliationResult]:
    """Run all reconciliation checks against a results directory."""
    all_results: list[ReconciliationResult] = []

    # Payroll reconciliation
    for payroll_file in sorted(results_dir.glob("payroll*.json")):
        with open(payroll_file) as f:
            data = json.load(f)
        for step in data.get("steps", []):
            if "summary" in step.get("output", {}) or "employees" in step.get("output", {}):
                all_results.extend(reconcile_payroll_totals(step["output"], tolerance))

    # Leave reconciliation
    for leave_file in sorted(results_dir.glob("leave*.json")):
        with open(leave_file) as f:
            data = json.load(f)
        balance_data = {}
        requests_data = []
        for step in data.get("steps", []):
            output = step.get("output", {})
            if "accrued" in output or "remaining" in output:
                balance_data = output
            if "requests" in output:
                requests_data = output["requests"]
        if balance_data:
            all_results.extend(reconcile_leave_balances(balance_data, requests_data))

    # Employee count reconciliation
    legacy_counts_file = results_dir / "employee-counts-legacy.json"
    modern_counts_file = results_dir / "employee-counts-modern.json"
    if legacy_counts_file.exists() and modern_counts_file.exists():
        with open(legacy_counts_file) as f:
            legacy_counts = json.load(f)
        with open(modern_counts_file) as f:
            modern_counts = json.load(f)
        all_results.extend(reconcile_employee_counts(legacy_counts, modern_counts))

    return all_results


def print_reconciliation_report(results: list[ReconciliationResult]) -> int:
    """Print report and return exit code (1 if any FAIL)."""
    failures = [r for r in results if r.status == "FAIL"]
    warnings = [r for r in results if r.status == "WARN"]
    passes = [r for r in results if r.status == "PASS"]

    print(f"\n{'=' * 60}")
    print("RECONCILIATION REPORT")
    print(f"{'=' * 60}")

    for r in results:
        icon = {"PASS": "OK", "FAIL": "FAIL", "WARN": "WARN", "SKIP": "SKIP"}[r.status]
        print(f"  [{icon:4s}] {r.module}/{r.rule}")
        if r.detail:
            print(f"         {r.detail}")
        if r.status == "FAIL":
            print(f"         expected={r.expected} actual={r.actual} diff={r.difference}")

    print(f"\n{'─' * 60}")
    print(f"  Total checks: {len(results)}")
    print(f"  Passed:       {len(passes)}")
    print(f"  Failed:       {len(failures)}")
    print(f"  Warnings:     {len(warnings)}")

    if failures:
        print(f"\n  RESULT: FAIL — {len(failures)} reconciliation check(s) failed")
    else:
        print(f"\n  RESULT: PASS — all reconciliation checks passed")

    return 1 if failures else 0


# ---------------------------------------------------------------------------
# Entrypoint
# ---------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser(
        description="Run per-module reconciliation checks on test results",
    )
    parser.add_argument(
        "--results",
        required=True,
        help="Directory with scenario execution results (JSON)",
    )
    parser.add_argument(
        "--tolerance",
        type=float,
        default=0.01,
        help="Financial tolerance per employee (default: $0.01)",
    )
    parser.add_argument(
        "--output",
        default="reconciliation-report.json",
        help="Output report file",
    )
    args = parser.parse_args()

    results_dir = Path(args.results)
    if not results_dir.is_dir():
        print(f"ERROR: Results directory not found: {results_dir}")
        sys.exit(2)

    results = run_reconciliation(results_dir, tolerance=args.tolerance)
    exit_code = print_reconciliation_report(results)

    # Write JSON report
    report = {
        "tolerance": args.tolerance,
        "total_checks": len(results),
        "passed": sum(1 for r in results if r.status == "PASS"),
        "failed": sum(1 for r in results if r.status == "FAIL"),
        "warnings": sum(1 for r in results if r.status == "WARN"),
        "checks": [
            {
                "module": r.module,
                "rule": r.rule,
                "description": r.description,
                "status": r.status,
                "expected": r.expected,
                "actual": r.actual,
                "difference": r.difference,
                "detail": r.detail,
            }
            for r in results
        ],
    }
    with open(args.output, "w") as f:
        json.dump(report, f, indent=2, default=str)

    print(f"\nDetailed report: {args.output}")
    sys.exit(exit_code)


if __name__ == "__main__":
    main()
