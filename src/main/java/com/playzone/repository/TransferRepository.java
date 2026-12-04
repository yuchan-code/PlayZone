package com.playzone.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.OptionalLong;

/**
 * 유저 간 송금 기록(wallet_transfers)을 저장하고 읽는 클래스.
 *
 * 호출한 쪽이 넘겨준 Connection을 사용하므로 그쪽의 트랜잭션에 함께 참여한다. 잔액은 다루지 않는다.
 */
public class TransferRepository {

    // 하루 횟수, 같은 상대 횟수, 송금 간격 검사와 기록을 SQL 한 문장으로 처리한다.
    // 이 문장이 트랜잭션의 첫 쓰기라서 DB 쓰기 잠금 안에서 검사와 삽입이 함께 일어나므로,
    // 동시에 여러 요청이 와도 한도를 넘을 수 없다. 조건에 걸리면 0행이 삽입되고 아무 것도 돌려주지 않는다.
    private static final String INSERT_IF_ALLOWED = """
            INSERT INTO wallet_transfers
                (guild_id, sender_id, recipient_id, amount, fee, transfer_date, created_at)
            SELECT ?, ?, ?, ?, ?, ?, ?
            WHERE (SELECT COUNT(*) FROM wallet_transfers
                   WHERE guild_id = ? AND sender_id = ? AND transfer_date = ?) < ?
              AND (SELECT COUNT(*) FROM wallet_transfers
                   WHERE guild_id = ? AND sender_id = ? AND recipient_id = ? AND transfer_date = ?) < ?
              AND NOT EXISTS (SELECT 1 FROM wallet_transfers
                              WHERE guild_id = ? AND sender_id = ? AND created_at > ?)
            RETURNING id
            """;

    private static final String COUNT_TODAY =
            "SELECT COUNT(*) FROM wallet_transfers WHERE guild_id = ? AND sender_id = ? AND transfer_date = ?";

    private static final String COUNT_TODAY_TO = """
            SELECT COUNT(*) FROM wallet_transfers
            WHERE guild_id = ? AND sender_id = ? AND recipient_id = ? AND transfer_date = ?
            """;

    private static final String LAST_SENT_AT =
            "SELECT MAX(created_at) FROM wallet_transfers WHERE guild_id = ? AND sender_id = ?";

    /**
     * 한도 안이면 송금 기록을 삽입한다.
     *
     * @param intervalCutoffMillis 이 시각보다 늦게 보낸 기록이 있으면 간격 위반 (현재 시각 - 최소 간격)
     * @return 삽입된 기록 번호. 한도나 간격에 걸리면 비어 있다.
     */
    public OptionalLong insertIfAllowed(Connection connection, long guildId, long senderId, long recipientId,
                                        long amount, long fee, String date, long nowMillis,
                                        int dailyLimit, int perRecipientLimit, long intervalCutoffMillis)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_IF_ALLOWED)) {
            int i = 1;
            ps.setLong(i++, guildId);
            ps.setLong(i++, senderId);
            ps.setLong(i++, recipientId);
            ps.setLong(i++, amount);
            ps.setLong(i++, fee);
            ps.setString(i++, date);
            ps.setLong(i++, nowMillis);
            ps.setLong(i++, guildId);
            ps.setLong(i++, senderId);
            ps.setString(i++, date);
            ps.setInt(i++, dailyLimit);
            ps.setLong(i++, guildId);
            ps.setLong(i++, senderId);
            ps.setLong(i++, recipientId);
            ps.setString(i++, date);
            ps.setInt(i++, perRecipientLimit);
            ps.setLong(i++, guildId);
            ps.setLong(i++, senderId);
            ps.setLong(i, intervalCutoffMillis);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    /** 오늘(한국 시간 날짜) 보낸 횟수 */
    public int countToday(Connection connection, long guildId, long senderId, String date) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(COUNT_TODAY)) {
            ps.setLong(1, guildId);
            ps.setLong(2, senderId);
            ps.setString(3, date);
            return readInt(ps);
        }
    }

    /** 오늘 같은 상대에게 보낸 횟수 */
    public int countTodayTo(Connection connection, long guildId, long senderId, long recipientId, String date)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(COUNT_TODAY_TO)) {
            ps.setLong(1, guildId);
            ps.setLong(2, senderId);
            ps.setLong(3, recipientId);
            ps.setString(4, date);
            return readInt(ps);
        }
    }

    /** 마지막으로 보낸 시각(epoch 밀리초). 보낸 적이 없으면 비어 있다. */
    public OptionalLong lastSentAt(Connection connection, long guildId, long senderId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(LAST_SENT_AT)) {
            ps.setLong(1, guildId);
            ps.setLong(2, senderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return OptionalLong.empty();
                }
                long value = rs.getLong(1);
                return rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(value);
            }
        }
    }

    private static int readInt(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
