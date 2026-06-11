package com.hrms.employee;

import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for EmployeeServiceImpl — verifies parity with PKG_EMPLOYEE behavior.
 */
@ExtendWith(MockitoExtension.class)
class EmployeeServiceImplTest {

    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeHistoryRepository historyRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private JobTitleRepository jobTitleRepository;
    @Mock private JobGradeRepository jobGradeRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private EmployeeValidator validator;
    private EmployeeServiceImpl service;

    @BeforeEach
    void setUp() {
        validator = new EmployeeValidator();
        service = new EmployeeServiceImpl(
                employeeRepository, historyRepository, departmentRepository,
                jobTitleRepository, jobGradeRepository, validator, eventPublisher);
    }

    // --- create (replaces PKG_EMPLOYEE.create_employee) ---

    @Test
    void create_success() {
        Department dept = new Department();
        dept.setDeptId(1L);
        dept.setLocationCode("NYC");
        when(departmentRepository.findByDeptIdAndActiveFlag(1L, "Y")).thenReturn(Optional.of(dept));

        JobTitle job = new JobTitle();
        job.setJobId(10L);
        job.setGradeId(5L);
        when(jobTitleRepository.findByJobIdAndActiveFlag(10L, "Y")).thenReturn(Optional.of(job));

        JobGrade grade = new JobGrade();
        grade.setMinSalary(new BigDecimal("50000"));
        grade.setMaxSalary(new BigDecimal("100000"));
        when(jobGradeRepository.findById(5L)).thenReturn(Optional.of(grade));

        when(employeeRepository.save(any(Employee.class))).thenAnswer(invocation -> {
            Employee e = invocation.getArgument(0);
            if (e.getEmpId() == null) e.setEmpId(100L);
            return e;
        });

        CreateEmployeeRequest request = new CreateEmployeeRequest(
                "John", "Doe", "john@example.com", null, null,
                LocalDate.now(), 1L, 10L, null, null, null, null, null, null,
                new BigDecimal("75000"));

        Employee result = service.create(request);

        assertNotNull(result);
        assertEquals("JOHN", result.getFirstName());
        assertEquals("DOE", result.getLastName());
        assertEquals("john@example.com", result.getEmail());
        assertEquals("ACTIVE", result.getEmploymentStatus());
        assertEquals("EMP-000100", result.getEmpNumber());
        assertEquals("NYC", result.getLocationCode());

        // Verify history was logged (matches PKG_EMPLOYEE.log_history call)
        verify(historyRepository).save(argThat(h ->
                "HIRE".equals(h.getChangeType()) && h.getEmpId().equals(100L)));

        // Verify event published instead of direct PKG_PAYROLL call (fixes circular dep)
        verify(eventPublisher).publishEvent(any(EmployeeCreatedEvent.class));
    }

    @Test
    void create_invalidDepartment_throws() {
        when(departmentRepository.findByDeptIdAndActiveFlag(999L, "Y")).thenReturn(Optional.empty());

        CreateEmployeeRequest request = new CreateEmployeeRequest(
                "John", "Doe", null, null, null,
                LocalDate.now(), 999L, 10L, null, null, null, null, null, null,
                new BigDecimal("75000"));

        assertThrows(EntityNotFoundException.class, () -> service.create(request));
    }

    @Test
    void create_salaryOutOfRange_throws() {
        Department dept = new Department();
        dept.setDeptId(1L);
        when(departmentRepository.findByDeptIdAndActiveFlag(1L, "Y")).thenReturn(Optional.of(dept));

        JobTitle job = new JobTitle();
        job.setJobId(10L);
        job.setGradeId(5L);
        when(jobTitleRepository.findByJobIdAndActiveFlag(10L, "Y")).thenReturn(Optional.of(job));

        JobGrade grade = new JobGrade();
        grade.setMinSalary(new BigDecimal("50000"));
        grade.setMaxSalary(new BigDecimal("100000"));
        when(jobGradeRepository.findById(5L)).thenReturn(Optional.of(grade));

        CreateEmployeeRequest request = new CreateEmployeeRequest(
                "John", "Doe", null, null, null,
                LocalDate.now(), 1L, 10L, null, null, null, null, null, null,
                new BigDecimal("200000"));

        assertThrows(IllegalArgumentException.class, () -> service.create(request));
    }

    @Test
    void create_withManager_validatesCircularChain() {
        Department dept = new Department();
        dept.setDeptId(1L);
        when(departmentRepository.findByDeptIdAndActiveFlag(1L, "Y")).thenReturn(Optional.of(dept));

        JobTitle job = new JobTitle();
        job.setJobId(10L);
        job.setGradeId(5L);
        when(jobTitleRepository.findByJobIdAndActiveFlag(10L, "Y")).thenReturn(Optional.of(job));

        JobGrade grade = new JobGrade();
        grade.setMinSalary(new BigDecimal("50000"));
        grade.setMaxSalary(new BigDecimal("100000"));
        when(jobGradeRepository.findById(5L)).thenReturn(Optional.of(grade));

        Employee manager = new Employee();
        manager.setEmpId(50L);
        manager.setEmploymentStatus("ACTIVE");
        when(employeeRepository.findById(50L)).thenReturn(Optional.of(manager));

        when(employeeRepository.save(any(Employee.class))).thenAnswer(invocation -> {
            Employee e = invocation.getArgument(0);
            if (e.getEmpId() == null) e.setEmpId(100L);
            return e;
        });

        CreateEmployeeRequest request = new CreateEmployeeRequest(
                "John", "Doe", null, null, null,
                LocalDate.now(), 1L, 10L, 50L, null, null, null, null, null,
                new BigDecimal("75000"));

        Employee result = service.create(request);
        assertEquals(50L, result.getManagerEmpId());
    }

    // --- update (replaces PKG_EMPLOYEE.update_employee) ---

    @Test
    void update_success() {
        Employee existing = createActiveEmployee(1L);
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(existing));

        Department dept = new Department();
        dept.setDeptId(1L);
        when(departmentRepository.findByDeptIdAndActiveFlag(1L, "Y")).thenReturn(Optional.of(dept));

        JobTitle job = new JobTitle();
        job.setJobId(10L);
        when(jobTitleRepository.findByJobIdAndActiveFlag(10L, "Y")).thenReturn(Optional.of(job));

        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));

        UpdateEmployeeRequest request = new UpdateEmployeeRequest(
                "Jane", "Smith", "jane@example.com", null, null,
                1L, 10L, null, null, null, null, null);

        Employee result = service.update(1L, request);
        assertEquals("JANE", result.getFirstName());
        assertEquals("SMITH", result.getLastName());
    }

    @Test
    void update_notFound_throws() {
        when(employeeRepository.findById(999L)).thenReturn(Optional.empty());

        UpdateEmployeeRequest request = new UpdateEmployeeRequest(
                "Jane", "Smith", null, null, null,
                1L, 10L, null, null, null, null, null);

        assertThrows(EntityNotFoundException.class, () -> service.update(999L, request));
    }

    // --- search (replaces PKG_EMPLOYEE.search_employees — SQL injection fixed) ---

    @Test
    @SuppressWarnings("unchecked")
    void search_usesSpecifications() {
        when(employeeRepository.findAll(any(Specification.class))).thenReturn(List.of());

        EmployeeSearchCriteria criteria = new EmployeeSearchCriteria(
                "Smith", null, null, null, "ACTIVE", null);

        List<Employee> results = service.search(criteria);
        assertNotNull(results);
        verify(employeeRepository).findAll(any(Specification.class));
    }

    // --- transfer (replaces PKG_EMPLOYEE.transfer_employee) ---

    @Test
    void transfer_success() {
        Employee emp = createActiveEmployee(1L);
        emp.setDeptId(1L);
        emp.setLocationCode("NYC");
        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp));

        Department newDept = new Department();
        newDept.setDeptId(2L);
        when(departmentRepository.findByDeptIdAndActiveFlag(2L, "Y")).thenReturn(Optional.of(newDept));

        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
        when(historyRepository.save(any(EmployeeHistory.class))).thenAnswer(i -> i.getArgument(0));

        TransferRequest request = new TransferRequest(2L, null, "SFO", LocalDate.now(), "RELOCATION");

        Employee result = service.transfer(1L, request);
        assertEquals(2L, result.getDeptId());
        assertEquals("SFO", result.getLocationCode());

        verify(historyRepository).save(argThat(h ->
                "TRANSFER".equals(h.getChangeType()) &&
                h.getOldDeptId().equals(1L) &&
                h.getNewDeptId().equals(2L)));
    }

    @Test
    void transfer_nonActiveEmployee_throws() {
        Employee emp = createActiveEmployee(1L);
        emp.setEmploymentStatus("TERMINATED");
        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp));

        TransferRequest request = new TransferRequest(2L, null, null, LocalDate.now(), null);

        assertThrows(IllegalStateException.class, () -> service.transfer(1L, request));
    }

    // --- terminate (replaces PKG_EMPLOYEE.terminate_employee) ---

    @Test
    void terminate_success() {
        Employee emp = createActiveEmployee(1L);
        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
        when(historyRepository.save(any(EmployeeHistory.class))).thenAnswer(i -> i.getArgument(0));

        TerminationRequest request = new TerminationRequest(LocalDate.now(), "RESIGNATION", "Voluntary");

        Employee result = service.terminate(1L, request);
        assertEquals("TERMINATED", result.getEmploymentStatus());
        assertEquals("N", result.getActiveFlag());
        assertNotNull(result.getTerminationDate());
    }

    @Test
    void terminate_alreadyTerminated_throws() {
        Employee emp = createActiveEmployee(1L);
        emp.setEmploymentStatus("TERMINATED");
        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp));

        TerminationRequest request = new TerminationRequest(LocalDate.now(), "RESIGNATION", null);

        assertThrows(IllegalStateException.class, () -> service.terminate(1L, request));
    }

    // --- promote (replaces PKG_EMPLOYEE.promote_employee) ---

    @Test
    void promote_success() {
        Employee emp = createActiveEmployee(1L);
        emp.setJobId(10L);
        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp));

        JobTitle newJob = new JobTitle();
        newJob.setJobId(20L);
        when(jobTitleRepository.findByJobIdAndActiveFlag(20L, "Y")).thenReturn(Optional.of(newJob));

        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
        when(historyRepository.save(any(EmployeeHistory.class))).thenAnswer(i -> i.getArgument(0));

        PromoteRequest request = new PromoteRequest(20L, new BigDecimal("90000"), LocalDate.now(), "Merit");

        Employee result = service.promote(1L, request);
        assertEquals(20L, result.getJobId());

        // Verify event published (circular dependency fix)
        verify(eventPublisher).publishEvent(any(EmployeePromotedEvent.class));
    }

    @Test
    void promote_nonActiveEmployee_throws() {
        Employee emp = createActiveEmployee(1L);
        emp.setEmploymentStatus("TERMINATED");
        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp));

        PromoteRequest request = new PromoteRequest(20L, new BigDecimal("90000"), LocalDate.now(), "Merit");

        assertThrows(IllegalStateException.class, () -> service.promote(1L, request));
    }

    // --- rehire (replaces PKG_EMPLOYEE.rehire_employee) ---

    @Test
    void rehire_success() {
        Employee emp = createActiveEmployee(1L);
        emp.setEmploymentStatus("TERMINATED");
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));

        Department dept = new Department();
        dept.setDeptId(3L);
        when(departmentRepository.findByDeptIdAndActiveFlag(3L, "Y")).thenReturn(Optional.of(dept));

        JobTitle job = new JobTitle();
        job.setJobId(10L);
        when(jobTitleRepository.findByJobIdAndActiveFlag(10L, "Y")).thenReturn(Optional.of(job));

        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
        when(historyRepository.save(any(EmployeeHistory.class))).thenAnswer(i -> i.getArgument(0));

        RehireRequest request = new RehireRequest(LocalDate.now(), 3L, 10L, new BigDecimal("80000"));

        Employee result = service.rehire(1L, request);
        assertEquals("ACTIVE", result.getEmploymentStatus());
        assertEquals("Y", result.getActiveFlag());
        assertNull(result.getTerminationDate());
    }

    @Test
    void rehire_activeEmployee_throws() {
        Employee emp = createActiveEmployee(1L);
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));

        RehireRequest request = new RehireRequest(LocalDate.now(), 3L, 10L, new BigDecimal("80000"));

        assertThrows(IllegalStateException.class, () -> service.rehire(1L, request));
    }

    // --- getOrgChart (replaces PKG_EMPLOYEE.get_org_chart — recursive CTE) ---

    @Test
    void getOrgChart_buildsTree() {
        Employee root = createActiveEmployee(1L);
        root.setEmpNumber("EMP-000001");
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(root));

        Employee child = createActiveEmployee(2L);
        child.setEmpNumber("EMP-000002");
        child.setManagerEmpId(1L);

        when(employeeRepository.findOrgChart(1L, 15)).thenReturn(List.of(root, child));

        OrgChartNode result = service.getOrgChart(1L);
        assertNotNull(result);
        assertEquals(1L, result.empId());
        assertEquals(1, result.directReports().size());
        assertEquals(2L, result.directReports().get(0).empId());
    }

    // --- getDirectReports (replaces PKG_EMPLOYEE.get_direct_reports) ---

    @Test
    void getDirectReports_returnsActiveReports() {
        Employee report = createActiveEmployee(2L);
        when(employeeRepository.findByManagerEmpIdAndEmploymentStatus(1L, "ACTIVE"))
                .thenReturn(List.of(report));

        List<Employee> result = service.getDirectReports(1L);
        assertEquals(1, result.size());
    }

    // --- getTenureYears (replaces PKG_EMPLOYEE.get_tenure_years) ---

    @Test
    void getTenureYears_activeEmployee() {
        Employee emp = createActiveEmployee(1L);
        emp.setHireDate(LocalDate.now().minusYears(3));
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));

        double tenure = service.getTenureYears(1L);
        assertEquals(3.0, tenure, 0.2);
    }

    // --- isActive (replaces PKG_EMPLOYEE.is_active) ---

    @Test
    void isActive_activeEmployee() {
        Employee emp = createActiveEmployee(1L);
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));
        assertTrue(service.isActive(1L));
    }

    @Test
    void isActive_terminatedEmployee() {
        Employee emp = createActiveEmployee(1L);
        emp.setEmploymentStatus("TERMINATED");
        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));
        assertFalse(service.isActive(1L));
    }

    @Test
    void isActive_notFound_returnsFalse() {
        when(employeeRepository.findById(999L)).thenReturn(Optional.empty());
        assertFalse(service.isActive(999L));
    }

    // --- circular dependency detection (replaces PKG_EMPLOYEE.validate_manager circular check) ---

    @Test
    void transfer_circularReporting_throws() {
        Employee emp1 = createActiveEmployee(1L);
        emp1.setManagerEmpId(null);
        emp1.setDeptId(1L);

        Employee emp2 = createActiveEmployee(2L);
        emp2.setManagerEmpId(1L);

        when(employeeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(emp1));
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(emp2));

        Department dept = new Department();
        dept.setDeptId(3L);
        when(departmentRepository.findByDeptIdAndActiveFlag(3L, "Y")).thenReturn(Optional.of(dept));

        // emp2 reports to emp1; trying to make emp1 report to emp2 → circular
        TransferRequest request = new TransferRequest(3L, 2L, null, LocalDate.now(), null);

        // emp2's manager chain: emp2 -> emp1 (which is the employee being updated)
        // So setting emp1's manager to emp2 would create: emp1 -> emp2 -> emp1 (circular!)
        assertThrows(IllegalArgumentException.class, () -> service.transfer(1L, request));
    }

    // --- helper ---

    private Employee createActiveEmployee(Long empId) {
        Employee emp = new Employee();
        emp.setEmpId(empId);
        emp.setEmpNumber("EMP-" + String.format("%06d", empId));
        emp.setFirstName("TEST");
        emp.setLastName("USER");
        emp.setHireDate(LocalDate.of(2020, 1, 1));
        emp.setDeptId(1L);
        emp.setJobId(10L);
        emp.setEmploymentStatus("ACTIVE");
        emp.setActiveFlag("Y");
        return emp;
    }
}
