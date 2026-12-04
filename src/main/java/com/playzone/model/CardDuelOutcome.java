package com.playzone.model;

/**
 * 카드 대결의 결과. name()은 DB의 card_duel_games.outcome 값과 같다.
 */
public enum CardDuelOutcome {

    /** 사용자의 점수가 더 높다 */
    USER_WIN,

    /** PlayZone의 점수가 더 높다 */
    PLAYZONE_WIN,

    /** 두 점수가 같다 */
    DRAW;

    /** 두 점수를 비교해 결과를 정한다. 같은 점수는 무승부이다. */
    public static CardDuelOutcome decide(int userScore, int playzoneScore) {
        if (userScore > playzoneScore) {
            return USER_WIN;
        }
        if (userScore < playzoneScore) {
            return PLAYZONE_WIN;
        }
        return DRAW;
    }
}
