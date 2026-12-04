package com.playzone.listener;

import com.playzone.command.AttendanceEmbedFactory;
import com.playzone.command.CommandNames;
import com.playzone.model.AttendanceSummary;
import com.playzone.model.CheckInResult;
import com.playzone.service.AttendanceService;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Optional;

/**
 * /출석, /출석조회, /출석랭킹 명령어를 처리하는 리스너.
 *
 * Discord에서 받은 정보(서버, 사용자)를 꺼내 AttendanceService에 전달하고,
 * 결과를 Embed로 응답하는 일만 한다. 출석 규칙은 Service가 담당한다.
 */
public class AttendanceCommandListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(AttendanceCommandListener.class);

    /** 랭킹에 보여줄 최대 인원 */
    private static final int RANKING_SIZE = 10;

    private final AttendanceService attendanceService;

    public AttendanceCommandListener(AttendanceService attendanceService) {
        this.attendanceService = attendanceService;
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case CommandNames.ATTENDANCE -> handle(event, this::checkIn);
            case CommandNames.ATTENDANCE_INFO -> handle(event, this::showSummary);
            case CommandNames.ATTENDANCE_RANKING -> handle(event, this::showRanking);
            default -> {
                // 다른 명령어는 다른 리스너가 처리한다.
            }
        }
    }

    /** 서버 안에서 실행되었는지 확인하고, DB 오류를 한 곳에서 처리한다. */
    private void handle(SlashCommandInteractionEvent event, CommandAction action) {
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        try {
            action.run(event);
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}",
                    event.getName(), e.getMessage());
            if (!event.isAcknowledged()) {
                event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.")
                        .setEphemeral(true).queue();
            }
        }
    }

    private void checkIn(SlashCommandInteractionEvent event) throws SQLException {
        Guild guild = event.getGuild();
        User user = event.getUser();
        String name = displayNameOf(event);

        CheckInResult result = attendanceService.checkIn(
                guild.getIdLong(), guild.getName(),
                user.getIdLong(), user.getName(), name);

        if (result.newlyRecorded()) {
            event.replyEmbeds(AttendanceEmbedFactory.success(name, result)).queue();
        } else {
            // 중복 출석 안내는 본인에게만 보여 채널이 어수선해지지 않게 한다.
            event.replyEmbeds(AttendanceEmbedFactory.alreadyCheckedIn(name, result))
                    .setEphemeral(true).queue();
        }
    }

    private void showSummary(SlashCommandInteractionEvent event) throws SQLException {
        String name = displayNameOf(event);
        // 조회 대상은 "현재 서버의 실행한 사용자"로 고정되어 다른 서버의 기록은 조회되지 않는다.
        Optional<AttendanceSummary> summary = attendanceService.getSummary(
                event.getGuild().getIdLong(), event.getUser().getIdLong());

        if (summary.isPresent()) {
            event.replyEmbeds(AttendanceEmbedFactory.summary(name, summary.get())).queue();
        } else {
            event.replyEmbeds(AttendanceEmbedFactory.noRecord(name)).queue();
        }
    }

    private void showRanking(SlashCommandInteractionEvent event) throws SQLException {
        Guild guild = event.getGuild();
        var entries = attendanceService.getRanking(guild.getIdLong(), RANKING_SIZE);
        event.replyEmbeds(AttendanceEmbedFactory.ranking(guild.getName(), entries)).queue();
    }

    /** 서버 표시 이름(닉네임). 없으면 사용자 이름을 사용한다. */
    private String displayNameOf(SlashCommandInteractionEvent event) {
        Member member = event.getMember();
        return member != null ? member.getEffectiveName() : event.getUser().getName();
    }

    /** SQLException을 던질 수 있는 명령어 처리 동작 */
    @FunctionalInterface
    private interface CommandAction {
        void run(SlashCommandInteractionEvent event) throws SQLException;
    }
}
