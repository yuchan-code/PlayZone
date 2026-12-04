package com.playzone.service;

import com.playzone.model.Card;
import com.playzone.model.CardDuelHand;
import com.playzone.model.CardDuelOutcome;
import com.playzone.model.CardRank;
import com.playzone.model.CardSuit;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 카드, 덱, 점수 계산, 승패 판정을 검증한다. (Discord, DB 없이 순수 계산만 확인) */
class CardDeckTest {

    // ===== 카드와 덱 =====

    @Test
    void 덱에는_카드가_정확히_52장_있다() {
        assertEquals(52, CardDeck.ordered().remaining());
        assertEquals(52, CardDeck.shuffled(new Random(1)).remaining());
        assertEquals(52, CardDeck.FULL_DECK_SIZE);
    }

    @Test
    void 덱의_카드는_모두_서로_다르다() {
        Set<Card> unique = new HashSet<>(CardDeck.shuffled(new Random(2)).snapshot());

        assertEquals(52, unique.size());
    }

    @Test
    void 조커는_포함되지_않고_숫자와_문양_조합만_있다() {
        // 카드는 (숫자 13종 × 문양 4종)으로만 만들 수 있으므로 52장이 곧 조커 없는 한 벌이다.
        assertEquals(13, CardRank.values().length);
        assertEquals(4, CardSuit.values().length);
        for (Card card : CardDeck.ordered().snapshot()) {
            assertTrue(List.of(CardRank.values()).contains(card.rank()));
            assertTrue(List.of(CardSuit.values()).contains(card.suit()));
            assertFalse(card.display().toLowerCase().contains("joker"));
        }
    }

    @Test
    void 네_문양이_모두_13장씩_존재한다() {
        Map<CardSuit, Integer> counts = new EnumMap<>(CardSuit.class);
        for (Card card : CardDeck.ordered().snapshot()) {
            counts.merge(card.suit(), 1, Integer::sum);
        }

        assertEquals(4, counts.size());
        for (CardSuit suit : CardSuit.values()) {
            assertEquals(13, counts.get(suit), suit.displayName());
        }
    }

    @Test
    void 각_숫자는_네_문양으로_4장씩_존재한다() {
        Map<CardRank, Integer> counts = new EnumMap<>(CardRank.class);
        for (Card card : CardDeck.ordered().snapshot()) {
            counts.merge(card.rank(), 1, Integer::sum);
        }

        for (CardRank rank : CardRank.values()) {
            assertEquals(4, counts.get(rank), rank.label());
        }
    }

    @Test
    void 모든_숫자와_JQKA의_점수가_올바르다() {
        assertEquals(2, new Card(CardRank.TWO, CardSuit.SPADE).points());
        assertEquals(3, new Card(CardRank.THREE, CardSuit.SPADE).points());
        assertEquals(4, new Card(CardRank.FOUR, CardSuit.SPADE).points());
        assertEquals(5, new Card(CardRank.FIVE, CardSuit.SPADE).points());
        assertEquals(6, new Card(CardRank.SIX, CardSuit.SPADE).points());
        assertEquals(7, new Card(CardRank.SEVEN, CardSuit.SPADE).points());
        assertEquals(8, new Card(CardRank.EIGHT, CardSuit.SPADE).points());
        assertEquals(9, new Card(CardRank.NINE, CardSuit.SPADE).points());
        assertEquals(10, new Card(CardRank.TEN, CardSuit.SPADE).points());
        assertEquals(11, new Card(CardRank.JACK, CardSuit.SPADE).points());
        assertEquals(12, new Card(CardRank.QUEEN, CardSuit.SPADE).points());
        assertEquals(13, new Card(CardRank.KING, CardSuit.SPADE).points());
        assertEquals(14, new Card(CardRank.ACE, CardSuit.SPADE).points());
    }

    @Test
    void 문양은_점수에_영향을_주지_않는다() {
        for (CardRank rank : CardRank.values()) {
            for (CardSuit suit : CardSuit.values()) {
                assertEquals(rank.points(), new Card(rank, suit).points(), rank.label() + suit.code());
            }
        }
    }

    @Test
    void 하트와_다이아몬드는_빨간색_스페이드와_클로버는_검은색이다() {
        assertTrue(CardSuit.HEART.isRed());
        assertTrue(CardSuit.DIAMOND.isRed());
        assertFalse(CardSuit.SPADE.isRed());
        assertFalse(CardSuit.CLUB.isRed());
    }

    @Test
    void 카드_표시는_숫자와_문양으로_구분된다() {
        assertEquals("Q ♥️", new Card(CardRank.QUEEN, CardSuit.HEART).display());
        assertEquals("10 ♠️", new Card(CardRank.TEN, CardSuit.SPADE).display());
        assertEquals("A ♦️", new Card(CardRank.ACE, CardSuit.DIAMOND).display());
        assertEquals("J ♣️", new Card(CardRank.JACK, CardSuit.CLUB).display());
    }

    @Test
    void 카드_코드는_저장했다가_다시_같은_카드로_복원된다() {
        for (Card card : CardDeck.ordered().snapshot()) {
            assertEquals(card, Card.fromCode(card.code()), card.code());
        }
        assertEquals("QH", new Card(CardRank.QUEEN, CardSuit.HEART).code());
        assertEquals("10S", new Card(CardRank.TEN, CardSuit.SPADE).code());
    }

    @Test
    void 올바르지_않은_카드_코드는_거부된다() {
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode(null));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("Q"));
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("QX"));   // 없는 문양
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("1H"));   // 없는 숫자
        assertThrows(IllegalArgumentException.class, () -> Card.fromCode("QHH"));
    }

    // ===== 뽑기 =====

    @Test
    void 같은_덱에서_카드를_중복해서_뽑지_않는다() {
        CardDeck deck = CardDeck.shuffled(new Random(3));

        Set<Card> drawn = new HashSet<>();
        for (int i = 0; i < 52; i++) {
            assertTrue(drawn.add(deck.draw()), "중복된 카드가 뽑혔습니다: " + i);
        }

        assertEquals(52, drawn.size());
        assertEquals(0, deck.remaining());
    }

    @Test
    void 카드를_뽑으면_남은_카드가_줄어든다() {
        CardDeck deck = CardDeck.shuffled(new Random(4));

        deck.draw();
        deck.draw();

        assertEquals(50, deck.remaining());
    }

    @Test
    void 덱이_비면_더_뽑을_수_없다() {
        CardDeck deck = CardDeck.ordered();
        for (int i = 0; i < 52; i++) {
            deck.draw();
        }

        assertThrows(IllegalStateException.class, deck::draw);
    }

    @Test
    void 네_장을_뽑으면_모두_서로_다른_카드이다() {
        // 게임에서는 덱 하나에서 4장(사용자 2장, PlayZone 2장)을 뽑는다.
        for (int seed = 0; seed < 5_000; seed++) {
            CardDeck deck = CardDeck.shuffled(new Random(seed));
            Set<Card> four = new HashSet<>();
            for (int i = 0; i < 4; i++) {
                four.add(deck.draw());
            }
            assertEquals(4, four.size(), "seed " + seed);
        }
    }

    @Test
    void 섞으면_순서가_바뀌고_같은_시드는_같은_순서를_만든다() {
        List<Card> ordered = CardDeck.ordered().snapshot();
        List<Card> shuffledA = CardDeck.shuffled(new Random(10)).snapshot();
        List<Card> shuffledB = CardDeck.shuffled(new Random(10)).snapshot();
        List<Card> shuffledC = CardDeck.shuffled(new Random(11)).snapshot();

        assertNotEquals(ordered, shuffledA);
        assertEquals(shuffledA, shuffledB);
        assertNotEquals(shuffledA, shuffledC);
        assertEquals(new HashSet<>(ordered), new HashSet<>(shuffledA));   // 섞어도 같은 52장
    }

    @Test
    void 매번_새로_섞으면_첫_카드가_골고루_나온다() {
        Random random = new Random(77);
        Set<Card> firstCards = new HashSet<>();
        for (int i = 0; i < 3_000; i++) {
            firstCards.add(CardDeck.shuffled(random).draw());
        }

        // 3,000번이면 52장이 거의 다 한 번 이상 맨 위에 나온다.
        assertTrue(firstCards.size() >= 50, "서로 다른 첫 카드 수: " + firstCards.size());
    }

    @Test
    void 지정한_순서로_쌓은_덱은_그_순서대로_뽑힌다() {
        Card ace = new Card(CardRank.ACE, CardSuit.SPADE);
        Card two = new Card(CardRank.TWO, CardSuit.HEART);
        CardDeck deck = CardDeck.stacked(List.of(ace, two));

        assertEquals(ace, deck.draw());
        assertEquals(two, deck.draw());
        assertThrows(IllegalArgumentException.class, () -> CardDeck.stacked(List.of(ace, ace)));
    }

    // ===== 점수 합산과 승패 =====

    @Test
    void 두_장의_카드_합계가_올바르다() {
        CardDuelHand hand = new CardDuelHand(
                new Card(CardRank.QUEEN, CardSuit.HEART), new Card(CardRank.FOUR, CardSuit.SPADE));

        assertEquals(16, hand.score());   // 12 + 4
    }

    @Test
    void 에이스는_14점으로_계산된다() {
        CardDuelHand aceAndTwo = new CardDuelHand(
                new Card(CardRank.ACE, CardSuit.CLUB), new Card(CardRank.TWO, CardSuit.CLUB));
        CardDuelHand twoAces = new CardDuelHand(
                new Card(CardRank.ACE, CardSuit.CLUB), new Card(CardRank.ACE, CardSuit.HEART));

        assertEquals(16, aceAndTwo.score());
        assertEquals(28, twoAces.score());   // 가능한 최고점
    }

    @Test
    void 가능한_점수는_4점에서_28점_사이이다() {
        List<Card> all = CardDeck.ordered().snapshot();
        int min = Integer.MAX_VALUE;
        int max = 0;
        for (Card a : all) {
            for (Card b : all) {
                if (a.equals(b)) {
                    continue;
                }
                int score = new CardDuelHand(a, b).score();
                min = Math.min(min, score);
                max = Math.max(max, score);
            }
        }

        assertEquals(4, min);    // 2 + 2 (같은 숫자, 다른 문양)
        assertEquals(28, max);   // 14 + 14 (에이스 두 장)
    }

    @Test
    void 같은_숫자라면_문양이_달라도_점수는_같다() {
        CardDuelHand hearts = new CardDuelHand(
                new Card(CardRank.KING, CardSuit.HEART), new Card(CardRank.NINE, CardSuit.HEART));
        CardDuelHand spades = new CardDuelHand(
                new Card(CardRank.KING, CardSuit.SPADE), new Card(CardRank.NINE, CardSuit.SPADE));
        CardDuelHand mixed = new CardDuelHand(
                new Card(CardRank.NINE, CardSuit.CLUB), new Card(CardRank.KING, CardSuit.DIAMOND));

        assertEquals(hearts.score(), spades.score());
        assertEquals(hearts.score(), mixed.score());
        assertEquals(CardDuelOutcome.DRAW, CardDuelOutcome.decide(hearts.score(), spades.score()));
    }

    @Test
    void 사용자_점수가_더_높으면_사용자_승리이다() {
        assertEquals(CardDuelOutcome.USER_WIN, CardDuelOutcome.decide(21, 16));
        assertEquals(CardDuelOutcome.USER_WIN, CardDuelOutcome.decide(5, 4));
    }

    @Test
    void PlayZone_점수가_더_높으면_PlayZone_승리이다() {
        assertEquals(CardDuelOutcome.PLAYZONE_WIN, CardDuelOutcome.decide(16, 21));
        assertEquals(CardDuelOutcome.PLAYZONE_WIN, CardDuelOutcome.decide(4, 5));
    }

    @Test
    void 점수가_같으면_무승부이다() {
        assertEquals(CardDuelOutcome.DRAW, CardDuelOutcome.decide(16, 16));
        assertEquals(CardDuelOutcome.DRAW, CardDuelOutcome.decide(28, 28));
    }

    @Test
    void 두_장_합계가_같으면_구성이_달라도_무승부이다() {
        // 12 + 4 = 16 vs 8 + 8 = 16
        CardDuelHand a = new CardDuelHand(
                new Card(CardRank.QUEEN, CardSuit.HEART), new Card(CardRank.FOUR, CardSuit.SPADE));
        CardDuelHand b = new CardDuelHand(
                new Card(CardRank.EIGHT, CardSuit.CLUB), new Card(CardRank.EIGHT, CardSuit.DIAMOND));

        assertEquals(CardDuelOutcome.DRAW, CardDuelOutcome.decide(a.score(), b.score()));
    }

    @Test
    void 승패_판정은_모든_두_장_조합에서_점수_비교와_일치한다() {
        Random random = new Random(5);
        int user = 0;
        int playzone = 0;
        int draw = 0;
        for (int i = 0; i < 20_000; i++) {
            CardDeck deck = CardDeck.shuffled(random);
            CardDuelHand u = new CardDuelHand(deck.draw(), deck.draw());
            CardDuelHand p = new CardDuelHand(deck.draw(), deck.draw());

            CardDuelOutcome outcome = CardDuelOutcome.decide(u.score(), p.score());
            if (u.score() > p.score()) {
                assertEquals(CardDuelOutcome.USER_WIN, outcome);
                user++;
            } else if (u.score() < p.score()) {
                assertEquals(CardDuelOutcome.PLAYZONE_WIN, outcome);
                playzone++;
            } else {
                assertEquals(CardDuelOutcome.DRAW, outcome);
                draw++;
            }
        }
        // 공정한 게임이므로 사용자와 PlayZone의 승수는 비슷해야 한다. (통계적으로 매우 넉넉한 범위)
        double diff = Math.abs(user - playzone) / (double) (user + playzone);
        assertTrue(diff < 0.05, "사용자 " + user + " / PlayZone " + playzone + " / 무승부 " + draw);
        assertTrue(draw > 0);
    }
}
