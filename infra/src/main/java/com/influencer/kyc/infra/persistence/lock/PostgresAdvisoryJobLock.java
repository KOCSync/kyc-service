package com.influencer.kyc.infra.persistence.lock;

import com.influencer.kyc.core.application.port.out.JobLockPort;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Khoá job bằng advisory lock cấp session của PostgreSQL (repo chưa có ShedLock).
 * Giữ MỘT connection riêng suốt lượt chạy: lock gắn với connection nên không lẫn với pool;
 * pod chết / mất kết nối thì PostgreSQL tự nhả khoá.
 */
@Component
public class PostgresAdvisoryJobLock implements JobLockPort {

    private final DataSource dataSource;

    public PostgresAdvisoryJobLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean runExclusively(long lockKey, Runnable task) {
        try (Connection connection = dataSource.getConnection()) {
            if (!connection.getAutoCommit()) connection.setAutoCommit(true);
            if (!tryLock(connection, lockKey)) {
                return false;
            }
            try {
                task.run();
                return true;
            } finally {
                unlock(connection, lockKey);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Không lấy được advisory lock cho job", failure);
        }
    }

    private static boolean tryLock(Connection connection, long key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
            statement.setLong(1, key);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static void unlock(Connection connection, long key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            statement.setLong(1, key);
            statement.execute();
        }
    }
}
