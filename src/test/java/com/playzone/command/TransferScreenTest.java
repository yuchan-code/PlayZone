package com.playzone.command;

import com.playzone.model.RacePlayer;
import com.playzone.service.PendingTransfers;
import com.playzone.service.TransferPolicy;
import com.playzone.service.TransferService;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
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

/** 송금 화면, 버튼, 대기 상태(소유자, 취소, 만료), 명령어 정의를 검증한다. */
class TransferScreenTest {

    private static final RacePlayer SENDER = new RacePlayer(1L, "s", "보내는사람");
    private static final RacePlayer RECIPIENT = new RacePlayer(2L, "r", "받는사람");

    private static String field(MessageEmbed embed, String name) {
        return embed.getFields().stream().filter(f -> name.equals(f.getName())).findFirst()
                .orElseThrow(() -> new AssertionError("필드 없음: " + name)).getValue();
    }

    @Test
    void 확인_화면에_받는_사람_송금액_수수료_총_차감액_보낸_뒤_잔액_남은_횟수가_표시된다() {
        TransferService.Check check = new TransferService.Check(TransferService.Status.OK, 10_000, 1_000,
                50_000, 3, 5, 0, 0);

        MessageEmbed embed = TransferEmbedFactory.confirm("*민수*", check, TransferPolicy.DEFAULT);

        assertEquals("\\*민수\\*", field(embed, "받는 사람"));   // 마크다운 이스케이프
        assertEquals("10,000원", field(embed, "송금액"));
        assertEquals("1,000원", field(embed, "수수료 (10%, 소멸)"));
        assertEquals("11,000원", field(embed, "총 차감액"));
        assertEquals("39,000원", field(embed, "보낸 뒤 잔액"));
        assertEquals("3회", field(embed, "오늘 남은 송금"));
        assertFalse(embed.toData().toString().contains("가상 재화"));
    }

    @Test
    void 결과_화면에_송금_내용과_보낸_뒤_잔액과_남은_횟수가_표시된다() {
        TransferService.Check done = new TransferService.Check(TransferService.Status.OK, 10_000, 1_000,
                39_000, 2, 5, 0, 7);

        MessageEmbed embed = TransferEmbedFactory.result("민수", done);

        assertEquals("송금 완료", embed.getTitle());
        assertEquals("11,000원", field(embed, "총 차감액"));
        assertEquals("39,000원", field(embed, "보낸 뒤 잔액"));
        assertEquals("2회", field(embed, "오늘 남은 송금"));
        assertFalse(embed.toData().toString().contains("가상 재화"));
    }

    @Test
    void 확인_버튼과_취소_버튼의_ID가_해석된다() {
        ActionRow row = TransferEmbedFactory.confirmRow(42);

        assertEquals(List.of("송금 확인", "취소"), row.getButtons().stream().map(b -> b.getLabel()).toList());
        assertTrue(TransferEmbedFactory.isConfirm(row.getButtons().get(0).getCustomId()));
        assertFalse(TransferEmbedFactory.isConfirm(row.getButtons().get(1).getCustomId()));
        assertEquals(Optional.of(42L), TransferEmbedFactory.parsePendingId(row.getButtons().get(1).getCustomId()));
        assertTrue(TransferEmbedFactory.parsePendingId("transfer-confirm:abc").isEmpty());
        assertFalse(TransferEmbedFactory.isTransferButton("card-start:1:2:3"));
    }

    @Test
    void 대기_중인_송금은_명령어를_실행한_사용자만_꺼낼_수_있고_한_번만_꺼내진다() {
        PendingTransfers pending = new PendingTransfers(Clock.fixed(Instant.parse("2026-11-30T03:00:00Z"), ZoneOffset.UTC));
        PendingTransfers.Pending created = pending.create(1, "서버", SENDER, RECIPIENT, 1_000);

        assertEquals(PendingTransfers.TakeStatus.NOT_OWNER, pending.take(created.id(), RECIPIENT.userId()).status());
        assertEquals(PendingTransfers.TakeStatus.TAKEN, pending.take(created.id(), SENDER.userId()).status());
        assertEquals(PendingTransfers.TakeStatus.NOT_FOUND, pending.take(created.id(), SENDER.userId()).status());
    }

    @Test
    void 만료되었거나_만료_처리된_송금은_진행되지_않는다() {
        Instant start = Instant.parse("2026-11-30T03:00:00Z");
        PendingTransfers early = new PendingTransfers(Clock.fixed(start, ZoneOffset.UTC));
        PendingTransfers.Pending a = early.create(1, "서버", SENDER, RECIPIENT, 1_000);
        assertTrue(early.expire(a.id()).isPresent());   // 60초 예약 만료
        assertEquals(PendingTransfers.TakeStatus.NOT_FOUND, early.take(a.id(), SENDER.userId()).status());

        // 만료 예약이 실행되기 전에 버튼이 눌렸지만 60초가 지난 경우: 진행하지 않고 만료로 처리한다.
        Instant[] now = {start};
        Clock moving = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0];
            }
        };
        PendingTransfers late = new PendingTransfers(moving);
        PendingTransfers.Pending b = late.create(1, "서버", SENDER, RECIPIENT, 1_000);
        now[0] = start.plusSeconds(61);
        assertEquals(PendingTransfers.TakeStatus.EXPIRED, late.take(b.id(), SENDER.userId()).status());
        assertEquals(PendingTransfers.TakeStatus.NOT_FOUND, late.take(b.id(), SENDER.userId()).status());
    }

    @Test
    void 취소_만료_실패_화면은_재화가_이동하지_않았다고_알린다() {
        assertTrue(TransferEmbedFactory.canceled().getDescription().contains("재화는 이동하지 않았습니다"));
        assertTrue(TransferEmbedFactory.expired().getDescription().contains("재화는 이동하지 않았습니다"));
        assertTrue(TransferEmbedFactory.failed("이유").getDescription().contains("이유"));
    }

    @Test
    void 송금할_수_없는_이유가_안내된다() {
        TransferPolicy policy = TransferPolicy.DEFAULT;
        String notEligible = TransferEmbedFactory.reason(new TransferService.Check(
                TransferService.Status.NOT_ELIGIBLE, 1_000, 100, 5_000, 5, 2, 0, 0), policy);
        assertTrue(notEligible.contains("현재 2일 / 필요 3일") && notEligible.contains("/출석"));
        String funds = TransferEmbedFactory.reason(new TransferService.Check(
                TransferService.Status.INSUFFICIENT_FUNDS, 10_000, 1_000, 10_999, 5, 3, 0, 0), policy);
        assertTrue(funds.contains("10,999원") && funds.contains("11,000원"));
        String soon = TransferEmbedFactory.reason(new TransferService.Check(
                TransferService.Status.TOO_SOON, 1_000, 100, 5_000, 4, 3, 1_000, 0), policy);
        assertTrue(soon.contains("1분") && soon.contains("1초"));
    }

    @Test
    void 송금_명령어와_한글_옵션이_JDA_검증을_통과한다() {
        SlashCommandData data = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.TRANSFER, "같은 서버의 사용자에게 돈을 보냅니다. (수수료 10%)")
                        .addOptions(
                                new OptionData(OptionType.USER, CommandNames.TRANSFER_OPTION_TARGET, "받는 사람", true),
                                new OptionData(OptionType.INTEGER, CommandNames.TRANSFER_OPTION_AMOUNT,
                                        "보낼 금액 (1,000원 이상)", true).setMinValue(1_000))
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("송금", data.getName());
        assertEquals(List.of("대상", "금액"), data.getOptions().stream().map(OptionData::getName).toList());
        assertTrue(data.getOptions().stream().allMatch(OptionData::isRequired));
        assertEquals(OptionType.USER, data.getOptions().get(0).getType());
    }
}
