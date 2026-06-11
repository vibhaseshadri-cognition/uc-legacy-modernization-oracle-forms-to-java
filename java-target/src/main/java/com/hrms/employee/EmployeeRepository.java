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

@Repository
public interface EmployeeRepository extends JpaRepository<Employee, Long>, JpaSpecificationExecutor<Employee> {

    Optional<Employee> findByEmpNumber(String empNumber);

    List<Employee> findByManagerEmpIdAndEmploymentStatus(Long managerId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Employee e WHERE e.empId = :empId")
    Optional<Employee> findByIdForUpdate(@Param("empId") Long empId);

    long countByDeptIdAndEmploymentStatusAndHireDateLessThanEqual(Long deptId, String status, LocalDate asOfDate);

    @Query("SELECT e FROM Employee e WHERE e.deptId = :deptId AND e.employmentStatus = 'ACTIVE'")
    List<Employee> findActiveByDeptId(@Param("deptId") Long deptId);
}
