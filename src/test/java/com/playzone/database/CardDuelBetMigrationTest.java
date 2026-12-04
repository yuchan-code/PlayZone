package com.playzone.database;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 카드 대결 베팅용 컬럼 추가(마이그레이션)가 기존 데이터를 보존하고 여러 번 실행해도 안전한지 검증한다.
 * 임시 DB에서 "베팅 컬럼이 없던 예전 DB"를 재현한다. 실제 data/playzone.db는 사용하지 않는다.
 */
class CardDuelBetMigrationTest {

    private static final long GUILD = 111111111111111111L;
    private static final long USER = 100000000000000001L;

    /** 베팅 기능이 추가되기 전의 card_duel_games 정의 (컬럼 4개가 없던 시절) */
    private static final String LEGACY_TABLE = """
            CREATE TABLE card_duel_games (
                id             INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id       INTEGER NOT NULL,
                user_id        INTEGER NOT NULL,
                user_card1     TEXT    NOT NULL,
                user_card2     TEXT    NOT NULL,
                playzone_card1 TEXT    NOT NULL,
                playzone_card2 TEXT    NOT NULL,
                outcome        TEXT    NOT NULL CHECK (outcome IN ('USER_WIN', 'PLAYZONE_WIN', 'DRAW')),
                status         TEXT    NOT NULL CHECK (status IN ('DEALT', 'REVEALED')),
                reward_status  TEXT    NOT NULL DEFAULT 'NONE'
                                       CHECK (reward_status IN ('NONE', 'PAID', 'COOLDOWN')),
                reward_amount  INTEGER NOT NULL DEFAULT 0 CHECK (reward_amount >= 0),
                dealt_at       INTEGER NOT NULL,
                revealed_at    INTEGER,
                FOREIGN KEY (guild_id, user_id) REFERENCES users (guild_id, user_id)
            )
            """;

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("legacy.db"));
        new DatabaseInitializer(databaseManager).initialize();
        recreateAsLegacyWithRows();
    }

    @Test
    void 베팅_컬럼이_없던_예전_DB에_컬럼이_추가된다() throws Exception {
        // 예전 DB를 재현했으므로 이전 전에는 4개 컬럼이 모두 없어야 한다.
        assertEquals(List.of("bet_amount", "bet_status", "bet_payout", "voided"), missingBetColumns());

        new DatabaseInitializer(databaseManager).initialize();

        assertEquals(List.of(), missingBetColumns());
        assertTrue(columns().containsAll(List.of("bet_amount", "bet_status", "bet_payout", "voided")));
    }

    @Test
    void 기존_게임_행은_보존되고_베팅_값은_안전한_기본값이_된다() throws Exception {
        new DatabaseInitializer(databaseManager).initialize();

        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT id, user_card1, outcome, status, reward_status, reward_amount, "
                             + "bet_amount, bet_status, bet_payout, voided FROM card_duel_games ORDER BY id")) {
            // 예전에 지급되었던 승리 보상 기록은 그대로 남아 있다.
            assertTrue(rs.next());
            assertEquals(1, rs.getLong("id"));
            assertEquals("KS", rs.getString("user_card1"));
            assertEquals("USER_WIN", rs.getString("outcome"));
            assertEquals("REVEALED", rs.getString("status"));
            assertEquals("PAID", rs.getString("reward_status"));
            assertEquals(10_000, rs.getLong("reward_amount"));
            assertEquals(0, rs.getLong("bet_amount"));
            assertEquals("NONE", rs.getString("bet_status"));
            assertEquals(0, rs.getLong("bet_payout"));
            assertEquals(0, rs.getInt("voided"));

            assertTrue(rs.next());
            assertEquals(2, rs.getLong("id"));
            assertEquals("COOLDOWN", rs.getString("reward_status"));
            assertEquals("NONE", rs.getString("bet_status"));
        }
        assertEquals(2, count("card_duel_games"));
    }

    @Test
    void 마이그레이션을_여러_번_실행해도_오류가_없고_데이터가_그대로이다() throws Exception {
        for (int i = 0; i < 4; i++) {
            new DatabaseInitializer(databaseManager).initialize();
        }

        assertEquals(2, count("card_duel_games"));
        assertEquals(List.of(), missingBetColumns());
        assertEquals(1, count("card_duel_stats"));
    }

    @Test
    void 이전된_DB에서_새_베팅_값을_저장할_수_있고_잘못된_값은_거부된다() throws Exception {
        new DatabaseInitializer(databaseManager).initialize();

        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO card_duel_games (guild_id, user_id, user_card1, user_card2, "
                    + "playzone_card1, playzone_card2, outcome, status, dealt_at, bet_amount, bet_status) "
                    + "VALUES (" + GUILD + ", " + USER + ", 'KS', 'QH', '2C', '3D', 'USER_WIN', 'DEALT', 0, 5000, 'HELD')");
        }
        assertEquals(3, count("card_duel_games"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> {
            try (Connection connection = databaseManager.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE card_duel_games SET bet_status = 'INVALID' WHERE id = 1");
            }
        });
    }

    @Test
    void 이전은_다른_테이블의_데이터를_건드리지_않는다() throws Exception {
        int usersBefore = count("users");
        int statsBefore = count("card_duel_stats");

        new DatabaseInitializer(databaseManager).initialize();

        assertEquals(usersBefore, count("users"));
        assertEquals(statsBefore, count("card_duel_stats"));
    }

    // ===== 도우미 =====

    /** 새 DB에서 시작해 card_duel_games를 "베팅 컬럼이 없던 예전 정의"로 되돌리고 예전 행 2건을 넣는다. */
    private void recreateAsLegacyWithRows() throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DROP INDEX IF EXISTS idx_card_duel_games_active");
            statement.executeUpdate("DROP TABLE card_duel_games");
            statement.executeUpdate(LEGACY_TABLE);
            statement.executeUpdate("CREATE UNIQUE INDEX idx_card_duel_games_active "
                    + "ON card_duel_games (guild_id, user_id) WHERE status = 'DEALT'");
            statement.executeUpdate("INSERT INTO guilds (guild_id, guild_name) VALUES (" + GUILD + ", '서버')");
            statement.executeUpdate("INSERT INTO users (guild_id, user_id, username) VALUES ("
                    + GUILD + ", " + USER + ", 'tester')");
            // 예전 승리 보상을 받은 게임, 쿨다운 때문에 보상이 없던 게임
            statement.executeUpdate("INSERT INTO card_duel_games (guild_id, user_id, user_card1, user_card2, "
                    + "playzone_card1, playzone_card2, outcome, status, reward_status, reward_amount, dealt_at, revealed_at) "
                    + "VALUES (" + GUILD + ", " + USER + ", 'KS', 'QH', '2C', '3D', 'USER_WIN', 'REVEALED', 'PAID', 10000, 1, 2)");
            statement.executeUpdate("INSERT INTO card_duel_games (guild_id, user_id, user_card1, user_card2, "
                    + "playzone_card1, playzone_card2, outcome, status, reward_status, reward_amount, dealt_at, revealed_at) "
                    + "VALUES (" + GUILD + ", " + USER + ", 'AS', 'AH', '2D', '3C', 'USER_WIN', 'REVEALED', 'COOLDOWN', 0, 3, 4)");
            statement.executeUpdate("INSERT INTO card_duel_stats (guild_id, user_id, total_games, wins, current_win_streak, max_win_streak) "
                    + "VALUES (" + GUILD + ", " + USER + ", 2, 2, 2, 2)");
        }
    }

    private List<String> columns() throws SQLException {
        List<String> names = new ArrayList<>();
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(card_duel_games)")) {
            while (rs.next()) {
                names.add(rs.getString("name"));
            }
        }
        return names;
    }

    /** 베팅 컬럼 4개 중 현재 테이블에 없는 것 */
    private List<String> missingBetColumns() throws SQLException {
        List<String> present = columns();
        List<String> missing = new ArrayList<>();
        for (String column : List.of("bet_amount", "bet_status", "bet_payout", "voided")) {
            if (!present.contains(column)) {
                missing.add(column);
            }
        }
        return missing;
    }

    private int count(String table) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement("SELECT COUNT(*) FROM " + table);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
