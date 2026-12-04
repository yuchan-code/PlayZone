package com.playzone.command;

import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.RacePlayer;
import com.playzone.service.LottoConfig;
import com.playzone.service.LottoService;
import com.playzone.service.PendingLottoPurchases;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 로또 화면, 버튼, 구매 대기(소유자, 한 번만), 명령어 정의를 검증한다. */
class LottoScreenTest {

    private static final RacePlayer BUYER = new RacePlayer(1L, "b", "구매자");
    private static final LottoRound ROUND = new LottoRound(1, 1, 3, LottoRound.Status.OPEN,
            Instant.parse("2026-11-29T11:50:00Z").toEpochMilli(), Instant.parse("2026-11-29T12:00:00Z").toEpochMilli(),
            null, LottoConfig.DEFAULT);

    private static String field(MessageEmbed embed, String name) {
        return embed.getFields().stream().filter(f -> name.equals(f.getName())).findFirst()
                .orElseThrow(() -> new AssertionError("필드 없음: " + name)).getValue();
    }

    @Test
    void 구매_확인_화면에_번호_총액_구매_후_잔액_남은_장수가_표시된다() {
        LottoService.Purchase preview = new LottoService.Purchase(LottoService.PurchaseStatus.OK, "", ROUND,
                List.of(LottoNumbers.parse("3 7 12 15 18 20", LottoConfig.DEFAULT),
                        LottoNumbers.parse("1 2 3 4 5 6", LottoConfig.DEFAULT)), 50_000, 1);

        MessageEmbed embed = LottoEmbedFactory.confirm(preview);

        assertTrue(embed.getTitle().contains("3회"));
        assertTrue(embed.getDescription().contains("`03 07 12 15 18 20`"));
        assertEquals("2장", field(embed, "수량"));
        assertEquals("20,000원", field(embed, "총액"));
        assertEquals("30,000원", field(embed, "구매 후 잔액"));
        assertEquals("7장", field(embed, "구매 후 남은 구매 가능"));
        assertTrue(field(embed, "추첨").contains("11월 29일(일) 21:00"));
        assertTrue(field(embed, "추첨").contains("20:50"));
    }

    @Test
    void 추첨_결과와_공지에_당첨_번호와_등수별_인원과_당첨자와_판매액이_표시된다() {
        LottoRound drawn = new LottoRound(1, 1, 3, LottoRound.Status.DRAWN, 0, 0,
                LottoNumbers.parse("1 2 3 4 5 6", LottoConfig.DEFAULT), LottoConfig.DEFAULT);
        LottoService.DrawResult result = new LottoService.DrawResult(drawn, new long[]{0, 2, 1, 0, 3, 5},
                List.of("*가*", "나"), List.of("다"), 20, 200_000, 38_885_000, ROUND, 4);

        MessageEmbed embed = LottoEmbedFactory.announcement(result);

        assertTrue(embed.getDescription().contains("01 02 03 04 05 06"));
        assertTrue(field(embed, "등수별 당첨").contains("1등 (6개) · 2장 · 1장당 38,885,000원"));
        assertEquals("\\*가\\*, 나", field(embed, "1등 당첨자"));
        assertEquals("다", field(embed, "2등 당첨자"));
        assertEquals("20장 · 200,000원", field(embed, "총 판매"));
        assertTrue(LottoEmbedFactory.result(Optional.empty()).getDescription().contains("아직 추첨한 회차가 없습니다"));
    }

    @Test
    void 판매_0장_공지는_추첨하지_않았다고_알린다() {
        LottoRound noSales = new LottoRound(1, 1, 3, LottoRound.Status.NO_SALES, 0, 0, null, LottoConfig.DEFAULT);
        MessageEmbed embed = LottoEmbedFactory.announcement(new LottoService.DrawResult(noSales, new long[6],
                List.of(), List.of(), 0, 0, 0, ROUND, 0));

        assertTrue(embed.getDescription().contains("판매된 티켓이 없어"));
    }

    @Test
    void 구매할_수_없는_이유가_안내된다() {
        assertTrue(LottoEmbedFactory.reason(new LottoService.Purchase(LottoService.PurchaseStatus.LIMIT, "", ROUND,
                List.of(), 0, 10)).contains("최대 10장"));
        assertTrue(LottoEmbedFactory.reason(new LottoService.Purchase(LottoService.PurchaseStatus.CLOSED, "", ROUND,
                List.of(), 0, 0)).contains("마감"));
        assertTrue(LottoEmbedFactory.reason(new LottoService.Purchase(LottoService.PurchaseStatus.INSUFFICIENT_FUNDS,
                "", ROUND, List.of(LottoNumbers.parse("1 2 3 4 5 6", LottoConfig.DEFAULT)), 500, 0)).contains("/출석"));
    }

    @Test
    void 구매_대기는_명령어를_실행한_사용자만_한_번만_꺼낼_수_있다() {
        PendingLottoPurchases pending = new PendingLottoPurchases(
                Clock.fixed(Instant.parse("2026-11-29T03:00:00Z"), ZoneOffset.UTC));
        PendingLottoPurchases.Pending created = pending.create(1, "서버", BUYER, List.of());

        assertEquals(PendingLottoPurchases.TakeStatus.NOT_OWNER, pending.take(created.id(), 2L).status());
        assertEquals(PendingLottoPurchases.TakeStatus.TAKEN, pending.take(created.id(), 1L).status());
        assertEquals(PendingLottoPurchases.TakeStatus.NOT_FOUND, pending.take(created.id(), 1L).status());
        PendingLottoPurchases.Pending other = pending.create(1, "서버", BUYER, List.of());
        assertTrue(pending.expire(other.id()).isPresent());   // 60초 만료
        assertEquals(PendingLottoPurchases.TakeStatus.NOT_FOUND, pending.take(other.id(), 1L).status());
    }

    @Test
    void 추첨_확인은_매_분_정각_1초_뒤에_실행되도록_맞춰진다() {
        long minute = Instant.parse("2026-11-29T12:00:00Z").toEpochMilli();   // 21:00:00 한국 시간

        assertEquals(1_000, com.playzone.listener.LottoDrawTask.millisUntilNextCheck(minute));
        assertEquals(500, com.playzone.listener.LottoDrawTask.millisUntilNextCheck(minute + 500));
        assertEquals(60_000, com.playzone.listener.LottoDrawTask.millisUntilNextCheck(minute + 1_000));
        assertEquals(1_001, com.playzone.listener.LottoDrawTask.millisUntilNextCheck(minute - 1));
        // 21:00:01에 확인하므로 21:00 추첨은 최대 약 1초 늦게 처리된다.
        long at = minute - 30_000 + com.playzone.listener.LottoDrawTask.millisUntilNextCheck(minute - 30_000);
        assertEquals(minute + 1_000, at);
    }

    @Test
    void 공지_채널_설정_결과를_관리자에게_안내한다() {
        assertTrue(LottoEmbedFactory.settingsSaved(123L, true).contains("<#123>"));
        String failed = LottoEmbedFactory.settingsSaved(123L, false);
        assertTrue(failed.contains("메시지를 보내지 못했습니다") && failed.contains("메시지 보내기"));
        assertTrue(failed.contains("/로또결과"));
        assertTrue(LottoEmbedFactory.channelConfigured().getDescription().contains("21:00"));
    }

    @Test
    void 버튼_ID가_해석된다() {
        ActionRow row = LottoEmbedFactory.confirmRow(77);

        assertEquals(List.of("구매 확인", "취소"), row.getButtons().stream().map(b -> b.getLabel()).toList());
        assertTrue(LottoEmbedFactory.isConfirm(row.getButtons().get(0).getCustomId()));
        assertEquals(Optional.of(77L), LottoEmbedFactory.parsePendingId(row.getButtons().get(1).getCustomId()));
        assertFalse(LottoEmbedFactory.isLottoButton("transfer-confirm:1"));
    }

    @Test
    void 로또_명령어와_한글_옵션과_관리자_권한이_JDA_검증을_통과한다() {
        SlashCommandData buy = assertDoesNotThrow(() -> Commands.slash(CommandNames.LOTTO_BUY, "이번 회차 로또를 삽니다.")
                .addOptions(new OptionData(OptionType.INTEGER, CommandNames.LOTTO_OPTION_COUNT, "자동 장수", false)
                                .setRequiredRange(1, 10),
                        new OptionData(OptionType.STRING, CommandNames.LOTTO_OPTION_NUMBERS, "직접 고를 번호", false))
                .setContexts(InteractionContextType.GUILD));
        SlashCommandData settings = assertDoesNotThrow(() -> Commands.slash(CommandNames.LOTTO_SETTINGS, "공지 채널")
                .addOptions(new OptionData(OptionType.CHANNEL, CommandNames.LOTTO_OPTION_CHANNEL, "공지 채널", true))
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER))
                .setContexts(InteractionContextType.GUILD));
        for (String name : List.of(CommandNames.LOTTO, CommandNames.MY_LOTTO, CommandNames.LOTTO_RESULT)) {
            assertDoesNotThrow(() -> Commands.slash(name, "설명").setContexts(InteractionContextType.GUILD));
        }

        assertEquals(List.of("수량", "번호"), buy.getOptions().stream().map(OptionData::getName).toList());
        assertTrue(buy.getOptions().stream().noneMatch(OptionData::isRequired));
        assertEquals("채널", settings.getOptions().get(0).getName());
        assertEquals(Permission.getRaw(Permission.MANAGE_SERVER),
                settings.getDefaultPermissions().getPermissionsRaw().longValue());
    }
}
