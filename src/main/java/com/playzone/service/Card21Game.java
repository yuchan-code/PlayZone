package com.playzone.service;

import com.playzone.model.Card21Ending;
import com.playzone.model.Card21Hand;
import com.playzone.model.RacePlayer;

/**
 * 21점 카드게임 한 판의 진행 상태. Discord와 DB를 모르는 순수 Java 로직이다.
 *
 * 규칙
 * - 플레이어, 딜러, 플레이어, 딜러 순서로 두 장씩 받는다. 딜러의 두 번째 카드는 플레이어 차례 동안 숨긴다.
 * - 플레이어가 처음 두 장으로 21점이면 바로 끝난다. (딜러도 21점 완성이면 무승부)
 * - 카드를 더 받아 21점을 넘으면 즉시 패배, 21점이 되면 자동으로 멈춘다.
 * - 플레이어가 멈추면 딜러는 16점 이하일 때 카드를 받고 17점 이상이면 멈춘다. (A+6 같은 17점도 멈춤)
 * - 처음 두 장으로 만든 21점은 카드를 더 받아 만든 21점보다 우선한다.
 *
 * 안전장치
 * - 모든 동작은 synchronized이고, 게임은 PLAYER_TURN에서 FINISHED로 한 번만 바뀐다.
 *   그 한 번을 일으킨 호출만 {@link Action#FINISHED}를 받으므로 전적은 한 번만 기록된다.
 * - 끝난 게임에 대한 동작은 아무 것도 바꾸지 않고 {@link Action#IGNORED}를 돌려준다.
 */
public final class Card21Game {

    /** 딜러가 이 점수 이상이면 반드시 멈춘다. */
    public static final int DEALER_STAND = 17;

    /** 게임 상태 */
    public enum Status {

        /** 플레이어가 카드를 더 받을지 고르는 중 */
        PLAYER_TURN,

        /** 승패가 정해졌다 */
        FINISHED
    }

    /** 동작의 결과 */
    public enum Action {

        /** 카드를 받았고 아직 플레이어 차례이다 */
        CONTINUE,

        /** 이 호출로 게임이 끝났다 (전적은 이 호출에서만 기록한다) */
        FINISHED,

        /** 이미 끝난 게임이라 아무 것도 바뀌지 않았다 (중복 클릭 등) */
        IGNORED
    }

    /**
     * 화면을 그리기 위한 한 순간의 상태 (변경 불가).
     *
     * @param ending    끝났으면 끝난 이유, 진행 중이면 null
     * @param timedOut  응답이 없어 자동으로 멈춘 게임이면 true
     * @param betAmount 베팅 금액. 0이면 무료 게임
     */
    public record View(long gameId, long guildId, long userId, Card21Hand player, Card21Hand dealer,
                       Status status, Card21Ending ending, boolean timedOut, long betAmount) {

        public boolean finished() {
            return status == Status.FINISHED;
        }
    }

    private final long id;
    private final long guildId;
    private final String guildName;
    private final RacePlayer player;
    private final long startedAtMillis;
    private final CardDeck deck;
    private final long betId;
    private final long betAmount;

    private Card21Hand playerHand = Card21Hand.empty();
    private Card21Hand dealerHand = Card21Hand.empty();
    private Status status = Status.PLAYER_TURN;
    private Card21Ending ending;
    private boolean timedOut;

    /** 베팅 없는 무료 게임 */
    public Card21Game(long id, long guildId, String guildName, RacePlayer player, CardDeck deck,
                      long startedAtMillis) {
        this(id, guildId, guildName, player, deck, startedAtMillis, 0, 0);
    }

    /**
     * 새 덱으로 카드를 두 장씩 나눠준다. 플레이어가 21점 완성이면 바로 끝난 상태가 된다.
     *
     * @param betId     베팅 번호 (card21_bets.id). 무료 게임이면 0
     * @param betAmount 베팅 금액. 무료 게임이면 0
     */
    public Card21Game(long id, long guildId, String guildName, RacePlayer player, CardDeck deck,
                      long startedAtMillis, long betId, long betAmount) {
        this.id = id;
        this.betId = betId;
        this.betAmount = betAmount;
        this.guildId = guildId;
        this.guildName = guildName;
        this.player = player;
        this.deck = deck;
        this.startedAtMillis = startedAtMillis;

        playerHand = playerHand.with(deck.draw());
        dealerHand = dealerHand.with(deck.draw());
        playerHand = playerHand.with(deck.draw());
        dealerHand = dealerHand.with(deck.draw());

        if (playerHand.isNatural()) {
            finish(dealerHand.isNatural() ? Card21Ending.BOTH_NATURAL : Card21Ending.PLAYER_NATURAL);
        }
    }

    /** [카드 더 받기] 21점을 넘으면 패배, 21점이면 자동으로 멈춘다. */
    public synchronized Action hit() {
        if (status != Status.PLAYER_TURN) {
            return Action.IGNORED;
        }
        playerHand = playerHand.with(deck.draw());
        if (playerHand.isBust()) {
            finish(Card21Ending.PLAYER_BUST);
            return Action.FINISHED;
        }
        if (playerHand.score() == Card21Hand.TARGET) {
            dealerPlaysAndFinish();
            return Action.FINISHED;
        }
        return Action.CONTINUE;
    }

    /** [여기서 멈추기] 딜러가 규칙대로 카드를 받은 뒤 승패를 정한다. */
    public synchronized Action stand() {
        if (status != Status.PLAYER_TURN) {
            return Action.IGNORED;
        }
        dealerPlaysAndFinish();
        return Action.FINISHED;
    }

    /** 응답이 없을 때: 멈추기를 누른 것과 똑같이 처리하고 자동 처리였음을 표시한다. */
    public synchronized Action timeOut() {
        if (status != Status.PLAYER_TURN) {
            return Action.IGNORED;
        }
        timedOut = true;
        dealerPlaysAndFinish();
        return Action.FINISHED;
    }

    private void dealerPlaysAndFinish() {
        // 딜러의 21점 완성은 처음 두 장으로만 판단한다. (추가로 받기 전에 확인)
        boolean dealerNatural = dealerHand.isNatural();
        while (dealerHand.score() < DEALER_STAND) {
            dealerHand = dealerHand.with(deck.draw());
        }
        finish(decide(dealerNatural));
    }

    private Card21Ending decide(boolean dealerNatural) {
        if (dealerNatural) {
            return Card21Ending.DEALER_NATURAL;   // 플레이어의 21점 완성은 시작할 때 이미 끝났다.
        }
        if (dealerHand.isBust()) {
            return Card21Ending.DEALER_BUST;
        }
        int playerScore = playerHand.score();
        int dealerScore = dealerHand.score();
        if (playerScore > dealerScore) {
            return Card21Ending.PLAYER_CLOSER;
        }
        if (playerScore < dealerScore) {
            return Card21Ending.DEALER_CLOSER;
        }
        return Card21Ending.SAME_SCORE;
    }

    private void finish(Card21Ending result) {
        ending = result;
        status = Status.FINISHED;
    }

    public synchronized View view() {
        return new View(id, guildId, player.userId(), playerHand, dealerHand, status, ending, timedOut,
                betAmount);
    }

    public long id() {
        return id;
    }

    public long guildId() {
        return guildId;
    }

    public String guildName() {
        return guildName;
    }

    public RacePlayer player() {
        return player;
    }

    public long userId() {
        return player.userId();
    }

    public long betId() {
        return betId;
    }

    public long betAmount() {
        return betAmount;
    }

    public long startedAtMillis() {
        return startedAtMillis;
    }
}
