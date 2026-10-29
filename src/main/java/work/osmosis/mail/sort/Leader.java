package work.osmosis.mail.sort;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Lets only one of the two copies that run side by side during a deploy sort mail. The copy that asks first
 * holds a PostgreSQL lock on a connection of its own for as long as it runs; when it stops, the connection closes
 * and the other copy gets the lock at its next try.
 */
@Component
public class Leader {

    private final String url;
    private final String user;
    private final String password;
    private Connection held;

    public Leader(@Value("${spring.datasource.url}") String url, @Value("${spring.datasource.username:}") String user,
            @Value("${spring.datasource.password:}") String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    /** True when this copy holds the lock, taking it if it is free. Any other database needs no lock. */
    public synchronized boolean holds() {
        if (!url.startsWith("jdbc:postgresql:")) {
            return true;
        }
        try {
            if (held != null && held.isValid(5)) {
                return true;
            }
            close();
            Connection c = DriverManager.getConnection(url, user, password);
            try (Statement s = c.createStatement();
                    ResultSet r = s.executeQuery("select pg_try_advisory_lock(hashtext('mail/gmail'))")) {
                if (r.next() && r.getBoolean(1)) {
                    held = c;
                    return true;
                }
            }
            c.close();
            return false;
        } catch (SQLException e) {
            close();
            return false;
        }
    }

    private void close() {
        try {
            if (held != null) {
                held.close();
            }
        } catch (SQLException ignored) {
            // Already gone.
        } finally {
            held = null;
        }
    }
}
