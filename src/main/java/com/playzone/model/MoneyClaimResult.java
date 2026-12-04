package com.playzone.model;

/**
 * /돈줘 사용 결과.
 *
 * @param success         보상을 받았으면 true, 쿨타임이 남아 있어서 받지 못했으면 false
 * @param rewardAmount    지급된 금액(원). 받지 못했으면 0
 * @param balance         지급 직후의 잔액(원). 받지 못했으면 0 (이 경우 의미 없음)
 * @param remainingMillis 쿨타임이 끝날 때까지 남은 시간(밀리초). 받았으면 0
 */
public record MoneyClaimResult(boolean success, long rewardAmount, long balance,
                               long remainingMillis) {

    /** 보상을 받은 결과 */
    public static MoneyClaimResult claimed(long rewardAmount, long balance) {
        return new MoneyClaimResult(true, rewardAmount, balance, 0);
    }

    /** 쿨타임 때문에 받지 못한 결과 */
    public static MoneyClaimResult onCooldown(long remainingMillis) {
        return new MoneyClaimResult(false, 0, 0, remainingMillis);
    }
}
