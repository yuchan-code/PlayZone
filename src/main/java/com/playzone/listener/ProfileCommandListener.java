package com.playzone.listener;

import com.playzone.command.CommandNames;
import com.playzone.command.ProfileEmbedFactory;
import com.playzone.model.AttendanceSummary;
import com.playzone.service.AttendanceService;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;

/**
 * /프로필 명령어를 처리하는 리스너.
 *
 * 프로필 사진, 닉네임, 사용자명은 Discord의 Member 정보에서 읽고,
 * 출석 횟수와 연속 출석은 AttendanceService에서 가져온다.
 * 조회는 항상 "명령어를 실행한 서버" 기준이다.
 */
public class ProfileCommandListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(ProfileCommandListener.class);

    private final AttendanceService attendanceService;

    public ProfileCommandListener(AttendanceService attendanceService) {
        this.attendanceService = attendanceService;
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        if (!CommandNames.PROFILE.equals(event.getName())) {
            return;
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }

        Member target = resolveTarget(event);
        if (target == null) {
            event.reply("이 서버에서 해당 사용자를 찾을 수 없습니다.").setEphemeral(true).queue();
            return;
        }

        try {
            long guildId = event.getGuild().getIdLong();
            long userId = target.getIdLong();

            long totalAttendance = attendanceService.getSummary(guildId, userId)
                    .map(AttendanceSummary::totalCount)
                    .orElse(0L);
            int streak = attendanceService.getCurrentStreak(guildId, userId);

            event.replyEmbeds(ProfileEmbedFactory.create(
                    target.getEffectiveName(),
                    target.getUser().getName(),
                    target.getEffectiveAvatarUrl(),
                    totalAttendance,
                    streak)).queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}",
                    event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
        }
    }

    /** 옵션으로 지정한 사용자를, 옵션이 없으면 명령어를 실행한 본인을 반환한다. */
    private Member resolveTarget(SlashCommandInteractionEvent event) {
        OptionMapping option = event.getOption(CommandNames.PROFILE_OPTION_USER);
        if (option == null) {
            return event.getMember();
        }
        // 지정한 사용자가 이 서버의 멤버가 아니면 null이다.
        return option.getAsMember();
    }
}
