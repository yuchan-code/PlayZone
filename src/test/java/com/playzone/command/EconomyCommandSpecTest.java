package com.playzone.command;

import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.CheckInResult;
import com.playzone.service.MoneyClaimService;
import com.playzone.util.MoneyFormatter;
import com.playzone.util.TimeFormatter;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 금액 표시 형식과 /잔액 명령어, Embed가 규칙에 맞게 만들어지는지 확인한다. */
class EconomyCommandSpecTest {

    private static final String AVATAR = "https://cdn.discordapp.com/embed/avatars/0.png";

    @Test
    void 금액은_천_단위_구분_기호와_원_단위로_표시된다() {
        assertEquals("0원", MoneyFormatter.format(0));
        assertEquals("500원", MoneyFormatter.format(500));
        assertEquals("1,000원", MoneyFormatter.format(1_000));
        assertEquals("10,000원", MoneyFormatter.format(10_000));
        assertEquals("100,000원", MoneyFormatter.format(100_000));
        assertEquals("1,234,567원", MoneyFormatter.format(1_234_567));
    }

    @Test
    void 잔액_명령어가_JDA_검증을_통과한다() {
        SlashCommandData data = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.BALANCE, "내 보유 금액을 확인합니다.")
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("잔액", data.getName());
    }

    @Test
    void 잔액_Embed에_닉네임_프로필_사진_보유_금액이_표시된다() {
        MessageEmbed embed = EconomyEmbedFactory.balance("민수", AVATAR, 10_000);

        assertEquals("민수", embed.getAuthor().getName());
        assertEquals(AVATAR, embed.getAuthor().getIconUrl());
        assertEquals(AVATAR, embed.getThumbnail().getUrl());
        assertTrue(embed.getDescription().contains("보유 금액: 10,000원"));
    }

    @Test
    void 잔액이_0원인_사용자도_오류_없이_표시된다() {
        MessageEmbed embed = EconomyEmbedFactory.balance("신규", AVATAR, 0);

        assertTrue(embed.getDescription().contains("보유 금액: 0원"));
    }

    @Test
    void 남은_시간은_분_초_형식으로_표시되고_초는_올림한다() {
        assertEquals("10분", TimeFormatter.formatDuration(600_000));
        assertEquals("9분 59초", TimeFormatter.formatDuration(599_000));
        assertEquals("9분 59초", TimeFormatter.formatDuration(598_001));   // 올림
        assertEquals("5분 30초", TimeFormatter.formatDuration(330_000));
        assertEquals("45초", TimeFormatter.formatDuration(45_000));
        assertEquals("1초", TimeFormatter.formatDuration(1));              // 남았는데 0초로 보이지 않는다
        assertEquals("0초", TimeFormatter.formatDuration(0));
        assertEquals("0초", TimeFormatter.formatDuration(-5));
    }

    @Test
    void 돈줘_명령어가_JDA_검증을_통과한다() {
        String description = TimeFormatter.formatDuration(MoneyClaimService.COOLDOWN.toMillis())
                + "마다 " + MoneyFormatter.format(MoneyClaimService.REWARD_AMOUNT) + "을 받습니다.";

        SlashCommandData data = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.MONEY_CLAIM, description)
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("돈줘", data.getName());
        assertEquals("10분마다 1,000원을 받습니다.", data.getDescription());
    }

    @Test
    void 돈줘_성공_Embed에_지급_금액과_현재_잔액이_표시된다() {
        MessageEmbed embed = EconomyEmbedFactory.moneyClaimed("민수", AVATAR, 1_000, 11_000, "10분");

        assertTrue(embed.getDescription().contains("지급 금액: 1,000원"));
        assertTrue(embed.getDescription().contains("현재 잔액: 11,000원"));
        assertTrue(embed.getDescription().contains("10분 뒤에 다시 받을 수 있습니다."));
    }

    @Test
    void 돈줘_쿨타임_Embed에_남은_시간이_표시된다() {
        MessageEmbed embed = EconomyEmbedFactory.moneyCooldown("민수", AVATAR, "9분 30초");

        assertTrue(embed.getDescription().contains("9분 30초"));
    }

    @Test
    void 불필요한_안내_문구가_모든_관련_화면에서_제거되었다() {
        LocalDate date = LocalDate.of(2026, 11, 10);
        CheckInResult result = new CheckInResult(true, date, 3, 10_000, 30_000);
        List<MessageEmbed> embeds = List.of(
                EconomyEmbedFactory.balance("민수", AVATAR, 10_000),
                EconomyEmbedFactory.moneyClaimed("민수", AVATAR, 1_000, 11_000, "10분"),
                EconomyEmbedFactory.moneyCooldown("민수", AVATAR, "9분 30초"),
                AttendanceEmbedFactory.success("민수", result),
                AttendanceEmbedFactory.alreadyCheckedIn("민수", result),
                AttendanceEmbedFactory.summary("민수", new AttendanceSummary(3, date, date)),
                AttendanceEmbedFactory.noRecord("민수"),
                AttendanceEmbedFactory.ranking("서버", List.of(
                        new AttendanceRankEntry(1, 1L, "민수", 3))),
                AttendanceEmbedFactory.ranking("서버", List.of()),
                ProfileEmbedFactory.create("민수", "minsu", AVATAR, 3, 2));
        // /도움말은 공통 규칙으로 재화가 가상 재화라는 점을 한 번 설명해야 하므로 이 목록에서 뺀다. (HelpScreenTest에서 확인)

        for (MessageEmbed embed : embeds) {
            String everything = embed.toData().toString();   // 제목, 설명, 필드, 푸터 등 모든 문구
            assertFalse(everything.contains("PlayZone 가상 재화 · 실제 돈이 아닙니다"), everything);
            assertFalse(everything.contains("실제 돈이 아닙니다"), everything);
            assertFalse(everything.contains("가상 재화"), everything);
        }
    }
}
