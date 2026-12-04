package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.BetMessages;
import com.playzone.command.CommandNames;
import com.playzone.command.NumberGuessCustomId;
import com.playzone.command.NumberGuessEmbedFactory;
import com.playzone.model.NumberGuessGame;
import com.playzone.model.NumberGuessPreview;
import com.playzone.model.RacePlayer;
import com.playzone.service.NumberGuessRules;
import com.playzone.service.NumberGuessService;
import com.playzone.service.NumberGuessService.GuessResult;
import com.playzone.service.NumberGuessService.StartResult;
import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.Clock;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * /숫자맞추기, /숫자전적 명령어와 숫자 맞추기 버튼(게임 시작, 숫자 선택)을 처리하는 리스너.
 *
 * 규칙, 정답, 정산, 전적은 NumberGuessService가, 화면은 NumberGuessEmbedFactory가 담당한다.
 * 이 클래스는 지갑을 직접 바꾸지 않는다.
 *
 * 흐름
 * 1. /숫자맞추기 베팅:금액 → 금액과 잔액을 확인하고 안내 화면과 [게임 시작하기]. 차감하지 않는다.
 * 2. 게임 시작하기 → 정답 생성, 게임 기록, 보관 금액(3B) 차감을 한 번에 하고 진행 화면으로 바꾼다.
 *    진행 화면을 보여주지 못하면 게임을 취소하고 전액 환불한다.
 * 3. 숫자 버튼 → 맞으면 정산하고 결과 화면, 틀리면 그 숫자를 비활성화한다. 5번째도 틀리면 실패로 정산한다.
 * 4. 3분 동안 고르지 않으면 남은 기회를 자동 진행해 정산한다.
 * 시작 뒤에는 메시지 수정이 실패하거나 메시지가 지워져도 정해진 결과대로 정산한다.
 */
public class NumberGuessListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(NumberGuessListener.class);

    /** 안내 화면의 [게임 시작하기] 버튼이 유효한 시간(밀리초) */
    static final long START_TIMEOUT_MILLIS = 5 * 60_000;

    /** 마지막 선택 뒤 자동 진행을 확인하기까지의 시간(밀리초). 서비스의 방치 기준보다 약간 길다. */
    static final long AUTO_FINISH_DELAY_MILLIS = NumberGuessService.IDLE_TIMEOUT.toMillis() + 2_000;

    private final NumberGuessService service;
    private final ScheduledExecutorService scheduler;
    private final Clock clock;

    public NumberGuessListener(NumberGuessService service, ScheduledExecutorService scheduler) {
        this(service, scheduler, Clock.systemUTC());
    }

    public NumberGuessListener(NumberGuessService service, ScheduledExecutorService scheduler, Clock clock) {
        this.service = service;
        this.scheduler = scheduler;
        this.clock = clock;
    }

    // ===== 명령어 =====

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case CommandNames.NUMBER_GUESS -> showIntro(event);
            case CommandNames.NUMBER_GUESS_RECORD -> showRecord(event);
            default -> {
                // 다른 명령어는 다른 리스너가 처리한다.
            }
        }
    }

    private void showIntro(SlashCommandInteractionEvent event) {
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        OptionMapping betOption = event.getOption(CommandNames.NUMBER_GUESS_OPTION_BET);
        if (betOption == null) {
            event.reply(BetMessages.betRequired(CommandNames.NUMBER_GUESS, CommandNames.NUMBER_GUESS_OPTION_BET,
                    NumberGuessRules.MIN_BET)).setEphemeral(true).queue();
            return;
        }
        long userId = event.getUser().getIdLong();
        try {
            NumberGuessPreview preview = service.previewBet(event.getGuild().getIdLong(), userId,
                    betOption.getAsLong());
            if (!preview.ok()) {
                event.reply(previewErrorMessage(preview)).setEphemeral(true).queue();
                return;
            }
            event.replyEmbeds(NumberGuessEmbedFactory.intro(preview))
                    .addComponents(NumberGuessEmbedFactory.startRow(userId,
                            clock.millis() + START_TIMEOUT_MILLIS, preview.amount()))
                    .queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    static String previewErrorMessage(NumberGuessPreview preview) {
        return switch (preview.status()) {
            case AMOUNT_TOO_LOW -> BetMessages.amountTooLow(NumberGuessRules.MIN_BET, preview.amount());
            case AMOUNT_TOO_HIGH -> "최대 베팅 금액은 " + MoneyFormatter.format(NumberGuessRules.ABSOLUTE_MAX_BET)
                    + "입니다.";
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(preview.balance(), preview.heldAmount(),
                    NumberGuessRules.heldAmount(NumberGuessRules.MIN_BET))
                    + "\n숫자 맞추기는 베팅 금액의 3배를 보관하므로 지금 걸 수 있는 최대 금액은 "
                    + MoneyFormatter.format(preview.maxBet()) + "입니다.";
            case OK -> "";
        };
    }

    private void showRecord(SlashCommandInteractionEvent event) {
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        Member member = event.getMember();
        try {
            event.replyEmbeds(NumberGuessEmbedFactory.record(member.getEffectiveName(),
                    member.getEffectiveAvatarUrl(),
                    service.getRecord(event.getGuild().getIdLong(), member.getIdLong()))).queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    // ===== 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String componentId = event.getComponentId();
        if (!NumberGuessCustomId.isNumberGuessButton(componentId)) {
            return;   // 다른 기능의 버튼
        }
        if (!event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        if (NumberGuessCustomId.isStart(componentId)) {
            handleStart(event);
        } else {
            handlePick(event);
        }
    }

    private void handleStart(ButtonInteractionEvent event) {
        Optional<NumberGuessCustomId.Start> parsed = NumberGuessCustomId.parseStart(event.getComponentId());
        if (parsed.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        NumberGuessCustomId.Start start = parsed.get();
        if (event.getUser().getIdLong() != start.userId()) {
            event.reply("이 게임을 연 사용자만 시작할 수 있습니다. " + CommandMentions.mention(CommandNames.NUMBER_GUESS) + " 로 직접 시작해 보세요.").setEphemeral(true).queue();
            return;
        }
        if (clock.millis() > start.expiresAtMillis()) {
            event.editMessageEmbeds(NumberGuessEmbedFactory.expired())
                    .setComponents(Collections.emptyList()).queue();
            return;
        }

        Guild guild = event.getGuild();
        Member member = event.getMember();
        RacePlayer player = new RacePlayer(member.getIdLong(), member.getUser().getName(),
                member.getEffectiveName());
        StartResult started;
        try {
            started = service.start(guild.getIdLong(), guild.getName(), player, start.betAmount());
        } catch (SQLException e) {
            log.error("숫자 맞추기 시작 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 재화는 차감되지 않았습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
            return;
        }

        switch (started.status()) {
            case AMOUNT_TOO_LOW -> {
                event.reply(BetMessages.amountTooLow(NumberGuessRules.MIN_BET, start.betAmount()))
                        .setEphemeral(true).queue();
                return;
            }
            case AMOUNT_TOO_HIGH -> {
                event.reply("최대 베팅 금액을 넘었습니다.").setEphemeral(true).queue();
                return;
            }
            case INSUFFICIENT_FUNDS -> {
                event.reply(BetMessages.insufficientFunds(started.balance(),
                        NumberGuessRules.heldAmount(start.betAmount()),
                        NumberGuessRules.heldAmount(NumberGuessRules.MIN_BET))
                        + " 재화는 차감되지 않았습니다.").setEphemeral(true).queue();
                return;
            }
            case ALREADY_ACTIVE -> {
                event.reply("이미 진행 중인 숫자 맞추기가 있습니다. 그 메시지에서 숫자를 골라 주세요.")
                        .setEphemeral(true).queue();
                return;
            }
            case STARTED -> {
                // 아래에서 진행 화면을 보여준다.
            }
        }

        NumberGuessGame game = started.game();
        String name = member.getEffectiveName();
        event.editMessageEmbeds(NumberGuessEmbedFactory.inProgress(name, game))
                .setComponents(NumberGuessEmbedFactory.numberRows(game))
                .queue(
                        success -> scheduleAutoFinish(event.getHook(), game.id(), name),
                        failure -> {
                            // 사용자가 게임을 볼 수 없었으므로 취소하고 보관 금액을 전액 환불한다.
                            log.warn("숫자 맞추기 진행 화면을 표시하지 못해 취소하고 환불합니다: {}",
                                    failure.getMessage());
                            cancelAndRefund(game.id());
                        });
    }

    private void cancelAndRefund(long gameId) {
        try {
            service.cancelAndRefund(gameId);
        } catch (SQLException e) {
            log.error("숫자 맞추기 {} 취소와 환불에 실패했습니다. 나중에 자동으로 처리됩니다: {}",
                    gameId, e.getMessage());
        }
    }

    /** 숫자 버튼. 응답 제한 시간(3초)에 걸리지 않도록 먼저 deferEdit()으로 응답한다. */
    private void handlePick(ButtonInteractionEvent event) {
        Optional<NumberGuessCustomId.Pick> parsed = NumberGuessCustomId.parsePick(event.getComponentId());
        if (parsed.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        NumberGuessCustomId.Pick pick = parsed.get();
        if (event.getUser().getIdLong() != pick.userId()) {
            event.reply("게임을 시작한 사용자만 숫자를 고를 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        long guildId = event.getGuild().getIdLong();
        String name = event.getMember().getEffectiveName();
        event.deferEdit().queue(hook -> pickAndShow(hook, guildId, pick, name));
    }

    private void pickAndShow(InteractionHook hook, long guildId, NumberGuessCustomId.Pick pick, String name) {
        try {
            GuessResult result = service.guess(guildId, pick.userId(), pick.gameId(), pick.number());
            switch (result.status()) {
                case CONTINUE -> {
                    showProgress(hook, name, result.game());
                    scheduleAutoFinish(hook, result.game().id(), name);
                }
                case FINISHED -> showResult(hook, name, result);
                case IGNORED -> showProgress(hook, name, result.game());   // 중복 클릭: 현재 상태만 다시 보여준다
                case ALREADY_FINISHED -> showFinished(hook, name, result.game());
                case NOT_FOUND, NOT_OWNER, INVALID_NUMBER ->
                        hook.sendMessage("이 게임에서 숫자를 고를 수 없습니다.").setEphemeral(true).queue();
            }
        } catch (SQLException e) {
            // 트랜잭션이 취소되어 시도도 기록되지 않았다. 다시 누르면 된다.
            log.error("숫자 맞추기 처리 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            hook.sendMessage("일시적인 오류가 발생했습니다. 숫자를 다시 골라 주세요.").setEphemeral(true).queue();
        }
    }

    private void showProgress(InteractionHook hook, String name, NumberGuessGame game) {
        hook.editOriginalEmbeds(NumberGuessEmbedFactory.inProgress(name, game))
                .setComponents(NumberGuessEmbedFactory.numberRows(game))
                .queue(null, failure -> log.warn("숫자 맞추기 진행 화면을 갱신하지 못했습니다: {}",
                        failure.getMessage()));
    }

    private void showResult(InteractionHook hook, String name, GuessResult result) {
        hook.editOriginalEmbeds(NumberGuessEmbedFactory.result(name, result.game(),
                        result.settlement().balanceAfter(), result.record()))
                .setComponents(Collections.emptyList())
                .queue(null, failure -> log.warn("숫자 맞추기 결과 화면을 표시하지 못했습니다: {}",
                        failure.getMessage()));
    }

    /** 이미 끝난 게임: 정답과 결과만 다시 보여준다. (정산은 다시 하지 않는다) */
    private void showFinished(InteractionHook hook, String name, NumberGuessGame game) {
        var embed = game.status() == NumberGuessGame.Status.VOIDED
                ? NumberGuessEmbedFactory.voided(game)
                : NumberGuessEmbedFactory.result(name, game, -1, null);
        hook.editOriginalEmbeds(embed).setComponents(Collections.emptyList())
                .queue(null, failure -> log.debug("끝난 숫자 맞추기 화면 갱신에 실패했습니다."));
    }

    /** 마지막 선택 뒤 일정 시간이 지나도 고르지 않았으면 남은 기회를 자동 진행해 정산한다. */
    private void scheduleAutoFinish(InteractionHook hook, long gameId, String name) {
        scheduler.schedule(() -> {
            try {
                service.finishIfIdle(gameId).ifPresent(result -> showResult(hook, name, result));
            } catch (SQLException | RuntimeException e) {
                log.error("방치된 숫자 맞추기를 자동으로 처리하지 못했습니다. 나중에 다시 처리됩니다: {}",
                        e.getMessage());
            }
        }, AUTO_FINISH_DELAY_MILLIS, TimeUnit.MILLISECONDS);
    }
}
