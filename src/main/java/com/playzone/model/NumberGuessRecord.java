package com.playzone.model;

import java.util.List;

/**
 * 서버별, 사용자별 숫자 맞추기 전적. 승률은 저장하지 않고 계산한다.
 *
 * @param successByAttempt n번째(1~5)에 맞힌 횟수. 크기는 항상 5
 * @param netProfit        누적 순손익(원)
 */
public record NumberGuessRecord(long totalGames, long successes, long failures,
                                List<Long> successByAttempt, long netProfit,
                                long currentStreak, long maxStreak) {

    public NumberGuessRecord {
        successByAttempt = List.copyOf(successByAttempt);
    }

    /** 기록이 없는 사용자의 전적 */
    public static NumberGuessRecord empty() {
        return new NumberGuessRecord(0, 0, 0, List.of(0L, 0L, 0L, 0L, 0L), 0, 0, 0);
    }

    /** 승률(%) = 성공 ÷ 총 게임. 게임이 없으면 0 */
    public double winRatePercent() {
        return totalGames == 0 ? 0 : successes * 100.0 / totalGames;
    }
}
