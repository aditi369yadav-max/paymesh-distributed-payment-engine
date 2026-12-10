package io.paymesh.core.account;

import io.paymesh.core.auth.Role;
import io.paymesh.core.auth.User;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.domain.ledger.BalanceState;
import io.paymesh.domain.ledger.EntrySide;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The only writer of the accounts and account_balances tables. */
@Service
public class AccountService {

    private static final String SELECT_ACCOUNT =
            "SELECT id, public_id, owner_user_id, type, currency FROM accounts ";

    public record Account(long id, String publicId, Long ownerUserId, String type, String currency) {
    }

    public record Balance(long postedMinor, long heldMinor) {
        public long availableMinor() {
            return postedMinor - heldMinor;
        }
    }

    /** A balance row that stays locked until the surrounding transaction ends. */
    public record LockedBalance(long accountId, String currency, boolean active, BalanceState state) {
    }

    private final JdbcClient jdbc;

    AccountService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Account open(User owner, String currency) {
        if (!"INR".equals(currency)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_CURRENCY", "Only INR is supported");
        }
        String type = owner.getRole() == Role.MERCHANT ? "MERCHANT" : "CUSTOMER_WALLET";
        String publicId = UUID.randomUUID().toString();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        try {
            jdbc.sql("INSERT INTO accounts (public_id, owner_user_id, type, currency, normal_side) "
                            + "VALUES (?, ?, ?, ?, 'CREDIT')")
                    .params(publicId, owner.getId(), type, currency)
                    .update(key);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_EXISTS", "You already have an account in " + currency);
        }
        long id = key.getKey().longValue();
        jdbc.sql("INSERT INTO account_balances (account_id, allow_negative) VALUES (?, FALSE)")
                .param(id)
                .update();
        return new Account(id, publicId, owner.getId(), type, currency);
    }

    public Account require(String publicId) {
        return jdbc.sql(SELECT_ACCOUNT + "WHERE public_id = ?")
                .param(publicId)
                .query(AccountService::map)
                .optional()
                .orElseThrow(AccountService::notFound);
    }

    /** Owners and operations staff only. Everyone else gets 404, so ids cannot be probed. */
    public Account requireVisible(String publicId, User requester) {
        Account account = require(publicId);
        boolean staff = requester.getRole() == Role.ADMIN || requester.getRole() == Role.OPERATOR;
        if (!staff && !requester.getId().equals(account.ownerUserId())) {
            throw notFound();
        }
        return account;
    }

    public Balance balance(long accountId) {
        return jdbc.sql("SELECT posted_minor, held_minor FROM account_balances WHERE account_id = ?")
                .param(accountId)
                .query((rs, row) -> new Balance(rs.getLong("posted_minor"), rs.getLong("held_minor")))
                .single();
    }

    /** Callers locking several accounts must do so in ascending id order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedBalance lockBalance(long accountId) {
        return jdbc.sql("SELECT b.account_id, b.posted_minor, b.held_minor, b.allow_negative, "
                        + "a.normal_side, a.currency, a.status "
                        + "FROM account_balances b JOIN accounts a ON a.id = b.account_id "
                        + "WHERE b.account_id = ? FOR UPDATE OF b")
                .param(accountId)
                .query((rs, row) -> new LockedBalance(
                        rs.getLong("account_id"),
                        rs.getString("currency"),
                        "ACTIVE".equals(rs.getString("status")),
                        new BalanceState(
                                EntrySide.valueOf(rs.getString("normal_side")),
                                rs.getBoolean("allow_negative"),
                                rs.getLong("posted_minor"),
                                rs.getLong("held_minor"))))
                .optional()
                .orElseThrow(AccountService::notFound);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void saveBalance(long accountId, BalanceState state) {
        jdbc.sql("UPDATE account_balances SET posted_minor = ?, held_minor = ? WHERE account_id = ?")
                .params(state.posted(), state.held(), accountId)
                .update();
    }

    private static Account map(ResultSet rs, int row) throws SQLException {
        long owner = rs.getLong("owner_user_id");
        Long ownerId = rs.wasNull() ? null : owner;
        return new Account(rs.getLong("id"), rs.getString("public_id"), ownerId,
                rs.getString("type"), rs.getString("currency"));
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "No such account");
    }
}
