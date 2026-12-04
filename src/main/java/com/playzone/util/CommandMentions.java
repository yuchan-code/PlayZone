package com.playzone.util;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 슬래시 명령어 멘션(클릭할 수 있는 명령어, 형식 &lt;/이름:ID&gt;)을 보관하는 클래스.
 *
 * - 봇이 명령어를 등록하면(SlashCommandRegistrar) Discord가 돌려준 Command.getAsMention() 값을 저장한다.
 * - mention(이름)은 저장된 멘션을 돌려주고, 아직 없으면(봇 시작 직후, 조회 실패) 예외 없이 "/이름" 일반 텍스트를 돌려준다.
 * - 멘션은 Embed의 설명과 필드 값, 일반 메시지에서만 클릭할 수 있다. 제목, 필드 이름, 푸터, 코드 글자(`) 안에서는
 *   동작하지 않으므로 그런 곳에는 쓰지 않는다. 옵션이 들어간 사용 예시는 멘션 뒤에 코드 글자로 따로 둔다.
 *   예: mention("경마") + " `베팅:금액`"
 * - PlayZone의 명령어는 전역(Global) 명령어이므로 서버와 관계없이 같은 ID를 쓴다.
 * 여러 스레드가 동시에 읽고 쓰므로 ConcurrentHashMap을 쓴다.
 */
public final class CommandMentions {

    private static final Map<String, String> MENTIONS = new ConcurrentHashMap<>();

    private CommandMentions() {
    }

    /** 명령어 멘션. 아직 모르면 "/이름" 일반 텍스트 */
    public static String mention(String commandName) {
        String mention = commandName == null ? null : MENTIONS.get(commandName);
        return mention == null ? "/" + commandName : mention;
    }

    /** Discord에서 받은 멘션을 저장한다. (Command.getAsMention()) */
    public static void put(String commandName, String mention) {
        if (commandName != null && mention != null && !mention.isBlank()) {
            MENTIONS.put(commandName, mention);
        }
    }

    /** 지금까지 저장된 "이름 → 멘션" (이름순) */
    public static Map<String, String> snapshot() {
        return new TreeMap<>(MENTIONS);
    }

    /** 저장된 멘션을 모두 지운다. (테스트용) */
    public static void clear() {
        MENTIONS.clear();
    }
}
