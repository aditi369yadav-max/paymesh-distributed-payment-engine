package io.paymesh.core.reconciliation;

import io.paymesh.core.auth.AuthService;
import io.paymesh.core.platform.audit.AuditLog;
import io.paymesh.core.platform.error.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

    /** {@code nextCursor} is null on the last page. */
    public record ReportPage(List<ReconciliationService.Report> items, Long nextCursor) {
    }

    public record ReportDetail(ReconciliationService.Report report, List<ReconciliationService.Item> items) {
    }

    private final ReconciliationService reconciliation;
    private final AuthService auth;
    private final AuditLog audit;

    ReconciliationController(ReconciliationService reconciliation, AuthService auth, AuditLog audit) {
        this.reconciliation = reconciliation;
        this.auth = auth;
        this.audit = audit;
    }

    @PostMapping("/run")
    public ReconciliationService.Report run(@AuthenticationPrincipal Jwt jwt) {
        ReconciliationService.Report report = reconciliation.run();
        audit.record(auth.byPublicId(jwt.getSubject()).getId(), "RUN_RECONCILIATION", "REPORT", report.reportId());
        return report;
    }

    @GetMapping("/reports")
    public ReportPage reports(
            @RequestParam(required = false) Long cursor, @RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "limit must be 1 to 100");
        }
        List<ReconciliationService.Report> rows =
                reconciliation.list(cursor == null ? Long.MAX_VALUE : cursor, limit + 1);
        Long next = rows.size() > limit ? rows.get(limit - 1).id() : null;
        return new ReportPage(rows.stream().limit(limit).toList(), next);
    }

    @GetMapping("/reports/{reportId}")
    public ReportDetail report(@PathVariable String reportId) {
        ReconciliationService.Report report = reconciliation.require(reportId);
        return new ReportDetail(report, reconciliation.items(report.id()));
    }
}
