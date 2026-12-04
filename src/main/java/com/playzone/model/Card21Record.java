package com.playzone.model;

/**
 * 한 사용자의 한 서버 내 21점 카드게임 전적. 승률은 저장하지 않고 계산한다. (무승부도 총 게임 수에 포함)
 */
public record Card21Record(long totalGames, long wins, long losses, long draws) {

    /** 전적이 전혀 없는 상태 */
    public static Card21Record empty() {
        return new Card21Record(0, 0, 0, 0);
    }

    /** 승률(%). 게임 기록이 없으면 0 */
    public double winRatePercent() {
        return totalGames == 0 ? 0.0 : wins * 100.0 / totalGames;
    }
}
