package com.playzone.repository;

import com.playzone.model.Card;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardDuelRecord;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 카드 대결의 게임 기록(card_duel_games)과 전적(card_duel_stats)을 저장하고 조회하는 클래스.
 *
 * 이 클래스는 잔액(wallets)을 읽거나 바꾸지 않는다. 잔액은 Service가 EconomyService로만 다룬다.
 * 모든 메서드는 호출한 쪽의 트랜잭션 안에서 실행되도록 Connection을 받는다.
 * 모든 쿼리에 guild_id 조건이 있거나 게임 번호로 조회하므로 서버 간 데이터가 섞이지 않는다.
 */
public class CardDuelRepository {

    private static final String SELECT_COLUMNS = """
            SELECT id, guild_id, user_id, user_card1, user_card2, playzone_card1, playzone_card2,
                   outcome, status, reward_status, reward_amount, dealt_at, revealed_at,
                   bet_amount, bet_status, bet_payout, voided
            FROM card_duel_games
            """;

    // 이미 결과를 확인하지 않은(DEALT) 게임이 있으면 아무 것도 하지 않고 변경 행이 0개가 된다.
    // ON CONFLICT DO NOTHING은 중복 위반만 무시하고, 값 검사(CHECK) 같은 다른 위반은 그대로 오류가 난다.
    // 베팅이 있는 게임은 bet_status가 HELD(차감됨, 정산 전)로, 없는 게임은 NONE으로 저장된다.
    private static final String INSERT_DEALT = """
            INSERT INTO card_duel_games
                (guild_id, user_id, user_card1, user_card2, playzone_card1, playzone_card2,
                 outcome, status, dealt_at, bet_amount, bet_status)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'DEALT', ?, ?, ?)
            ON CONFLICT DO NOTHING
            """;

    // DEALT인 게임만, 그리고 게임을 시작한 사용자만 공개 상태로 바꿀 수 있다.
    // 이미 공개되었으면 변경 행이 0개가 되므로, 전적 기록과 베팅 정산은 게임당 단 한 번만 실행된다.
    private static final String MARK_REVEALED = """
            UPDATE card_duel_games
            SET status = 'REVEALED', revealed_at = ?
            WHERE id = ? AND user_id = ? AND status = 'DEALT'
            """;

    // 진행 중(DEALT)인 게임을 취소 처리한다. 공개된 것으로 바뀌어 새 게임을 막지 않고, voided로 구분되어 전적에서 제외된다.
    private static final String MARK_VOIDED = """
            UPDATE card_duel_games
            SET status = 'REVEALED', revealed_at = ?, voided = 1
            WHERE id = ? AND status = 'DEALT'
            """;

    // HELD인 베팅만 정산한다. 이미 정산된 베팅이면 변경 행이 0개가 되어 두 번 정산되지 않는다.
    private static final String MARK_BET_SETTLED = """
            UPDATE card_duel_games
            SET bet_status = ?, bet_payout = ?
            WHERE id = ? AND bet_status = 'HELD'
            """;

    private static final String SET_REWARD = """
            UPDATE card_duel_games SET reward_status = ?, reward_amount = ? WHERE id = ?
            """;

    // 연승 규칙: 이기면 현재 연승 +1, 지거나 비기면 0으로 돌아간다. 최대 연승은 현재 연승이 넘을 때 갱신된다.
    private static final String UPSERT_STATS = """
            INSERT INTO card_duel_stats
                (guild_id, user_id, total_games, wins, losses, draws, current_win_streak, max_win_streak)
            VALUES (?, ?, 1, ?, ?, ?, ?, ?)
            ON CONFLICT (guild_id, user_id) DO UPDATE SET
                total_games        = card_duel_stats.total_games + 1,
                wins               = card_duel_stats.wins + excluded.wins,
                losses             = card_duel_stats.losses + excluded.losses,
                draws              = card_duel_stats.draws + excluded.draws,
                current_win_streak = CASE WHEN excluded.wins = 1
                                          THEN card_duel_stats.current_win_streak + 1 ELSE 0 END,
                max_win_streak     = MAX(card_duel_stats.max_win_streak,
                                         CASE WHEN excluded.wins = 1
                                              THEN card_duel_stats.current_win_streak + 1 ELSE 0 END),
                updated_at         = CURRENT_TIMESTAMP
            """;

    private static final String SELECT_STATS = """
            SELECT total_games, wins, losses, draws, current_win_streak, max_win_streak
            FROM card_duel_stats WHERE guild_id = ? AND user_id = ?
            """;

    /**
     * 새 게임(카드 배분 완료, 결과 확인 전)을 저장한다. 사용자 정보(users)가 먼저 저장되어 있어야 한다.
     *
     * @param betAmount 베팅 금액(원). 0이면 베팅 없는 무료 게임이고, 0보다 크면 차감된 베팅으로 저장(HELD)된다.
     * @return 만들어진 게임 번호. 이미 진행 중인 게임이 있어서 만들지 못했으면 비어 있다.
     */
    public OptionalLong insertDealt(Connection connection, long guildId, long userId,
                                    CardDuelHand userHand, CardDuelHand playzoneHand,
                                    CardDuelOutcome outcome, long dealtAtMillis, long betAmount)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_DEALT)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, userHand.first().code());
            ps.setString(4, userHand.second().code());
            ps.setString(5, playzoneHand.first().code());
            ps.setString(6, playzoneHand.second().code());
            ps.setString(7, outcome.name());
            ps.setLong(8, dealtAtMillis);
            ps.setLong(9, betAmount);
            ps.setString(10, betAmount > 0 ? CardDuelGame.BetStatus.HELD.name()
                    : CardDuelGame.BetStatus.NONE.name());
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

    /** 게임 번호로 조회한다. */
    public Optional<CardDuelGame> findById(Connection connection, long gameId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_COLUMNS + " WHERE id = ?")) {
            ps.setLong(1, gameId);
            return readOne(ps);
        }
    }

    /** 해당 사용자가 이 서버에서 결과를 확인하지 않은 채 진행 중인 게임 */
    public Optional<CardDuelGame> findActive(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                SELECT_COLUMNS + " WHERE guild_id = ? AND user_id = ? AND status = 'DEALT'")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            return readOne(ps);
        }
    }

    /**
     * 진행 중(DEALT)인 게임을 공개(REVEALED) 상태로 바꾼다. 상태만 바꾸고 보상, 전적은 다루지 않는다.
     *
     * @return 이번 호출로 공개되었으면 true. 이미 공개되었거나 게임 주인이 아니면 false
     */
    public boolean markRevealed(Connection connection, long gameId, long userId, long revealedAtMillis)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(MARK_REVEALED)) {
            ps.setLong(1, revealedAtMillis);
            ps.setLong(2, gameId);
            ps.setLong(3, userId);
            return ps.executeUpdate() == 1;
        }
    }

    /** 보상 처리 결과를 게임 기록에 남긴다. (예전 보상 제도용. 새 게임에서는 쓰이지 않는다) */
    public void setReward(Connection connection, long gameId, CardDuelGame.RewardStatus status,
                          long amount) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SET_REWARD)) {
            ps.setString(1, status.name());
            ps.setLong(2, amount);
            ps.setLong(3, gameId);
            ps.executeUpdate();
        }
    }

    /**
     * 진행 중(DEALT)인 게임을 취소 처리한다. 공개 상태로 바뀌고 voided로 표시되어 전적에서 제외된다.
     * 상태만 바꾸고 베팅은 다루지 않는다.
     *
     * @return 이번 호출로 취소되었으면 true. 이미 공개되었거나 취소된 게임이면 false
     */
    public boolean markVoided(Connection connection, long gameId, long revealedAtMillis)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(MARK_VOIDED)) {
            ps.setLong(1, revealedAtMillis);
            ps.setLong(2, gameId);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * 진행 중(HELD)인 베팅을 정산 상태로 바꾼다. 상태와 지급액 기록만 하고 잔액은 바꾸지 않는다.
     *
     * @param newStatus WON, LOST, REFUNDED 중 하나
     * @return 이번 호출로 정산되었으면 true. 이미 정산되었거나 베팅이 없는 게임이면 false
     */
    public boolean markBetSettled(Connection connection, long gameId, CardDuelGame.BetStatus newStatus,
                                  long payout) throws SQLException {
        if (newStatus == CardDuelGame.BetStatus.HELD || newStatus == CardDuelGame.BetStatus.NONE) {
            throw new IllegalArgumentException("정산 상태는 WON, LOST, REFUNDED 중 하나여야 합니다.");
        }
        try (PreparedStatement ps = connection.prepareStatement(MARK_BET_SETTLED)) {
            ps.setString(1, newStatus.name());
            ps.setLong(2, payout);
            ps.setLong(3, gameId);
            return ps.executeUpdate() == 1;
        }
    }

    /** 결과를 확인하지 않은 모든 게임 번호 (봇 시작 시 복구에 사용) */
    public List<Long> findAllDealtIds(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id FROM card_duel_games WHERE status = 'DEALT' ORDER BY id")) {
            return readIds(ps);
        }
    }

    /** 해당 사용자의, 기준 시각 이전에 카드를 받았지만 아직 결과를 확인하지 않은 게임 번호 */
    public List<Long> findStaleDealtIds(Connection connection, long guildId, long userId,
                                        long cutoffMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id FROM card_duel_games WHERE guild_id = ? AND user_id = ? "
                        + "AND status = 'DEALT' AND dealt_at <= ? ORDER BY id")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, cutoffMillis);
            return readIds(ps);
        }
    }

    /** 기준 시각 이전에 카드를 받았지만 아직 결과를 확인하지 않은 모든 게임 번호 (봇 시작 시 사용) */
    public List<Long> findStaleDealtIds(Connection connection, long cutoffMillis)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id FROM card_duel_games WHERE status = 'DEALT' AND dealt_at <= ? ORDER BY id")) {
            ps.setLong(1, cutoffMillis);
            return readIds(ps);
        }
    }

    /**
     * 게임 결과를 전적에 반영한다.
     *
     * @return 반영 직후의 전적
     */
    public CardDuelRecord recordOutcome(Connection connection, long guildId, long userId,
                                        CardDuelOutcome outcome) throws SQLException {
        int win = outcome == CardDuelOutcome.USER_WIN ? 1 : 0;
        int loss = outcome == CardDuelOutcome.PLAYZONE_WIN ? 1 : 0;
        int draw = outcome == CardDuelOutcome.DRAW ? 1 : 0;
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setInt(3, win);
            ps.setInt(4, loss);
            ps.setInt(5, draw);
            ps.setInt(6, win);   // 새로 만드는 행의 현재 연승
            ps.setInt(7, win);   // 새로 만드는 행의 최대 연승
            ps.executeUpdate();
        }
        return findRecord(connection, guildId, userId);
    }

    /** 이 서버에서 해당 사용자의 전적. 기록이 없으면 모두 0이다. (조회만 하고 아무 것도 만들지 않는다) */
    public CardDuelRecord findRecord(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return CardDuelRecord.empty();
                }
                return new CardDuelRecord(rs.getLong("total_games"), rs.getLong("wins"),
                        rs.getLong("losses"), rs.getLong("draws"),
                        rs.getLong("current_win_streak"), rs.getLong("max_win_streak"));
            }
        }
    }

    // ----- 내부 메서드 -----

    private Optional<CardDuelGame> readOne(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            return rs.next() ? Optional.of(toGame(rs)) : Optional.empty();
        }
    }

    private List<Long> readIds(PreparedStatement ps) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        return ids;
    }

    private CardDuelGame toGame(ResultSet rs) throws SQLException {
        return new CardDuelGame(
                rs.getLong("id"), rs.getLong("guild_id"), rs.getLong("user_id"),
                new CardDuelHand(Card.fromCode(rs.getString("user_card1")),
                        Card.fromCode(rs.getString("user_card2"))),
                new CardDuelHand(Card.fromCode(rs.getString("playzone_card1")),
                        Card.fromCode(rs.getString("playzone_card2"))),
                CardDuelOutcome.valueOf(rs.getString("outcome")),
                CardDuelGame.Status.valueOf(rs.getString("status")),
                CardDuelGame.RewardStatus.valueOf(rs.getString("reward_status")),
                rs.getLong("reward_amount"), rs.getLong("dealt_at"),
                rs.getLong("revealed_at"),   // NULL이면 0
                rs.getLong("bet_amount"),
                CardDuelGame.BetStatus.valueOf(rs.getString("bet_status")),
                rs.getLong("bet_payout"), rs.getInt("voided") == 1);
    }
}
