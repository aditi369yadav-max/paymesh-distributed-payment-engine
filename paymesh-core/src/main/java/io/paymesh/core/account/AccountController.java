package io.paymesh.core.account;

import io.paymesh.core.auth.AuthService;
import io.paymesh.core.auth.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {

    public record OpenAccountRequest(@NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    public record AccountResponse(String accountId, String type, String currency) {
        static AccountResponse of(AccountService.Account a) {
            return new AccountResponse(a.publicId(), a.type(), a.currency());
        }
    }

    public record BalanceResponse(
            String accountId, String currency, long postedMinor, long heldMinor, long availableMinor) {
    }

    private final AccountService accounts;
    private final AuthService auth;

    AccountController(AccountService accounts, AuthService auth) {
        this.accounts = accounts;
        this.auth = auth;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse open(@Valid @RequestBody OpenAccountRequest body, @AuthenticationPrincipal Jwt jwt) {
        return AccountResponse.of(accounts.open(current(jwt), body.currency()));
    }

    @GetMapping("/{accountId}")
    public AccountResponse get(@PathVariable String accountId, @AuthenticationPrincipal Jwt jwt) {
        return AccountResponse.of(accounts.requireVisible(accountId, current(jwt)));
    }

    @GetMapping("/{accountId}/balance")
    public BalanceResponse balance(@PathVariable String accountId, @AuthenticationPrincipal Jwt jwt) {
        AccountService.Account account = accounts.requireVisible(accountId, current(jwt));
        AccountService.Balance balance = accounts.balance(account.id());
        return new BalanceResponse(account.publicId(), account.currency(),
                balance.postedMinor(), balance.heldMinor(), balance.availableMinor());
    }

    private User current(Jwt jwt) {
        return auth.byPublicId(jwt.getSubject());
    }
}
