package com.playzone.util;

import java.util.Locale;

/** 경제 시스템의 금액을 "1,000원" 형식으로 표시하는 유틸리티. */
public final class MoneyFormatter {

    private MoneyFormatter() {
    }

    /** 금액을 천 단위 구분 기호와 "원" 단위로 표시한다. 예: 10000 -> "10,000원" */
    public static String format(long amount) {
        return String.format(Locale.KOREA, "%,d원", amount);
    }
}
