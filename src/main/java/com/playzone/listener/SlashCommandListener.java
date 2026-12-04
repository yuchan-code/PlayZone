package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.CommandNames;
import com.playzone.command.HelpEmbedFactory;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

/**
 * 슬래시 명령어가 입력되었을 때 호출되는 리스너.
 *
 * 명령어 이름을 확인해서 해당하는 처리를 실행한다.
 * 알 수 없는 명령어는 임의로 처리하지 않고 로그만 남긴다.
 */
public class SlashCommandListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(SlashCommandListener.class);

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case CommandNames.PING -> event.reply("Pong!\nPlayZone이 정상적으로 응답했습니다!").queue();
            // 도움말은 본인에게만 보인다. 서버와 DM 모두에서 쓸 수 있다. (이름이 바뀌기 전과 같다)
            case CommandNames.HELP -> event.replyEmbeds(HelpEmbedFactory.overview())
                    .setComponents(HelpEmbedFactory.menu(event.getUser().getIdLong()))
                    .setEphemeral(true)
                    .queue();
            default -> log.debug("SlashCommandListener 담당이 아닌 명령어입니다: /{}", event.getName());
        }
    }

    /** 도움말 카테고리 메뉴. 명령어를 실행한 사용자만 쓸 수 있다. (DB를 쓰지 않아 바로 응답한다) */
    @Override
    public void onStringSelectInteraction(@NotNull StringSelectInteractionEvent event) {
        Optional<Long> owner = HelpEmbedFactory.menuOwner(event.getComponentId());
        if (owner.isEmpty()) {
            return;   // 다른 기능의 메뉴
        }
        if (owner.get() != event.getUser().getIdLong()) {
            event.reply(CommandMentions.mention(CommandNames.HELP) + " 를 직접 실행해서 확인해 주세요.").setEphemeral(true).queue();
            return;
        }
        String value = event.getValues().isEmpty() ? HelpEmbedFactory.OVERVIEW : event.getValues().get(0);
        event.editMessageEmbeds(HelpEmbedFactory.forSelection(value))
                .setComponents(HelpEmbedFactory.menu(owner.get()))
                .queue();
    }
}
