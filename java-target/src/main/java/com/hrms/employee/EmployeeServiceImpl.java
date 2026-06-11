package com.hrms.employee;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Full implementation of PKG_EMPLOYEE business logic.
 *
 * Fixes applied:
 * - SQL injection: search uses JPA Specifications (parameterized), not string concat
 * - Race condition: emp number uses DB sequence, not SELECT MAX()+1
 * - Circular dependency: publishes EmployeeCreatedEvent / EmployeePromotedEvent
 *   instead of calling PKG_PAYROLL directly; PayrollService listens via @EventListener
 */
@Service
@Transactional
public class EmployeeServiceImpl implements EmployeeService {

    private static final String EMP_NUMBER_PREFIX = "EMP-";
    private static final int MAX_HIERARCHY_DEPTH = 15;
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_TERMINATED = "TERMINATED";
    private static final String SYSTEM_USER = "SYSTEM";

    private final EmployeeRepository employeeRepository;
    private final EmployeeHistoryRepository historyRepository;
    private final DepartmentRepository departmentRepository;
    private final JobTitleRepository jobTitleRepository;
    private final JobGradeRepository jobGradeRepository;
    private final EmployeeValidator validator;
    private final ApplicationEventPublisher eventPublisher;

    public EmployeeServiceImpl(EmployeeRepository employeeRepository,
                               EmployeeHistoryRepository historyRepository,
                               DepartmentRepository departmentRepository,
                               JobTitleRepository jobTitleRepository,
                               JobGradeRepository jobGradeRepository,
                               EmployeeValidator validator,
                               ApplicationEventPublisher eventPublisher) {
        this.employeeRepository = employeeRepository;
        this.historyRepository = historyRepository;
        this.departmentRepository = departmentRepository;
        this.jobTitleRepository = jobTitleRepository;
        this.jobGradeRepository = jobGradeRepository;
        this.validator = validator;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public Employee create(CreateEmployeeRequest request) {
        List<String> errors = validator.validateCreateRequest(request);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Validation failed: " + String.join("; ", errors));
        }

        Department dept = departmentRepository.findByDeptIdAndActiveFlag(request.deptId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive department: " + request.deptId()));

        JobTitle job = jobTitleRepository.findByJobIdAndActiveFlag(request.jobId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive job: " + request.jobId()));

        if (request.managerEmpId() != null) {
            validateManager(request.managerEmpId(), null);
        }

        JobGrade grade = jobGradeRepository.findById(job.getGradeId())
                .orElse(null);
        if (grade != null && request.startingSalary() != null) {
            String salaryError = validator.validateSalaryRange(
                    request.startingSalary(), grade.getMinSalary(), grade.getMaxSalary());
            if (salaryError != null) {
                throw new IllegalArgumentException(salaryError);
            }
        }

        String locationCode = request.locationCode() != null
                ? request.locationCode()
                : dept.getLocationCode();

        Employee employee = new Employee();
        employee.setFirstName(request.firstName().trim().toUpperCase());
        employee.setLastName(request.lastName().trim().toUpperCase());
        employee.setEmail(request.email() != null ? request.email().trim().toLowerCase() : null);
        employee.setPhoneWork(request.phoneWork());
        employee.setPhoneMobile(request.phoneMobile());
        employee.setHireDate(request.hireDate());
        employee.setDeptId(request.deptId());
        employee.setJobId(request.jobId());
        employee.setManagerEmpId(request.managerEmpId());
        employee.setLocationCode(locationCode);
        employee.setEmploymentType(request.employmentType() != null ? request.employmentType() : "FULL_TIME");
        employee.setEmploymentStatus(STATUS_ACTIVE);
        employee.setGender(request.gender());
        employee.setDateOfBirth(request.dateOfBirth());
        employee.setMaritalStatus(request.maritalStatus());
        employee.setActiveFlag("Y");
        employee.setCreatedBy(SYSTEM_USER);

        Employee saved = employeeRepository.save(employee);

        // Sequence-backed number: fixes race condition (was SELECT MAX()+1 in legacy)
        saved.setEmpNumber(EMP_NUMBER_PREFIX + String.format("%06d", saved.getEmpId()));
        saved = employeeRepository.save(saved);

        logHistory(saved.getEmpId(), "HIRE", request.hireDate(),
                null, request.deptId(), null, request.jobId(),
                null, request.managerEmpId(), null, request.startingSalary(),
                null, locationCode, null, null);

        // Publish event instead of calling PKG_PAYROLL directly (fixes circular dependency)
        if (request.startingSalary() != null) {
            eventPublisher.publishEvent(new EmployeeCreatedEvent(
                    saved.getEmpId(), request.hireDate(), request.startingSalary(), SYSTEM_USER));
        }

        return saved;
    }

    @Override
    public Employee update(Long empId, UpdateEmployeeRequest request) {
        List<String> errors = validator.validateUpdateRequest(request);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Validation failed: " + String.join("; ", errors));
        }

        Employee employee = employeeRepository.findById(empId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + empId));

        departmentRepository.findByDeptIdAndActiveFlag(request.deptId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive department: " + request.deptId()));

        jobTitleRepository.findByJobIdAndActiveFlag(request.jobId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive job: " + request.jobId()));

        if (request.managerEmpId() != null) {
            validateManager(request.managerEmpId(), empId);
        }

        employee.setFirstName(request.firstName().trim().toUpperCase());
        employee.setLastName(request.lastName().trim().toUpperCase());
        employee.setEmail(request.email() != null ? request.email().trim().toLowerCase() : employee.getEmail());
        employee.setPhoneWork(request.phoneWork() != null ? request.phoneWork() : employee.getPhoneWork());
        employee.setPhoneMobile(request.phoneMobile() != null ? request.phoneMobile() : employee.getPhoneMobile());
        employee.setDeptId(request.deptId());
        employee.setJobId(request.jobId());
        employee.setManagerEmpId(request.managerEmpId());
        employee.setLocationCode(request.locationCode() != null ? request.locationCode() : employee.getLocationCode());
        employee.setEmploymentType(request.employmentType() != null ? request.employmentType() : employee.getEmploymentType());
        employee.setGender(request.gender() != null ? request.gender() : employee.getGender());
        employee.setMaritalStatus(request.maritalStatus() != null ? request.maritalStatus() : employee.getMaritalStatus());
        employee.setModifiedBy(SYSTEM_USER);

        return employeeRepository.save(employee);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Employee> findById(Long empId) {
        return employeeRepository.findById(empId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Employee> findByEmpNumber(String empNumber) {
        return employeeRepository.findByEmpNumber(empNumber);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Employee> search(EmployeeSearchCriteria criteria) {
        return employeeRepository.findAll(EmployeeSpecifications.withCriteria(criteria));
    }

    @Override
    public Employee transfer(Long empId, TransferRequest request) {
        List<String> errors = validator.validateTransferRequest(request);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Validation failed: " + String.join("; ", errors));
        }

        // Pessimistic lock — replaces SELECT ... FOR UPDATE NOWAIT in legacy
        Employee employee = employeeRepository.findByIdForUpdate(empId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + empId));

        if (!STATUS_ACTIVE.equals(employee.getEmploymentStatus())) {
            throw new IllegalStateException(
                    "Cannot transfer non-active employee. Status: " + employee.getEmploymentStatus());
        }

        Department newDept = departmentRepository.findByDeptIdAndActiveFlag(request.newDeptId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive department: " + request.newDeptId()));

        if (request.newManagerEmpId() != null) {
            validateManager(request.newManagerEmpId(), empId);
        }

        Long oldDeptId = employee.getDeptId();
        Long oldJobId = employee.getJobId();
        Long oldManagerId = employee.getManagerEmpId();
        String oldLocation = employee.getLocationCode();

        employee.setDeptId(request.newDeptId());
        if (request.newManagerEmpId() != null) {
            employee.setManagerEmpId(request.newManagerEmpId());
        }
        String newLocation = request.newLocationCode() != null
                ? request.newLocationCode()
                : employee.getLocationCode();
        employee.setLocationCode(newLocation);
        employee.setModifiedBy(SYSTEM_USER);

        Employee saved = employeeRepository.save(employee);

        logHistory(empId, "TRANSFER", request.effectiveDate(),
                oldDeptId, request.newDeptId(), oldJobId, employee.getJobId(),
                oldManagerId, employee.getManagerEmpId(),
                null, null, oldLocation, newLocation,
                request.reason(), null);

        return saved;
    }

    @Override
    public Employee promote(Long empId, PromoteRequest request) {
        Employee employee = employeeRepository.findByIdForUpdate(empId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + empId));

        if (!STATUS_ACTIVE.equals(employee.getEmploymentStatus())) {
            throw new IllegalStateException(
                    "Cannot promote non-active employee. Status: " + employee.getEmploymentStatus());
        }

        Long oldJobId = employee.getJobId();

        jobTitleRepository.findByJobIdAndActiveFlag(request.newJobId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive job: " + request.newJobId()));

        employee.setJobId(request.newJobId());
        employee.setModifiedBy(SYSTEM_USER);
        Employee saved = employeeRepository.save(employee);

        logHistory(empId, "PROMOTION", request.effectiveDate(),
                null, null, oldJobId, request.newJobId(),
                null, null, null, request.newSalary(),
                null, null, null, request.comments());

        // Publish event instead of calling PKG_PAYROLL (fixes circular dependency)
        eventPublisher.publishEvent(new EmployeePromotedEvent(
                empId, request.effectiveDate(), request.newSalary(),
                null, "PROMOTION", SYSTEM_USER));

        return saved;
    }

    @Override
    public Employee terminate(Long empId, TerminationRequest request) {
        // Pessimistic lock — mirrors SELECT ... FOR UPDATE in legacy
        Employee employee = employeeRepository.findByIdForUpdate(empId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + empId));

        if (STATUS_TERMINATED.equals(employee.getEmploymentStatus())) {
            throw new IllegalStateException("Employee " + empId + " is already terminated");
        }

        employee.setEmploymentStatus(STATUS_TERMINATED);
        employee.setTerminationDate(request.terminationDate());
        employee.setTerminationReason(request.reason());
        employee.setActiveFlag("N");
        employee.setModifiedBy(SYSTEM_USER);

        Employee saved = employeeRepository.save(employee);

        logHistory(empId, "TERMINATION", request.terminationDate(),
                null, null, null, null, null, null,
                null, null, null, null, request.reason(), request.notes());

        return saved;
    }

    @Override
    public Employee rehire(Long empId, RehireRequest request) {
        Employee employee = employeeRepository.findById(empId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found for rehire: " + empId));

        if (!STATUS_TERMINATED.equals(employee.getEmploymentStatus())) {
            throw new IllegalStateException(
                    "Cannot rehire non-terminated employee. Status: " + employee.getEmploymentStatus());
        }

        departmentRepository.findByDeptIdAndActiveFlag(request.deptId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive department: " + request.deptId()));

        jobTitleRepository.findByJobIdAndActiveFlag(request.jobId(), "Y")
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive job: " + request.jobId()));

        employee.setEmploymentStatus(STATUS_ACTIVE);
        employee.setHireDate(request.rehireDate());
        employee.setTerminationDate(null);
        employee.setTerminationReason(null);
        employee.setDeptId(request.deptId());
        employee.setJobId(request.jobId());
        employee.setActiveFlag("Y");
        employee.setModifiedBy(SYSTEM_USER);

        Employee saved = employeeRepository.save(employee);

        logHistory(empId, "REHIRE", request.rehireDate(),
                null, request.deptId(), null, request.jobId(),
                null, null, null, request.baseSalary(),
                null, null, null, null);

        eventPublisher.publishEvent(new EmployeeCreatedEvent(
                empId, request.rehireDate(), request.baseSalary(), SYSTEM_USER));

        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public OrgChartNode getOrgChart(Long rootEmpId) {
        Employee root = employeeRepository.findById(rootEmpId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + rootEmpId));

        List<Employee> allInTree = employeeRepository.findOrgChart(rootEmpId, MAX_HIERARCHY_DEPTH);

        Map<Long, List<Employee>> childrenMap = new LinkedHashMap<>();
        for (Employee emp : allInTree) {
            if (emp.getManagerEmpId() != null) {
                childrenMap.computeIfAbsent(emp.getManagerEmpId(), k -> new ArrayList<>()).add(emp);
            }
        }

        return buildOrgNode(root, childrenMap, 0);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Employee> getDirectReports(Long managerId) {
        return employeeRepository.findByManagerEmpIdAndEmploymentStatus(managerId, STATUS_ACTIVE);
    }

    @Override
    @Transactional(readOnly = true)
    public long getHeadcount(Long deptId, LocalDate asOfDate) {
        return employeeRepository.countActiveByDeptAndDate(deptId, asOfDate != null ? asOfDate : LocalDate.now());
    }

    @Override
    @Transactional(readOnly = true)
    public double getTenureYears(Long empId) {
        Employee employee = employeeRepository.findById(empId)
                .orElseThrow(() -> new EntityNotFoundException("Employee not found: " + empId));

        LocalDate endDate = employee.getTerminationDate() != null
                ? employee.getTerminationDate()
                : LocalDate.now();
        long months = ChronoUnit.MONTHS.between(employee.getHireDate(), endDate);
        return BigDecimal.valueOf(months)
                .divide(BigDecimal.valueOf(12), 1, RoundingMode.HALF_UP)
                .doubleValue();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isActive(Long empId) {
        return employeeRepository.findById(empId)
                .map(e -> STATUS_ACTIVE.equals(e.getEmploymentStatus()))
                .orElse(false);
    }

    // --- private helpers ---

    /**
     * Validates manager exists, is active, and does not create a circular reporting chain.
     * Migrated from PKG_EMPLOYEE.validate_manager.
     */
    private void validateManager(Long managerId, Long empId) {
        Employee manager = employeeRepository.findById(managerId)
                .orElseThrow(() -> new EntityNotFoundException("Invalid or inactive manager: " + managerId));

        if (!STATUS_ACTIVE.equals(manager.getEmploymentStatus())) {
            throw new EntityNotFoundException("Invalid or inactive manager: " + managerId);
        }

        if (empId != null) {
            Long current = managerId;
            int depth = 0;
            while (current != null && depth < MAX_HIERARCHY_DEPTH) {
                if (current.equals(empId)) {
                    throw new IllegalArgumentException(
                            "Circular reporting chain detected: Employee " + empId +
                            " cannot report to " + managerId);
                }
                Employee mgr = employeeRepository.findById(current).orElse(null);
                current = mgr != null ? mgr.getManagerEmpId() : null;
                depth++;
            }
        }
    }

    private void logHistory(Long empId, String changeType, LocalDate effectiveDate,
                            Long oldDeptId, Long newDeptId, Long oldJobId, Long newJobId,
                            Long oldManagerId, Long newManagerId,
                            BigDecimal oldSalary, BigDecimal newSalary,
                            String oldLocation, String newLocation,
                            String reasonCode, String comments) {
        EmployeeHistory history = new EmployeeHistory();
        history.setEmpId(empId);
        history.setChangeType(changeType);
        history.setEffectiveDate(effectiveDate);
        history.setOldDeptId(oldDeptId);
        history.setNewDeptId(newDeptId);
        history.setOldJobId(oldJobId);
        history.setNewJobId(newJobId);
        history.setOldManagerId(oldManagerId);
        history.setNewManagerId(newManagerId);
        history.setOldSalary(oldSalary);
        history.setNewSalary(newSalary);
        history.setOldLocation(oldLocation);
        history.setNewLocation(newLocation);
        history.setReasonCode(reasonCode);
        history.setComments(comments);
        history.setCreatedBy(SYSTEM_USER);
        historyRepository.save(history);
    }

    private OrgChartNode buildOrgNode(Employee emp, Map<Long, List<Employee>> childrenMap, int level) {
        List<OrgChartNode> children = new ArrayList<>();
        List<Employee> directReports = childrenMap.getOrDefault(emp.getEmpId(), List.of());
        for (Employee child : directReports) {
            children.add(buildOrgNode(child, childrenMap, level + 1));
        }
        return new OrgChartNode(
                emp.getEmpId(),
                emp.getEmpNumber(),
                emp.getFirstName() + " " + emp.getLastName(),
                null,
                null,
                level,
                children
        );
    }
}
