package com.hrms.employee;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Employee repository — replaces PKG_EMPLOYEE dynamic SQL and direct queries.
 * Uses JPA Specifications for search (fixes SQL injection in search_employees).
 * Uses pessimistic locking for transfer/terminate (fixes race condition).
 */
@Repository
public interface EmployeeRepository extends JpaRepository<Employee, Long>, JpaSpecificationExecutor<Employee> {

    Optional<Employee> findByEmpNumber(String empNumber);

    List<Employee> findByManagerEmpIdAndEmploymentStatus(Long managerId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Employee e WHERE e.empId = :empId")
    Optional<Employee> findByIdForUpdate(@Param("empId") Long empId);

    @Query("SELECT COUNT(e) FROM Employee e WHERE e.employmentStatus = 'ACTIVE' " +
           "AND (:deptId IS NULL OR e.deptId = :deptId) " +
           "AND e.hireDate <= :asOfDate " +
           "AND (e.terminationDate IS NULL OR e.terminationDate > :asOfDate)")
    long countActiveByDeptAndDate(@Param("deptId") Long deptId, @Param("asOfDate") LocalDate asOfDate);

    @Query("SELECT e FROM Employee e WHERE e.deptId = :deptId AND e.employmentStatus = 'ACTIVE'")
    List<Employee> findActiveByDeptId(@Param("deptId") Long deptId);

    @Query(value = "WITH org_chart (EMP_ID, EMP_NUMBER, FIRST_NAME, MIDDLE_NAME, LAST_NAME, " +
           "DATE_OF_BIRTH, GENDER, MARITAL_STATUS, NATIONALITY, SSN_ENCRYPTED, EMAIL, " +
           "PHONE_WORK, PHONE_MOBILE, ADDRESS_LINE1, ADDRESS_LINE2, CITY, STATE_PROVINCE, " +
           "POSTAL_CODE, COUNTRY_CODE, HIRE_DATE, TERMINATION_DATE, TERMINATION_REASON, " +
           "DEPT_ID, JOB_ID, MANAGER_EMP_ID, LOCATION_CODE, EMPLOYMENT_TYPE, EMPLOYMENT_STATUS, " +
           "NOTES, ACTIVE_FLAG, CREATED_BY, CREATED_DATE, MODIFIED_BY, MODIFIED_DATE, BASE_SALARY, depth) AS (" +
           "  SELECT e.*, 1 AS depth FROM HRMS.EMPLOYEES e WHERE e.EMP_ID = :rootEmpId " +
           "  UNION ALL " +
           "  SELECT e.*, oc.depth + 1 FROM HRMS.EMPLOYEES e " +
           "  JOIN org_chart oc ON e.MANAGER_EMP_ID = oc.EMP_ID " +
           "  WHERE oc.depth < :maxDepth AND e.EMPLOYMENT_STATUS = 'ACTIVE'" +
           ") SELECT * FROM org_chart ORDER BY depth, LAST_NAME, FIRST_NAME",
           nativeQuery = true)
    List<Employee> findOrgChart(@Param("rootEmpId") Long rootEmpId, @Param("maxDepth") int maxDepth);
}
