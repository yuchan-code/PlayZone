package com.playzone;

import com.playzone.model.Card;
import com.playzone.service.CardDeck;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 21점 카드게임 테스트용 덱 도우미 */
public final class Card21TestSupport {

    private Card21TestSupport() {
    }

    /**
     * 지정한 카드가 먼저 나오고, 그 뒤에 나머지 카드가 정해진 순서로 이어지는 52장 덱.
     * 뽑는 순서: 플레이어 1, 딜러 1, 플레이어 2, 딜러 2, 그 다음부터 추가 카드.
     */
    public static CardDeck deck(String... codes) {
        List<Card> first = Arrays.stream(codes).map(Card::fromCode).toList();
        List<Card> all = new ArrayList<>(first);
        for (Card card : CardDeck.ordered().snapshot()) {
            if (!first.contains(card)) {
                all.add(card);
            }
        }
        return CardDeck.stacked(all);
    }
}
