package com.playzone.model;

/**
 * 한 사용자의 한 서버 내 경마 전적.
 *
 * 승률은 저장하지 않고 승수와 총 경주 횟수로 계산한다. (저장하면 값이 어긋날 수 있다)
 *
 * @param totalRaces 총 경주 횟수
 * @param wins       승리 횟수
 * @param losses     패배 횟수
 */
public record HorseRaceRecord(long totalRaces, long wins, long losses) {

    /** 전적이 전혀 없는 상태 */
    public static HorseRaceRecord empty() {
        return new HorseRaceRecord(0, 0, 0);
    }

    /** 두 전적을 합친다. (유형별 전적을 합쳐서 총 전적을 만들 때 사용) */
    public HorseRaceRecord plus(HorseRaceRecord other) {
        return new HorseRaceRecord(totalRaces + other.totalRaces, wins + other.wins,
                losses + other.losses);
    }

    /** 승률(%). 경주 기록이 없으면 0 */
    public double winRatePercent() {
        return totalRaces == 0 ? 0.0 : wins * 100.0 / totalRaces;
    }
}
