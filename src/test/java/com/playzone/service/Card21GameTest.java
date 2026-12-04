package com.playzone.service;

import com.playzone.model.Card;
import com.playzone.model.Card21Ending;
import com.playzone.model.Card21Hand;
import com.playzone.model.RacePlayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static com.playzone.Card21TestSupport.deck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 21점 카드게임의 점수 계산과 승패 규칙을 검증한다. (Discord, DB 없이 계산만 확인) */
class Card21GameTest {

    private static final RacePlayer PLAYER = new RacePlayer(1L, "player", "플레이어");

    private static Card21Game game(CardDeck deck) {
        return new Card21Game(1, 10L, "서버", PLAYER, deck, 0);
    }

    private static Card21Hand hand(String... codes) {
        Card21Hand hand = Card21Hand.empty();
        for (String code : codes) {
            hand = hand.with(Card.fromCode(code));
        }
        return hand;
    }

    // ===== 점수 계산 =====

    @Test
    void 숫자는_그대로_JQK는_10점이다() {
        assertEquals(17, hand("7S", "KH").score());
        assertEquals(20, hand("JS", "QD").score());
        assertEquals(19, hand("2C", "7D", "10H").score());
    }

    @Test
    void A는_21점을_넘지_않으면_11점이고_넘으면_1점이다() {
        assertEquals(21, hand("AS", "KH").score());
        assertEquals(17, hand("AS", "6H").score());
        assertEquals(13, hand("AS", "6H", "6D").score());
        assertEquals(12, hand("AS", "AH").score());
        assertEquals(21, hand("AS", "AH", "9D").score());
        assertEquals(14, hand("AS", "AH", "AD", "AC").score());
    }

    @Test
    void 처음_두_장의_21점만_21점_완성이다() {
        assertTrue(hand("AS", "QH").isNatural());
        assertFalse(hand("7S", "7H", "7D").isNatural());
        assertTrue(hand("KS", "QH", "2D").isBust());
    }

    // ===== 진행 =====

    @Test
    void 처음에는_두_장씩_받고_플레이어_차례이다() {
        Card21Game.View view = game(deck("10S", "9H", "5D", "7C")).view();

        assertEquals(2, view.player().size());
        assertEquals(2, view.dealer().size());
        assertEquals(Card21Game.Status.PLAYER_TURN, view.status());
        assertEquals(15, view.player().score());
    }

    @Test
    void 카드를_더_받아_21점을_넘으면_즉시_패배하고_딜러는_카드를_받지_않는다() {
        Card21Game game = game(deck("10S", "9H", "5D", "7C", "KD"));

        assertEquals(Card21Game.Action.FINISHED, game.hit());
        Card21Game.View view = game.view();
        assertEquals(Card21Ending.PLAYER_BUST, view.ending());
        assertEquals(2, view.dealer().size());
    }

    @Test
    void 플레이어가_21점에_도달하면_자동으로_멈춘다() {
        // 플레이어 10+5+6 = 21, 딜러 9+7 = 16 → 다음 카드 2 → 18
        Card21Game game = game(deck("10S", "9H", "5D", "7C", "6D", "2S"));

        assertEquals(Card21Game.Action.FINISHED, game.hit());
        Card21Game.View view = game.view();
        assertEquals(21, view.player().score());
        assertEquals(18, view.dealer().score());
        assertEquals(Card21Ending.PLAYER_CLOSER, view.ending());
    }

    @Test
    void 딜러는_16점_이하면_받고_17점_이상이면_멈춘다() {
        // 딜러 9+7 = 16 → 2 → 18에서 멈춤
        Card21Game game = game(deck("10S", "9H", "8D", "7C", "2S", "3S"));
        game.stand();
        assertEquals(3, game.view().dealer().size());
        assertEquals(18, game.view().dealer().score());
    }

    @Test
    void 딜러는_A와_6으로_만든_17점에서도_멈춘다() {
        Card21Game game = game(deck("10S", "AH", "8D", "6C", "2S"));
        game.stand();

        Card21Game.View view = game.view();
        assertEquals(2, view.dealer().size());
        assertEquals(17, view.dealer().score());
        assertEquals(Card21Ending.PLAYER_CLOSER, view.ending());   // 18 vs 17
    }

    @Test
    void 딜러가_21점을_넘으면_플레이어가_이긴다() {
        // 딜러 10+6 = 16 → K → 26
        Card21Game game = game(deck("10S", "10H", "2D", "6C", "KD"));
        game.stand();
        assertEquals(Card21Ending.DEALER_BUST, game.view().ending());
    }

    @Test
    void 점수가_더_높은_쪽이_이기고_같으면_무승부이다() {
        Card21Game lose = game(deck("10S", "10H", "7D", "9C"));   // 17 vs 19
        lose.stand();
        assertEquals(Card21Ending.DEALER_CLOSER, lose.view().ending());

        Card21Game draw = game(deck("10S", "10H", "8D", "8C"));   // 18 vs 18
        draw.stand();
        assertEquals(Card21Ending.SAME_SCORE, draw.view().ending());
    }

    @Test
    void 처음_두_장으로_21점이면_바로_승리한다() {
        Card21Game.View view = game(deck("AS", "9H", "KD", "7C")).view();

        assertTrue(view.finished());
        assertEquals(Card21Ending.PLAYER_NATURAL, view.ending());
        assertEquals(2, view.dealer().size());
    }

    @Test
    void 둘_다_처음_두_장으로_21점이면_무승부이다() {
        Card21Game.View view = game(deck("AS", "AH", "KD", "QC")).view();
        assertEquals(Card21Ending.BOTH_NATURAL, view.ending());
    }

    @Test
    void 딜러의_21점_완성은_카드를_더_받아_만든_21점보다_우선한다() {
        // 플레이어 5+6+10 = 21 (세 장), 딜러 A+K = 21점 완성
        Card21Game game = game(deck("5S", "AH", "6D", "KC", "10D"));
        game.hit();
        assertEquals(Card21Ending.DEALER_NATURAL, game.view().ending());
    }

    @Test
    void 딜러가_카드를_더_받아_만든_21점과는_무승부이다() {
        // 플레이어 10+5+6 = 21, 딜러 10+6 = 16 → 5 → 21
        Card21Game game = game(deck("10S", "10H", "5D", "6C", "6D", "5S"));
        game.hit();
        assertEquals(21, game.view().dealer().score());
        assertEquals(Card21Ending.SAME_SCORE, game.view().ending());
    }

    @Test
    void 끝난_게임의_버튼은_아무_것도_바꾸지_않는다() {
        Card21Game game = game(deck("10S", "10H", "8D", "9C"));
        assertEquals(Card21Game.Action.FINISHED, game.stand());
        Card21Game.View before = game.view();

        assertEquals(Card21Game.Action.IGNORED, game.stand());
        assertEquals(Card21Game.Action.IGNORED, game.hit());
        assertEquals(Card21Game.Action.IGNORED, game.timeOut());
        assertEquals(before, game.view());
    }

    @Test
    void 응답이_없으면_멈추기와_같이_처리하고_표시한다() {
        Card21Game game = game(deck("10S", "10H", "9D", "8C"));
        assertEquals(Card21Game.Action.FINISHED, game.timeOut());
        assertTrue(game.view().timedOut());
        assertEquals(Card21Ending.PLAYER_CLOSER, game.view().ending());
    }

    @Test
    void 한_게임에서_같은_카드가_두_번_나오지_않는다() {
        Random random = new Random(7);
        for (int i = 0; i < 2_000; i++) {
            Card21Game game = game(CardDeck.shuffled(random));
            while (game.hit() == Card21Game.Action.CONTINUE) {
                // 끝날 때까지 받는다.
            }
            Card21Game.View view = game.view();
            List<Card> all = new ArrayList<>(view.player().cards());
            all.addAll(view.dealer().cards());
            Set<Card> distinct = new HashSet<>(all);
            assertEquals(all.size(), distinct.size());
            assertTrue(view.finished());
        }
    }
}
