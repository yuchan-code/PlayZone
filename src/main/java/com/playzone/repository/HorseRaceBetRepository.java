package com.playzone.repository;

import com.playzone.model.BetRecord;
import com.playzone.model.BetStatus;
import com.playzone.model.RaceType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 경마 베팅 기록(horse_race_bets)을 저장하고 조회하는 클래스.
 *
 * 이 클래스는 잔액(wallets)을 읽거나 바꾸지 않는다. 잔액은 EconomyService만 다룬다.
 * 모든 메서드는 호출한 쪽의 트랜잭션 안에서 실행되도록 Connection을 받는다.
 */
public class HorseRaceBetRepository {

    // 이미 진행 중(HELD)인 베팅이 있으면(부분 유니크 인덱스 위반) 아무 것도 하지 않고 변경 행이 0개가 된다.
    // ON CONFLICT DO NOTHING은 중복 위반만 무시하고, 금액 검사(CHECK) 같은 다른 위반은 그대로 오류가 난다.
    private static final String INSERT_HELD = """
            INSERT INTO horse_race_bets (guild_id, user_id, race_type, amount, status)
            VALUES (?, ?, ?, ?, 'HELD')
            ON CONFLICT DO NOTHING
            """;

    // HELD인 베팅만 정산한다. 이미 정산된 베팅이면 변경 행이 0개가 되어 두 번 정산되지 않는다.
    private static final String MARK_SETTLED = """
            UPDATE horse_race_bets
            SET status     = ?,
                payout     = CASE ? WHEN 'WON' THEN amount * 2 WHEN 'REFUNDED' THEN amount ELSE 0 END,
                settled_at = CURRENT_TIMESTAMP
            WHERE id = ? AND status = 'HELD'
            """;

    private static final String SELECT_BY_ID = """
            SELECT id, guild_id, user_id, race_type, amount, payout, status
            FROM horse_race_bets WHERE id = ?
            """;

    private static final String SELECT_ALL_HELD_IDS = """
            SELECT id FROM horse_race_bets WHERE status = 'HELD' ORDER BY id
            """;

    private static final String SELECT_STALE_HELD_IDS = """
            SELECT id FROM horse_race_bets
            WHERE guild_id = ? AND user_id = ? AND status = 'HELD' AND created_at <= ?
            ORDER BY id
            """;

    /**
     * 진행 중(HELD) 베팅을 만든다. 사용자 정보(users)가 먼저 저장되어 있어야 한다.
     *
     * @return 만들어진 베팅 번호. 이미 진행 중인 베팅이 있어서 만들지 못했으면 비어 있다.
     */
    public OptionalLong insertHeld(Connection connection, long guildId, long userId,
                                   RaceType raceType, long amount) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_HELD)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, raceType.name());
            ps.setLong(4, amount);
            if (ps.executeUpdate() == 0) {
                return OptionalLong.empty();
            }
        }
        try (PreparedStatement ps = connection.prepareStatement("SELECT last_insert_rowid()");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return OptionalLong.of(rs.getLong(1));
        }
    }

    /**
     * 진행 중(HELD)인 베팅을 정산 상태로 바꾼다. 이 메서드는 상태 기록만 하고 잔액은 바꾸지 않는다.
     *
     * @param newStatus WON, LOST, REFUNDED 중 하나
     * @return 정산된 베팅. 이미 정산되었거나 없는 베팅이면 비어 있다.
     */
    public Optional<BetRecord> markSettled(Connection connection, long betId, BetStatus newStatus)
            throws SQLException {
        if (newStatus == BetStatus.HELD) {
            throw new IllegalArgumentException("정산 상태는 HELD가 될 수 없습니다.");
        }
        try (PreparedStatement ps = connection.prepareStatement(MARK_SETTLED)) {
            ps.setString(1, newStatus.name());
            ps.setString(2, newStatus.name());
            ps.setLong(3, betId);
            if (ps.executeUpdate() == 0) {
                return Optional.empty();
            }
        }
        return findById(connection, betId);
    }

    /** 베팅 번호로 조회한다. */
    public Optional<BetRecord> findById(Connection connection, long betId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_BY_ID)) {
            ps.setLong(1, betId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new BetRecord(
                        rs.getLong("id"), rs.getLong("guild_id"), rs.getLong("user_id"),
                        RaceType.valueOf(rs.getString("race_type")),
                        rs.getLong("amount"), rs.getLong("payout"),
                        BetStatus.valueOf(rs.getString("status"))));
            }
        }
    }

    /** 진행 중(HELD)인 모든 베팅의 번호. (봇 시작 시 남아 있는 베팅을 환불하는 데 사용) */
    public List<Long> findAllHeldIds(Connection connection) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(SELECT_ALL_HELD_IDS);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        return ids;
    }

    /**
     * 해당 사용자의, 기준 시각 이전에 만들어진 채 아직 진행 중(HELD)인 베팅 번호.
     *
     * @param cutoffUtc UTC 기준 "yyyy-MM-dd HH:mm:ss" 형식. created_at 컬럼과 같은 형식이다.
     */
    public List<Long> findStaleHeldIds(Connection connection, long guildId, long userId,
                                       String cutoffUtc) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(SELECT_STALE_HELD_IDS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, cutoffUtc);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }
}
