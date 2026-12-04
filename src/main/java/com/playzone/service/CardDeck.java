package com.playzone.service;

import com.playzone.model.Card;
import com.playzone.model.CardRank;
import com.playzone.model.CardSuit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * 트럼프 카드 한 벌(52장, 조커 제외)과 카드를 뽑는 동작을 관리하는 클래스.
 *
 * Discord와 DB를 전혀 모르는 순수 Java 로직이다.
 * 카드를 뽑으면 덱에서 빠지므로, 같은 덱에서는 같은 카드가 두 번 나오지 않는다.
 */
public final class CardDeck {

    /** 한 벌의 카드 수 */
    public static final int FULL_DECK_SIZE = 52;

    private final Deque<Card> cards;

    private CardDeck(List<Card> cards) {
        this.cards = new ArrayDeque<>(cards);
    }

    /** 4개 문양 × 13개 숫자 = 52장을 정해진 순서로 만든 새 덱 (섞지 않음) */
    public static CardDeck ordered() {
        return new CardDeck(allCards());
    }

    /** 52장을 새로 만들고 섞은 덱. 매 경기마다 새로 호출해야 한다. */
    public static CardDeck shuffled(RandomGenerator random) {
        List<Card> cards = allCards();
        Collections.shuffle(cards, random);
        return new CardDeck(cards);
    }

    /**
     * 지정한 순서대로 카드를 뽑게 되는 덱. 테스트나 재현에서 원하는 카드를 배분할 때 쓴다.
     * 목록의 첫 카드가 가장 먼저 뽑힌다. 같은 카드가 두 번 들어 있으면 예외를 던진다.
     */
    public static CardDeck stacked(List<Card> cardsInDrawOrder) {
        if (cardsInDrawOrder.stream().distinct().count() != cardsInDrawOrder.size()) {
            throw new IllegalArgumentException("같은 카드가 두 번 들어 있습니다.");
        }
        return new CardDeck(cardsInDrawOrder);
    }

    /** 맨 위의 카드 한 장을 뽑는다. 뽑힌 카드는 덱에서 사라진다. */
    public Card draw() {
        Card card = cards.pollFirst();
        if (card == null) {
            throw new IllegalStateException("덱에 남은 카드가 없습니다.");
        }
        return card;
    }

    /** 덱에 남은 카드 수 */
    public int remaining() {
        return cards.size();
    }

    /** 덱에 남은 카드를 뽑는 순서대로 담은 복사본 */
    public List<Card> snapshot() {
        return List.copyOf(cards);
    }

    private static List<Card> allCards() {
        List<Card> cards = new ArrayList<>(FULL_DECK_SIZE);
        for (CardSuit suit : CardSuit.values()) {
            for (CardRank rank : CardRank.values()) {
                cards.add(new Card(rank, suit));
            }
        }
        return cards;
    }
}
