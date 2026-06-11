#!/usr/bin/env python3
"""
Result Comparator — Legacy vs Modern System Output Comparison

Compares the outputs of business scenarios executed against both the legacy
Oracle Forms/PL/SQL system and the modernized Java Spring Boot system.

Features:
  - Field-by-field comparison with configurable tolerances
  - Financial tolerance rules (absolute and percentage-based)
  - Wildcard / glob pattern matching for auto-generated values
  - Per-module reconciliation checks

Usage:
    python result-comparator.py --legacy results/legacy/ --modern results/modern/
    python result-comparator.py --legacy results/legacy/ --modern results/modern/ \
        --tolerance-profile financial
"""

import argparse
import fnmatch
import json
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


# ---------------------------------------------------------------------------
# Tolerance profiles
# ---------------------------------------------------------------------------

TOLERANCE_PROFILES: dict[str, dict] = {
    "default": {
        "numeric_abs": 0.0,
        "numeric_pct": 0.0,
        "date_seconds": 0,
    },
    "financial": {
        "numeric_abs": 0.01,
        "numeric_pct": 0.0001,  # 0.01 %
        "date_seconds": 1,
        "field_rules": {
            # Per-field overrides keyed by regex on field name
            r".*_tax$": {"numeric_abs": 0.01, "numeric_pct": 0.005},
            r"total_gross|total_net": {"numeric_abs": 0.05, "numeric_pct": 0.001},
            r"fica|medicare": {"numeric_abs": 0.01, "numeric_pct": 0.005},
            r".*_pay$": {"numeric_abs": 0.01, "numeric_pct": 0.001},
        },
    },
}


# ---------------------------------------------------------------------------
# Data classes
# ---------------------------------------------------------------------------

@dataclass
class ComparisonResult:
    scenario: str
    step: str
    field: str
    legacy_value: Any
    modern_value: Any
    status: str  # MATCH, MISMATCH, TOLERANCE, WILDCARD, MISSING
    tolerance: float = 0.0
    detail: str = ""


@dataclass
class ScenarioSummary:
    name: str
    total: int = 0
    matches: int = 0
    mismatches: int = 0
    tolerances: int = 0
    wildcards: int = 0
    missing: int = 0


# ---------------------------------------------------------------------------
# Tolerance helpers
# ---------------------------------------------------------------------------

def _resolve_field_tolerance(
    field_name: str,
    step_tolerance: dict,
    profile: dict,
) -> dict:
    """Return the effective tolerance dict for *field_name*.

    Priority: step-level YAML > profile field_rules > profile defaults.
    """
    base = {
        "numeric_abs": profile.get("numeric_abs", 0.0),
        "numeric_pct": profile.get("numeric_pct", 0.0),
        "date_seconds": profile.get("date_seconds", 0),
    }

    # Apply profile field-rule overrides
    for pattern, overrides in profile.get("field_rules", {}).items():
        if re.fullmatch(pattern, field_name):
            base.update(overrides)
            break

    # Step-level YAML tolerance (plain float → numeric_abs)
    if field_name in step_tolerance:
        val = step_tolerance[field_name]
        if isinstance(val, (int, float)):
            base["numeric_abs"] = val
        elif isinstance(val, dict):
            base.update(val)

    return base


def _is_numeric(value: Any) -> bool:
    if isinstance(value, (int, float)):
        return True
    if isinstance(value, str):
        try:
            float(value)
            return True
        except (ValueError, TypeError):
            return False
    return False


def _to_float(value: Any) -> float:
    return float(value)


# ---------------------------------------------------------------------------
# Comparison engine
# ---------------------------------------------------------------------------

def compare_values(
    legacy: Any,
    modern: Any,
    *,
    tol: dict | None = None,
) -> tuple[str, str]:
    """Compare two values and return (status, detail)."""
    if tol is None:
        tol = {}

    # --- Wildcard matching ---
    if isinstance(legacy, str) and ("*" in legacy or "?" in legacy):
        if modern is None:
            return ("MISMATCH", "modern value is None")
        if fnmatch.fnmatch(str(modern), legacy):
            return ("WILDCARD", f"pattern={legacy}")
        return ("MISMATCH", f"pattern={legacy} did not match '{modern}'")

    # --- None / missing handling ---
    if legacy is None and modern is None:
        return ("MATCH", "")
    if legacy is None or modern is None:
        return ("MISSING", f"legacy={legacy!r} modern={modern!r}")

    # --- Numeric comparison with tolerances ---
    if _is_numeric(legacy) and _is_numeric(modern):
        l_num = _to_float(legacy)
        m_num = _to_float(modern)
        diff = abs(l_num - m_num)

        abs_tol = tol.get("numeric_abs", 0.0)
        pct_tol = tol.get("numeric_pct", 0.0)
        pct_limit = abs(l_num) * pct_tol if pct_tol and l_num != 0 else 0.0
        effective_tol = max(abs_tol, pct_limit)

        if diff == 0:
            return ("MATCH", "")
        if diff <= effective_tol:
            return (
                "TOLERANCE",
                f"diff={diff:.6f} within tol={effective_tol:.6f}",
            )
        return (
            "MISMATCH",
            f"diff={diff:.6f} exceeds tol={effective_tol:.6f}",
        )

    # --- Relational operators in expected strings (e.g. "> 0", ">= 5") ---
    if isinstance(legacy, str):
        rel_match = re.fullmatch(r"(>=?|<=?|!=)\s*(.+)", legacy.strip())
        if rel_match and _is_numeric(modern):
            op, threshold = rel_match.group(1), _to_float(rel_match.group(2))
            m_num = _to_float(modern)
            ops = {
                ">": m_num > threshold,
                ">=": m_num >= threshold,
                "<": m_num < threshold,
                "<=": m_num <= threshold,
                "!=": m_num != threshold,
            }
            passed = ops.get(op, False)
            return (
                ("MATCH" if passed else "MISMATCH"),
                f"{m_num} {op} {threshold} → {'pass' if passed else 'fail'}",
            )

    # --- String equality ---
    if str(legacy) == str(modern):
        return ("MATCH", "")

    return ("MISMATCH", f"legacy={legacy!r} != modern={modern!r}")


def compare_scenario(
    legacy_file: Path,
    modern_file: Path,
    profile: dict,
) -> list[ComparisonResult]:
    """Compare results from a single scenario."""
    results: list[ComparisonResult] = []

    with open(legacy_file) as f:
        legacy_data = json.load(f)
    with open(modern_file) as f:
        modern_data = json.load(f)

    scenario_name = legacy_data.get("name", legacy_file.stem)

    legacy_steps = legacy_data.get("steps", [])
    modern_steps = modern_data.get("steps", [])

    # Pair steps; handle unequal lengths
    max_steps = max(len(legacy_steps), len(modern_steps))
    for i in range(max_steps):
        l_step = legacy_steps[i] if i < len(legacy_steps) else {}
        m_step = modern_steps[i] if i < len(modern_steps) else {}

        step_name = l_step.get("name") or m_step.get("name") or f"step-{i}"
        step_tolerance = l_step.get("tolerance", {})

        l_output = l_step.get("output", {})
        m_output = m_step.get("output", {})

        all_fields = sorted(set(l_output.keys()) | set(m_output.keys()))

        for field_name in all_fields:
            l_val = l_output.get(field_name)
            m_val = m_output.get(field_name)
            tol = _resolve_field_tolerance(field_name, step_tolerance, profile)

            status, detail = compare_values(l_val, m_val, tol=tol)

            results.append(ComparisonResult(
                scenario=scenario_name,
                step=step_name,
                field=field_name,
                legacy_value=l_val,
                modern_value=m_val,
                status=status,
                tolerance=tol.get("numeric_abs", 0.0),
                detail=detail,
            ))

    return results


# ---------------------------------------------------------------------------
# Reporting
# ---------------------------------------------------------------------------

def _build_summary(all_results: list[ComparisonResult]) -> dict[str, ScenarioSummary]:
    by_scenario: dict[str, ScenarioSummary] = {}
    for r in all_results:
        s = by_scenario.setdefault(r.scenario, ScenarioSummary(name=r.scenario))
        s.total += 1
        if r.status == "MATCH":
            s.matches += 1
        elif r.status == "TOLERANCE":
            s.tolerances += 1
        elif r.status == "WILDCARD":
            s.wildcards += 1
        elif r.status == "MISSING":
            s.missing += 1
        else:
            s.mismatches += 1
    return by_scenario


def _print_report(
    all_results: list[ComparisonResult],
    summaries: dict[str, ScenarioSummary],
) -> int:
    """Print human-readable report and return exit code."""
    mismatch_count = 0

    for r in all_results:
        if r.status == "MISMATCH":
            mismatch_count += 1
            print(
                f"MISMATCH: {r.scenario}/{r.step}/{r.field}: "
                f"legacy={r.legacy_value} modern={r.modern_value}"
                f"  ({r.detail})"
            )
        elif r.status == "MISSING":
            mismatch_count += 1
            print(
                f"MISSING:  {r.scenario}/{r.step}/{r.field}: {r.detail}"
            )

    total = sum(s.total for s in summaries.values())
    matches = sum(s.matches + s.tolerances + s.wildcards for s in summaries.values())

    print(f"\n{'=' * 60}")
    print(f"Comparison complete: {total} fields checked")
    print(f"  Exact matches : {sum(s.matches for s in summaries.values())}")
    print(f"  Tolerances    : {sum(s.tolerances for s in summaries.values())}")
    print(f"  Wildcards     : {sum(s.wildcards for s in summaries.values())}")
    print(f"  Missing       : {sum(s.missing for s in summaries.values())}")
    print(f"  Mismatches    : {mismatch_count}")
    if total > 0:
        print(f"  Pass rate     : {matches / total * 100:.1f}%")
    else:
        print("  No data")

    print(f"\nPer-scenario breakdown:")
    for s in summaries.values():
        passed = s.matches + s.tolerances + s.wildcards
        rate = f"{passed / s.total * 100:.1f}%" if s.total else "N/A"
        flag = "PASS" if s.mismatches == 0 and s.missing == 0 else "FAIL"
        print(f"  [{flag}] {s.name}: {passed}/{s.total} ({rate})")

    return 1 if mismatch_count > 0 else 0


# ---------------------------------------------------------------------------
# Entrypoint
# ---------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser(
        description="Compare legacy vs modern system outputs",
    )
    parser.add_argument("--legacy", required=True, help="Directory with legacy results")
    parser.add_argument("--modern", required=True, help="Directory with modern results")
    parser.add_argument("--output", default="comparison-report.json", help="Output report file")
    parser.add_argument(
        "--tolerance-profile",
        default="default",
        choices=list(TOLERANCE_PROFILES.keys()),
        help="Named tolerance profile (default: 'default')",
    )
    args = parser.parse_args()

    legacy_dir = Path(args.legacy)
    modern_dir = Path(args.modern)
    profile = TOLERANCE_PROFILES[args.tolerance_profile]

    all_results: list[ComparisonResult] = []

    for legacy_file in sorted(legacy_dir.glob("*.json")):
        modern_file = modern_dir / legacy_file.name
        if not modern_file.exists():
            print(f"WARNING: No modern result for {legacy_file.name}")
            continue

        results = compare_scenario(legacy_file, modern_file, profile)
        all_results.extend(results)

    summaries = _build_summary(all_results)
    exit_code = _print_report(all_results, summaries)

    # Write detailed report
    report = {
        "tolerance_profile": args.tolerance_profile,
        "summary": {
            "total": sum(s.total for s in summaries.values()),
            "matches": sum(s.matches for s in summaries.values()),
            "tolerances": sum(s.tolerances for s in summaries.values()),
            "wildcards": sum(s.wildcards for s in summaries.values()),
            "missing": sum(s.missing for s in summaries.values()),
            "mismatches": sum(s.mismatches for s in summaries.values()),
        },
        "scenarios": {
            name: {
                "total": s.total,
                "matches": s.matches,
                "tolerances": s.tolerances,
                "wildcards": s.wildcards,
                "missing": s.missing,
                "mismatches": s.mismatches,
            }
            for name, s in summaries.items()
        },
        "details": [
            {
                "scenario": r.scenario,
                "step": r.step,
                "field": r.field,
                "legacy": r.legacy_value,
                "modern": r.modern_value,
                "status": r.status,
                "detail": r.detail,
            }
            for r in all_results
        ],
    }
    with open(args.output, "w") as f:
        json.dump(report, f, indent=2, default=str)

    print(f"Detailed report: {args.output}")
    sys.exit(exit_code)


if __name__ == "__main__":
    main()
