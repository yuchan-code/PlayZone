package com.playzone.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 21점 카드게임에서 한 사람이 가진 카드들. 카드를 받으면 새 객체를 만든다. (변경 불가)
 *
 * 점수 계산
 * - 2~10은 숫자 그대로, J/Q/K는 10점이다.
 * - A는 1점 또는 11점이며, 21점을 넘지 않는 범위에서 더 큰 쪽으로 계산한다.
 *
 * @param cards 받은 순서대로의 카드
 */
public record Card21Hand(List<Card> cards) {

    /** 목표 점수 */
    public static final int TARGET = 21;

    public Card21Hand {
        cards = List.copyOf(cards);
    }

    /** 카드가 없는 빈 손 */
    public static Card21Hand empty() {
        return new Card21Hand(List.of());
    }

    /** 카드 한 장을 더한 새 손 */
    public Card21Hand with(Card card) {
        List<Card> next = new ArrayList<>(cards);
        next.add(card);
        return new Card21Hand(next);
    }

    /** 카드 한 장의 기본 점수. A는 1점으로 센다. (11점 여부는 score()가 정한다) */
    public static int baseValue(Card card) {
        return switch (card.rank()) {
            case ACE -> 1;
            case JACK, QUEEN, KING -> 10;
            default -> card.rank().points();
        };
    }

    /** 현재 점수. A 하나를 11점으로 쳐도 21점을 넘지 않으면 11점으로 계산한다. */
    public int score() {
        int total = 0;
        boolean hasAce = false;
        for (Card card : cards) {
            total += baseValue(card);
            hasAce |= card.rank() == CardRank.ACE;
        }
        return hasAce && total + 10 <= TARGET ? total + 10 : total;
    }

    /** 21점을 넘었는지 */
    public boolean isBust() {
        return score() > TARGET;
    }

    /** 처음 받은 두 장으로 21점을 만들었는지 ("21점 완성") */
    public boolean isNatural() {
        return cards.size() == 2 && score() == TARGET;
    }

    /** 카드 수 */
    public int size() {
        return cards.size();
    }
}
