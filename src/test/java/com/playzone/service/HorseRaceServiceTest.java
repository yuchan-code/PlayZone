package com.playzone.service;

import com.playzone.RaceTestSupport;
import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceMatch;
import com.playzone.repository.HorseRaceRepository;
import com.playzone.repository.UserRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AI 선택, 승패 판정, 전적 기록을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class HorseRaceServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER_1 = 100000000000000001L;
    private static final long USER_2 = 100000000000000002L;

    @TempDir
    Path tempDir;

    private Path dbFile;
    private DatabaseManager databaseManager;
    private HorseRaceService service;

    @BeforeEach
    void setUp() throws Exception {
        dbFile = tempDir.resolve("test.db");
        databaseManager = new DatabaseManager(dbFile);
        new DatabaseInitializer(databaseManager).initialize();
        service = new HorseRaceService(new HorseRaceRepository(databaseManager), () -> new Random(1));
    }

    // ----- AI 선택 -----

    @Test
    void AI는_항상_사용자와_다른_말을_선택한다() {
        assertEquals(Horse.BLACK, service.chooseAiHorse(Horse.WHITE));
        assertEquals(Horse.WHITE, service.chooseAiHorse(Horse.BLACK));
    }

    @Test
    void 만들어진_대결에서도_사용자와_AI의_말이_다르다() {
        for (Horse userHorse : Horse.values()) {
            RaceMatch match = service.createMatch(userHorse);

            assertEquals(userHorse, match.userHorse());
            assertNotEquals(match.userHorse(), match.aiHorse());
            assertEquals(userHorse.opposite(), match.aiHorse());
        }
    }

    // ----- 승패 판정 -----

    @Test
    void 사용자가_고른_말이_이기면_사용자_승리이다() {
        assertTrue(RaceTestSupport.match(Horse.WHITE, Horse.WHITE).userWon());
        assertTrue(RaceTestSupport.match(Horse.BLACK, Horse.BLACK).userWon());
    }

    @Test
    void AI가_고른_말이_이기면_AI_승리이다() {
        assertEquals(false, RaceTestSupport.match(Horse.WHITE, Horse.BLACK).userWon());
        assertEquals(false, RaceTestSupport.match(Horse.BLACK, Horse.WHITE).userWon());
    }

    @Test
    void 실제로_계산된_경주에서도_우승_말에_따라_승패가_맞게_나온다() {
        HorseRaceService randomService = new HorseRaceService(
                new HorseRaceRepository(databaseManager), () -> new Random(77));
        for (int i = 0; i < 200; i++) {
            RaceMatch match = randomService.createMatch(i % 2 == 0 ? Horse.WHITE : Horse.BLACK);

            assertEquals(match.winner() == match.userHorse(), match.userWon());
        }
    }

    // ----- 전적 -----

    @Test
    void 전적이_없는_사용자는_모두_0이고_조회만으로_기록이_만들어지지_않는다() throws Exception {
        HorseRaceRecord record = service.getRecord(GUILD_A, USER_1);

        assertEquals(0, record.totalRaces());
        assertEquals(0, record.wins());
        assertEquals(0, record.losses());
        assertEquals(0.0, record.winRatePercent());
        assertEquals(0, count("horse_race_stats"));
    }

    @Test
    void 승리와_패배가_정확하게_기록된다() throws Exception {
        HorseRaceRecord afterWin = record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        assertEquals(new HorseRaceRecord(1, 1, 0), afterWin);

        HorseRaceRecord afterLoss = record(GUILD_A, USER_1, Horse.WHITE, Horse.BLACK);
        assertEquals(new HorseRaceRecord(2, 1, 1), afterLoss);

        record(GUILD_A, USER_1, Horse.BLACK, Horse.BLACK);
        HorseRaceRecord third = record(GUILD_A, USER_1, Horse.BLACK, Horse.BLACK);

        assertEquals(new HorseRaceRecord(4, 3, 1), third);
        assertEquals(third, service.getRecord(GUILD_A, USER_1));
    }

    @Test
    void 승률은_승수를_총_경주_횟수로_나눈_값이다() throws Exception {
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        HorseRaceRecord third = record(GUILD_A, USER_1, Horse.WHITE, Horse.BLACK);

        assertEquals(66.666, third.winRatePercent(), 0.01);
    }

    @Test
    void 서버가_다르면_전적이_분리된다() throws Exception {
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        record(GUILD_B, USER_1, Horse.WHITE, Horse.BLACK);

        assertEquals(new HorseRaceRecord(2, 2, 0), service.getRecord(GUILD_A, USER_1));
        assertEquals(new HorseRaceRecord(1, 0, 1), service.getRecord(GUILD_B, USER_1));
    }

    @Test
    void 사용자가_다르면_전적이_분리된다() throws Exception {
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        record(GUILD_A, USER_2, Horse.WHITE, Horse.BLACK);

        assertEquals(new HorseRaceRecord(1, 1, 0), service.getRecord(GUILD_A, USER_1));
        assertEquals(new HorseRaceRecord(1, 0, 1), service.getRecord(GUILD_A, USER_2));
    }

    @Test
    void 봇을_재시작해도_전적이_유지된다() throws Exception {
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);
        record(GUILD_A, USER_1, Horse.WHITE, Horse.BLACK);

        // 재시작 시뮬레이션: 같은 DB 파일을 새 객체들로 다시 열고 초기화도 다시 실행한다.
        DatabaseManager restarted = new DatabaseManager(dbFile);
        new DatabaseInitializer(restarted).initialize();
        HorseRaceService restartedService = new HorseRaceService(new HorseRaceRepository(restarted));

        assertEquals(new HorseRaceRecord(2, 1, 1), restartedService.getRecord(GUILD_A, USER_1));
    }

    @Test
    void 동시에_여러_경주를_기록해도_횟수가_어긋나지_않는다() throws Exception {
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<HorseRaceRecord>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                boolean win = i % 3 != 0;   // 12번 중 8승 4패
                futures.add(pool.submit(() -> {
                    start.await();
                    return service.recordResult(GUILD_A, "서버A", USER_1, "user", "닉네임",
                            RaceTestSupport.match(Horse.WHITE, win ? Horse.WHITE : Horse.BLACK));
                }));
            }
            start.countDown();
            for (Future<HorseRaceRecord> future : futures) {
                future.get();
            }

            assertEquals(new HorseRaceRecord(12, 8, 4), service.getRecord(GUILD_A, USER_1));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void DB_제약으로도_총_횟수와_승패_합이_어긋나는_값은_저장되지_않는다() throws Exception {
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);

        assertThrows(SQLException.class, () -> {
            try (Connection connection = databaseManager.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE horse_race_stats SET wins = wins + 5");
            }
        });
        assertEquals(new HorseRaceRecord(1, 1, 0), service.getRecord(GUILD_A, USER_1));
    }

    // ----- 경제 시스템과의 분리 -----

    @Test
    void 경마는_지갑_잔액과_거래_내역을_바꾸지_않는다() throws Exception {
        EconomyService economy = new EconomyService(new WalletRepository(databaseManager), databaseManager);
        // 지갑이 만들어지려면 사용자 정보가 먼저 있어야 한다.
        databaseManager.executeInTransaction(connection -> {
            new UserRepository().ensureGuildAndUser(connection, GUILD_A, "서버A", USER_1, "user", "닉네임");
            return null;
        });
        economy.credit(GUILD_A, USER_1, 5_000, "TEST_REWARD");

        for (int i = 0; i < 5; i++) {
            record(GUILD_A, USER_1, Horse.WHITE, i % 2 == 0 ? Horse.WHITE : Horse.BLACK);
        }

        assertEquals(5_000, economy.getBalance(GUILD_A, USER_1));
        assertEquals(1, count("wallet_transactions"));   // 처음 지급한 1건뿐
        assertEquals(1, count("wallets"));
    }

    @Test
    void 경마는_출석_기록을_만들거나_바꾸지_않는다() throws Exception {
        record(GUILD_A, USER_1, Horse.WHITE, Horse.WHITE);

        assertEquals(0, count("attendance_records"));
        assertEquals(0, count("wallet_transactions"));
    }

    // ----- 도우미 -----

    private HorseRaceRecord record(long guildId, long userId, Horse userHorse, Horse winner)
            throws SQLException {
        return service.recordResult(guildId, "서버" + guildId, userId, "user" + userId, "닉네임",
                RaceTestSupport.match(userHorse, winner));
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
