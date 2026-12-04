package com.playzone.model;

/**
 * 결과 공개 시점의 보상 처리 결과.
 *
 * @param status                   지급, 쿨다운 중, 대상 아님 중 하나
 * @param amount                   지급된 금액(원). PAID가 아니면 0
 * @param balanceAfter             처리 직후의 잔액(원). NONE이면 0이고 의미 없음
 * @param cooldownRemainingMillis  쿨다운 중이면 보상을 다시 받을 수 있을 때까지 남은 시간. 아니면 0
 */
public record CardDuelReward(CardDuelGame.RewardStatus status, long amount, long balanceAfter,
                             long cooldownRemainingMillis) {

    /** 승리가 아니라서 보상 대상이 아닌 경우 */
    public static CardDuelReward none() {
        return new CardDuelReward(CardDuelGame.RewardStatus.NONE, 0, 0, 0);
    }

    /** 보상을 지급한 경우 */
    public static CardDuelReward paid(long amount, long balanceAfter) {
        return new CardDuelReward(CardDuelGame.RewardStatus.PAID, amount, balanceAfter, 0);
    }

    /** 승리했지만 쿨다운 중이라 지급하지 않은 경우 */
    public static CardDuelReward onCooldown(long remainingMillis, long balance) {
        return new CardDuelReward(CardDuelGame.RewardStatus.COOLDOWN, 0, balance, remainingMillis);
    }
}
