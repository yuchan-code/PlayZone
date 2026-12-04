package com.playzone.command;

import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /도움말: 등록된 명령어와 도움말 내용의 일치, Discord 한도, 이모지 없음, 명령어 정의, 예전 help 이름 제거를 검증한다. */
class HelpScreenTest {

    /** 실제로 등록되는 명령어 이름 (SlashCommandRegistrar가 등록하는 목록 그대로) */
    private static Set<String> registeredNames() {
        return SlashCommandRegistrar.commandDefinitions().stream().map(SlashCommandData::getName)
                .collect(Collectors.toSet());
    }

    private static Set<String> helpNames() {
        return HelpCatalog.entries().stream().map(HelpCatalog.Entry::command).collect(Collectors.toSet());
    }

    private static List<MessageEmbed> allScreens() {
        List<MessageEmbed> screens = new ArrayList<>();
        screens.add(HelpEmbedFactory.overview());
        for (HelpCatalog.Category category : HelpCatalog.Category.values()) {
            screens.add(HelpEmbedFactory.detail(category));
        }
        return screens;
    }

    // (a) 등록된 모든 명령어가 도움말에 있다. 제외하는 명령어는 없다. (/ping도 기본 카테고리에 안내한다)
    @Test
    void 등록된_모든_명령어가_도움말에_빠짐없이_있다() {
        Set<String> missing = new HashSet<>(registeredNames());
        missing.removeAll(helpNames());

        assertEquals(Set.of(), missing, "도움말에 빠진 명령어");
        assertEquals(registeredNames().size(), HelpCatalog.entries().size(), "같은 명령어가 두 번 들어가면 안 된다");
    }

    // (b) 도움말에는 등록되지 않은 명령어가 없다. 화면에 `/이름` 형태로 나오는 모든 명령어도 등록된 것이다.
    @Test
    void 도움말에는_등록되지_않은_명령어가_없다() {
        Set<String> unknown = new HashSet<>(helpNames());
        unknown.removeAll(registeredNames());
        assertEquals(Set.of(), unknown);

        // 화면에 나오는 명령어: 멘션 </이름:ID> 또는 일반 텍스트 /이름. 코드 글자(`옵션`) 안과 "맞음/틀림", "1/3" 같은 글자는 제외한다.
        Pattern command = Pattern.compile("(?:</|(?<![\\p{L}\\p{N}/<])/)([\\p{L}][\\p{L}\\p{N}]*)");
        for (MessageEmbed screen : allScreens()) {
            Matcher m = command.matcher(screenTextWithoutCode(screen));
            while (m.find()) {
                assertTrue(registeredNames().contains(m.group(1)), "등록되지 않은 명령어: /" + m.group(1));
            }
        }
    }

    /** 설명, 필드 이름과 값에서 코드 글자(`...`) 부분을 뺀 글자 */
    private static String screenTextWithoutCode(MessageEmbed screen) {
        StringBuilder text = new StringBuilder(String.valueOf(screen.getDescription()));
        screen.getFields().forEach(f -> text.append('\n').append(f.getName()).append('\n').append(f.getValue()));
        return text.toString().replaceAll("`[^`]*`", "");
    }

    // (c) Discord Embed 한도: 필드 25개, 필드 이름 256자, 필드 값 1,024자, 설명 4,096자, 전체 6,000자
    @Test
    void 모든_도움말_화면이_Discord_한도를_지킨다() {
        for (MessageEmbed screen : allScreens()) {
            assertTrue(screen.getFields().size() <= 25, screen.getTitle());
            assertTrue(screen.getLength() <= MessageEmbed.EMBED_MAX_LENGTH_BOT, screen.getTitle() + " " + screen.getLength());
            assertTrue(screen.getDescription() == null || screen.getDescription().length() <= 4_096);
            for (MessageEmbed.Field field : screen.getFields()) {
                assertTrue(field.getName().length() <= 256, field.getName());
                assertTrue(field.getValue().length() <= 1_024, field.getName() + " " + field.getValue().length());
            }
        }
        StringSelectMenu menu = (StringSelectMenu) HelpEmbedFactory.menu(1).getComponents().get(0);
        assertTrue(menu.getOptions().size() <= 25);
    }

    // (d) 이모지 없음
    @Test
    void 도움말_화면과_메뉴에_이모지가_없다() {
        for (MessageEmbed screen : allScreens()) {
            assertEquals(List.of(), EmojiFreeScreenTest.forbidden(screen.toData().toString(), false), screen.getTitle());
        }
        assertEquals(List.of(), EmojiFreeScreenTest.forbidden(menuText(HelpEmbedFactory.menu(1)), false));
    }

    /** 메뉴에 보이는 모든 글자(안내 문구, 선택지 이름과 설명)와 선택지 이모지 유무 */
    static String menuText(ActionRow row) {
        StringSelectMenu menu = (StringSelectMenu) row.getComponents().get(0);
        StringBuilder text = new StringBuilder(String.valueOf(menu.getPlaceholder()));
        menu.getOptions().forEach(option -> {
            assertTrue(option.getEmoji() == null, "메뉴 선택지에 이모지가 있습니다: " + option.getLabel());
            text.append(' ').append(option.getLabel()).append(' ').append(String.valueOf(option.getDescription()));
        });
        return text.toString();
    }

    // (e) /도움말 명령어 정의가 JDA 검증을 통과한다. (목록을 만드는 과정에서 검증된다)
    @Test
    void 도움말_명령어_정의가_JDA_검증을_통과한다() {
        SlashCommandData help = SlashCommandRegistrar.commandDefinitions().stream()
                .filter(c -> c.getName().equals(CommandNames.HELP)).findFirst().orElseThrow();

        assertEquals("도움말", help.getName());
        assertTrue(help.getOptions().isEmpty());
        assertTrue(help.getContexts().size() > 1, "예전처럼 서버와 DM 모두에서 쓸 수 있다");
    }

    // (f) 예전 help 이름이 등록 목록과 코드에 남아 있지 않다. (예전 명령어를 지우는 목록에만 있다)
    @Test
    void 예전_help_이름은_삭제_목록에만_남아_있다() throws IOException {
        assertFalse(registeredNames().contains("help"));
        assertEquals(Set.of("help"), SlashCommandRegistrar.OBSOLETE_COMMANDS);
        assertTrue(SlashCommandRegistrar.shouldDelete("help", registeredNames()));
        for (String name : registeredNames()) {
            assertFalse(SlashCommandRegistrar.shouldDelete(name, registeredNames()), "지금 등록된 명령어는 지우지 않는다: " + name);
        }
        assertFalse(SlashCommandRegistrar.shouldDelete("다른봇명령", registeredNames()), "목록에 없는 다른 명령어는 지우지 않는다");

        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i).strip();
                    if (line.startsWith("*") || line.startsWith("//") || line.contains("OBSOLETE_COMMANDS = Set.of(\"help\")")) {
                        continue;
                    }
                    if (line.contains("\"help\"") || line.contains("/help")) {
                        found.add(file.getFileName() + ":" + (i + 1) + " " + line);
                    }
                }
            }
        }
        assertEquals(List.of(), found);
    }

    // ===== 화면 내용 =====

    @Test
    void 첫_화면에_소개_공통_규칙_카테고리별_명령어가_있고_관리자_전용이_표시된다() {
        MessageEmbed overview = HelpEmbedFactory.overview();
        String text = overview.toData().toString();

        assertEquals("PlayZone 도움말", overview.getTitle());
        assertTrue(overview.getDescription().contains("서버별로 따로 저장"));
        assertTrue(overview.getDescription().contains("가상 재화"));
        assertTrue(overview.getDescription().contains("베팅이 필요"));
        assertEquals(List.of("기본", "출석과 재화", "프로필과 기록", "게임", "로또와 상점"),
                overview.getFields().stream().map(MessageEmbed.Field::getName).toList());
        assertTrue(text.contains("/로또설정 로또 추첨 결과를 공지할 채널을 정합니다. (관리자 전용)"));
        assertTrue(text.contains("/돈줘 10분마다 1,000원을 받습니다."));
        assertTrue(text.contains("/출석 하루 한 번 출석하고 10,000원을 받습니다."));
    }

    @Test
    void 자세히_보기의_규칙_숫자는_코드의_상수와_같다() {
        String economy = HelpEmbedFactory.detail(HelpCatalog.Category.ECONOMY).toData().toString();
        String game = HelpEmbedFactory.detail(HelpCatalog.Category.GAME).toData().toString();
        String lotto = HelpEmbedFactory.detail(HelpCatalog.Category.LOTTO_SHOP).toData().toString();

        assertTrue(economy.contains("수수료: 금액의 10%(올림, 최소 100원)"), economy);
        assertTrue(economy.contains("하루 5회(한국 시간 자정에 초기화), 같은 사람에게 하루 2회, 송금 간격 1분"), economy);
        assertTrue(economy.contains("3일 이상 출석"), economy);
        assertTrue(game.contains("/경마 `베팅:금액 [상대:@유저]`"), game);   // 명령어는 멘션 자리, 옵션은 코드 글자
        assertTrue(game.contains("최소 1,000원"), game);
        assertTrue(game.contains("1번째 성공 7배") && game.contains("5번째 성공 3배") && game.contains("모두 실패 0배"), game);
        assertTrue(game.contains("J 11, Q 12, K 13, A 14"), game);
        assertTrue(game.contains("무승부는 전액 환불"), game);
        assertTrue(lotto.contains("1~20 중 6개, 장당 10,000원, 한 회차에 1인 최대 10장"), lotto);
        assertTrue(lotto.contains("매주 일요일 21:00(한국 시간), 구매 마감은 추첨 10분 전"), lotto);
        assertTrue(lotto.contains("1등(6개) 77,770,000원"), lotto);
        assertTrue(lotto.contains("로또 보너스 번호(50,000원)"), lotto);
        assertTrue(lotto.contains("/로또설정 (관리자 전용)"), lotto);
    }

    @Test
    void 카테고리_메뉴는_명령어를_실행한_사용자_것이고_고른_화면을_보여준다() {
        ActionRow row = HelpEmbedFactory.menu(42);
        StringSelectMenu menu = (StringSelectMenu) row.getComponents().get(0);

        assertEquals(Optional.of(42L), HelpEmbedFactory.menuOwner(menu.getCustomId()));
        assertTrue(HelpEmbedFactory.menuOwner("shop-bonus-ticket:42").isEmpty());
        assertEquals(List.of("처음 화면", "기본", "출석과 재화", "프로필과 기록", "게임", "로또와 상점"),
                menu.getOptions().stream().map(o -> o.getLabel()).toList());
        assertEquals("PlayZone 도움말 · 게임", HelpEmbedFactory.forSelection("game").getTitle());
        assertEquals("PlayZone 도움말", HelpEmbedFactory.forSelection(HelpEmbedFactory.OVERVIEW).getTitle());
    }
}
