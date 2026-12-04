package com.playzone.model;

/**
 * 경마 랭킹의 한 줄.
 *
 * @param rank       순위 (승수와 승률이 모두 같으면 같은 순위)
 * @param userId     Discord 사용자 ID
 * @param name       표시 이름
 * @param totalRaces 총 경주 횟수
 * @param wins       승리 횟수
 * @param losses     패배 횟수
 */
public record HorseRaceRankEntry(int rank, long userId, String name,
                                 long totalRaces, long wins, long losses) {

    /** 승률(%) */
    public double winRatePercent() {
        return totalRaces == 0 ? 0.0 : wins * 100.0 / totalRaces;
    }
}
