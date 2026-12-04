package com.playzone.command;

import com.playzone.model.BetSettlement;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RaceType;
import com.playzone.service.DuelInviteRegistry;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.List;
import java.util.Locale;

/**
 * 경마 유저 대결 화면(초대, 말 선택, 경주, 결과)과 버튼을 만드는 클래스.
 * 트랙 그림은 PlayZone 대결과 같은 {@link HorseRaceEmbedFactory#trackLine}을 쓴다.
 *
 * 경주 화면의 match는 "도전자의 말 = userHorse, 상대의 말 = aiHorse"로 만든다.
 */
public final class HorseDuelEmbedFactory {

    private static final String TITLE = "경마 유저 대결";
    private static final Color TRACK_COLOR = new Color(0x8B5E3C);
    private static final Color INFO_COLOR = new Color(0x5865F2);
    private static final Color END_COLOR = new Color(0x95A5A6);
    private static final Color WIN_COLOR = new Color(0x57F287);

    private HorseDuelEmbedFactory() {
    }

    // ===== 초대 =====

    public static MessageEmbed invite(String challenger, String opponent, long amount) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("**" + safe(challenger) + "**님이 **" + safe(opponent) + "**님에게 경마 대결을 신청했습니다!\n"
                        + safe(opponent) + "님만 수락하거나 거절할 수 있습니다.")
                .addField("베팅 금액 (각자)", MoneyFormatter.format(amount), true)
                .addField("승자 지급액", MoneyFormatter.format(amount * 2), true)
                .addField("규칙", "• 수락하면 두 사람의 베팅 금액이 동시에 차감됩니다.\n"
                        + "• 각자 서로 다른 말을 고르고 경주를 진행합니다.\n"
                        + "• 이긴 사람이 두 사람의 베팅 금액을 모두 받습니다.\n"
                        + "• 거절하거나 " + DuelInviteRegistry.INVITE_TIMEOUT.toSeconds()
                        + "초 안에 수락하지 않으면 재화는 이동하지 않습니다.", false)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone · 유저 대결")
                .build();
    }

    public static ActionRow inviteRow(long inviteId) {
        return ActionRow.of(
                Button.success(DuelCustomId.acceptId(inviteId), "수락"),
                Button.danger(DuelCustomId.declineId(inviteId), "거절"));
    }

    /** 초대가 거절, 만료, 시작 실패 등으로 끝났을 때의 화면. 재화는 이동하지 않았다. */
    public static MessageEmbed inviteClosed(String reason) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(reason + "\n재화는 이동하지 않았습니다.")
                .setColor(END_COLOR)
                .setFooter("PlayZone · 유저 대결")
                .build();
    }

    // ===== 말 선택 =====

    /**
     * 말 선택 화면. 이미 고른 사람과 말을 보여준다.
     *
     * @param challengerHorse 도전자가 고른 말 (아직이면 null)
     * @param opponentHorse   상대가 고른 말 (아직이면 null)
     */
    public static MessageEmbed selection(String challenger, String opponent, long amount,
                                         Horse challengerHorse, Horse opponentHorse) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("대결이 성사되었습니다! 두 사람 모두 베팅 금액 " + MoneyFormatter.format(amount)
                        + "이 차감되었습니다.\n각자 서로 다른 말을 골라 주세요. 먼저 고른 말은 선택할 수 없습니다.")
                .addField(safe(challenger), challengerHorse == null ? "선택 중..." : challengerHorse.label(), true)
                .addField(safe(opponent), opponentHorse == null ? "선택 중..." : opponentHorse.label(), true)
                .addField("안내", DuelInviteRegistry.INVITE_TIMEOUT.toSeconds()
                        + "초 안에 두 사람이 모두 고르지 않으면 대결이 취소되고 양쪽 모두 전액 환불됩니다.", false)
                .setColor(TRACK_COLOR)
                .setFooter("PlayZone · 유저 대결 · 베팅 " + MoneyFormatter.format(amount))
                .build();
    }

    /** 말 선택 버튼. 이미 누군가 고른 말은 비활성화한다. */
    public static ActionRow selectionRow(long inviteId, Horse takenA, Horse takenB) {
        return ActionRow.of(
                horseButton(inviteId, Horse.WHITE, Horse.WHITE == takenA || Horse.WHITE == takenB, true),
                horseButton(inviteId, Horse.BLACK, Horse.BLACK == takenA || Horse.BLACK == takenB, false));
    }

    private static Button horseButton(long inviteId, Horse horse, boolean taken, boolean light) {
        String id = DuelCustomId.horsePickId(inviteId, horse);
        Button button = (light ? Button.secondary(id, horse.label()) : Button.primary(id, horse.label()));
        return taken ? button.asDisabled() : button;
    }

    /** 선택 시간이 지나 취소되고 환불된 화면 */
    public static MessageEmbed selectionCanceled(String reason, long amount) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(reason + "\n두 사람 모두 베팅 금액 " + MoneyFormatter.format(amount)
                        + "을 전액 환불받았습니다.")
                .setColor(END_COLOR)
                .setFooter("PlayZone · 유저 대결")
                .build();
    }

    // ===== 경주 =====

    public static MessageEmbed raceFrame(String challenger, String opponent, RaceMatch match, RaceFrame frame,
                                         long amount) {
        StringBuilder text = new StringBuilder();
        for (Horse horse : Horse.values()) {
            text.append(lane(challenger, opponent, match, horse, frame.progressOf(horse))).append("\n\n");
        }
        if (!frame.events().isEmpty()) {
            text.append(String.join("\n", frame.events())).append("\n\n");
        }
        text.append("현재 순위: ").append(frame.leader() == null ? "동률"
                : "1위 " + frame.leader().label() + " · 2위 " + frame.leader().opposite().label());
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(text.toString())
                .setColor(TRACK_COLOR)
                .setFooter("PlayZone · 유저 대결 진행 중 · 베팅 " + MoneyFormatter.format(amount))
                .build();
    }

    /**
     * 결과 화면: 두 참가자와 말, 우승자, 베팅 금액, 승자 지급액, 패자 손실액, 양쪽 최종 잔액, 유저 대결 전적.
     *
     * @param settlements {도전자, 상대}의 정산 결과. 정산에 실패했으면 null
     * @param records     {도전자, 상대}의 유저 대결 전적. 기록에 실패했으면 null
     */
    public static MessageEmbed raceResult(String challenger, String opponent, RaceMatch match, long amount,
                                          List<BetSettlement> settlements, List<HorseRaceRecord> records) {
        boolean challengerWon = match.userWon();
        String winner = challengerWon ? challenger : opponent;
        String loser = challengerWon ? opponent : challenger;
        StringBuilder text = new StringBuilder("**" + safe(winner) + "님의 승리입니다!**\n\n");
        for (Horse horse : Horse.values()) {
            text.append(lane(challenger, opponent, match, horse, match.lastFrame().progressOf(horse))).append("\n\n");
        }
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle("유저 대결 결과")
                .setDescription(text.toString().trim())
                .addField("참가자", safe(challenger) + " · " + match.userHorse().label() + "\n"
                        + safe(opponent) + " · " + match.aiHorse().label(), false)
                .addField("우승", safe(winner) + " (" + match.winner().label() + ")", true)
                .addField("베팅 금액 (각자)", MoneyFormatter.format(amount), true)
                .setColor(WIN_COLOR)
                .setFooter("PlayZone · " + RaceType.VS_USER.displayName());
        if (settlements == null) {
            builder.addField("정산 오류", "정산 중 오류가 발생했습니다. 베팅 금액은 다음 봇 시작 때 자동으로 환불됩니다.", false);
        } else {
            BetSettlement first = settlements.get(0);
            BetSettlement second = settlements.get(1);
            BetSettlement winnerSettlement = challengerWon ? first : second;
            builder.addField("승자 지급액", safe(winner) + " +" + MoneyFormatter.format(winnerSettlement.payout()), true)
                    .addField("패자 손실액", safe(loser) + " -" + MoneyFormatter.format(amount), true)
                    .addField("최종 잔액", safe(challenger) + " " + MoneyFormatter.format(first.balanceAfter()) + "\n"
                            + safe(opponent) + " " + MoneyFormatter.format(second.balanceAfter()), false);
        }
        if (records != null) {
            builder.addField("유저 대결 전적", safe(challenger) + " " + recordLine(records.get(0)) + "\n"
                    + safe(opponent) + " " + recordLine(records.get(1)), false);
        }
        return builder.build();
    }

    private static String lane(String challenger, String opponent, RaceMatch match, Horse horse, double progress) {
        int percent = (int) Math.min(100, Math.max(0, progress));
        String owner = horse == match.userHorse() ? challenger : opponent;
        return "**" + horse.trailEmoji() + " " + horse.label() + "** · " + safe(owner) + "\n"
                + HorseRaceEmbedFactory.trackLine(horse, progress) + " `" + percent + "%`";
    }

    private static String recordLine(HorseRaceRecord record) {
        return record.totalRaces() + "전 " + record.wins() + "승 " + record.losses() + "패 ("
                + String.format(Locale.KOREA, "%.1f%%", record.winRatePercent()) + ")";
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
