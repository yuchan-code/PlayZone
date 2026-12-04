package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.CheckInResult;
import com.playzone.repository.AttendanceRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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

/** 출석 보상(하루 1회, 10,000원)이 출석 기록과 함께 일관되게 지급되는지 임시 DB로 검증한다. */
class AttendanceRewardTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER_1 = 100000000000000001L;

    /** 출석 보상 금액. 아래 첫 번째 테스트가 이 값이 10,000원임을 직접 확인한다. */
    private static final long REWARD = AttendanceService.ATTENDANCE_REWARD_AMOUNT;

    @TempDir
    Path tempDir;

    private DatabaseManager databaseManager;
    private AttendanceRepository attendanceRepository;
    private EconomyService economyService;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(databaseManager).initialize();
        attendanceRepository = new AttendanceRepository(databaseManager);
        economyService = new EconomyService(new WalletRepository(databaseManager), databaseManager);
    }

    @Test
    void 출석_보상은_10000원이다() {
        assertEquals(10_000, AttendanceService.ATTENDANCE_REWARD_AMOUNT);
    }

    @Test
    void 처음_출석하면_보상이_지급된다() throws Exception {
        CheckInResult result = checkIn("2026-11-10", GUILD_A);

        assertTrue(result.newlyRecorded());
        assertEquals(10_000, result.rewardAmount());
        assertEquals(10_000, result.balance());
        assertEquals(10_000, economyService.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 같은_날_다시_출석하면_추가_지급되지_않는다() throws Exception {
        checkIn("2026-11-10", GUILD_A);

        CheckInResult second = checkIn("2026-11-10", GUILD_A);

        assertFalse(second.newlyRecorded());
        assertEquals(0, second.rewardAmount());
        assertEquals(REWARD, second.balance());   // 현재 잔액은 그대로 보여준다
        assertEquals(REWARD, economyService.getBalance(GUILD_A, USER_1));
        assertEquals(1, countTransactions(GUILD_A, USER_1));   // 거래 기록도 1건뿐
    }

    @Test
    void 같은_날에는_몇_시간이_지나도_다시_출석할_수_없다() throws Exception {
        // 출석은 시간 단위가 아니라 "하루(한국 시간 기준 날짜)"에 한 번이다.
        Instant morning = LocalDate.parse("2026-11-10").atTime(0, 5)
                .atZone(AttendanceService.SEOUL).toInstant();
        Instant night = LocalDate.parse("2026-11-10").atTime(23, 55)
                .atZone(AttendanceService.SEOUL).toInstant();
        AttendanceService morningService = new AttendanceService(attendanceRepository,
                economyService, databaseManager, Clock.fixed(morning, AttendanceService.SEOUL));
        AttendanceService nightService = new AttendanceService(attendanceRepository,
                economyService, databaseManager, Clock.fixed(night, AttendanceService.SEOUL));

        CheckInResult first = morningService.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");
        CheckInResult almostMidnight = nightService.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");

        assertTrue(first.newlyRecorded());
        assertFalse(almostMidnight.newlyRecorded());   // 23시간 50분 뒤여도 같은 날이라 불가
        assertEquals(REWARD, economyService.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 다음_날_출석하면_다시_보상이_지급된다() throws Exception {
        checkIn("2026-11-10", GUILD_A);

        CheckInResult nextDay = checkIn("2026-11-11", GUILD_A);

        assertTrue(nextDay.newlyRecorded());
        assertEquals(10_000, nextDay.rewardAmount());
        assertEquals(20_000, nextDay.balance());
        assertEquals(2, countTransactions(GUILD_A, USER_1));
    }

    @Test
    void 서버가_다르면_잔액이_분리된다() throws Exception {
        checkIn("2026-11-10", GUILD_A);
        checkIn("2026-11-11", GUILD_A);
        CheckInResult inB = checkIn("2026-11-10", GUILD_B);

        assertEquals(20_000, economyService.getBalance(GUILD_A, USER_1));
        assertEquals(10_000, economyService.getBalance(GUILD_B, USER_1));
        assertEquals(10_000, inB.balance());
    }

    @Test
    void 지급_거래_기록이_정확히_남는다() throws Exception {
        checkIn("2026-11-10", GUILD_A);

        try (Connection connection = databaseManager.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT * FROM wallet_transactions WHERE guild_id = ? AND user_id = ?")) {
            ps.setLong(1, GUILD_A);
            ps.setLong(2, USER_1);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("EARN", rs.getString("transaction_type"));
                assertEquals(10_000, rs.getLong("amount"));
                assertEquals(10_000, rs.getLong("balance_after"));
                assertEquals("ATTENDANCE_REWARD", rs.getString("reason"));
                assertTrue(rs.getString("created_at") != null);
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void 동시에_여러_번_출석해도_보상은_한_번만_지급된다() throws Exception {
        AttendanceService service = serviceAt("2026-11-10");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<CheckInResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return service.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");
                }));
            }
            start.countDown();

            int rewarded = 0;
            for (Future<CheckInResult> future : futures) {
                if (future.get().rewardAmount() > 0) {
                    rewarded++;
                }
            }
            assertEquals(1, rewarded);
            assertEquals(REWARD, economyService.getBalance(GUILD_A, USER_1));
            assertEquals(1, countTransactions(GUILD_A, USER_1));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 봇을_재실행해도_잔액이_유지된다() throws Exception {
        checkIn("2026-11-10", GUILD_A);
        checkIn("2026-11-11", GUILD_A);

        // 재실행 시뮬레이션: 같은 DB 파일을 새 객체들로 다시 연다. (DatabaseInitializer도 다시 실행)
        DatabaseManager restartedManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(restartedManager).initialize();
        EconomyService restartedEconomy = new EconomyService(
                new WalletRepository(restartedManager), restartedManager);

        assertEquals(20_000, restartedEconomy.getBalance(GUILD_A, USER_1));
    }

    @Test
    void 보상_지급에_실패하면_출석_기록도_함께_취소된다() throws Exception {
        // 지급 단계에서 항상 실패하는 경제 서비스
        EconomyService failingEconomy = new EconomyService(
                new WalletRepository(databaseManager), databaseManager) {
            @Override
            public long credit(Connection connection, long guildId, long userId,
                               long amount, String reason) throws SQLException {
                throw new SQLException("테스트용 지급 실패");
            }
        };
        AttendanceService service = new AttendanceService(attendanceRepository, failingEconomy,
                databaseManager, clockAt("2026-11-10"));

        assertThrows(SQLException.class,
                () -> service.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수"));

        // 출석만 기록되는 일이 없어야 한다.
        assertEquals(0, attendanceRepository.countAttendance(GUILD_A, USER_1));
        assertEquals(0, economyService.getBalance(GUILD_A, USER_1));
        // 실패 후 정상적으로 다시 출석할 수 있어야 한다.
        CheckInResult retry = serviceAt("2026-11-10").checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");
        assertTrue(retry.newlyRecorded());
        assertEquals(REWARD, retry.balance());
    }

    // ----- 테스트용 도우미 메서드 -----

    private Clock clockAt(String kstDate) {
        Instant instant = LocalDate.parse(kstDate).atTime(12, 0)
                .atZone(AttendanceService.SEOUL).toInstant();
        return Clock.fixed(instant, AttendanceService.SEOUL);
    }

    private AttendanceService serviceAt(String kstDate) {
        return new AttendanceService(attendanceRepository, economyService, databaseManager,
                clockAt(kstDate));
    }

    private CheckInResult checkIn(String kstDate, long guildId) throws Exception {
        return serviceAt(kstDate).checkIn(guildId, "서버" + guildId, USER_1, "민수", "민수");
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
}
