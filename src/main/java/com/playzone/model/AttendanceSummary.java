package com.playzone.model;

import java.time.LocalDate;

/**
 * 한 사용자의 한 서버 내 출석 요약.
 *
 * @param totalCount 누적 출석 횟수
 * @param firstDate  최초 출석일
 * @param lastDate   최근 출석일
 */
public record AttendanceSummary(long totalCount, LocalDate firstDate, LocalDate lastDate) {
}
