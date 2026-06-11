package com.hrms.employee;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * REST API for employee management.
 * Replaces Oracle Forms HRMS_EMPLOYEE block operations and PKG_EMPLOYEE procedure calls.
 */
@RestController
@RequestMapping("/api/employees")
public class EmployeeController {

    private final EmployeeService employeeService;

    public EmployeeController(EmployeeService employeeService) {
        this.employeeService = employeeService;
    }

    @PostMapping
    public ResponseEntity<Employee> create(@Valid @RequestBody CreateEmployeeRequest request) {
        Employee created = employeeService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/{empId}")
    public ResponseEntity<Employee> update(@PathVariable Long empId,
                                           @Valid @RequestBody UpdateEmployeeRequest request) {
        return ResponseEntity.ok(employeeService.update(empId, request));
    }

    @GetMapping("/{empId}")
    public ResponseEntity<Employee> getById(@PathVariable Long empId) {
        return employeeService.findById(empId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/by-number/{empNumber}")
    public ResponseEntity<Employee> getByNumber(@PathVariable String empNumber) {
        return employeeService.findByEmpNumber(empNumber)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/search")
    public ResponseEntity<List<Employee>> search(
            @RequestParam(required = false) String name,
            @RequestParam(required = false) Long deptId,
            @RequestParam(required = false) Long jobId,
            @RequestParam(required = false) String locationCode,
            @RequestParam(required = false) String employmentStatus,
            @RequestParam(required = false) String employmentType) {
        EmployeeSearchCriteria criteria = new EmployeeSearchCriteria(
                name, deptId, jobId, locationCode, employmentStatus, employmentType);
        return ResponseEntity.ok(employeeService.search(criteria));
    }

    @PostMapping("/{empId}/transfer")
    public ResponseEntity<Employee> transfer(@PathVariable Long empId,
                                             @Valid @RequestBody TransferRequest request) {
        return ResponseEntity.ok(employeeService.transfer(empId, request));
    }

    @PostMapping("/{empId}/promote")
    public ResponseEntity<Employee> promote(@PathVariable Long empId,
                                            @Valid @RequestBody PromoteRequest request) {
        return ResponseEntity.ok(employeeService.promote(empId, request));
    }

    @PostMapping("/{empId}/terminate")
    public ResponseEntity<Employee> terminate(@PathVariable Long empId,
                                              @Valid @RequestBody TerminationRequest request) {
        return ResponseEntity.ok(employeeService.terminate(empId, request));
    }

    @PostMapping("/{empId}/rehire")
    public ResponseEntity<Employee> rehire(@PathVariable Long empId,
                                           @Valid @RequestBody RehireRequest request) {
        return ResponseEntity.ok(employeeService.rehire(empId, request));
    }

    @GetMapping("/{empId}/org-chart")
    public ResponseEntity<OrgChartNode> getOrgChart(@PathVariable Long empId) {
        return ResponseEntity.ok(employeeService.getOrgChart(empId));
    }

    @GetMapping("/{empId}/direct-reports")
    public ResponseEntity<List<Employee>> getDirectReports(@PathVariable Long empId) {
        return ResponseEntity.ok(employeeService.getDirectReports(empId));
    }

    @GetMapping("/headcount")
    public ResponseEntity<Long> getHeadcount(
            @RequestParam(required = false) Long deptId,
            @RequestParam(required = false) LocalDate asOfDate) {
        return ResponseEntity.ok(employeeService.getHeadcount(deptId, asOfDate));
    }

    @GetMapping("/{empId}/tenure")
    public ResponseEntity<Double> getTenure(@PathVariable Long empId) {
        return ResponseEntity.ok(employeeService.getTenureYears(empId));
    }

    @GetMapping("/{empId}/active")
    public ResponseEntity<Boolean> isActive(@PathVariable Long empId) {
        return ResponseEntity.ok(employeeService.isActive(empId));
    }
}
