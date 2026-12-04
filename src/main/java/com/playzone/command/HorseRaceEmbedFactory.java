package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.BetPreview;
import com.playzone.model.BetSettlement;
import com.playzone.model.Horse;
import com.playzone.model.HorseRaceRankEntry;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RaceType;
import com.playzone.service.HorseBettingService;
import com.playzone.service.HorseRaceEngine;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 경마 관련 화면(선택, 경주 진행, 결과, 전적)을 만드는 클래스. */
public final class HorseRaceEmbedFactory {

    /** 트랙의 칸 수. 말은 이 칸들 위를 왼쪽에서 오른쪽으로 이동한다. */
    static final int TRACK_CELLS = 14;

    private static final String TITLE = "PLAYZONE HORSE RACE";
    private static final String AI_NAME = "PlayZone";

    private static final Color TRACK_COLOR = new Color(0x8B5E3C);
    private static final Color WIN_COLOR = new Color(0x57F287);
    private static final Color LOSE_COLOR = new Color(0xED4245);
    private static final Color INFO_COLOR = new Color(0x5865F2);

    private HorseRaceEmbedFactory() {
    }

    /**
     * 베팅이 걸린 말 선택 화면. 경주 유형, 베팅 금액, 현재 잔액, 베팅 후 예상 잔액을 보여준다.
     * 이 화면을 보여줄 때는 아직 재화가 차감되지 않는다. 말을 선택하면 경주 시작과 함께 차감된다.
     */
    public static MessageEmbed selection(String userName, BetPreview bet) {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("오늘의 경주가 시작됩니다!\n\n"
                        + "**" + Horse.WHITE.trailEmoji() + " " + Horse.WHITE.label() + "**\n"
                        + "**" + Horse.BLACK.trailEmoji() + " " + Horse.BLACK.label() + "**\n\n"
                        + safe(userName) + "님, 응원할 말을 선택하세요!\n"
                        + AI_NAME + "은 반대편 말을 선택합니다.")
                .addField("경주 유형", RaceType.VS_PLAYZONE.displayName() + " · 베팅", false)
                .addField("베팅 금액", MoneyFormatter.format(bet.amount()), true)
                .addField("현재 잔액", MoneyFormatter.format(bet.balance()), true)
                .addField("베팅 후 예상 잔액", MoneyFormatter.format(bet.balanceAfter()), true)
                .addField("규칙", "말을 선택하면 베팅 금액이 먼저 차감됩니다.\n"
                        + "이기면 원금을 포함해 " + MoneyFormatter.format(bet.amount() * 2)
                        + "을 받고, 지면 베팅 금액을 돌려받지 못합니다.\n"
                        + BetMessages.requiredRule(HorseBettingService.MIN_BET), false)
                .setColor(TRACK_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 선택 시간이 지났을 때 선택 화면을 대체하는 화면 */
    public static MessageEmbed expired() {
        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription("말을 선택하는 시간이 지났습니다.\n"
                        + CommandMentions.mention(CommandNames.HORSE_RACE) + " 로 다시 시작해 주세요.")
                .setColor(TRACK_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /** 말 선택 버튼 두 개 (1번 백마, 2번 흑마). betAmount는 이 경주의 베팅 금액이다. */
    public static ActionRow selectionRow(long userId, long expiresAtMillis, long betAmount) {
        return ActionRow.of(
                button(userId, Horse.WHITE, expiresAtMillis, betAmount, true),
                button(userId, Horse.BLACK, expiresAtMillis, betAmount, false));
    }

    private static Button button(long userId, Horse horse, long expiresAtMillis, long betAmount,
                                 boolean light) {
        String id = new HorseRaceCustomId(userId, horse, expiresAtMillis, betAmount).toId();
        Button button = light ? Button.secondary(id, horse.label()) : Button.primary(id, horse.label());
        return button;
    }

    /** 경주 진행 화면. 진행률에 따라 말이 트랙 위에서 오른쪽으로 이동하고 푸터에 베팅 금액을 보여준다. */
    public static MessageEmbed raceFrame(String userName, RaceMatch match, RaceFrame frame,
                                         long betAmount) {
        StringBuilder text = new StringBuilder();
        for (Horse horse : Horse.values()) {
            text.append(laneText(userName, match, horse, frame.progressOf(horse))).append("\n\n");
        }
        if (!frame.events().isEmpty()) {
            text.append(String.join("\n", frame.events())).append("\n\n");
        }
        text.append("현재 순위: ").append(standings(frame));

        return new EmbedBuilder()
                .setTitle(TITLE)
                .setDescription(text.toString())
                .setColor(TRACK_COLOR)
                .setFooter(betAmount > 0
                        ? "PlayZone · 경주 진행 중 · 베팅 " + MoneyFormatter.format(betAmount)
                        : "PlayZone · 경주 진행 중")
                .build();
    }

    /**
     * 경주 결과 화면.
     *
     * @param record     이번 결과가 반영된 전적. 기록에 실패했으면 null
     * @param betAmount  베팅 금액(원)
     * @param settlement 베팅 정산 결과. 베팅이 있었는데 정산에 실패했으면 null
     */
    public static MessageEmbed raceResult(String userName, RaceMatch match, HorseRaceRecord record,
                                          long betAmount, BetSettlement settlement) {
        RaceFrame last = match.lastFrame();
        Horse winner = match.winner();
        Horse second = winner.opposite();

        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(match.userWon() ? "승리!" : "패배...")
                .setColor(match.userWon() ? WIN_COLOR : LOSE_COLOR)
                .setFooter("PlayZone");

        StringBuilder text = new StringBuilder();
        text.append(match.userWon()
                ? "**" + safe(userName) + "님의 승리입니다!**"
                : "**" + AI_NAME + "의 승리입니다!**").append("\n\n");
        for (Horse horse : Horse.values()) {
            text.append(laneText(userName, match, horse, last.progressOf(horse))).append("\n\n");
        }
        builder.setDescription(text.toString().trim());

        builder.addField("최종 순위",
                "1위 " + winner.label() + " · " + participant(userName, match, winner) + "\n"
                        + "2위 " + second.label() + " · " + participant(userName, match, second),
                false);
        if (betAmount > 0) {
            addBetFields(builder, match, betAmount, settlement);
        }
        if (record != null) {
            builder.addField("내 전적", recordLine(record), false);
        }
        return builder.build();
    }

    /** /경마전적 화면. 총 전적과 경주 유형별 전적을 함께 보여준다. */
    public static MessageEmbed record(String nickname, String avatarUrl,
                                      Map<RaceType, HorseRaceRecord> recordsByType) {
        HorseRaceRecord total = recordsByType.values().stream()
                .reduce(HorseRaceRecord.empty(), HorseRaceRecord::plus);

        EmbedBuilder builder = new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle("경마 전적")
                .setThumbnail(avatarUrl)
                .setColor(INFO_COLOR)
                .setFooter("PlayZone");

        if (total.totalRaces() == 0) {
            builder.setDescription("아직 경마 기록이 없습니다.\n"
                    + CommandMentions.mention(CommandNames.HORSE_RACE) + " 로 첫 경주를 시작해 보세요!");
            return builder.build();
        }
        builder.addField("총 경주", total.totalRaces() + "회", true)
                .addField("승리", total.wins() + "회", true)
                .addField("패배", total.losses() + "회", true)
                .addField("승률", formatRate(total.winRatePercent()), true);
        for (RaceType type : RaceType.values()) {
            HorseRaceRecord record = recordsByType.getOrDefault(type, HorseRaceRecord.empty());
            builder.addField(type.displayName(),
                    record.totalRaces() == 0 ? "기록 없음" : recordLine(record), false);
        }
        return builder.build();
    }

    /**
     * /경마랭킹 화면.
     *
     * @param type 특정 유형의 랭킹이면 그 유형, 전체 합산이면 null
     */
    public static MessageEmbed ranking(String guildName, RaceType type,
                                       List<HorseRaceRankEntry> entries) {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle("경마 랭킹 · " + (type == null ? "전체" : type.displayName()))
                .setColor(INFO_COLOR)
                .setFooter("승수 → 승률 순 · 같으면 같은 순위입니다 · PlayZone");

        if (entries.isEmpty()) {
            builder.setDescription("아직 이 서버에 경마 기록이 없습니다.\n"
                    + CommandMentions.mention(CommandNames.HORSE_RACE) + " 로 첫 경주를 시작해 보세요!");
            return builder.build();
        }

        StringBuilder lines = new StringBuilder(safe(guildName)).append(" 경마 순위\n\n");
        for (HorseRaceRankEntry entry : entries) {
            lines.append(rankLabel(entry.rank())).append(' ')
                    .append(safe(entry.name())).append(" — ")
                    .append(entry.wins()).append("승 ").append(entry.losses()).append("패 (")
                    .append(formatRate(entry.winRatePercent())).append(")\n");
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

    /**
     * 말 한 마리의 트랙 한 줄. 예: 🚩⬜⬜🐎🟫🟫🟫🏁
     *
     * 지나온 칸은 말 색깔, 말의 위치는 🐎, 남은 칸은 🟫로 표시한다.
     * 진행률이 0이면 출발선, 100 이상이면 결승선 바로 앞 칸에 말이 있다.
     */
    public static String trackLine(Horse horse, double progress) {
        double clamped = Math.min(HorseRaceEngine.FINISH, Math.max(0, progress));
        int position = Math.min(TRACK_CELLS - 1,
                (int) (clamped / HorseRaceEngine.FINISH * TRACK_CELLS));

        StringBuilder line = new StringBuilder("🚩");
        for (int cell = 0; cell < TRACK_CELLS; cell++) {
            if (cell < position) {
                line.append(horse.trailEmoji());
            } else if (cell == position) {
                line.append("🐎");
            } else {
                line.append("🟫");
            }
        }
        return line.append("🏁").toString();
    }

    /** 결과 화면에 베팅 정보(선택한 말, 우승한 말, 결과, 베팅 금액, 획득·손실 금액, 최종 잔액)를 더한다. */
    private static void addBetFields(EmbedBuilder builder, RaceMatch match, long betAmount,
                                     BetSettlement settlement) {
        builder.addField("경주 유형", RaceType.VS_PLAYZONE.displayName() + " · 베팅", false)
                .addField("선택한 말", match.userHorse().label(), true)
                .addField("우승한 말", match.winner().label(), true)
                .addField("경주 결과", match.userWon() ? "승리" : "패배", true)
                .addField("베팅 금액", MoneyFormatter.format(betAmount), true);

        if (settlement == null) {
            builder.addField("정산 오류",
                    "베팅 정산 중 오류가 발생했습니다.\n베팅 금액은 다음 봇 시작 때 자동으로 환불됩니다.",
                    false);
            return;
        }
        switch (settlement.status()) {
            case WON -> builder.addField("획득 금액",
                    "+" + MoneyFormatter.format(settlement.payout())
                            + " (원금 " + MoneyFormatter.format(settlement.amount())
                            + " + 순이익 " + MoneyFormatter.format(settlement.netProfit()) + ")",
                    false);
            case LOST -> builder.addField("손실 금액",
                    "-" + MoneyFormatter.format(settlement.amount()), false);
            default -> builder.addField("환불",
                    "베팅 금액 " + MoneyFormatter.format(settlement.payout()) + "을 전액 환불했습니다.",
                    false);
        }
        builder.addField("최종 잔액", MoneyFormatter.format(settlement.balanceAfter()), true);
    }

    private static String laneText(String userName, RaceMatch match, Horse horse, double progress) {
        int percent = (int) Math.min(100, Math.max(0, progress));
        return "**" + horse.trailEmoji() + " " + horse.label() + "** · "
                + participant(userName, match, horse) + "\n"
                + trackLine(horse, progress) + " `" + percent + "%`";
    }

    private static String participant(String userName, RaceMatch match, Horse horse) {
        return horse == match.userHorse() ? safe(userName) : AI_NAME;
    }

    private static String standings(RaceFrame frame) {
        if (frame.leader() == null) {
            return "동률";
        }
        return "1위 " + frame.leader().label() + " · 2위 " + frame.leader().opposite().label();
    }

    private static String recordLine(HorseRaceRecord record) {
        return "총 " + record.totalRaces() + "전 " + record.wins() + "승 " + record.losses()
                + "패 (승률 " + formatRate(record.winRatePercent()) + ")";
    }

    private static String formatRate(double percent) {
        return String.format(Locale.KOREA, "%.1f%%", percent);
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
