package com.playzone.model;

/**
 * 결과 공개 시점의 베팅 정산 결과.
 *
 * @param amount       베팅 금액(원). 베팅 없는 게임이면 0
 * @param status       정산 결과 (NONE, WON, LOST, REFUNDED)
 * @param payout       이번 정산으로 지급된 금액(원). 이기면 amount의 2배, 무승부면 amount, 지면 0
 * @param balanceAfter 정산 직후의 잔액(원). 모르면 음수이고, 화면에서 그 줄이 생략된다.
 */
public record CardDuelBetResult(long amount, CardDuelGame.BetStatus status, long payout,
                                long balanceAfter) {

    /** 베팅 없는 무료 게임 */
    public static CardDuelBetResult none() {
        return new CardDuelBetResult(0, CardDuelGame.BetStatus.NONE, 0, -1);
    }

    /** 저장된 게임 기록으로 만든다. (이미 공개된 게임을 다시 보여줄 때. 잔액은 알 수 없다.) */
    public static CardDuelBetResult fromGame(CardDuelGame game) {
        return new CardDuelBetResult(game.betAmount(), game.betStatus(), game.betPayout(), -1);
    }

    /** 순이익(원). 이기면 +amount, 지면 -amount, 무승부나 환불이면 0 */
    public long netProfit() {
        return payout - amount;
    }
}
