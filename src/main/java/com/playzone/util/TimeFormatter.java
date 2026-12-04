package com.playzone.util;

/** 시간 길이를 "9분 59초" 형식으로 표시하는 유틸리티. */
public final class TimeFormatter {

    private TimeFormatter() {
    }

    /**
     * 밀리초를 "N분 N초" 형식으로 표시한다. 초 단위로 올림해서, 아직 남은 시간이 "0초"로 보이지 않는다.
     * 예: 600000 -> "10분", 599001 -> "10분", 569000 -> "9분 29초", 45000 -> "45초"
     */
    public static String formatDuration(long millis) {
        long totalSeconds = (Math.max(millis, 0) + 999) / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;

        if (minutes > 0 && seconds > 0) {
            return minutes + "분 " + seconds + "초";
        }
        if (minutes > 0) {
            return minutes + "분";
        }
        return seconds + "초";
    }
}
