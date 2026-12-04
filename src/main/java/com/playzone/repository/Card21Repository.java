package com.playzone.repository;

import com.playzone.model.BetStatus;
import com.playzone.model.Card21Outcome;
import com.playzone.model.Card21Record;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 21점 카드게임 전적(card21_stats)과 베팅(card21_bets)을 저장하고 읽는 클래스.
 *
 * 호출한 쪽이 넘겨준 Connection을 사용하므로 그쪽의 트랜잭션에 함께 참여한다.
 * 사용자 정보(users)는 호출한 쪽이 먼저 저장해야 한다. 잔액은 다루지 않는다. (EconomyService 담당)
 */
public class Card21Repository {

    /** 진행 중(HELD)인 베팅 한 건 */
    public record HeldBet(long id, long guildId, long userId, long amount) {
    }

    private static final String UPSERT_STATS = """
            INSERT INTO card21_stats (guild_id, user_id, total_games, wins, losses, draws)
            VALUES (?, ?, 1, ?, ?, ?)
            ON CONFLICT (guild_id, user_id) DO UPDATE SET
                total_games = card21_stats.total_games + 1,
                wins        = card21_stats.wins + excluded.wins,
                losses      = card21_stats.losses + excluded.losses,
                draws       = card21_stats.draws + excluded.draws,
                updated_at  = CURRENT_TIMESTAMP
            """;

    private static final String SELECT_STATS = """
            SELECT total_games, wins, losses, draws
            FROM card21_stats
            WHERE guild_id = ? AND user_id = ?
            """;

    // 이미 진행 중(HELD)인 베팅이 있으면 부분 유니크 인덱스 때문에 무시되고 아무 행도 돌려주지 않는다.
    private static final String INSERT_HELD_BET = """
            INSERT OR IGNORE INTO card21_bets (guild_id, user_id, amount, status)
            VALUES (?, ?, ?, 'HELD')
            RETURNING id
            """;

    // HELD인 베팅만 정산한다. 이미 정산된 베팅이면 변경 행이 0개가 되어 두 번 정산되지 않는다.
    private static final String MARK_BET_SETTLED = """
            UPDATE card21_bets
            SET status = ?, payout = ?, settled_at = CURRENT_TIMESTAMP
            WHERE id = ? AND status = 'HELD'
            """;

    private static final String SELECT_HELD = """
            SELECT id, guild_id, user_id, amount FROM card21_bets WHERE status = 'HELD'
            """;

    // ===== 전적 =====

    /**
     * 게임 결과를 전적에 반영한다.
     *
     * @return 반영 직후의 전적
     */
    public Card21Record recordOutcome(Connection connection, long guildId, long userId,
                                      Card21Outcome outcome) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setInt(3, outcome == Card21Outcome.PLAYER_WIN ? 1 : 0);
            ps.setInt(4, outcome == Card21Outcome.DEALER_WIN ? 1 : 0);
            ps.setInt(5, outcome == Card21Outcome.DRAW ? 1 : 0);
            ps.executeUpdate();
        }
        return findRecord(connection, guildId, userId);
    }

    /** 이 서버에서 해당 사용자의 전적. 기록이 없으면 모두 0이다. */
    public Card21Record findRecord(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Card21Record.empty();
                }
                return new Card21Record(rs.getLong("total_games"), rs.getLong("wins"),
                        rs.getLong("losses"), rs.getLong("draws"));
            }
        }
    }

    // ===== 베팅 =====

    /**
     * 진행 중(HELD)인 베팅을 만든다. 차감은 하지 않는다.
     *
     * @return 새 베팅 번호. 이미 진행 중인 베팅이 있으면 비어 있다.
     */
    public OptionalLong insertHeldBet(Connection connection, long guildId, long userId, long amount)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_HELD_BET)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, amount);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    /**
     * 진행 중(HELD)인 베팅을 정산 상태로 바꾼다. 상태와 지급액 기록만 하고 잔액은 바꾸지 않는다.
     *
     * @return 이번 호출로 정산되었으면 true. 이미 정산된 베팅이면 false
     */
    public boolean markBetSettled(Connection connection, long betId, BetStatus newStatus, long payout)
            throws SQLException {
        if (newStatus == BetStatus.HELD) {
            throw new IllegalArgumentException("정산 상태는 WON, LOST, REFUNDED 중 하나여야 합니다.");
        }
        try (PreparedStatement ps = connection.prepareStatement(MARK_BET_SETTLED)) {
            ps.setString(1, newStatus.name());
            ps.setLong(2, payout);
            ps.setLong(3, betId);
            return ps.executeUpdate() == 1;
        }
    }

    /** 진행 중인 모든 베팅 (봇 시작 시 환불에 사용) */
    public List<HeldBet> findHeldBets(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_HELD + " ORDER BY id")) {
            return readHeld(ps);
        }
    }

    /** 해당 사용자의 진행 중인 베팅 */
    public Optional<HeldBet> findHeldBet(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                SELECT_HELD + " AND guild_id = ? AND user_id = ?")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            return readHeld(ps).stream().findFirst();
        }
    }

    /** 베팅 한 건 (테스트, 점검용) */
    public Optional<BetStatus> findBetStatus(Connection connection, long betId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT status FROM card21_bets WHERE id = ?")) {
            ps.setLong(1, betId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(BetStatus.valueOf(rs.getString(1))) : Optional.empty();
            }
        }
    }

    private List<HeldBet> readHeld(PreparedStatement ps) throws SQLException {
        List<HeldBet> bets = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                bets.add(new HeldBet(rs.getLong("id"), rs.getLong("guild_id"),
                        rs.getLong("user_id"), rs.getLong("amount")));
            }
        }
        return bets;
    }
}
