package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.AttendanceRankEntry;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.CheckInResult;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** 출석 관련 명령어의 응답 Embed를 만드는 클래스. */
public final class AttendanceEmbedFactory {

    private static final Color SUCCESS_COLOR = new Color(0x57F287);
    private static final Color WARNING_COLOR = new Color(0xFEE75C);
    private static final Color INFO_COLOR = new Color(0x5865F2);
    private static final Color RANKING_COLOR = new Color(0xF1C40F);

    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd (E)", Locale.KOREAN);

    private AttendanceEmbedFactory() {
    }

    /** 출석 성공 (지급된 보상과 현재 잔액을 함께 표시) */
    public static MessageEmbed success(String name, CheckInResult result) {
        return new EmbedBuilder()
                .setAuthor(name)
                .setTitle("출석 완료!")
                .setDescription("출석이 정상적으로 처리되었습니다.\n\n"
                        + "출석 보상: " + MoneyFormatter.format(result.rewardAmount()) + "\n"
                        + "현재 잔액: " + MoneyFormatter.format(result.balance()))
                .addField("출석 날짜", formatDate(result.date()), true)
                .addField("누적 출석", result.totalCount() + "회", true)
                .setColor(SUCCESS_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 오늘 이미 출석함 */
    public static MessageEmbed alreadyCheckedIn(String name, CheckInResult result) {
        return new EmbedBuilder()
                .setTitle("이미 출석했습니다")
                .setDescription(safe(name) + "님은 오늘(" + formatDate(result.date())
                        + ") 이미 출석하셨습니다. 내일 다시 출석해 주세요.")
                .addField("누적 출석", result.totalCount() + "회", true)
                .setColor(WARNING_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 출석 조회 */
    public static MessageEmbed summary(String name, AttendanceSummary summary) {
        return new EmbedBuilder()
                .setTitle("출석 기록")
                .setDescription(safe(name) + "님의 이 서버 출석 기록입니다.")
                .addField("누적 출석", summary.totalCount() + "회", true)
                .addField("최초 출석일", formatDate(summary.firstDate()), true)
                .addField("최근 출석일", formatDate(summary.lastDate()), true)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 출석 기록이 없음 */
    public static MessageEmbed noRecord(String name) {
        return new EmbedBuilder()
                .setTitle("출석 기록")
                .setDescription(safe(name) + "님은 이 서버에서 아직 출석 기록이 없습니다.\n"
                        + CommandMentions.mention(CommandNames.ATTENDANCE) + " 으로 첫 출석을 해 보세요!")
                .setColor(INFO_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 출석 랭킹 */
    public static MessageEmbed ranking(String guildName, List<AttendanceRankEntry> entries) {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle("출석 랭킹")
                .setColor(RANKING_COLOR)
                .setFooter("동점자는 같은 순위입니다 · PlayZone");

        if (entries.isEmpty()) {
            builder.setDescription("아직 이 서버에 출석 기록이 없습니다.\n"
                    + CommandMentions.mention(CommandNames.ATTENDANCE) + " 으로 첫 출석을 해 보세요!");
            return builder.build();
        }

        StringBuilder lines = new StringBuilder(safe(guildName)).append(" 누적 출석 순위\n\n");
        for (AttendanceRankEntry entry : entries) {
            lines.append(rankLabel(entry.rank()))
                    .append(' ')
                    .append(safe(entry.name()))
                    .append(" — ")
                    .append(entry.totalCount())
                    .append("회\n");
        }
        return builder.setDescription(lines.toString()).build();
    }

    private static String rankLabel(int rank) {
        return switch (rank) {
            case 1 -> "1위";
            case 2 -> "2위";
            case 3 -> "3위";
            default -> rank + "위";
        };
    }

    private static String formatDate(LocalDate date) {
        return date.format(DATE_FORMAT);
    }

    /** 이름에 들어 있는 Markdown 문자(*, _ 등)가 서식으로 해석되지 않게 한다. */
    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
