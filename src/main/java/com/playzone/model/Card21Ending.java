package com.playzone.model;

/** 21점 카드게임이 끝난 이유와 그에 따른 승패 */
public enum Card21Ending {

    PLAYER_BUST(Card21Outcome.DEALER_WIN, "21점을 넘어서 패배했습니다."),
    DEALER_BUST(Card21Outcome.PLAYER_WIN, "딜러가 21점을 넘었습니다."),
    PLAYER_NATURAL(Card21Outcome.PLAYER_WIN, "처음 두 장으로 21점을 완성했습니다!"),
    DEALER_NATURAL(Card21Outcome.DEALER_WIN, "딜러가 처음 두 장으로 21점을 완성했습니다."),
    BOTH_NATURAL(Card21Outcome.DRAW, "둘 다 처음 두 장으로 21점을 완성했습니다."),
    PLAYER_CLOSER(Card21Outcome.PLAYER_WIN, "딜러보다 21점에 더 가깝습니다."),
    DEALER_CLOSER(Card21Outcome.DEALER_WIN, "딜러가 21점에 더 가깝습니다."),
    SAME_SCORE(Card21Outcome.DRAW, "점수가 같습니다.");

    private final Card21Outcome outcome;
    private final String reason;

    Card21Ending(Card21Outcome outcome, String reason) {
        this.outcome = outcome;
        this.reason = reason;
    }

    public Card21Outcome outcome() {
        return outcome;
    }

    /** 결과 화면에 보여줄 이유 */
    public String reason() {
        return reason;
    }
}
