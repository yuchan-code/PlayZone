package com.playzone.model;

/**
 * 한 사용자의 한 서버 내 카드 대결 전적.
 *
 * 승률은 저장하지 않고 승수와 총 게임 수로 계산한다. (무승부도 총 게임 수에 포함된다)
 *
 * @param totalGames       총 게임 횟수
 * @param wins             승리 횟수
 * @param losses           패배 횟수
 * @param draws            무승부 횟수
 * @param currentWinStreak 현재 연승. 패배하거나 비기면 0으로 돌아간다.
 * @param maxWinStreak     최대 연승 기록
 */
public record CardDuelRecord(long totalGames, long wins, long losses, long draws,
                             long currentWinStreak, long maxWinStreak) {

    /** 전적이 전혀 없는 상태 */
    public static CardDuelRecord empty() {
        return new CardDuelRecord(0, 0, 0, 0, 0, 0);
    }

    /** 승률(%). 게임 기록이 없으면 0 */
    public double winRatePercent() {
        return totalGames == 0 ? 0.0 : wins * 100.0 / totalGames;
    }
}
