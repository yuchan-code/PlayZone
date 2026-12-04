package com.playzone.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 서버별, 사용자별, 동작별 쿨타임을 SQLite에 저장하고 조회하는 클래스.
 *
 * 쿨타임 규칙(몇 분인지 등)은 이 클래스가 정하지 않고 사용하는 서비스가 정한다.
 * 호출한 쪽의 트랜잭션 안에서 실행되도록 Connection을 받는다.
 * 시각은 모두 UTC 기준 epoch 밀리초(정수)이다.
 */
public class CooldownRepository {

    // 처음 사용하거나 쿨타임이 끝났을 때만 "다시 사용할 수 있는 시각"을 새로 기록한다.
    // 쿨타임이 남아 있으면 WHERE 조건이 거짓이라 아무 것도 바뀌지 않고, 변경된 행이 0개가 된다.
    // 확인과 갱신이 한 문장이라서 동시에 여러 요청이 와도 하나만 통과한다.
    private static final String TRY_START = """
            INSERT INTO user_cooldowns (guild_id, user_id, action, available_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (guild_id, user_id, action) DO UPDATE SET
                available_at = excluded.available_at
            WHERE user_cooldowns.available_at <= ?
            """;

    private static final String SELECT_AVAILABLE_AT = """
            SELECT available_at FROM user_cooldowns
            WHERE guild_id = ? AND user_id = ? AND action = ?
            """;

    /**
     * 쿨타임을 시작한다. 사용자 정보(users)가 먼저 저장되어 있어야 한다.
     *
     * @param nowMillis      현재 시각
     * @param cooldownMillis 쿨타임 길이
     * @return 시작되었으면 true (지금 사용해도 된다). 아직 쿨타임이 남아 있으면 false
     */
    public boolean tryStart(Connection connection, long guildId, long userId, String action,
                            long nowMillis, long cooldownMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(TRY_START)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, action);
            ps.setLong(4, nowMillis + cooldownMillis);
            ps.setLong(5, nowMillis);
            return ps.executeUpdate() == 1;
        }
    }

    /** 다시 사용할 수 있게 되는 시각. 기록이 없으면 0이다. */
    public long findAvailableAt(Connection connection, long guildId, long userId, String action)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_AVAILABLE_AT)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, action);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong("available_at") : 0;
            }
        }
    }
}
