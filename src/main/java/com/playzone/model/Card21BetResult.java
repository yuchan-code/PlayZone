package com.playzone.model;

/**
 * 21점 카드게임 한 판의 베팅 정산 결과.
 *
 * @param amount       베팅 금액. 0이면 베팅 없는 무료 게임이다.
 * @param status       정산 상태 (WON, LOST, REFUNDED). 무료 게임이면 null
 * @param payout       지급된 금액 (승리: 베팅액의 2배, 무승부·환불: 베팅액, 패배: 0)
 * @param balanceAfter 정산 직후의 잔액. 모르면 -1
 */
public record Card21BetResult(long amount, BetStatus status, long payout, long balanceAfter) {

    /** 베팅 없는 무료 게임 */
    public static Card21BetResult none() {
        return new Card21BetResult(0, null, 0, -1);
    }

    public boolean hasBet() {
        return amount > 0;
    }

    /** 순이익 (지급 금액 - 베팅 금액) */
    public long netProfit() {
        return payout - amount;
    }
}
