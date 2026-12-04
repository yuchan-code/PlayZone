package com.playzone.command;

import com.playzone.util.CommandMentions;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.entities.MessageEmbed;

import java.awt.Color;
import java.util.Optional;

/**
 * /도움말 화면을 만드는 클래스. 내용의 원본은 {@link HelpCatalog} 한 곳에 있다.
 *
 * - 첫 화면: PlayZone 소개, 공통 규칙, 카테고리별 명령어와 한 줄 설명
 * - 자세히 보기: 카테고리 Select Menu로 고른 카테고리의 사용법과 주요 규칙
 * 메뉴 ID: help-category:사용자ID (명령어를 실행한 사용자만 쓸 수 있다)
 */
public final class HelpEmbedFactory {

    private static final Color EMBED_COLOR = new Color(0x5865F2);

    /** 메뉴 ID 접두어 */
    public static final String MENU = "help-category";

    /** 메뉴에서 첫 화면으로 돌아가는 선택지 값 */
    public static final String OVERVIEW = "overview";

    // 객체를 만들 필요가 없는 유틸리티 클래스이므로 생성자를 막는다.
    private HelpEmbedFactory() {
    }

    /** 첫 화면: 소개, 공통 규칙, 카테고리별 명령어 목록 */
    public static MessageEmbed overview() {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle("PlayZone 도움말")
                .setDescription("PlayZone은 출석, 재화, 미니게임, 로또를 즐길 수 있는 디스코드 봇입니다.\n\n"
                        + "**공통 규칙**\n" + bullets(HelpCatalog.commonRules()))
                .setColor(EMBED_COLOR)
                .setFooter("아래 메뉴에서 카테고리를 고르면 자세한 규칙을 볼 수 있습니다 · PlayZone");
        for (HelpCatalog.Category category : HelpCatalog.Category.values()) {
            StringBuilder lines = new StringBuilder();
            for (HelpCatalog.Entry entry : HelpCatalog.entries(category)) {
                lines.append(CommandMentions.mention(entry.command())).append(' ').append(entry.summary());
                if (entry.adminOnly()) {
                    lines.append(" (관리자 전용)");
                }
                lines.append('\n');
            }
            builder.addField(category.title(), lines.toString().trim(), false);
        }
        return builder.build();
    }

    /** 카테고리 자세히 보기: 명령어마다 사용법과 주요 규칙 */
    public static MessageEmbed detail(HelpCatalog.Category category) {
        EmbedBuilder builder = new EmbedBuilder()
                .setTitle("PlayZone 도움말 · " + category.title())
                .setColor(EMBED_COLOR)
                .setFooter("메뉴에서 다른 카테고리를 고르거나 처음 화면으로 돌아갈 수 있습니다 · PlayZone");
        for (HelpCatalog.Entry entry : HelpCatalog.entries(category)) {
            // 사용법: 클릭할 수 있는 명령어 멘션 + 옵션은 코드 글자로 따로 (멘션은 코드 글자 안에서 동작하지 않는다)
            StringBuilder text = new StringBuilder(CommandMentions.mention(entry.command()));
            if (!entry.options().isEmpty()) {
                text.append(" `").append(entry.options()).append('`');
            }
            text.append('\n').append(entry.summary());
            if (!entry.rules().isEmpty()) {
                text.append('\n').append(bullets(entry.rules()));
            }
            builder.addField("/" + entry.command() + (entry.adminOnly() ? " (관리자 전용)" : ""),
                    text.toString(), false);
        }
        return builder.build();
    }

    /** 카테고리 선택 메뉴 */
    public static ActionRow menu(long userId) {
        StringSelectMenu.Builder menu = StringSelectMenu.create(MENU + ":" + userId)
                .setPlaceholder("카테고리별 자세히 보기")
                .addOption("처음 화면", OVERVIEW, "모든 명령어 목록");
        for (HelpCatalog.Category category : HelpCatalog.Category.values()) {
            menu.addOption(category.title(), category.key());
        }
        return ActionRow.of(menu.build());
    }

    /** 메뉴 ID의 사용자 ID. 도움말 메뉴가 아니면 비어 있다. */
    public static Optional<Long> menuOwner(String componentId) {
        if (componentId == null || !componentId.startsWith(MENU + ":")) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(componentId.substring(MENU.length() + 1)));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 메뉴에서 고른 값에 맞는 화면 */
    public static MessageEmbed forSelection(String value) {
        HelpCatalog.Category category = HelpCatalog.Category.fromKey(value);
        return category == null ? overview() : detail(category);
    }

    private static String bullets(java.util.List<String> lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            text.append("• ").append(line).append('\n');
        }
        return text.toString().trim();
    }
}
