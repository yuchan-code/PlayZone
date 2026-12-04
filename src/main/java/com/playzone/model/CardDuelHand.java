package com.playzone.model;

/**
 * 한 참가자가 받은 두 장의 카드.
 *
 * @param first  첫 번째 카드 (처음부터 공개된다)
 * @param second 두 번째 카드 (결과를 확인할 때 공개된다)
 */
public record CardDuelHand(Card first, Card second) {

    /** 두 장의 카드 점수 합계. 문양은 점수에 영향을 주지 않는다. */
    public int score() {
        return first.points() + second.points();
    }
}
