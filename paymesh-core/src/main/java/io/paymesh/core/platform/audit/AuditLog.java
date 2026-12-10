package io.paymesh.core.platform.audit;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Append-only record of who did what. Call inside the transaction of the action it describes. */
@Component
public class AuditLog {

    private final JdbcClient jdbc;

    AuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(long actorUserId, String action, String resourceType, String resourceId) {
        jdbc.sql("INSERT INTO audit_logs (actor_user_id, action, resource_type, resource_id) VALUES (?, ?, ?, ?)")
                .params(actorUserId, action, resourceType, resourceId)
                .update();
    }
}
