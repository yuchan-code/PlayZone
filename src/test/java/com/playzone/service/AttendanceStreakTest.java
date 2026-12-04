package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.repository.AttendanceRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 연속 출석 일수 계산 규칙을 임시 DB로 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class AttendanceStreakTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER_1 = 100000000000000001L;
    private static final long USER_2 = 100000000000000002L;

    @TempDir
    Path tempDir;

    private AttendanceRepository repository;
    private DatabaseManager databaseManager;
    private EconomyService economyService;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(tempDir.resolve("test.db"));
        new DatabaseInitializer(databaseManager).initialize();
        repository = new AttendanceRepository(databaseManager);
        economyService = new EconomyService(new WalletRepository(databaseManager), databaseManager);
    }

    /** 주어진 시계로 동작하는 서비스를 만든다. */
    private AttendanceService serviceWith(Clock clock) {
        return new AttendanceService(repository, economyService, databaseManager, clock);
    }

    @Test
    void 출석_기록이_없으면_연속은_0이다() throws Exception {
        assertEquals(0, streakOn("2026-11-10", GUILD_A, USER_1));
    }

    @Test
    void 오늘만_출석했으면_연속은_1이다() throws Exception {
        checkIn("2026-11-10", GUILD_A, USER_1);

        assertEquals(1, streakOn("2026-11-10", GUILD_A, USER_1));
    }

    @Test
    void 오늘까지_이어서_출석하면_일수만큼_연속이다() throws Exception {
        checkIn("2026-11-08", GUILD_A, USER_1);
        checkIn("2026-11-09", GUILD_A, USER_1);
        checkIn("2026-11-10", GUILD_A, USER_1);

        assertEquals(3, streakOn("2026-11-10", GUILD_A, USER_1));
    }

    @Test
    void 오늘_출석_전이어도_어제까지_이어졌다면_연속이_유지된다() throws Exception {
        checkIn("2026-11-08", GUILD_A, USER_1);
        checkIn("2026-11-09", GUILD_A, USER_1);

        // 오늘(11-10)은 아직 출석하지 않은 상태
        assertEquals(2, streakOn("2026-11-10", GUILD_A, USER_1));
    }

    @Test
    void 마지막_출석이_그저께_이전이면_연속은_0이다() throws Exception {
        checkIn("2026-11-07", GUILD_A, USER_1);
        checkIn("2026-11-08", GUILD_A, USER_1);

        // 11-09를 건너뛴 채 11-10이 되었다
        assertEquals(0, streakOn("2026-11-10", GUILD_A, USER_1));
    }

    @Test
    void 중간에_빠진_날이_있으면_그_이후부터_센다() throws Exception {
        // 11-01, 11-02 | 11-03 결석 | 11-04, 11-05, 11-06
        for (String date : new String[]{"2026-11-01", "2026-11-02",
                "2026-11-04", "2026-11-05", "2026-11-06"}) {
            checkIn(date, GUILD_A, USER_1);
        }

        assertEquals(3, streakOn("2026-11-06", GUILD_A, USER_1));
    }

    @Test
    void 연속_출석은_서버와_사용자별로_분리된다() throws Exception {
        checkIn("2026-11-09", GUILD_A, USER_1);
        checkIn("2026-11-10", GUILD_A, USER_1);
        checkIn("2026-11-10", GUILD_B, USER_1);   // 다른 서버: 오늘 1회만
        checkIn("2026-11-10", GUILD_A, USER_2);   // 다른 사용자: 오늘 1회만

        assertEquals(2, streakOn("2026-11-10", GUILD_A, USER_1));
        assertEquals(1, streakOn("2026-11-10", GUILD_B, USER_1));
        assertEquals(1, streakOn("2026-11-10", GUILD_A, USER_2));
    }

    @Test
    void 연속_출석은_한국_시간_자정을_기준으로_이어진다() throws Exception {
        // 한국 11-09 23:59:59 (UTC 14:59:59)
        serviceWith(Clock.fixed(Instant.parse("2026-11-09T14:59:59Z"),
                AttendanceService.SEOUL)).checkIn(GUILD_A, "서버", USER_1, "u", "u");
        // 한국 11-10 00:00:01 (UTC 15:00:01) -> 다음 날이므로 연속 2일
        AttendanceService afterMidnight = serviceWith(
                Clock.fixed(Instant.parse("2026-11-09T15:00:01Z"), AttendanceService.SEOUL));
        afterMidnight.checkIn(GUILD_A, "서버", USER_1, "u", "u");

        assertEquals(2, afterMidnight.getCurrentStreak(GUILD_A, USER_1));
    }

    // ----- 테스트용 도우미 메서드 -----

    /** 한국 시간 기준 해당 날짜 낮 12시로 시각을 고정한 서비스 */
    private AttendanceService serviceAt(String kstDate) {
        Instant instant = LocalDate.parse(kstDate).atTime(12, 0)
                .atZone(AttendanceService.SEOUL).toInstant();
        return serviceWith(Clock.fixed(instant, AttendanceService.SEOUL));
    }

    private void checkIn(String kstDate, long guildId, long userId) throws Exception {
        serviceAt(kstDate).checkIn(guildId, "서버" + guildId, userId, "user", "user");
    }

    private int streakOn(String kstDate, long guildId, long userId) throws Exception {
        return serviceAt(kstDate).getCurrentStreak(guildId, userId);
    }
}
