package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.LottoTicket;
import com.playzone.service.ShopCatalog;
import com.playzone.service.ShopService;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.modals.Modal;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 상점(/상점) 화면, 버튼, Select Menu, Modal을 만드는 클래스.
 *
 * ID 규칙 (사용자 ID가 들어가는 ID는 그 사용자만 누를 수 있다)
 * - 상품 구매 버튼:      shop-buy:상품코드:사용자ID
 * - 보너스 티켓 선택:    shop-bonus-ticket:사용자ID  (선택값 = 티켓 번호)
 * - 번호 직접 입력/자동: shop-bonus-manual:티켓번호:사용자ID, shop-bonus-auto:티켓번호:사용자ID
 * - 직접 입력 Modal:     shop-bonus-modal:티켓번호:사용자ID (입력칸 ID: bonus)
 * - 구매 확인/취소:      shop-confirm:대기번호, shop-cancel:대기번호
 */
public final class ShopEmbedFactory {

    private static final String TITLE = "PlayZone 상점";
    private static final Color INFO_COLOR = new Color(0x9B59B6);
    private static final Color DONE_COLOR = new Color(0x57F287);
    private static final Color END_COLOR = new Color(0x95A5A6);

    public static final String BUY = "shop-buy";
    public static final String BONUS_TICKET = "shop-bonus-ticket";
    public static final String BONUS_MANUAL = "shop-bonus-manual";
    public static final String BONUS_AUTO = "shop-bonus-auto";
    public static final String BONUS_MODAL = "shop-bonus-modal";
    public static final String CONFIRM = "shop-confirm";
    public static final String CANCEL = "shop-cancel";
    public static final String BONUS_INPUT = "bonus";

    private ShopEmbedFactory() {
    }

    // ===== 상품 목록 =====

    /** /상점: 상품 목록(이름, 가격, 설명)과 현재 잔액 */
    public static MessageEmbed shop(List<ShopCatalog.ShopItem> items, long balance) {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("원하는 상품의 **구매** 버튼을 눌러 주세요.")
                .setColor(INFO_COLOR)
                .setFooter("PlayZone");
        for (ShopCatalog.ShopItem item : items) {
            builder.addField(ShopCatalog.priceLine(item), item.description(), false);
        }
        return builder.addField("현재 잔액", MoneyFormatter.format(balance), false).build();
    }

    public static List<ActionRow> buyButtons(List<ShopCatalog.ShopItem> items, long userId) {
        List<Button> buttons = new ArrayList<>();
        for (ShopCatalog.ShopItem item : items) {
            buttons.add(Button.primary(BUY + ":" + item.code() + ":" + userId, item.name() + " 구매"));
        }
        return List.of(ActionRow.of(buttons));
    }

    // ===== 로또 보너스 번호: 티켓 선택 → 번호 선택 =====

    /** 보너스를 붙일 티켓 고르기 */
    public static MessageEmbed chooseTicket() {
        return new EmbedBuilder()
                .setTitle("로또 보너스 번호")
                .setDescription("보너스 번호를 붙일 이번 회차 티켓을 골라 주세요.")
                .setColor(INFO_COLOR)
                .build();
    }

    /** 보너스 없는 내 티켓 목록 (최대 10장) */
    public static ActionRow ticketSelect(List<LottoTicket> tickets, long userId) {
        StringSelectMenu.Builder menu = StringSelectMenu.create(BONUS_TICKET + ":" + userId)
                .setPlaceholder("티켓 선택");
        for (LottoTicket ticket : tickets) {
            menu.addOption(ticket.roundNo() + "회 " + ticket.numbers().display(), String.valueOf(ticket.id()));
        }
        return ActionRow.of(menu.build());
    }

    /** 살 수 있는 티켓이 없을 때 */
    public static String noEligibleTicket() {
        return "보너스 번호를 붙일 수 있는 티켓이 없습니다. (이번 회차, 마감 전, 보너스가 없는 내 티켓만 가능)\n" + CommandMentions.mention(CommandNames.LOTTO_BUY) + " 로 이번 회차 로또를 먼저 사 주세요.";
    }

    /** 티켓을 고른 뒤 번호 고르는 방법 선택 */
    public static MessageEmbed chooseNumberMethod(LottoTicket ticket) {
        return new EmbedBuilder()
                .setTitle("로또 보너스 번호")
                .setDescription("선택한 티켓: `" + ticket.numbers().display() + "`\n보너스 번호를 직접 입력하거나 자동으로 고르세요.")
                .setColor(INFO_COLOR)
                .build();
    }

    public static ActionRow numberMethodRow(long ticketId, long userId) {
        return ActionRow.of(
                Button.primary(BONUS_MANUAL + ":" + ticketId + ":" + userId, "직접 입력"),
                Button.secondary(BONUS_AUTO + ":" + ticketId + ":" + userId, "자동 선택"));
    }

    /** 보너스 번호 직접 입력 창 */
    public static Modal bonusModal(long ticketId, long userId, int min, int max) {
        TextInput input = TextInput.create(BONUS_INPUT, TextInputStyle.SHORT)
                .setPlaceholder(min + "~" + max + " 중 티켓에 없는 번호")
                .setRequiredRange(1, 2)
                .build();
        return Modal.create(BONUS_MODAL + ":" + ticketId + ":" + userId, "로또 보너스 번호")
                .addComponents(Label.of("보너스 번호", input))
                .build();
    }

    // ===== 확인과 결과 =====

    /** 확인 화면: 티켓 번호, 보너스 번호, 가격, 구매 후 잔액, 효과 안내 */
    public static MessageEmbed confirm(ShopService.BonusPurchase preview, ShopCatalog.ShopItem item) {
        return new EmbedBuilder()
                .setTitle("로또 보너스 번호 구매 확인")
                .setDescription("60초 안에 **구매 확인**을 눌러 주세요. 구매 후에는 바꾸거나 환불할 수 없습니다.")
                .addField("티켓", "`" + preview.ticket().numbers().display() + "` (" + preview.ticket().roundNo() + "회)", false)
                .addField("보너스 번호", String.valueOf(preview.bonus()), true)
                .addField("가격", MoneyFormatter.format(preview.price()), true)
                .addField("구매 후 잔액", MoneyFormatter.format(preview.balance() - preview.price()), true)
                .addField("효과", item.description(), false)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    public static ActionRow confirmRow(long pendingId) {
        return ActionRow.of(
                Button.success(CONFIRM + ":" + pendingId, "구매 확인"),
                Button.secondary(CANCEL + ":" + pendingId, "취소"));
    }

    public static MessageEmbed purchased(ShopService.BonusPurchase done) {
        return new EmbedBuilder()
                .setTitle("보너스 번호 구매 완료")
                .setDescription("`" + done.ticket().display() + "`")
                .addField("가격", MoneyFormatter.format(done.price()), true)
                .addField("구매 후 잔액", MoneyFormatter.format(done.balance()), true)
                .setColor(DONE_COLOR)
                .setFooter("이번 회차 추첨에서 보너스 번호까지 7개 번호로 일치 개수를 셉니다 · PlayZone")
                .build();
    }

    public static MessageEmbed closed(String text) {
        return new EmbedBuilder().setTitle(TITLE).setDescription(text).setColor(END_COLOR).setFooter("PlayZone").build();
    }

    /** 살 수 없는 이유 */
    public static String reason(ShopService.BonusPurchase result) {
        return switch (result.status()) {
            case OK -> "";
            case NO_TICKET -> "이 서버의 내 티켓이 아닙니다.";
            case CLOSED -> "이번 회차 판매가 마감되었거나 이미 추첨된 티켓입니다.";
            case ALREADY_HAS_BONUS -> "이 티켓에는 이미 보너스 번호가 있습니다.";
            case INVALID_NUMBER -> result.message();
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(result.balance(), result.price(), result.price());
        };
    }

    // ===== ID 해석 =====

    public static boolean isShopComponent(String id) {
        return id != null && id.startsWith("shop-");
    }

    /** "접두어:a:b" 형식에서 접두어 뒤의 값들. 접두어가 다르면 비어 있다. */
    public static Optional<String[]> parts(String id, String prefix) {
        if (id == null || !id.startsWith(prefix + ":")) {
            return Optional.empty();
        }
        return Optional.of(id.substring(prefix.length() + 1).split(":"));
    }
}
