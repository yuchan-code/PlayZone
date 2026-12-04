package com.playzone.model;

import java.time.LocalDate;

/**
 * 출석 시도의 결과.
 *
 * @param newlyRecorded 이번에 새로 출석이 기록되었으면 true, 오늘 이미 출석한 상태였으면 false
 * @param date          출석 기준 날짜 (한국 시간)
 * @param totalCount    이 서버에서의 누적 출석 횟수
 * @param rewardAmount  이번 출석으로 지급된 보상(원). 중복 출석이면 0
 * @param balance       처리 후 이 서버에서의 현재 잔액(원)
 */
public record CheckInResult(boolean newlyRecorded, LocalDate date, long totalCount,
                            long rewardAmount, long balance) {
}
