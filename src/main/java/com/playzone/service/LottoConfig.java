package com.playzone.service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 주간 로또의 규칙 값. 회차를 만들 때 가격, 번호 범위, 개수, 한도, 상금표가 회차별로 DB에 저장되므로
 * 나중에 이 값을 바꿔도 이미 만들어진 회차에는 영향이 없다.
 *
 * 등수: 1등 = pickCount개 일치, 2등 = pickCount-1개, ... 5등 = pickCount-4개. 그보다 적으면 꽝.
 * 1등은 고정 상금을 당첨자 수로 균등 분할(내림)하고, 2~5등은 인원과 무관한 고정액이다.
 *
 * @param prizes 1등~5등 상금(원). 크기는 항상 5
 */
public record LottoConfig(long ticketPrice, int minNumber, int maxNumber, int pickCount, int maxTicketsPerUser,
                          List<Long> prizes) {

    /** 등수 개수 */
    public static final int RANKS = 5;

    /** 기본 규칙: 1~20 중 6개, 장당 10,000원, 1인 10장, 상금 77,770,000 / 1,500,000 / 70,000 / 5,000 / 1,000 */
    public static final LottoConfig DEFAULT = new LottoConfig(10_000, 1, 20, 6, 10,
            List.of(77_770_000L, 1_500_000L, 70_000L, 5_000L, 1_000L));

    /** 추첨 요일과 시각(한국 시간). 구매는 추첨 SALES_CLOSE_BEFORE 전에 마감한다. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    public static final DayOfWeek DRAW_DAY = DayOfWeek.SUNDAY;
    public static final LocalTime DRAW_TIME = LocalTime.of(21, 0);
    public static final Duration SALES_CLOSE_BEFORE = Duration.ofMinutes(10);

    public LottoConfig {
        prizes = List.copyOf(prizes);
        if (ticketPrice <= 0 || minNumber < 0 || maxNumber <= minNumber || pickCount < RANKS
                || pickCount > maxNumber - minNumber + 1 || maxTicketsPerUser <= 0 || prizes.size() != RANKS) {
            throw new IllegalArgumentException("올바르지 않은 로또 규칙입니다.");
        }
    }

    /** n등(1~5)의 상금 */
    public long prize(int rank) {
        return prizes.get(rank - 1);
    }

    /** n등에 필요한 일치 개수 */
    public int matchesFor(int rank) {
        return pickCount - (rank - 1);
    }

    /** 일치 개수로 등수를 정한다. 꽝이면 0 */
    public int rankFor(int matches) {
        int rank = pickCount - matches + 1;
        return rank >= 1 && rank <= RANKS ? rank : 0;
    }

    /**
     * 티켓 한 장이 정확히 matches개 일치할 확률.
     *
     * @param bonus 보너스 번호가 있으면 true (티켓 번호가 pickCount+1개인 것과 같다)
     */
    public double probabilityOfMatches(int matches, boolean bonus) {
        int total = maxNumber - minNumber + 1;
        int mine = pickCount + (bonus ? 1 : 0);
        if (matches < 0 || matches > Math.min(mine, pickCount) || pickCount - matches > total - mine) {
            return 0;
        }
        return combinations(mine, matches) * combinations(total - mine, pickCount - matches)
                / combinations(total, pickCount);
    }

    /** rank등 이상(1등~rank등)에 당첨될 확률 */
    public double probabilityAtLeastRank(int rank, boolean bonus) {
        double sum = 0;
        for (int r = 1; r <= rank; r++) {
            sum += probabilityOfMatches(matchesFor(r), bonus);
        }
        return sum;
    }

    /** 장당 기대 당첨금(1등 분할은 없다고 본 값) */
    public double expectedPayout(boolean bonus) {
        double sum = 0;
        for (int rank = 1; rank <= RANKS; rank++) {
            sum += probabilityOfMatches(matchesFor(rank), bonus) * prize(rank);
        }
        return sum;
    }

    private static double combinations(int n, int k) {
        if (k < 0 || k > n) {
            return 0;
        }
        double result = 1;
        for (int i = 1; i <= k; i++) {
            result = result * (n - k + i) / i;
        }
        return result;
    }
}
