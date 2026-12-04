package com.playzone.command;

import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** /프로필 명령어 정의와 Embed가 Discord(JDA) 규칙에 맞게 만들어지는지 확인한다. */
class ProfileCommandSpecTest {

    private static final String AVATAR = "https://cdn.discordapp.com/embed/avatars/0.png";

    @Test
    void 프로필_명령어와_한글_선택_옵션이_JDA_검증을_통과한다() {
        SlashCommandData data = assertDoesNotThrow(() ->
                Commands.slash(CommandNames.PROFILE, "프로필을 확인합니다.")
                        .addOptions(new OptionData(OptionType.USER, CommandNames.PROFILE_OPTION_USER,
                                "프로필을 볼 사용자 (생략하면 내 프로필)", false))
                        .setContexts(InteractionContextType.GUILD));

        assertEquals("프로필", data.getName());
        assertEquals(1, data.getOptions().size());
        assertEquals("사용자", data.getOptions().get(0).getName());
        assertEquals(OptionType.USER, data.getOptions().get(0).getType());
        assertFalse(data.getOptions().get(0).isRequired());   // 생략하면 본인
    }

    @Test
    void 프로필_Embed에_닉네임_사용자명_출석_정보가_들어간다() {
        MessageEmbed embed = ProfileEmbedFactory.create("민수", "minsu", AVATAR, 12, 5);

        assertEquals(AVATAR, embed.getThumbnail().getUrl());
        assertEquals("민수", embed.getAuthor().getName());
        assertEquals(AVATAR, embed.getAuthor().getIconUrl());

        assertEquals("민수", fieldValue(embed, "닉네임"));
        assertEquals("@minsu", fieldValue(embed, "사용자명"));
        assertEquals("12회", fieldValue(embed, "누적 출석"));
        assertEquals("5일", fieldValue(embed, "연속 출석"));
    }

    @Test
    void 출석_기록이_없는_사용자도_0으로_표시된다() {
        MessageEmbed embed = ProfileEmbedFactory.create("신규", "newbie", AVATAR, 0, 0);

        assertEquals("0회", fieldValue(embed, "누적 출석"));
        assertEquals("0일", fieldValue(embed, "연속 출석"));
    }

    @Test
    void 이름의_마크다운_문자는_이스케이프된다() {
        MessageEmbed embed = ProfileEmbedFactory.create("*굵게*", "_italic_", AVATAR, 1, 1);

        assertEquals("\\*굵게\\*", fieldValue(embed, "닉네임"));
        assertEquals("@\\_italic\\_", fieldValue(embed, "사용자명"));
    }

    /** 이름이 일치하는 필드의 값을 반환한다. */
    private static String fieldValue(MessageEmbed embed, String fieldName) {
        return embed.getFields().stream()
                .filter(field -> fieldName.equals(field.getName()))
                .map(MessageEmbed.Field::getValue)
                .findFirst()
                .orElseThrow(() -> new AssertionError("필드가 없습니다: " + fieldName));
    }
}
