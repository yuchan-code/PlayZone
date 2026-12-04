package com.playzone.listener;

import com.playzone.command.CommandNames;
import com.playzone.command.UserStatsEmbedFactory;
import com.playzone.model.UserGameProfile;
import com.playzone.service.UserStatsService;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;

/**
 * /내정보, /랭킹 명령어를 처리하는 리스너.
 *
 * 전적 조회와 잔액 순위 계산은 UserStatsService가, 화면은 UserStatsEmbedFactory가 담당한다.
 * 조회만 하고 아무 것도 기록하지 않는다.
 */
public class UserStatsListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(UserStatsListener.class);

    private final UserStatsService service;

    public UserStatsListener(UserStatsService service) {
        this.service = service;
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        String name = event.getName();
        if (!CommandNames.MY_INFO.equals(name) && !CommandNames.RANKING.equals(name)) {
            return;   // 다른 명령어는 다른 리스너가 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        try {
            if (CommandNames.MY_INFO.equals(name)) {
                showProfile(event);
            } else {
                showRanking(event);
            }
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", name, e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    /** /내정보: 이 서버에서의 본인 통합 게임 기록 */
    private void showProfile(SlashCommandInteractionEvent event) throws SQLException {
        Member member = event.getMember();
        UserGameProfile profile = service.getProfile(event.getGuild().getIdLong(), member.getIdLong());
        event.replyEmbeds(UserStatsEmbedFactory.profile(
                member.getEffectiveName(), member.getEffectiveAvatarUrl(), profile)).queue();
    }

    /** /랭킹: 이 서버의 잔액 TOP 10과 본인 순위 */
    private void showRanking(SlashCommandInteractionEvent event) throws SQLException {
        Guild guild = event.getGuild();
        long userId = event.getUser().getIdLong();
        event.replyEmbeds(UserStatsEmbedFactory.ranking(guild.getName(),
                service.getRanking(guild.getIdLong()),
                service.getUserRank(guild.getIdLong(), userId))).queue();
    }
}
