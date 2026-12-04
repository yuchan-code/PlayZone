package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.LottoNumbers;
import com.playzone.model.LottoRound;
import com.playzone.model.LottoTicket;
import com.playzone.service.LottoConfig;
import com.playzone.service.LottoService;
import com.playzone.util.MoneyFormatter;
import com.playzone.util.TimeFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 주간 로또 화면(구매 확인, 구매 결과, 현재 회차, 내 로또, 추첨 결과, 공지)과 버튼을 만드는 클래스.
 *
 * 버튼 ID: lotto-confirm:대기번호, lotto-cancel:대기번호 (누를 수 있는 사람은 서버의 대기 상태로 확인한다)
 */
public final class LottoEmbedFactory {

    private static final String TITLE = "PlayZone 주간 로또";
    private static final String CONFIRM_PREFIX = "lotto-confirm:";
    private static final String CANCEL_PREFIX = "lotto-cancel:";
    private static final Color INFO_COLOR = new Color(0xF1C40F);
    private static final Color DONE_COLOR = new Color(0x57F287);
    private static final Color END_COLOR = new Color(0x95A5A6);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("M월 d일(E) HH:mm", Locale.KOREAN)
            .withZone(LottoConfig.ZONE);

    private LottoEmbedFactory() {
    }

    // ===== 구매 =====

    /** 구매 확인 화면: 번호, 총액, 구매 후 잔액, 남은 구매 가능 장수 */
    public static MessageEmbed confirm(LottoService.Purchase preview) {
        LottoRound round = preview.round();
        return new EmbedBuilder()
                .setTitle(TITLE + " · " + round.roundNo() + "회 구매 확인")
                .setDescription("아래 번호로 구매할까요? 60초 안에 **구매 확인**을 눌러 주세요.\n\n" + numberLines(preview.picks()))
                .addField("수량", preview.picks().size() + "장", true)
                .addField("총액", MoneyFormatter.format(preview.total()), true)
                .addField("구매 후 잔액", MoneyFormatter.format(preview.balance() - preview.total()), true)
                .addField("구매 후 남은 구매 가능", preview.remainingAfter(false) + "장", true)
                .addField("추첨", TIME.format(Instant.ofEpochMilli(round.drawAtMillis())) + " (마감 "
                        + TIME.format(Instant.ofEpochMilli(round.closeAtMillis())) + ")", false)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    public static ActionRow confirmRow(long pendingId) {
        return ActionRow.of(
                Button.success(CONFIRM_PREFIX + pendingId, "구매 확인"),
                Button.secondary(CANCEL_PREFIX + pendingId, "취소"));
    }

    /** 구매 완료 화면 */
    public static MessageEmbed purchased(LottoService.Purchase done) {
        return new EmbedBuilder()
                .setTitle(done.round().roundNo() + "회 로또 구매 완료")
                .setDescription(numberLines(done.picks()))
                .addField("총액", MoneyFormatter.format(done.total()), true)
                .addField("구매 후 잔액", MoneyFormatter.format(done.balance()), true)
                .addField("이번 회차 보유", done.owned() + "장 (남은 구매 가능 " + done.remainingAfter(true) + "장)", true)
                .addField("추첨", TIME.format(Instant.ofEpochMilli(done.round().drawAtMillis())), false)
                .setColor(DONE_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    public static MessageEmbed failed(String reason) {
        return closed("구매하지 못했습니다.\n" + reason + "\n재화는 차감되지 않았습니다.");
    }

    public static MessageEmbed canceled() {
        return closed("구매를 취소했습니다. 재화는 차감되지 않았습니다.");
    }

    public static MessageEmbed expired() {
        return closed("확인 시간이 지나 구매가 취소되었습니다. 재화는 차감되지 않았습니다.");
    }

    private static MessageEmbed closed(String text) {
        return new EmbedBuilder().setTitle(TITLE).setDescription(text).setColor(END_COLOR).setFooter("PlayZone").build();
    }

    /** 구매할 수 없는 이유 */
    public static String reason(LottoService.Purchase result) {
        LottoRound round = result.round();
        return switch (result.status()) {
            case OK -> "";
            case INVALID_REQUEST, INVALID_NUMBERS -> result.message().isEmpty()
                    ? "입력을 확인해 주세요." : result.message();
            case CLOSED -> "이번 회차 판매가 마감되었습니다. 추첨이 끝나면 다음 회차를 살 수 있습니다.";
            case LIMIT -> "한 회차에 최대 " + (round == null ? LottoConfig.DEFAULT.maxTicketsPerUser()
                    : round.config().maxTicketsPerUser()) + "장까지 살 수 있습니다. (현재 " + result.owned() + "장)";
            case DUPLICATE -> "이미 같은 번호 조합을 샀습니다.";
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(result.balance(), result.total(),
                    round == null ? LottoConfig.DEFAULT.ticketPrice() : round.config().ticketPrice());
        };
    }

    // ===== 조회 =====

    /** /로또: 추첨 시각, 마감까지 남은 시간, 전체 판매 장수, 내 티켓 */
    public static MessageEmbed status(LottoService.RoundStatus status, long nowMillis) {
        LottoRound round = status.round();
        LottoConfig config = round.config();
        String remaining = nowMillis < round.closeAtMillis()
                ? TimeFormatter.formatDuration(round.closeAtMillis() - nowMillis) : "마감됨 (추첨 대기 중)";
        return new EmbedBuilder()
                .setTitle(TITLE + " · " + round.roundNo() + "회")
                .setDescription(config.minNumber() + "~" + config.maxNumber() + " 중 " + config.pickCount()
                        + "개를 고르는 로또입니다. 장당 " + MoneyFormatter.format(config.ticketPrice()) + ", 1인 최대 "
                        + config.maxTicketsPerUser() + "장")
                .addField("추첨", TIME.format(Instant.ofEpochMilli(round.drawAtMillis())), true)
                .addField("마감까지", remaining, true)
                .addField("전체 판매", status.totalSold() + "장", true)
                .addField("상금", prizeTable(config), false)
                .addField("내 티켓 (" + status.myTickets().size() + "장)", status.myTickets().isEmpty()
                        ? CommandMentions.mention(CommandNames.LOTTO_BUY) + " 로 구매해 보세요!" : ticketLines(status.myTickets(), false), false)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** /내로또: 내 티켓, 지난 당첨 내역, 누적 구매액, 누적 당첨금, 순손익 */
    public static MessageEmbed myLotto(String nickname, LottoService.MyLotto my) {
        return new EmbedBuilder()
                .setTitle(safe(nickname) + "님의 로또")
                .addField(my.round().roundNo() + "회 내 티켓 (" + my.currentTickets().size() + "장)",
                        my.currentTickets().isEmpty() ? "없음" : ticketLines(my.currentTickets(), false), false)
                .addField("지난 당첨 내역", my.winnings().isEmpty() ? "아직 당첨 내역이 없습니다." : ticketLines(my.winnings(), true), false)
                .addField("누적 구매액", MoneyFormatter.format(my.totalSpent()), true)
                .addField("누적 당첨금", MoneyFormatter.format(my.totalWon()), true)
                .addField("순손익", signed(my.netProfit()), true)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** /로또결과: 최근 추첨 번호와 등수별 인원 */
    public static MessageEmbed result(Optional<LottoService.DrawResult> latest) {
        if (latest.isEmpty()) {
            return new EmbedBuilder().setTitle(TITLE + " · 추첨 결과")
                    .setDescription("아직 추첨한 회차가 없습니다.").setColor(INFO_COLOR).setFooter("PlayZone").build();
        }
        return resultEmbed(latest.get(), TITLE + " · " + latest.get().round().roundNo() + "회 추첨 결과");
    }

    /** 추첨 공지: 번호, 등수별 인원, 1등과 2등 당첨자 이름, 총 판매액 */
    public static MessageEmbed announcement(LottoService.DrawResult result) {
        if (!result.drawn()) {
            return new EmbedBuilder().setTitle(TITLE + " · " + result.round().roundNo() + "회")
                    .setDescription("판매된 티켓이 없어 추첨하지 않았습니다.\n" + nextLine(result))
                    .setColor(END_COLOR).setFooter("PlayZone").build();
        }
        EmbedBuilder builder = new EmbedBuilder(resultEmbed(result, result.round().roundNo() + "회 로또 추첨 결과"));
        builder.setDescription(builder.getDescriptionBuilder().toString() + "\n" + nextLine(result));
        return builder.build();
    }

    private static MessageEmbed resultEmbed(LottoService.DrawResult result, String title) {
        LottoConfig config = result.round().config();
        StringBuilder ranks = new StringBuilder();
        for (int rank = 1; rank <= LottoConfig.RANKS; rank++) {
            long prize = rank == 1 ? result.firstPrizeEach() : config.prize(rank);
            ranks.append(rank).append("등 (").append(config.matchesFor(rank)).append("개) · ")
                    .append(result.rankCounts()[rank]).append("장");
            if (result.rankCounts()[rank] > 0) {
                ranks.append(" · 1장당 ").append(MoneyFormatter.format(prize));
            }
            ranks.append('\n');
        }
        return new EmbedBuilder()
                .setTitle(title)
                .setDescription("당첨 번호: **" + result.round().winning().display() + "**")
                .addField("등수별 당첨", ranks.toString().trim(), false)
                .addField("1등 당첨자", names(result.firstWinners()), true)
                .addField("2등 당첨자", names(result.secondWinners()), true)
                .addField("보너스 번호 적중", result.bonusHits() + "장", true)
                .addField("총 판매", result.ticketCount() + "장 · " + MoneyFormatter.format(result.totalSales()), false)
                .setColor(DONE_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    private static String nextLine(LottoService.DrawResult result) {
        return result.nextRound() == null ? "" : "다음 " + result.nextRound().roundNo() + "회 추첨: "
                + TIME.format(Instant.ofEpochMilli(result.nextRound().drawAtMillis()));
    }

    // ===== 설정 =====

    /** 공지 채널로 정해졌을 때 그 채널에 보내는 안내 */
    public static MessageEmbed channelConfigured() {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("이 채널에 매주 " + "일요일 " + LottoConfig.DRAW_TIME + " 로또 추첨 결과를 공지합니다.\n" + CommandMentions.mention(CommandNames.LOTTO_BUY) + " 로 이번 회차 로또를 사 보세요!")
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** /로또설정 결과 안내 (관리자에게만 보인다) */
    public static String settingsSaved(long channelId, boolean sent) {
        if (sent) {
            return "설정 완료: 로또 추첨 결과를 <#" + channelId + "> 채널에 공지합니다. (확인 메시지를 보냈습니다)";
        }
        return "주의: <#" + channelId + "> 채널을 공지 채널로 저장했지만 메시지를 보내지 못했습니다.\n"
                + "봇에게 그 채널의 **채널 보기, 메시지 보내기, 링크 첨부** 권한을 준 뒤 다시 설정해 주세요.\n"
                + "(공지가 실패해도 추첨과 당첨금 지급은 정상 처리되고 " + CommandMentions.mention(CommandNames.LOTTO_RESULT) + " 로 확인할 수 있습니다)";
    }

    // ===== 공통 =====

    static String prizeTable(LottoConfig config) {
        StringBuilder text = new StringBuilder();
        for (int rank = 1; rank <= LottoConfig.RANKS; rank++) {
            text.append(rank).append("등 ").append(config.matchesFor(rank)).append("개 일치 · ")
                    .append(MoneyFormatter.format(config.prize(rank)));
            if (rank == 1) {
                text.append(" (여러 명이면 나눠 받음)");
            }
            text.append('\n');
        }
        return text.toString().trim();
    }

    private static String numberLines(List<LottoNumbers> picks) {
        return picks.stream().map(p -> "`" + p.display() + "`").collect(Collectors.joining("\n"));
    }

    private static String ticketLines(List<LottoTicket> tickets, boolean showRound) {
        return tickets.stream().map(t -> {
            String line = (showRound ? t.roundNo() + "회 " : "") + "`" + t.display() + "`";
            if (t.rank() > 0) {
                line += " · " + t.rank() + "등 " + MoneyFormatter.format(t.payout());
            }
            return line;
        }).collect(Collectors.joining("\n"));
    }

    private static String names(List<String> names) {
        return names.isEmpty() ? "없음" : names.stream().map(LottoEmbedFactory::safe).collect(Collectors.joining(", "));
    }

    private static String signed(long amount) {
        return amount > 0 ? "+" + MoneyFormatter.format(amount)
                : amount < 0 ? "-" + MoneyFormatter.format(-amount) : MoneyFormatter.format(0);
    }

    // ===== 버튼 ID =====

    public static boolean isLottoButton(String id) {
        return id != null && (id.startsWith(CONFIRM_PREFIX) || id.startsWith(CANCEL_PREFIX));
    }

    public static boolean isConfirm(String id) {
        return id != null && id.startsWith(CONFIRM_PREFIX);
    }

    public static Optional<Long> parsePendingId(String id) {
        if (!isLottoButton(id)) {
            return Optional.empty();
        }
        String rest = id.startsWith(CONFIRM_PREFIX) ? id.substring(CONFIRM_PREFIX.length())
                : id.substring(CANCEL_PREFIX.length());
        try {
            return Optional.of(Long.parseLong(rest));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
