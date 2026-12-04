package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.MoneyClaimResult;
import com.playzone.repository.CooldownRepository;
import com.playzone.repository.UserRepository;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /돈줘(1,000원, 쿨타임 10분)의 규칙을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class MoneyClaimServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER_1 = 100000000000000001L;
    private static final long USER_2 = 100000000000000002L;

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private EconomyService economyService;
    private MutableClock clock;
    private MoneyClaimService service;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        economyService = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        clock = new MutableClock(Instant.parse("2026-11-10T03:00:00Z"));
        service = newService(databaseManager, economyService, clock);
    }

    @Test
    void 규칙은_1000원과_10분이다() {
        assertEquals(1_000, MoneyClaimService.REWARD_AMOUNT);
        assertEquals(Duration.ofMinutes(10), MoneyClaimService.COOLDOWN);
    }

    @Test
    void 처음_사용하면_1000원이_지급된다() throws Exception {
        MoneyClaimResult result = claim(GUILD_A, USER_1);

        assertTrue(result.success());
        assertEquals(1_000, result.rewardAmount());
        assertEquals(1_000, result.balance());
        assertEquals(1_000, economyService.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 출석한_적_없는_사용자도_오류_없이_받을_수_있다() throws Exception {
        // 사용자 정보(users)는 /돈줘가 직접 등록한다.
        assertTrue(claim(GUILD_A, USER_1).success());
    }

    @Test
    void 사용_직후_다시_사용하면_쿨타임_안내가_나오고_지급되지_않는다() throws Exception {
        claim(GUILD_A, USER_1);

        MoneyClaimResult again = claim(GUILD_A, USER_1);

        assertFalse(again.success());
        assertEquals(0, again.rewardAmount());
        assertEquals(Duration.ofMinutes(10).toMillis(), again.remainingMillis());
        assertEquals(1_000, economyService.getBalance(GUILD_A, USER_1));
        assertEquals(1, countTransactions(GUILD_A, USER_1));
    }

    @Test
    void 남은_시간이_시간에_따라_줄어든다() throws Exception {
        claim(GUILD_A, USER_1);

        clock.advance(Duration.ofMinutes(4).plusSeconds(30));

        MoneyClaimResult result = claim(GUILD_A, USER_1);
        assertFalse(result.success());
        assertEquals(Duration.ofMinutes(5).plusSeconds(30).toMillis(), result.remainingMillis());
    }

    @Test
    void 쿨타임_직전에는_사용할_수_없고_10분이_지나면_다시_사용할_수_있다() throws Exception {
        claim(GUILD_A, USER_1);

        clock.advance(Duration.ofMinutes(10).minusMillis(1));
        MoneyClaimResult tooEarly = claim(GUILD_A, USER_1);
        assertFalse(tooEarly.success());
        assertEquals(1, tooEarly.remainingMillis());

        clock.advance(Duration.ofMillis(1));   // 정확히 10분 경과
        MoneyClaimResult again = claim(GUILD_A, USER_1);
        assertTrue(again.success());
        assertEquals(2_000, again.balance());
    }

    @Test
    void 두_번째_지급_후에는_쿨타임이_새로_시작된다() throws Exception {
        claim(GUILD_A, USER_1);
        clock.advance(Duration.ofMinutes(10));
        claim(GUILD_A, USER_1);

        clock.advance(Duration.ofMinutes(9));
        MoneyClaimResult result = claim(GUILD_A, USER_1);

        assertFalse(result.success());
        assertEquals(Duration.ofMinutes(1).toMillis(), result.remainingMillis());
    }

    @Test
    void 쿨타임은_서버별_사용자별로_적용된다() throws Exception {
        claim(GUILD_A, USER_1);

        assertTrue(claim(GUILD_B, USER_1).success());   // 같은 사용자, 다른 서버
        assertTrue(claim(GUILD_A, USER_2).success());   // 같은 서버, 다른 사용자
        assertFalse(claim(GUILD_A, USER_1).success());  // 원래 서버와 사용자는 여전히 쿨타임
        assertEquals(1_000, economyService.getBalance(GUILD_A, USER_1));
        assertEquals(1_000, economyService.getBalance(GUILD_B, USER_1));
    }

    @Test
    void 봇을_재시작해도_쿨타임이_유지된다() throws Exception {
        claim(GUILD_A, USER_1);
        clock.advance(Duration.ofMinutes(3));

        // 재시작 시뮬레이션: 같은 DB 파일을 새 객체들로 다시 열고 초기화도 다시 실행한다.
        DatabaseManager restartedManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(restartedManager).initialize();
        EconomyService restartedEconomy = new EconomyService(
                new WalletRepository(restartedManager), restartedManager);
        MoneyClaimService restartedService = newService(restartedManager, restartedEconomy, clock);

        MoneyClaimResult result = restartedService.claim(GUILD_A, "서버A", USER_1, "민수", "민수");

        assertFalse(result.success());
        assertEquals(Duration.ofMinutes(7).toMillis(), result.remainingMillis());
        assertEquals(1_000, restartedEconomy.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 동시에_여러_번_사용해도_한_번만_지급된다() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MoneyClaimResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return claim(GUILD_A, USER_1);
                }));
            }
            start.countDown();

            int successes = 0;
            for (Future<MoneyClaimResult> future : futures) {
                if (future.get().success()) {
                    successes++;
                }
            }
            assertEquals(1, successes);
            assertEquals(1_000, economyService.getBalance(GUILD_A, USER_1));
            assertEquals(1, countTransactions(GUILD_A, USER_1));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 지급_거래_기록이_wallet_transactions에_남는다() throws Exception {
        claim(GUILD_A, USER_1);

        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT * FROM wallet_transactions WHERE guild_id = ? AND user_id = ?")) {
            ps.setLong(1, GUILD_A);
            ps.setLong(2, USER_1);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("EARN", rs.getString("transaction_type"));
                assertEquals(1_000, rs.getLong("amount"));
                assertEquals(1_000, rs.getLong("balance_after"));
                assertEquals("MONEY_CLAIM", rs.getString("reason"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void 지급에_실패하면_쿨타임도_시작되지_않는다() throws Exception {
        EconomyService failingEconomy = new EconomyService(
                new WalletRepository(databaseManager), databaseManager) {
            @Override
            public long credit(Connection connection, long guildId, long userId,
                               long amount, String reason) throws SQLException {
                throw new SQLException("테스트용 지급 실패");
            }
        };
        MoneyClaimService failingService = newService(databaseManager, failingEconomy, clock);

        assertThrows(SQLException.class,
                () -> failingService.claim(GUILD_A, "서버A", USER_1, "민수", "민수"));

        // 실패했으니 쿨타임이 남아 있으면 안 되고, 바로 다시 받을 수 있어야 한다.
        assertEquals(0, economyService.getBalance(GUILD_A, USER_1));
        assertTrue(claim(GUILD_A, USER_1).success());
    }

    @Test
    void 기존_데이터가_있는_DB에_테이블을_추가해도_데이터가_보존된다() throws Exception {
        // 쿨타임 테이블이 없던 "예전 DB"를 임시 DB에서 재현한다.
        claim(GUILD_A, USER_1);   // 지갑과 거래 기록 생성
        try (Connection connection = databaseManager.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DROP TABLE user_cooldowns");
        }

        new DatabaseInitializer(databaseManager).initialize();   // 봇 시작 시 실행되는 초기화

        assertEquals(1_000, economyService.getBalance(GUILD_A, USER_1));   // 지갑 보존
        assertEquals(1, countTransactions(GUILD_A, USER_1));                // 거래 내역 보존
        assertEquals(0, count("user_cooldowns"));                           // 새 테이블이 만들어짐
    }

    // ----- 테스트용 도우미 -----

    private MoneyClaimService newService(DatabaseManager manager, EconomyService economy,
                                         Clock serviceClock) {
        return new MoneyClaimService(new CooldownRepository(), new UserRepository(),
                economy, manager, serviceClock);
    }

    private MoneyClaimResult claim(long guildId, long userId) throws SQLException {
        return service.claim(guildId, "서버" + guildId, userId, "user" + userId, "닉네임");
    }

    private int countTransactions(long guildId, long userId) throws SQLException {
        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM wallet_transactions WHERE guild_id = ? AND user_id = ?")) {
            ps.setLong(1, guildId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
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

    /** 테스트에서 시간을 원하는 만큼 앞으로 움직일 수 있는 시계 */
    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
