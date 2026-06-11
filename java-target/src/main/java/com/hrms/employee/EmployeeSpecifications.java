package com.hrms.employee;

import org.springframework.data.jpa.domain.Specification;

/**
 * Type-safe JPA Specifications for employee search.
 * Replaces PKG_EMPLOYEE.search_employees dynamic SQL string concatenation.
 * FIX: Eliminates SQL injection vulnerability — all values are bound as parameters.
 */
public final class EmployeeSpecifications {

    private EmployeeSpecifications() {}

    public static Specification<Employee> withCriteria(EmployeeSearchCriteria criteria) {
        return Specification.where(nameLike(criteria.name()))
                .and(hasDept(criteria.deptId()))
                .and(hasJob(criteria.jobId()))
                .and(hasLocation(criteria.locationCode()))
                .and(hasStatus(criteria.employmentStatus()))
                .and(hasType(criteria.employmentType()));
    }

    private static Specification<Employee> nameLike(String name) {
        if (name == null || name.isBlank()) return null;
        return (root, query, cb) -> cb.or(
                cb.like(cb.upper(root.get("firstName")), "%" + name.toUpperCase() + "%"),
                cb.like(cb.upper(root.get("lastName")), "%" + name.toUpperCase() + "%")
        );
    }

    private static Specification<Employee> hasDept(Long deptId) {
        if (deptId == null) return null;
        return (root, query, cb) -> cb.equal(root.get("deptId"), deptId);
    }

    private static Specification<Employee> hasJob(Long jobId) {
        if (jobId == null) return null;
        return (root, query, cb) -> cb.equal(root.get("jobId"), jobId);
    }

    private static Specification<Employee> hasLocation(String locationCode) {
        if (locationCode == null || locationCode.isBlank()) return null;
        return (root, query, cb) -> cb.equal(root.get("locationCode"), locationCode);
    }

    private static Specification<Employee> hasStatus(String status) {
        if (status == null || status.isBlank()) return null;
        return (root, query, cb) -> cb.equal(root.get("employmentStatus"), status);
    }

    private static Specification<Employee> hasType(String type) {
        if (type == null || type.isBlank()) return null;
        return (root, query, cb) -> cb.equal(root.get("employmentType"), type);
    }
}
