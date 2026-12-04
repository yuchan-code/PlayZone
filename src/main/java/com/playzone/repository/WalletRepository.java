package com.playzone.repository;

import com.playzone.database.DatabaseManager;
import com.playzone.model.TransactionType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.OptionalLong;

/**
 * 서버별, 사용자별 잔액(원)과 거래 기록을 SQLite에 저장하고 조회하는 클래스.
 *
 * SQL 처리만 담당하고, 지급과 차감의 규칙(금액 검사 등)은 EconomyService가 맡는다.
 * 지급과 차감 메서드는 Connection을 받아서, 호출한 쪽의 트랜잭션에 함께 참여한다.
 * 모든 쿼리에 guild_id 조건이 있어서 서버 간 잔액이 섞이지 않는다.
 */
public class WalletRepository {

    // 지갑이 없으면 새로 만들고, 있으면 잔액을 더한다. (DB가 한 문장으로 원자적으로 처리)
    private static final String UPSERT_ADD_BALANCE = """
            INSERT INTO wallets (guild_id, user_id, balance) VALUES (?, ?, ?)
            ON CONFLICT (guild_id, user_id) DO UPDATE SET
                balance    = wallets.balance + excluded.balance,
                updated_at = CURRENT_TIMESTAMP
            """;

    // 잔액이 충분할 때만 차감한다. 부족하면 변경된 행이 0개가 된다.
    private static final String UPDATE_SUBTRACT_BALANCE = """
            UPDATE wallets
            SET balance = balance - ?, updated_at = CURRENT_TIMESTAMP
            WHERE guild_id = ? AND user_id = ? AND balance >= ?
            """;

    private static final String SELECT_BALANCE = """
            SELECT balance FROM wallets WHERE guild_id = ? AND user_id = ?
            """;

    private static final String INSERT_TRANSACTION = """
            INSERT INTO wallet_transactions
                (guild_id, user_id, transaction_type, amount, balance_after, reason)
            VALUES (?, ?, ?, ?, ?, ?)
            """;

    private final DatabaseManager databaseManager;

    public WalletRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /** 현재 잔액. 지갑이 아직 없는 사용자는 0이다. (조회만 하고 아무 것도 만들지 않는다) */
    public long findBalance(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            return findBalance(connection, guildId, userId);
        }
    }

    /**
     * 잔액을 늘리고 거래 기록(EARN)을 남긴다. 호출한 쪽의 트랜잭션 안에서 실행된다.
     * 사용자 정보(users)가 먼저 저장되어 있어야 한다.
     *
     * @return 지급 직후의 잔액
     */
    public long addBalance(Connection connection, long guildId, long userId,
                           long amount, String reason) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_ADD_BALANCE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, amount);
            ps.executeUpdate();
        }
        long balanceAfter = findBalance(connection, guildId, userId);
        insertTransaction(connection, guildId, userId, TransactionType.EARN, amount,
                balanceAfter, reason);
        return balanceAfter;
    }

    /**
     * 잔액이 충분하면 차감하고 거래 기록(SPEND)을 남긴다. 호출한 쪽의 트랜잭션 안에서 실행된다.
     *
     * @return 차감 직후의 잔액. 잔액이 부족하면 비어 있고 아무 것도 바뀌지 않는다.
     */
    public OptionalLong subtractBalance(Connection connection, long guildId, long userId,
                                        long amount, String reason) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(UPDATE_SUBTRACT_BALANCE)) {
            ps.setLong(1, amount);
            ps.setLong(2, guildId);
            ps.setLong(3, userId);
            ps.setLong(4, amount);
            if (ps.executeUpdate() == 0) {
                return OptionalLong.empty();
            }
        }
        long balanceAfter = findBalance(connection, guildId, userId);
        insertTransaction(connection, guildId, userId, TransactionType.SPEND, amount,
                balanceAfter, reason);
        return OptionalLong.of(balanceAfter);
    }

    // ----- 같은 연결(트랜잭션) 안에서 실행되는 내부 메서드 -----

    /** 현재 잔액. 호출한 쪽의 트랜잭션 안에서 읽는다. 지갑이 없으면 0이다. */
    public long findBalance(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_BALANCE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong("balance") : 0;
            }
        }
    }

    private void insertTransaction(Connection connection, long guildId, long userId,
                                   TransactionType type, long amount, long balanceAfter,
                                   String reason) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_TRANSACTION)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, type.name());
            ps.setLong(4, amount);
            ps.setLong(5, balanceAfter);
            ps.setString(6, reason);
            ps.executeUpdate();
        }
    }
}
