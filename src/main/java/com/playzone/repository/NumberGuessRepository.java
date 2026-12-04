package com.playzone.repository;

import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessRecord;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 숫자 맞추기 게임(number_guess_games)과 전적(number_guess_stats)을 저장하고 읽는 클래스.
 *
 * 호출한 쪽이 넘겨준 Connection을 사용하므로 그쪽의 트랜잭션에 함께 참여한다.
 * 사용자 정보(users)는 호출한 쪽이 먼저 저장해야 한다. 잔액은 다루지 않는다. (EconomyService 담당)
 *
 * 상태를 바꾸는 UPDATE는 모두 조건부라서 한 번만 반영된다.
 * - 시도 기록: "ACTIVE이고 지금까지 고른 숫자가 내가 읽은 값과 같은" 게임만 바뀐다. (중복 클릭, 동시 클릭 방지)
 * - 정산과 취소: "ACTIVE인" 게임만 바뀐다. (중복 정산, 중복 환불 방지)
 */
public class NumberGuessRepository {

    private static final String COLUMNS = """
            id, guild_id, user_id, bet_amount, held_amount, answer, guesses, status,
            solved_attempt, payout, started_at, last_action_at
            """;

    // 이미 진행 중(ACTIVE)인 게임이 있으면 부분 유니크 인덱스 때문에 무시되고 아무 행도 돌려주지 않는다.
    private static final String INSERT_ACTIVE = """
            INSERT OR IGNORE INTO number_guess_games
                (guild_id, user_id, bet_amount, held_amount, answer, status, started_at, last_action_at)
            VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, ?)
            RETURNING id
            """;

    private static final String SELECT_BY_ID = "SELECT " + COLUMNS + " FROM number_guess_games WHERE id = ?";

    private static final String SELECT_ACTIVE = "SELECT " + COLUMNS
            + " FROM number_guess_games WHERE guild_id = ? AND user_id = ? AND status = 'ACTIVE'";

    private static final String RECORD_GUESS = """
            UPDATE number_guess_games
            SET guesses = ?, attempts = attempts + 1, last_action_at = ?
            WHERE id = ? AND status = 'ACTIVE' AND guesses = ? AND attempts < 5
            """;

    private static final String MARK_FINISHED = """
            UPDATE number_guess_games
            SET status = ?, solved_attempt = ?, payout = ?, finished_at = ?
            WHERE id = ? AND status = 'ACTIVE'
            """;

    private static final String MARK_VOIDED = """
            UPDATE number_guess_games
            SET status = 'VOIDED', payout = held_amount, finished_at = ?
            WHERE id = ? AND status = 'ACTIVE'
            """;

    private static final String SELECT_ALL_ACTIVE_IDS =
            "SELECT id FROM number_guess_games WHERE status = 'ACTIVE' ORDER BY id";

    private static final String SELECT_IDLE_IDS =
            "SELECT id FROM number_guess_games WHERE status = 'ACTIVE' AND last_action_at <= ? ORDER BY id";

    private static final String SELECT_USER_IDLE_IDS = """
            SELECT id FROM number_guess_games
            WHERE guild_id = ? AND user_id = ? AND status = 'ACTIVE' AND last_action_at <= ?
            """;

    // 같은 게임이 두 번 반영되지 않도록 마지막으로 반영한 게임 번호보다 큰 게임만 반영한다.
    private static final String UPSERT_STATS = """
            INSERT INTO number_guess_stats
                (guild_id, user_id, total_games, successes, failures,
                 success_at_1, success_at_2, success_at_3, success_at_4, success_at_5,
                 net_profit, current_streak, max_streak, last_game_id)
            VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (guild_id, user_id) DO UPDATE SET
                total_games    = number_guess_stats.total_games + 1,
                successes      = number_guess_stats.successes + excluded.successes,
                failures       = number_guess_stats.failures + excluded.failures,
                success_at_1   = number_guess_stats.success_at_1 + excluded.success_at_1,
                success_at_2   = number_guess_stats.success_at_2 + excluded.success_at_2,
                success_at_3   = number_guess_stats.success_at_3 + excluded.success_at_3,
                success_at_4   = number_guess_stats.success_at_4 + excluded.success_at_4,
                success_at_5   = number_guess_stats.success_at_5 + excluded.success_at_5,
                net_profit     = number_guess_stats.net_profit + excluded.net_profit,
                current_streak = CASE WHEN excluded.successes = 1
                                      THEN number_guess_stats.current_streak + 1 ELSE 0 END,
                max_streak     = MAX(number_guess_stats.max_streak,
                                     CASE WHEN excluded.successes = 1
                                          THEN number_guess_stats.current_streak + 1 ELSE 0 END),
                last_game_id   = excluded.last_game_id,
                updated_at     = CURRENT_TIMESTAMP
            WHERE excluded.last_game_id > number_guess_stats.last_game_id
            """;

    private static final String SELECT_STATS = """
            SELECT total_games, successes, failures,
                   success_at_1, success_at_2, success_at_3, success_at_4, success_at_5,
                   net_profit, current_streak, max_streak
            FROM number_guess_stats WHERE guild_id = ? AND user_id = ?
            """;

    // ===== 게임 =====

    /** 진행 중인 게임을 만든다. 이미 진행 중인 게임이 있으면 비어 있다. */
    public OptionalLong insertActive(Connection connection, long guildId, long userId, long betAmount,
                                     long heldAmount, int answer, long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_ACTIVE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, betAmount);
            ps.setLong(4, heldAmount);
            ps.setInt(5, answer);
            ps.setLong(6, nowMillis);
            ps.setLong(7, nowMillis);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
            }
        }
    }

    public Optional<NumberGuessGame> findById(Connection connection, long gameId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_BY_ID)) {
            ps.setLong(1, gameId);
            return readOne(ps);
        }
    }

    public Optional<NumberGuessGame> findActive(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_ACTIVE)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            return readOne(ps);
        }
    }

    /**
     * 시도 하나를 기록한다. 내가 읽은 시도 기록(expectedGuesses)이 그대로일 때만 바뀐다.
     *
     * @return 이번 호출로 기록되었으면 true. 이미 다른 요청이 먼저 기록했으면 false
     */
    public boolean recordGuess(Connection connection, long gameId, List<Integer> expectedGuesses,
                               List<Integer> newGuesses, long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(RECORD_GUESS)) {
            ps.setString(1, NumberGuessGame.joinGuesses(newGuesses));
            ps.setLong(2, nowMillis);
            ps.setLong(3, gameId);
            ps.setString(4, NumberGuessGame.joinGuesses(expectedGuesses));
            return ps.executeUpdate() == 1;
        }
    }

    /** 진행 중인 게임만 정산 상태(SUCCESS, FAILED)로 바꾼다. 이미 끝난 게임이면 false */
    public boolean markFinished(Connection connection, long gameId, NumberGuessGame.Status status,
                                int solvedAttempt, long payout, long nowMillis) throws SQLException {
        if (status != NumberGuessGame.Status.SUCCESS && status != NumberGuessGame.Status.FAILED) {
            throw new IllegalArgumentException("정산 상태는 SUCCESS 또는 FAILED여야 합니다: " + status);
        }
        try (PreparedStatement ps = connection.prepareStatement(MARK_FINISHED)) {
            ps.setString(1, status.name());
            if (solvedAttempt > 0) {
                ps.setInt(2, solvedAttempt);
            } else {
                ps.setNull(2, java.sql.Types.INTEGER);
            }
            ps.setLong(3, payout);
            ps.setLong(4, nowMillis);
            ps.setLong(5, gameId);
            return ps.executeUpdate() == 1;
        }
    }

    /** 진행 중인 게임만 취소(VOIDED)한다. 이미 끝났거나 취소된 게임이면 false */
    public boolean markVoided(Connection connection, long gameId, long nowMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(MARK_VOIDED)) {
            ps.setLong(1, nowMillis);
            ps.setLong(2, gameId);
            return ps.executeUpdate() == 1;
        }
    }

    public List<Long> findAllActiveIds(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_ALL_ACTIVE_IDS)) {
            return readIds(ps);
        }
    }

    /** 마지막 행동 시각이 cutoff 이전인 진행 중 게임 */
    public List<Long> findIdleIds(Connection connection, long cutoffMillis) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_IDLE_IDS)) {
            ps.setLong(1, cutoffMillis);
            return readIds(ps);
        }
    }

    public List<Long> findIdleIds(Connection connection, long guildId, long userId, long cutoffMillis)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_USER_IDLE_IDS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setLong(3, cutoffMillis);
            return readIds(ps);
        }
    }

    // ===== 전적 =====

    /**
     * 끝난 게임 하나를 전적에 반영한다. 같은 게임은 두 번 반영되지 않는다.
     *
     * @return 이번 호출로 반영되었으면 true
     */
    public boolean recordOutcome(Connection connection, NumberGuessGame game) throws SQLException {
        boolean success = game.status() == NumberGuessGame.Status.SUCCESS;
        try (PreparedStatement ps = connection.prepareStatement(UPSERT_STATS)) {
            ps.setLong(1, game.guildId());
            ps.setLong(2, game.userId());
            ps.setInt(3, success ? 1 : 0);
            ps.setInt(4, success ? 0 : 1);
            for (int attempt = 1; attempt <= 5; attempt++) {
                ps.setInt(4 + attempt, success && game.solvedAttempt() == attempt ? 1 : 0);
            }
            ps.setLong(10, game.netProfit());
            ps.setInt(11, success ? 1 : 0);   // 새로 만드는 행의 현재 연속 성공
            ps.setInt(12, success ? 1 : 0);   // 새로 만드는 행의 최대 연속 성공
            ps.setLong(13, game.id());
            return ps.executeUpdate() == 1;
        }
    }

    public NumberGuessRecord findRecord(Connection connection, long guildId, long userId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(SELECT_STATS)) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return NumberGuessRecord.empty();
                }
                List<Long> byAttempt = new ArrayList<>();
                for (int attempt = 1; attempt <= 5; attempt++) {
                    byAttempt.add(rs.getLong("success_at_" + attempt));
                }
                return new NumberGuessRecord(rs.getLong("total_games"), rs.getLong("successes"),
                        rs.getLong("failures"), byAttempt, rs.getLong("net_profit"),
                        rs.getLong("current_streak"), rs.getLong("max_streak"));
            }
        }
    }

    // ===== 내부 =====

    private static Optional<NumberGuessGame> readOne(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return Optional.empty();
            }
            return Optional.of(new NumberGuessGame(
                    rs.getLong("id"), rs.getLong("guild_id"), rs.getLong("user_id"),
                    rs.getLong("bet_amount"), rs.getLong("held_amount"), rs.getInt("answer"),
                    NumberGuessGame.parseGuesses(rs.getString("guesses")),
                    NumberGuessGame.Status.valueOf(rs.getString("status")),
                    rs.getInt("solved_attempt"), rs.getLong("payout"),
                    rs.getLong("started_at"), rs.getLong("last_action_at")));
        }
    }

    private static List<Long> readIds(PreparedStatement ps) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        return ids;
    }
}
