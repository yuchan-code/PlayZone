package com.playzone.command;

import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoTicket;
import com.playzone.service.LottoConfig;
import com.playzone.service.ShopCatalog;
import com.playzone.service.ShopService;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.modals.Modal;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 상점 화면, 버튼과 Select Menu와 Modal의 ID(소유자), 티켓 보너스 표시, 명령어 정의를 검증한다. */
class ShopScreenTest {

    private static final long USER = 42L;

    private static String field(MessageEmbed embed, String name) {
        return embed.getFields().stream().filter(f -> name.equals(f.getName())).findFirst()
                .orElseThrow(() -> new AssertionError("필드 없음: " + name)).getValue();
    }

    private static LottoTicket ticket(long id, int bonus, boolean matched) {
        return new LottoTicket(id, 1, 3, USER, LottoNumbers.parse("3 7 12 15 18 20", LottoConfig.DEFAULT), -1, 0, 0,
                false, bonus, matched);
    }

    @Test
    void 상점_화면에_상품_이름_가격_설명과_현재_잔액이_표시된다() {
        List<ShopCatalog.ShopItem> items = ShopCatalog.items(LottoConfig.DEFAULT);

        MessageEmbed embed = ShopEmbedFactory.shop(items, 123_456);
        List<ActionRow> rows = ShopEmbedFactory.buyButtons(items, USER);

        assertEquals(1, items.size());
        assertTrue(field(embed, "로또 보너스 번호 · 50,000원").contains("1등 확률 7배"));
        assertEquals("123,456원", field(embed, "현재 잔액"));
        String buyId = rows.get(0).getButtons().get(0).getCustomId();
        assertArrayEquals(new String[]{"LOTTO_BONUS", "42"}, ShopEmbedFactory.parts(buyId, ShopEmbedFactory.BUY).orElseThrow());
    }

    @Test
    void 티켓_선택_메뉴와_번호_선택_버튼과_입력창에_사용자가_담긴다() {
        ActionRow select = ShopEmbedFactory.ticketSelect(List.of(ticket(5, 0, false), ticket(6, 0, false)), USER);
        StringSelectMenu menu = (StringSelectMenu) select.getComponents().get(0);
        assertEquals(List.of("5", "6"), menu.getOptions().stream().map(o -> o.getValue()).toList());
        assertArrayEquals(new String[]{"42"}, ShopEmbedFactory.parts(menu.getCustomId(), ShopEmbedFactory.BONUS_TICKET).orElseThrow());

        ActionRow method = ShopEmbedFactory.numberMethodRow(5, USER);
        assertArrayEquals(new String[]{"5", "42"},
                ShopEmbedFactory.parts(method.getButtons().get(0).getCustomId(), ShopEmbedFactory.BONUS_MANUAL).orElseThrow());
        assertArrayEquals(new String[]{"5", "42"},
                ShopEmbedFactory.parts(method.getButtons().get(1).getCustomId(), ShopEmbedFactory.BONUS_AUTO).orElseThrow());

        Modal modal = ShopEmbedFactory.bonusModal(5, USER, 1, 20);
        assertArrayEquals(new String[]{"5", "42"}, ShopEmbedFactory.parts(modal.getId(), ShopEmbedFactory.BONUS_MODAL).orElseThrow());
        assertTrue(ShopEmbedFactory.parts(modal.getId(), ShopEmbedFactory.BONUS_MANUAL).isEmpty());
    }

    @Test
    void 확인_화면에_티켓_보너스_가격_구매_후_잔액_효과가_표시된다() {
        ShopService.BonusPurchase preview = new ShopService.BonusPurchase(ShopService.Status.OK, "",
                ticket(5, 0, false), 9, 50_000, 80_000);

        MessageEmbed embed = ShopEmbedFactory.confirm(preview, ShopCatalog.lottoBonus(LottoConfig.DEFAULT));

        assertEquals("`03 07 12 15 18 20` (3회)", field(embed, "티켓"));
        assertEquals("9", field(embed, "보너스 번호"));
        assertEquals("50,000원", field(embed, "가격"));
        assertEquals("30,000원", field(embed, "구매 후 잔액"));
        assertTrue(field(embed, "효과").contains("7.8%"));
        assertEquals(List.of("구매 확인", "취소"),
                ShopEmbedFactory.confirmRow(7).getButtons().stream().map(b -> b.getLabel()).toList());
    }

    @Test
    void 티켓_표시에_보너스_번호와_적중_여부가_나온다() {
        assertEquals("03 07 12 15 18 20", ticket(1, 0, false).display());
        assertEquals("03 07 12 15 18 20 + 보너스 9", ticket(1, 9, false).display());
        assertEquals("03 07 12 15 18 20 + 보너스 9(적중)", ticket(1, 9, true).display());
    }

    @Test
    void 구매할_수_없는_이유와_티켓이_없을_때의_안내() {
        assertTrue(ShopEmbedFactory.noEligibleTicket().contains("/로또구매"));
        assertTrue(ShopEmbedFactory.reason(new ShopService.BonusPurchase(ShopService.Status.CLOSED, "", null, 9,
                50_000, 0)).contains("마감"));
        assertTrue(ShopEmbedFactory.reason(new ShopService.BonusPurchase(ShopService.Status.INSUFFICIENT_FUNDS, "",
                null, 9, 50_000, 49_999)).contains("잔액이 부족합니다"));
    }

    @Test
    void 상점_명령어가_JDA_검증을_통과한다() {
        SlashCommandData data = assertDoesNotThrow(() -> Commands.slash(CommandNames.SHOP, "상점에서 상품을 확인하고 구매합니다.")
                .setContexts(InteractionContextType.GUILD));

        assertEquals("상점", data.getName());
    }
}
