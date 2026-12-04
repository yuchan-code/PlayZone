package com.playzone.listener;

import com.playzone.command.CommandNames;
import com.playzone.command.EconomyEmbedFactory;
import com.playzone.model.MoneyClaimResult;
import com.playzone.service.EconomyService;
import com.playzone.service.MoneyClaimService;
import com.playzone.util.TimeFormatter;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;

/**
 * 경제 시스템 명령어(/잔액, /돈줘)를 처리하는 리스너.
 *
 * Discord에서 받은 정보(서버, 사용자)를 Service에 전달하고 결과를 Embed로 응답한다.
 * 조회와 지급은 항상 "명령어를 실행한 서버"의 "명령어를 실행한 본인" 기준이다.
 */
public class EconomyCommandListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(EconomyCommandListener.class);

    private final EconomyService economyService;
    private final MoneyClaimService moneyClaimService;

    public EconomyCommandListener(EconomyService economyService,
                                  MoneyClaimService moneyClaimService) {
        this.economyService = economyService;
        this.moneyClaimService = moneyClaimService;
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case CommandNames.BALANCE -> handle(event, this::showBalance);
            case CommandNames.MONEY_CLAIM -> handle(event, this::claimMoney);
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

    private void showBalance(SlashCommandInteractionEvent event) throws SQLException {
        Member member = event.getMember();
        long balance = economyService.getBalance(
                event.getGuild().getIdLong(), member.getIdLong());
        event.replyEmbeds(EconomyEmbedFactory.balance(
                member.getEffectiveName(), member.getEffectiveAvatarUrl(), balance)).queue();
    }

    private void claimMoney(SlashCommandInteractionEvent event) throws SQLException {
        Guild guild = event.getGuild();
        Member member = event.getMember();

        MoneyClaimResult result = moneyClaimService.claim(
                guild.getIdLong(), guild.getName(),
                member.getIdLong(), member.getUser().getName(), member.getEffectiveName());

        if (result.success()) {
            event.replyEmbeds(EconomyEmbedFactory.moneyClaimed(
                    member.getEffectiveName(), member.getEffectiveAvatarUrl(),
                    result.rewardAmount(), result.balance(),
                    TimeFormatter.formatDuration(MoneyClaimService.COOLDOWN.toMillis()))).queue();
        } else {
            // 쿨타임 안내는 본인에게만 보여 채널이 어수선해지지 않게 한다.
            event.replyEmbeds(EconomyEmbedFactory.moneyCooldown(
                            member.getEffectiveName(), member.getEffectiveAvatarUrl(),
                            TimeFormatter.formatDuration(result.remainingMillis())))
                    .setEphemeral(true).queue();
        }
    }

    /** SQLException을 던질 수 있는 명령어 처리 동작 */
    @FunctionalInterface
    private interface CommandAction {
        void run(SlashCommandInteractionEvent event) throws SQLException;
    }
}
