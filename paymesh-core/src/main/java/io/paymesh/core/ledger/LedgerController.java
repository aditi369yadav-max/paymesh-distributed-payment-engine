package io.paymesh.core.ledger;

import io.paymesh.core.account.AccountService;
import io.paymesh.core.auth.AuthService;
import io.paymesh.core.platform.error.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
public class LedgerController {

    /** {@code nextCursor} is null on the last page. */
    public record StatementPage(List<LedgerService.StatementLine> items, Long nextCursor) {
    }

    private final LedgerService ledger;
    private final AccountService accounts;
    private final AuthService auth;

    LedgerController(LedgerService ledger, AccountService accounts, AuthService auth) {
        this.ledger = ledger;
        this.accounts = accounts;
        this.auth = auth;
    }

    @GetMapping("/accounts/{accountId}")
    public StatementPage statement(
            @PathVariable String accountId,
            @RequestParam(required = false) Long cursor,
            @RequestParam(defaultValue = "20") int limit,
            @AuthenticationPrincipal Jwt jwt) {
        if (limit < 1 || limit > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "limit must be 1 to 100");
        }
        AccountService.Account account = accounts.requireVisible(accountId, auth.byPublicId(jwt.getSubject()));
        // one extra row tells us whether another page exists
        List<LedgerService.StatementLine> rows =
                ledger.statement(account.id(), cursor == null ? Long.MAX_VALUE : cursor, limit + 1);
        if (rows.size() <= limit) {
            return new StatementPage(rows, null);
        }
        return new StatementPage(rows.subList(0, limit), rows.get(limit - 1).entryId());
    }

    @GetMapping("/transactions/{transactionId}")
    public LedgerService.JournalView transaction(@PathVariable String transactionId) {
        return ledger.journal(transactionId);
    }
}
