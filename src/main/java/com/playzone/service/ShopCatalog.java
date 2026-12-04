package com.playzone.service;

import com.playzone.util.MoneyFormatter;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 상점(/상점)에서 파는 상품 목록. 상품은 이 카탈로그 한 곳에서만 정의한다.
 * 새 상품(칭호, 프로필 배경 등)은 코드와 이름, 가격, 설명을 여기에 추가하고 구매 처리를 따로 연결하면 된다.
 */
public final class ShopCatalog {

    /** 상품 하나 */
    public record ShopItem(String code, String name, long price, String description) {

        public String label() {
            return name;
        }
    }

    /** 로또 보너스 번호 상품 코드 (shop_purchases.item_code) */
    public static final String LOTTO_BONUS = "LOTTO_BONUS";

    /** 로또 보너스 번호 가격(원) */
    public static final long LOTTO_BONUS_PRICE = 50_000;

    private ShopCatalog() {
    }

    /** 판매 중인 상품 목록. 효과 수치는 로또 규칙에서 계산한다. */
    public static List<ShopItem> items(LottoConfig lotto) {
        return List.of(lottoBonus(lotto));
    }

    public static Optional<ShopItem> find(String code, LottoConfig lotto) {
        return items(lotto).stream().filter(item -> item.code().equals(code)).findFirst();
    }

    /** 로또 보너스 번호: 이번 회차 내 티켓 한 장에 번호 1개를 더한다. */
    public static ShopItem lottoBonus(LottoConfig lotto) {
        double before = lotto.probabilityAtLeastRank(3, false) * 100;
        double after = lotto.probabilityAtLeastRank(3, true) * 100;
        double firstRatio = lotto.probabilityOfMatches(lotto.pickCount(), true)
                / lotto.probabilityOfMatches(lotto.pickCount(), false);
        String description = "이번 회차 내 로또 티켓 한 장에 보너스 번호(" + lotto.minNumber() + "~" + lotto.maxNumber()
                + ") 1개를 붙입니다. 당첨 번호와 겹치는 개수를 " + (lotto.pickCount() + 1) + "개 번호로 셉니다.\n"
                + "3등 이상 확률 약 " + percent(before) + " → 약 " + percent(after) + ", 1등 확률 "
                + Math.round(firstRatio) + "배\n"
                + "티켓당 1개, 마감 전까지 구매 가능 · 구매 후 변경, 환불 불가 (회차 취소 시에만 환불)";
        return new ShopItem(LOTTO_BONUS, "로또 보너스 번호", LOTTO_BONUS_PRICE, description);
    }

    private static String percent(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value);
    }

    /** "로또 보너스 번호 · 50,000원" */
    public static String priceLine(ShopItem item) {
        return item.label() + " · " + MoneyFormatter.format(item.price());
    }
}
