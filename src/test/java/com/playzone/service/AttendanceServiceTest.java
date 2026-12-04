package com.playzone.service;

import com.playzone.database.DatabaseInitializer;
import com.playzone.database.DatabaseManager;
import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.CheckInResult;
import com.playzone.repository.AttendanceRepository;
import com.playzone.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 임시 DB로 출석 서비스(+Repository)의 규칙을 검증한다. 실제 data/playzone.db는 사용하지 않는다. */
class AttendanceServiceTest {

    private static final long GUILD_A = 111111111111111111L;
    private static final long GUILD_B = 222222222222222222L;
    private static final long USER_1 = 100000000000000001L;
    private static final long USER_2 = 100000000000000002L;
    private static final long USER_3 = 100000000000000003L;
    private static final long USER_4 = 100000000000000004L;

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
    void 첫_출석은_성공한다() throws Exception {
        CheckInResult result = checkIn("2026-11-09", GUILD_A, USER_1, "민수");

        assertTrue(result.newlyRecorded());
        assertEquals(LocalDate.of(2026, 11, 9), result.date());
        assertEquals(1, result.totalCount());
    }

    @Test
    void 같은_날_중복_출석은_기록되지_않는다() throws Exception {
        checkIn("2026-11-09", GUILD_A, USER_1, "민수");

        CheckInResult second = checkIn("2026-11-09", GUILD_A, USER_1, "민수");

        assertFalse(second.newlyRecorded());
        assertEquals(1, second.totalCount());
    }

    @Test
    void 동시에_여러_번_출석해도_한_번만_기록된다() throws Exception {
        AttendanceService service = serviceAt("2026-11-09");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<CheckInResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<CheckInResult> task = () -> {
                    start.await();
                    return service.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");
                };
                futures.add(pool.submit(task));
            }
            start.countDown();

            int successes = 0;
            for (Future<CheckInResult> future : futures) {
                if (future.get().newlyRecorded()) {
                    successes++;
                }
            }
            assertEquals(1, successes);
            assertEquals(1, service.getSummary(GUILD_A, USER_1).orElseThrow().totalCount());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 날짜가_바뀌면_다시_출석할_수_있다() throws Exception {
        checkIn("2026-11-09", GUILD_A, USER_1, "민수");

        CheckInResult nextDay = checkIn("2026-11-10", GUILD_A, USER_1, "민수");

        assertTrue(nextDay.newlyRecorded());
        assertEquals(2, nextDay.totalCount());
    }

    @Test
    void 출석_날짜는_한국_시간_기준이다() throws Exception {
        // UTC 11-08 15:30 = 한국 11-09 00:30 -> 날짜는 11-09
        AttendanceService afterMidnight = serviceWith(
                Clock.fixed(Instant.parse("2026-11-08T15:30:00Z"), ZoneOffset.UTC));
        // UTC 11-08 14:59:59 = 한국 11-08 23:59:59 -> 날짜는 11-08
        AttendanceService beforeMidnight = serviceWith(
                Clock.fixed(Instant.parse("2026-11-08T14:59:59Z"), ZoneOffset.UTC));

        CheckInResult before = beforeMidnight.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");
        CheckInResult after = afterMidnight.checkIn(GUILD_A, "서버A", USER_1, "민수", "민수");

        assertEquals(LocalDate.of(2026, 11, 8), before.date());
        assertEquals(LocalDate.of(2026, 11, 9), after.date());
        // 한국 시간으로 자정을 넘겼으므로 서로 다른 날의 출석이다.
        assertTrue(before.newlyRecorded());
        assertTrue(after.newlyRecorded());
    }

    @Test
    void 서버가_다르면_같은_사용자의_출석이_분리된다() throws Exception {
        CheckInResult inA = checkIn("2026-11-09", GUILD_A, USER_1, "민수");
        CheckInResult inB = checkIn("2026-11-09", GUILD_B, USER_1, "민수");
        checkIn("2026-11-10", GUILD_B, USER_1, "민수");

        // 같은 날이어도 서버가 다르면 둘 다 성공한다.
        assertTrue(inA.newlyRecorded());
        assertTrue(inB.newlyRecorded());

        AttendanceService service = serviceAt("2026-11-10");
        assertEquals(1, service.getSummary(GUILD_A, USER_1).orElseThrow().totalCount());
        assertEquals(2, service.getSummary(GUILD_B, USER_1).orElseThrow().totalCount());
    }

    @Test
    void 출석_조회는_누적_횟수와_최초_최근_출석일을_정확히_반환한다() throws Exception {
        // 일부러 날짜 순서를 섞어서 기록한다.
        checkIn("2026-11-05", GUILD_A, USER_1, "민수");
        checkIn("2026-11-01", GUILD_A, USER_1, "민수");
        checkIn("2026-11-03", GUILD_A, USER_1, "민수");

        AttendanceSummary summary = serviceAt("2026-11-09")
                .getSummary(GUILD_A, USER_1).orElseThrow();

        assertEquals(3, summary.totalCount());
        assertEquals(LocalDate.of(2026, 11, 1), summary.firstDate());
        assertEquals(LocalDate.of(2026, 11, 5), summary.lastDate());
    }

    @Test
    void 출석_기록이_없으면_조회_결과가_비어_있다() throws Exception {
        checkIn("2026-11-09", GUILD_A, USER_1, "민수");
        AttendanceService service = serviceAt("2026-11-09");

        assertTrue(service.getSummary(GUILD_A, USER_2).isEmpty());   // 기록 없는 사용자
        assertTrue(service.getSummary(GUILD_B, USER_1).isEmpty());   // 다른 서버의 기록은 조회 불가
    }

    @Test
    void 랭킹은_횟수순이고_동점자는_같은_순위이며_다른_서버는_제외된다() throws Exception {
        // 의도적으로 정렬과 다른 순서로 기록한다.
        checkIn("2026-11-05", GUILD_A, USER_4, "서연");                       // 1회
        checkIn("2026-11-01", GUILD_A, USER_3, "도윤");                       // 2회
        checkIn("2026-11-05", GUILD_A, USER_3, "도윤");
        checkIn("2026-11-02", GUILD_A, USER_2, "지민");                       // 3회 (최초 11-02)
        checkIn("2026-11-03", GUILD_A, USER_2, "지민");
        checkIn("2026-11-04", GUILD_A, USER_2, "지민");
        checkIn("2026-11-01", GUILD_A, USER_1, "민수");                       // 3회 (최초 11-01)
        checkIn("2026-11-02", GUILD_A, USER_1, "민수");
        checkIn("2026-11-03", GUILD_A, USER_1, "민수");
        for (int day = 1; day <= 5; day++) {                                  // 다른 서버: 5회
            checkIn("2026-11-0" + day, GUILD_B, USER_1, "민수");
        }

        List<AttendanceRankEntry> ranking = serviceAt("2026-11-09").getRanking(GUILD_A, 10);

        assertEquals(List.of(
                new AttendanceRankEntry(1, USER_1, "민수", 3),   // 동점 1위 (최초 출석일이 더 빠름)
                new AttendanceRankEntry(1, USER_2, "지민", 3),   // 동점 1위
                new AttendanceRankEntry(3, USER_3, "도윤", 2),   // 1, 1 다음은 3위
                new AttendanceRankEntry(4, USER_4, "서연", 1)),
                ranking);
    }

    @Test
    void 랭킹은_요청한_인원수까지만_반환한다() throws Exception {
        checkIn("2026-11-01", GUILD_A, USER_1, "민수");
        checkIn("2026-11-01", GUILD_A, USER_2, "지민");
        checkIn("2026-11-01", GUILD_A, USER_3, "도윤");

        assertEquals(2, serviceAt("2026-11-09").getRanking(GUILD_A, 2).size());
        assertThrows(IllegalArgumentException.class,
                () -> serviceAt("2026-11-09").getRanking(GUILD_A, 0));
    }

    @Test
    void 사용자_이름은_서버_표시_이름이_우선이고_바뀌면_갱신된다() throws Exception {
        serviceAt("2026-11-01").checkIn(GUILD_A, "서버A", USER_1, "minsu", "민수(옛 닉네임)");
        serviceAt("2026-11-02").checkIn(GUILD_A, "서버A", USER_1, "minsu", "민수(새 닉네임)");

        List<AttendanceRankEntry> ranking = serviceAt("2026-11-09").getRanking(GUILD_A, 10);

        assertEquals("민수(새 닉네임)", ranking.get(0).name());
    }

    // ----- 테스트용 도우미 메서드 -----

    /** 한국 시간 기준 해당 날짜 낮 12시로 시각을 고정한 서비스 */
    private AttendanceService serviceAt(String kstDate) {
        Instant instant = LocalDate.parse(kstDate).atTime(12, 0)
                .atZone(AttendanceService.SEOUL).toInstant();
        return serviceWith(Clock.fixed(instant, AttendanceService.SEOUL));
    }

    private CheckInResult checkIn(String kstDate, long guildId, long userId, String name)
            throws Exception {
        return serviceAt(kstDate).checkIn(guildId, "서버" + guildId, userId, name, name);
    }
}
