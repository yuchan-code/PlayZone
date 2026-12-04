package com.playzone.service;

/**
 * 숫자 맞추기의 규칙과 배당표. 모든 배수와 한도는 이 클래스에만 둔다.
 *
 * 배당표 (B = 베팅 금액, 시작할 때 3B를 보관(차감)하고 정산 때 지급액을 돌려준다)
 *
 * | 결과          | 순손익 | 지급액 |
 * |--------------|--------|--------|
 * | 1번째에 맞힘  | +4B    | 7B     |
 * | 2번째에 맞힘  | +3B    | 6B     |
 * | 3번째에 맞힘  | +2B    | 5B     |
 * | 4번째에 맞힘  | +1B    | 4B     |
 * | 5번째에 맞힘  | 0      | 3B     |
 * | 5번 모두 실패 | -3B    | 0      |
 *
 * 힌트가 없으므로 어떤 순서로 고르든 n번째 시도에서 처음 맞힐 확률은 1/10이고(n = 1~5),
 * 5번 안에 맞힐 확률은 1/2이다. 평균 순손익은 (4+3+2+1+0)/10 - 3/2 = -0.5B (-50%)이다.
 */
public final class NumberGuessRules {

    /** 정답 범위의 가장 작은 수 */
    public static final int MIN_NUMBER = 1;

    /** 정답 범위의 가장 큰 수 */
    public static final int MAX_NUMBER = 10;

    /** 최대 시도 횟수 */
    public static final int MAX_ATTEMPTS = 5;

    /** 시작할 때 보관(차감)하는 금액의 배수 (실패하면 이만큼 잃는다) */
    public static final int HOLD_MULTIPLIER = 3;

    /** n번째(1부터)에 맞혔을 때의 순손익 배수 */
    private static final int[] NET_MULTIPLIERS = {4, 3, 2, 1, 0};

    /** 5번 모두 실패했을 때의 순손익 배수 */
    public static final int FAIL_NET_MULTIPLIER = -HOLD_MULTIPLIER;

    /** 최소 베팅 금액(원) */
    public static final long MIN_BET = 1_000;

    /** 베팅 금액의 절대 상한(원). 기본값은 무제한이고, 실제 최대 베팅은 floor(잔액 / 3)이다. */
    public static final long ABSOLUTE_MAX_BET = Long.MAX_VALUE;

    private NumberGuessRules() {
    }

    /** n번째(1~5)에 맞혔을 때의 순손익 배수 */
    public static int netMultiplier(int attempt) {
        checkAttempt(attempt);
        return NET_MULTIPLIERS[attempt - 1];
    }

    /** 보관 금액 (베팅 금액의 3배) */
    public static long heldAmount(long betAmount) {
        return Math.multiplyExact(betAmount, HOLD_MULTIPLIER);
    }

    /** n번째(1~5)에 맞혔을 때의 지급액 (보관 금액 포함) */
    public static long payoutForSuccess(long betAmount, int attempt) {
        return Math.multiplyExact(betAmount, HOLD_MULTIPLIER + netMultiplier(attempt));
    }

    /** 실패했을 때의 지급액 */
    public static long payoutForFailure(long betAmount) {
        return Math.multiplyExact(betAmount, HOLD_MULTIPLIER + FAIL_NET_MULTIPLIER);
    }

    /** 이 잔액으로 걸 수 있는 최대 베팅 금액: floor(잔액 / 3), 절대 상한 적용 */
    public static long maxBet(long balance) {
        return Math.min(Math.max(balance, 0) / HOLD_MULTIPLIER, ABSOLUTE_MAX_BET);
    }

    /** 상수로 계산한 이론적 평균 순손익 배수 (베팅 금액 대비). 결과는 -0.5이다. */
    public static double expectedNetMultiplier() {
        double perNumber = 1.0 / (MAX_NUMBER - MIN_NUMBER + 1);
        double expected = 0;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            expected += perNumber * netMultiplier(attempt);
        }
        double failProbability = 1 - perNumber * MAX_ATTEMPTS;
        return expected + failProbability * FAIL_NET_MULTIPLIER;
    }

    private static void checkAttempt(int attempt) {
        if (attempt < 1 || attempt > MAX_ATTEMPTS) {
            throw new IllegalArgumentException("시도 번호는 1~" + MAX_ATTEMPTS + "이어야 합니다: " + attempt);
        }
    }
}
