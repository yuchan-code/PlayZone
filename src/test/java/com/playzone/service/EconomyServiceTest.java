package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.repository.WalletRepository;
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
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 지급, 차감, 음수 방지 규칙을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class EconomyServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER_1 = 100000000000000001L;

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;
    private EconomyService economy;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(databaseManager).initialize();
        economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        // 지갑은 users를 참조하므로 테스트용 서버와 사용자를 미리 만든다.
        registerUser(GUILD_A, USER_1);
        registerUser(GUILD_B, USER_1);
    }

    @Test
    void 경제_시스템을_쓴_적_없는_사용자의_잔액은_0원이다() throws Exception {
        assertEquals(0, economy.getBalance(GUILD_A, USER_1));
        // 조회만으로 지갑이 만들어지지 않는다.
        assertEquals(0, count("wallets"));
    }

    @Test
    void 지급하면_잔액이_늘고_거래가_기록된다() throws Exception {
        long balance = economy.credit(GUILD_A, USER_1, 1_000, "TEST_REWARD");

        assertEquals(1_000, balance);
        assertEquals(1_000, economy.getBalance(GUILD_A, USER_1));
        assertEquals(1, count("wallet_transactions"));
    }

    @Test
    void 서버가_다르면_잔액이_분리된다() throws Exception {
        economy.credit(GUILD_A, USER_1, 700, "TEST_REWARD");

        assertEquals(700, economy.getBalance(GUILD_A, USER_1));
        assertEquals(0, economy.getBalance(GUILD_B, USER_1));
    }

    @Test
    void 차감하면_잔액이_줄고_SPEND_거래가_기록된다() throws Exception {
        economy.credit(GUILD_A, USER_1, 1_000, "TEST_REWARD");

        OptionalLong balance = economy.spend(GUILD_A, USER_1, 300, "TEST_PURCHASE");

        assertEquals(700, balance.orElseThrow());
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT transaction_type, amount, balance_after, reason "
                             + "FROM wallet_transactions ORDER BY id DESC LIMIT 1")) {
            assertTrue(rs.next());
            assertEquals("SPEND", rs.getString("transaction_type"));
            assertEquals(300, rs.getLong("amount"));
            assertEquals(700, rs.getLong("balance_after"));
            assertEquals("TEST_PURCHASE", rs.getString("reason"));
        }
    }

    @Test
    void 잔액이_정확히_같으면_0원까지_차감할_수_있다() throws Exception {
        economy.credit(GUILD_A, USER_1, 500, "TEST_REWARD");

        assertEquals(0, economy.spend(GUILD_A, USER_1, 500, "TEST_PURCHASE").orElseThrow());
    }

    @Test
    void 잔액이_부족하면_차감이_실패하고_아무것도_바뀌지_않는다() throws Exception {
        economy.credit(GUILD_A, USER_1, 500, "TEST_REWARD");

        OptionalLong result = economy.spend(GUILD_A, USER_1, 501, "TEST_PURCHASE");

        assertTrue(result.isEmpty());
        assertEquals(500, economy.getBalance(GUILD_A, USER_1));
        assertEquals(1, count("wallet_transactions"));   // 실패한 차감은 기록되지 않는다
    }

    @Test
    void 지갑이_없는_사용자의_차감은_실패한다() throws Exception {
        assertTrue(economy.spend(GUILD_A, USER_1, 100, "TEST_PURCHASE").isEmpty());
        assertEquals(0, economy.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 금액이_1원_미만이거나_사유가_없으면_거부된다() {
        assertThrows(IllegalArgumentException.class,
                () -> economy.credit(GUILD_A, USER_1, 0, "TEST"));
        assertThrows(IllegalArgumentException.class,
                () -> economy.credit(GUILD_A, USER_1, -100, "TEST"));
        assertThrows(IllegalArgumentException.class,
                () -> economy.spend(GUILD_A, USER_1, 0, "TEST"));
        assertThrows(IllegalArgumentException.class,
                () -> economy.credit(GUILD_A, USER_1, 100, " "));
    }

    @Test
    void DB_제약으로도_음수_잔액은_저장되지_않는다() throws Exception {
        economy.credit(GUILD_A, USER_1, 500, "TEST_REWARD");

        // 서비스를 거치지 않고 직접 음수로 만들려 해도 CHECK 제약이 막는다.
        assertThrows(SQLException.class, () -> {
            try (Connection connection = databaseManager.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE wallets SET balance = -1");
            }
        });
        assertEquals(500, economy.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 동시에_여러_번_차감해도_잔액은_음수가_되지_않는다() throws Exception {
        economy.credit(GUILD_A, USER_1, 1_000, "TEST_REWARD");
        int threads = 20;   // 100원씩 20번 시도 -> 성공은 정확히 10번이어야 한다
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<OptionalLong>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return economy.spend(GUILD_A, USER_1, 100, "TEST_PURCHASE");
                }));
            }
            start.countDown();

            int successes = 0;
            for (Future<OptionalLong> future : futures) {
                if (future.get().isPresent()) {
                    successes++;
                }
            }
            assertEquals(10, successes);
            assertEquals(0, economy.getBalance(GUILD_A, USER_1));
        } finally {
            pool.shutdownNow();
        }
    }

    // ----- 테스트용 도우미 메서드 -----

    private void registerUser(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection()) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT OR IGNORE INTO guilds (guild_id, guild_name) VALUES (?, 'test')")) {
                ps.setLong(1, guildId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO users (guild_id, user_id, username) VALUES (?, ?, 'tester')")) {
                ps.setLong(1, guildId);
                ps.setLong(2, userId);
                ps.executeUpdate();
            }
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
