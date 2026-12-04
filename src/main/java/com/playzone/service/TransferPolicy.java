package com.playzone.service;

import java.time.Duration;

/**
 * 유저 간 송금(/송금)의 정책 값. 모든 한도와 수수료 규칙은 이 객체에만 둔다.
 * 테스트에서는 원하는 값으로 만들어 TransferService에 넣을 수 있다.
 *
 * @param minAmount              최소 송금액(원)
 * @param feePercent             수수료율(%). 수수료 = max(minFee, 올림(금액 × feePercent / 100))
 * @param minFee                 최소 수수료(원)
 * @param dailyLimit             하루(한국 시간) 보내기 횟수
 * @param perRecipientDailyLimit 같은 상대에게 하루 보내기 횟수
 * @param minInterval            같은 보내는 사람의 송금 간격
 * @param requiredAttendanceDays 보내는 사람에게 필요한 이 서버의 출석 일수(서로 다른 날짜)
 */
public record TransferPolicy(long minAmount, int feePercent, long minFee, int dailyLimit,
                             int perRecipientDailyLimit, Duration minInterval, int requiredAttendanceDays) {

    /** 기본 정책: 최소 1,000원, 수수료 10%(최소 100원), 하루 5회, 같은 상대 2회, 간격 1분, 출석 3일 */
    public static final TransferPolicy DEFAULT =
            new TransferPolicy(1_000, 10, 100, 5, 2, Duration.ofMinutes(1), 3);

    public TransferPolicy {
        if (minAmount <= 0 || feePercent < 0 || minFee < 0 || dailyLimit <= 0 || perRecipientDailyLimit <= 0
                || minInterval == null || minInterval.isNegative() || requiredAttendanceDays < 0) {
            throw new IllegalArgumentException("올바르지 않은 송금 정책입니다.");
        }
    }

    /** 수수료: max(최소 수수료, 올림(금액 × 수수료율)). 보내는 사람이 추가로 부담하고 소멸한다. */
    public long fee(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("송금액은 양수여야 합니다: " + amount);
        }
        long scaled = Math.multiplyExact(amount, (long) feePercent);
        long rounded = scaled / 100 + (scaled % 100 == 0 ? 0 : 1);   // 올림
        return Math.max(minFee, rounded);
    }

    /** 보내는 사람의 총 차감액 (송금액 + 수수료) */
    public long totalCost(long amount) {
        return Math.addExact(amount, fee(amount));
    }
}
