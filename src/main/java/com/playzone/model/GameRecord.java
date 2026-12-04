package com.playzone.model;

/**
 * 게임 하나(또는 여러 게임을 합친) 순수 승패 전적. 베팅 금액이나 잔액은 들어 있지 않다.
 *
 * 승률은 저장하지 않고 승수와 총 게임 수로 계산한다. (무승부도 총 게임 수에 포함된다)
 */
public record GameRecord(long totalGames, long wins, long losses, long draws) {

    /** 전적이 전혀 없는 상태 */
    public static GameRecord empty() {
        return new GameRecord(0, 0, 0, 0);
    }

    public static GameRecord of(HorseRaceRecord record) {
        return new GameRecord(record.totalRaces(), record.wins(), record.losses(), 0);
    }

    public static GameRecord of(CardDuelRecord record) {
        return new GameRecord(record.totalGames(), record.wins(), record.losses(), record.draws());
    }

    /** 숫자 맞추기: 성공 = 승리, 실패 = 패배 (무승부 없음) */
    public static GameRecord of(NumberGuessRecord record) {
        return new GameRecord(record.totalGames(), record.successes(), record.failures(), 0);
    }

    public static GameRecord of(Card21Record record) {
        return new GameRecord(record.totalGames(), record.wins(), record.losses(), record.draws());
    }

    /** 두 전적을 합친다. */
    public GameRecord plus(GameRecord other) {
        return new GameRecord(totalGames + other.totalGames, wins + other.wins,
                losses + other.losses, draws + other.draws);
    }

    public boolean isEmpty() {
        return totalGames == 0;
    }

    /** 승률(%). 기록이 없으면 0 */
    public double winRatePercent() {
        return totalGames == 0 ? 0.0 : wins * 100.0 / totalGames;
    }
}
