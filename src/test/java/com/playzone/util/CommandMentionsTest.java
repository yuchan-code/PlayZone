package com.playzone.util;

import com.playzone.command.CommandNames;
import com.playzone.command.HelpCatalog;
import com.playzone.command.HelpEmbedFactory;
import com.playzone.command.SlashCommandRegistrar;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 명령어 멘션 보관. Discord에서 ID를 조회하는 부분은 Discord 없이 테스트할 수 없으므로,
 * 못 찾았을 때의 대체 문자열과 보관된 멘션을 화면에 쓰는 방식만 검증한다.
 */
class CommandMentionsTest {

    @AfterEach
    void tearDown() {
        CommandMentions.clear();   // 다른 테스트가 멘션 없는 상태를 기대하므로 항상 지운다
    }

    @Test
    void ID를_모르면_예외_없이_일반_텍스트를_돌려준다() {
        assertEquals("/출석", CommandMentions.mention(CommandNames.ATTENDANCE));
        assertEquals("/없는명령어", CommandMentions.mention("없는명령어"));
        assertEquals("/null", CommandMentions.mention(null));
    }

    @Test
    void 받은_멘션을_돌려주고_다른_명령어는_계속_일반_텍스트이다() {
        CommandMentions.put("출석", "</출석:1234567890123456789>");

        assertEquals("</출석:1234567890123456789>", CommandMentions.mention("출석"));
        assertEquals("/돈줘", CommandMentions.mention("돈줘"));
        assertEquals(Map.of("출석", "</출석:1234567890123456789>"), CommandMentions.snapshot());
    }

    @Test
    void 비어_있는_값은_저장하지_않는다() {
        CommandMentions.put("출석", null);
        CommandMentions.put("돈줘", " ");
        CommandMentions.put(null, "</x:1>");

        assertTrue(CommandMentions.snapshot().isEmpty());
        assertEquals("/출석", CommandMentions.mention("출석"));
    }

    @Test
    void 멘션이_있으면_도움말에_클릭할_수_있는_멘션이_나오고_옵션은_멘션_밖의_코드_글자이다() {
        fillAllMentions();

        String overview = HelpEmbedFactory.overview().toData().toString();
        String game = HelpEmbedFactory.detail(HelpCatalog.Category.GAME).toData().toString();

        assertTrue(overview.contains("</출석:" + id("출석") + "> 하루 한 번 출석하고"), overview);
        assertTrue(game.contains("</경마:" + id("경마") + "> `베팅:금액 [상대:@유저]`"), game);
        assertFalse(game.contains("`</"), "멘션은 코드 글자 안에 있으면 동작하지 않는다");
        assertTrue(overview.contains("</돈줘:" + id("돈줘") + "> 으로 재화를 얻을 수 있습니다."), "공통 규칙도 멘션");
    }

    @Test
    void 멘션이_길어져도_도움말이_Discord_한도를_지킨다() {
        fillAllMentions();

        List<MessageEmbed> screens = new ArrayList<>(List.of(HelpEmbedFactory.overview()));
        for (HelpCatalog.Category category : HelpCatalog.Category.values()) {
            screens.add(HelpEmbedFactory.detail(category));
        }
        for (MessageEmbed screen : screens) {
            assertTrue(screen.getLength() <= MessageEmbed.EMBED_MAX_LENGTH_BOT, screen.getTitle() + " " + screen.getLength());
            for (MessageEmbed.Field field : screen.getFields()) {
                assertTrue(field.getValue().length() <= MessageEmbed.VALUE_MAX_LENGTH,
                        field.getName() + " " + field.getValue().length());
            }
        }
    }

    /** 등록되는 모든 명령어에 Discord 형식의 가장 긴 ID(19자리)로 멘션을 넣는다. */
    private static void fillAllMentions() {
        for (SlashCommandData command : SlashCommandRegistrar.commandDefinitions()) {
            CommandMentions.put(command.getName(), "</" + command.getName() + ":" + id(command.getName()) + ">");
        }
    }

    private static String id(String name) {
        return String.valueOf(1_000_000_000_000_000_000L + Math.abs(name.hashCode()));
    }
}
