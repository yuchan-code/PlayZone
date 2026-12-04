package com.playzone.command;

import com.playzone.util.CommandMentions;
import com.playzone.model.BalanceRankEntry;
import com.playzone.model.GameRecord;
import com.playzone.model.GameType;
import com.playzone.model.UserGameProfile;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;

import java.awt.Color;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 통합 유저 프로필(/내정보)과 잔액 랭킹(/랭킹) 화면을 만드는 클래스.
 *
 * /내정보는 순수 승패 기록만 보여준다. /랭킹은 보유 금액 순위를 보여준다.
 */
public final class UserStatsEmbedFactory {

    private static final String PLAYZONE_NAME = "PlayZone";
    private static final Color PROFILE_COLOR = new Color(0x5865F2);
    private static final Color RANKING_COLOR = new Color(0xF1C40F);

    /** 게임 시작 명령어 안내 (기록이 없을 때) */
    private static String howToStart() {
        return CommandMentions.mention(CommandNames.HORSE_RACE) + " · " + CommandMentions.mention(CommandNames.CARD_DUEL) + " · " + CommandMentions.mention(CommandNames.CARD21) + " · " + CommandMentions.mention(CommandNames.NUMBER_GUESS) + " 로 게임을 시작해 보세요!";
    }

    private UserStatsEmbedFactory() {
    }

    // ===== /내정보 =====

    /** /내정보 화면. 기록이 없으면 시작 방법을 안내한다. */
    public static MessageEmbed profile(String nickname, String avatarUrl, UserGameProfile profile) {
        EmbedBuilder builder = new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle(safe(nickname) + "님의 게임 정보")
                .setThumbnail(avatarUrl)
                .setColor(PROFILE_COLOR);

        GameRecord total = profile.total();
        if (total.isEmpty()) {
            return builder.setDescription("아직 이 서버에서 플레이한 게임 기록이 없습니다.\n" + howToStart())
                    .setFooter(PLAYZONE_NAME)
                    .build();
        }

        builder.setDescription("이 서버에서의 전체 게임 기록입니다.")
                .addField("전체 게임", total.totalGames() + "회", true)
                .addField("승 / 패 / 무", total.wins() + "승 " + total.losses() + "패 "
                        + total.draws() + "무", true)
                .addField("전체 승률", formatRate(total.winRatePercent()), true);

        StringBuilder byGame = new StringBuilder();
        for (GameType type : GameType.values()) {
            byGame.append(type.label()).append(" · ").append(recordLine(type, profile.record(type)))
                    .append('\n');
        }
        builder.addField("게임별 전적", byGame.toString(), false);

        builder.addField("최고 연승",
                profile.cardDuelMaxWinStreak() > 0
                        ? GameType.CARD_DUEL.label() + " " + profile.cardDuelMaxWinStreak() + "연승"
                        : "아직 연승 기록이 없습니다.",
                false);

        return builder.setFooter("승률 = 승리 ÷ 전체 게임 (무승부 포함) · 연승은 PlayZone 카드 대결만 기록됩니다 · "
                        + PLAYZONE_NAME)
                .build();
    }

    private static String recordLine(GameType type, GameRecord record) {
        if (record.isEmpty()) {
            return "기록 없음";
        }
        String line = record.totalGames() + "전 " + record.wins() + "승 " + record.losses() + "패";
        if (type != GameType.HORSE_RACE && type != GameType.NUMBER_GUESS) {
            line += " " + record.draws() + "무";   // 경마와 숫자 맞추기는 무승부가 없다.
        }
        return line + " (" + formatRate(record.winRatePercent()) + ")";
    }

    // ===== /랭킹 =====

    /** 랭킹이 비었을 때 돈을 버는 방법 안내 */
    private static String howToEarn() {
        return CommandMentions.mention(CommandNames.ATTENDANCE) + " 으로 출석 보상을 받거나 게임에서 베팅해 보세요!";
    }

    /**
     * /랭킹 화면: 보유 금액 순위. 1~3위는 메달, 4위부터는 순위 숫자로 보여준다.
     *
     * @param myRank 명령어를 쓴 사용자의 순위. 잔액이 없으면 비어 있다.
     */
    public static MessageEmbed ranking(String guildName, List<BalanceRankEntry> entries,
                                       Optional<BalanceRankEntry> myRank) {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(safe(guildName) + " 부자 랭킹")
                .setColor(RANKING_COLOR)
                .setFooter("순위: 보유 금액이 많은 순 (같으면 같은 순위) · " + PLAYZONE_NAME);

        if (entries.isEmpty()) {
            return builder.setDescription("아직 이 서버에 돈을 가진 사람이 없습니다.\n" + howToEarn())
                    .build();
        }

        StringBuilder lines = new StringBuilder();
        for (BalanceRankEntry entry : entries) {
            lines.append(rankLine(entry)).append('\n');
        }
        builder.setDescription(lines.toString());
        builder.addField("내 순위", myRank.map(UserStatsEmbedFactory::rankLine)
                .orElse("아직 보유 금액이 없습니다. " + howToEarn()), false);
        return builder.build();
    }

    /** "🥇 **이름** — 12,000원" */
    static String rankLine(BalanceRankEntry entry) {
        return rankLabel(entry.rank()) + " **" + safe(entry.name()) + "** — "
                + MoneyFormatter.format(entry.balance());
    }

    static String rankLabel(int rank) {
        return switch (rank) {
            case 1 -> "`1위`";
            case 2 -> "`2위`";
            case 3 -> "`3위`";
            default -> "`" + rank + "위`";
        };
    }

    private static String formatRate(double percent) {
        return String.format(Locale.ROOT, "%.1f%%", percent);
    }

    private static String safe(String text) {
        return MarkdownSanitizer.escape(text);
    }
}
