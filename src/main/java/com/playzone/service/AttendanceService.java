package com.playzone.service;

import com.playzone.database.DatabaseManager;
import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.CheckInResult;
import com.playzone.repository.AttendanceRepository;

import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 출석 규칙을 담당하는 클래스.
 *
 * - 출석 날짜는 항상 한국 시간(Asia/Seoul) 기준으로 계산한다.
 * - 같은 날 중복 출석인지는 DB의 UNIQUE 제약이 판단한다. (Java의 if문으로 미리 검사하지 않는다)
 */
public class AttendanceService {

    /** 출석 날짜의 기준 시간대 */
    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /** 출석 한 번당 지급하는 보상(원). 출석은 하루 1회만 가능하다. */
    public static final long ATTENDANCE_REWARD_AMOUNT = 10_000;

    /** 출석 보상의 거래 사유 코드 (wallet_transactions.reason에 저장된다) */
    public static final String ATTENDANCE_REWARD_REASON = "ATTENDANCE_REWARD";

    private final AttendanceRepository repository;
    private final EconomyService economyService;
    private final DatabaseManager databaseManager;
    private final Clock clock;

    /** 실제 현재 시각을 사용한다. */
    public AttendanceService(AttendanceRepository repository, EconomyService economyService,
                             DatabaseManager databaseManager) {
        this(repository, economyService, databaseManager, Clock.systemUTC());
    }

    /** 테스트에서 시각을 고정할 수 있도록 Clock을 받는다. 어떤 시간대의 Clock이든 한국 시간으로 바꿔 쓴다. */
    public AttendanceService(AttendanceRepository repository, EconomyService economyService,
                             DatabaseManager databaseManager, Clock clock) {
        this.repository = repository;
        this.economyService = economyService;
        this.databaseManager = databaseManager;
        this.clock = clock.withZone(SEOUL);
    }

    /**
     * 오늘(한국 시간) 출석을 시도하고, 새로 출석이 기록되었으면 보상을 지급한다.
     *
     * 출석 기록과 보상 지급은 하나의 트랜잭션이다. 둘 중 하나라도 실패하면 모두 취소되므로
     * "출석만 기록되거나 보상만 지급되는" 상태가 생기지 않는다.
     * 이미 출석한 날이면 보상은 지급되지 않는다.
     *
     * @return 새로 기록되었는지 여부, 기준 날짜, 누적 출석 횟수, 지급된 보상, 현재 잔액
     */
    public CheckInResult checkIn(long guildId, String guildName,
                                 long userId, String username, String displayName)
            throws SQLException {
        LocalDate today = LocalDate.now(clock);

        // 새로 출석이 기록된 경우에만 보상을 지급하고, 지급 직후의 잔액을 돌려준다.
        OptionalLong balanceAfterReward = databaseManager.executeInTransaction(connection -> {
            boolean recorded = repository.recordAttendance(
                    connection, guildId, guildName, userId, username, displayName, today);
            if (!recorded) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(economyService.credit(connection, guildId, userId,
                    ATTENDANCE_REWARD_AMOUNT, ATTENDANCE_REWARD_REASON));
        });

        long total = repository.countAttendance(guildId, userId);
        if (balanceAfterReward.isPresent()) {
            return new CheckInResult(true, today, total,
                    ATTENDANCE_REWARD_AMOUNT, balanceAfterReward.getAsLong());
        }
        return new CheckInResult(false, today, total, 0,
                economyService.getBalance(guildId, userId));
    }

    /** 이 서버에서 해당 사용자의 출석 요약. 기록이 없으면 비어 있다. */
    public Optional<AttendanceSummary> getSummary(long guildId, long userId) throws SQLException {
        return repository.findSummary(guildId, userId);
    }

    /**
     * 현재 연속 출석 일수(한국 시간 기준).
     *
     * - 오늘 출석했으면 오늘부터 거꾸로 이어진 날짜 수
     * - 오늘은 아직 출석 전이어도 어제 출석했다면 연속은 유지된다 (오늘 출석하면 이어진다)
     * - 마지막 출석이 그저께 이전이면 0
     */
    public int getCurrentStreak(long guildId, long userId) throws SQLException {
        List<LocalDate> datesDescending = repository.findAttendanceDatesDescending(guildId, userId);
        return calculateStreak(datesDescending, LocalDate.now(clock));
    }

    /** 최신순으로 정렬된 출석 날짜 목록에서 연속 일수를 계산한다. */
    private static int calculateStreak(List<LocalDate> datesDescending, LocalDate today) {
        if (datesDescending.isEmpty()) {
            return 0;
        }
        LocalDate latest = datesDescending.get(0);
        if (latest.isBefore(today.minusDays(1))) {
            return 0;
        }
        int streak = 0;
        LocalDate expected = latest;
        for (LocalDate date : datesDescending) {
            if (!date.equals(expected)) {
                break;
            }
            streak++;
            expected = expected.minusDays(1);
        }
        return streak;
    }

    /** 이 서버의 출석 랭킹을 최대 limit줄 반환한다. 동점자는 같은 순위이다. */
    public List<AttendanceRankEntry> getRanking(long guildId, int limit) throws SQLException {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit은 1 이상이어야 합니다: " + limit);
        }
        return repository.findRanking(guildId, limit);
    }
}
