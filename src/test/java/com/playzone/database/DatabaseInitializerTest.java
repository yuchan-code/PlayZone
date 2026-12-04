package com.playzone.database;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 임시 폴더의 테스트용 DB로 DatabaseManager와 DatabaseInitializer를 검증한다. */
class DatabaseInitializerTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER = 333333333333333333L;

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;
    private DatabaseInitializer initializer;

    @BeforeEach
    void setUp() {
        // 아직 존재하지 않는 하위 폴더를 지정해 "폴더 자동 생성"도 함께 검증한다.
        databaseManager = new DatabaseManager(tempDir.resolve("data").resolve("test.db"));
        initializer = new DatabaseInitializer(databaseManager);
    }

    @Test
    void 폴더와_DB_파일과_네_개의_테이블이_생성된다() throws SQLException {
        initializer.initialize();

        assertTrue(Files.exists(databaseManager.getDatabasePath()));

        Set<String> tables = new HashSet<>();
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type = 'table'")) {
            while (rs.next()) {
                tables.add(rs.getString("name"));
            }
        }
        assertTrue(tables.containsAll(
                Set.of("guilds", "users", "attendance_records", "game_scores")));
    }

    @Test
    void 다시_초기화해도_기존_데이터가_유지된다() throws SQLException {
        initializer.initialize();
        insertGuild(GUILD_A);

        initializer.initialize();

        assertEquals(1, count("guilds"));
    }

    @Test
    void 서버가_다르면_같은_사용자_ID를_따로_저장할_수_있다() throws SQLException {
        initializer.initialize();
        insertGuild(GUILD_A);
        insertGuild(GUILD_B);

        insertUser(GUILD_A, USER);
        insertUser(GUILD_B, USER);

        assertEquals(2, count("users"));
    }

    @Test
    void 같은_서버에_같은_사용자를_두_번_저장할_수_없다() throws SQLException {
        initializer.initialize();
        insertGuild(GUILD_A);
        insertUser(GUILD_A, USER);

        assertThrows(SQLException.class, () -> insertUser(GUILD_A, USER));
    }

    @Test
    void 같은_날_중복_출석은_저장되지_않는다() throws SQLException {
        initializer.initialize();
        insertGuild(GUILD_A);
        insertUser(GUILD_A, USER);

        insertAttendance(GUILD_A, USER, "2026-11-05");

        assertThrows(SQLException.class, () -> insertAttendance(GUILD_A, USER, "2026-11-05"));
        // 다른 날짜는 저장된다.
        insertAttendance(GUILD_A, USER, "2026-11-06");
        assertEquals(2, count("attendance_records"));
    }

    @Test
    void 서버가_없는_사용자는_저장할_수_없다() throws SQLException {
        initializer.initialize();

        // guilds에 없는 서버 ID이므로 외래 키 제약에 걸려야 한다.
        assertThrows(SQLException.class, () -> insertUser(GUILD_A, USER));
    }

    // ----- 테스트용 도우미 메서드 -----

    private void insertGuild(long guildId) throws SQLException {
        execute("INSERT INTO guilds (guild_id, guild_name) VALUES (?, 'test')", guildId);
    }

    private void insertUser(long guildId, long userId) throws SQLException {
        execute("INSERT INTO users (guild_id, user_id, username) VALUES (?, ?, 'tester')",
                guildId, userId);
    }

    private void insertAttendance(long guildId, long userId, String date) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "INSERT INTO attendance_records (guild_id, user_id, attendance_date) "
                             + "VALUES (?, ?, ?)")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            ps.setString(3, date);
            ps.executeUpdate();
        }
    }

    private void execute(String sql, long... params) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setLong(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    private int count(String table) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
