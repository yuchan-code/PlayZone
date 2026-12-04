package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.BetMessages;
import com.playzone.command.Card21CustomId;
import com.playzone.command.Card21EmbedFactory;
import com.playzone.command.CommandNames;
import com.playzone.model.BetPreview;
import com.playzone.model.RacePlayer;
import com.playzone.service.Card21Game;
import com.playzone.service.Card21Service;
import com.playzone.service.Card21Service.ActionResult;
import com.playzone.service.Card21Service.StartResult;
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
 * /카드21 명령어와 21점 카드게임 버튼(게임 시작하기, 카드 더 받기, 여기서 멈추기)을 처리하는 리스너.
 *
 * 게임 규칙, 베팅 정산, 전적은 Card21Service가, 화면은 Card21EmbedFactory가 담당하고
 * 이 클래스는 Discord 이벤트를 받아 그것들을 연결하는 일만 한다. (지갑을 직접 바꾸지 않는다)
 *
 * 흐름
 * 1. /카드21 [베팅:금액] → 게임 설명 화면과 [게임 시작하기] 버튼. 이 시점에는 차감도 기록도 하지 않는다.
 * 2. 게임 시작하기 → 베팅 금액을 차감하고 카드를 두 장씩 나눠준 뒤 게임 화면으로 바꾼다. (21점 완성이면 바로 결과)
 *    게임 화면을 보여주지 못하면 게임을 버리고 베팅을 전액 환불한다.
 * 3. 카드 더 받기 / 여기서 멈추기 → 같은 메시지를 수정한다. 끝나면 정산하고 버튼을 비활성화한다.
 * 4. 응답이 없으면 TURN_TIMEOUT 뒤 자동으로 멈추기 처리하고 결과를 보여준다.
 */
public class Card21Listener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(Card21Listener.class);

    /** 안내 화면의 [게임 시작하기] 버튼이 유효한 시간(밀리초) */
    static final long START_TIMEOUT_MILLIS = 5 * 60_000;

    /** 응답이 없는 게임을 자동으로 멈추기 처리하기까지의 시간(밀리초) */
    static final long AUTO_STAND_DELAY_MILLIS = Card21Service.TURN_TIMEOUT.toMillis();

    private final Card21Service service;
    private final ScheduledExecutorService scheduler;
    private final Clock clock;

    public Card21Listener(Card21Service service, ScheduledExecutorService scheduler) {
        this(service, scheduler, Clock.systemUTC());
    }

    public Card21Listener(Card21Service service, ScheduledExecutorService scheduler, Clock clock) {
        this.service = service;
        this.scheduler = scheduler;
        this.clock = clock;
    }

    // ===== /카드21 =====

    /** 게임 설명과 시작 버튼을 보여준다. 베팅 옵션이 있으면 금액과 잔액을 미리 확인해서 부족하면 안내만 한다. */
    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        if (!CommandNames.CARD21.equals(event.getName())) {
            return;   // 다른 명령어는 다른 리스너가 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        long expiresAt = clock.millis() + START_TIMEOUT_MILLIS;
        long userId = event.getUser().getIdLong();
        OptionMapping betOption = event.getOption(CommandNames.CARD21_OPTION_BET);

        if (betOption == null) {
            // 베팅은 필수 옵션이다. 예전 명령어 정보가 남은 클라이언트에서 옵션 없이 오면 안내만 한다.
            event.reply(BetMessages.betRequired(CommandNames.CARD21, CommandNames.CARD21_OPTION_BET,
                    Card21Service.MIN_BET)).setEphemeral(true).queue();
            return;
        }

        long amount = betOption.getAsLong();
        try {
            BetPreview preview = service.previewBet(event.getGuild().getIdLong(), userId, amount);
            if (!preview.ok()) {
                event.reply(previewErrorMessage(preview)).setEphemeral(true).queue();
                return;
            }
            event.replyEmbeds(Card21EmbedFactory.intro(preview))
                    .addComponents(Card21EmbedFactory.startRow(userId, expiresAt, amount))
                    .queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    private static String previewErrorMessage(BetPreview preview) {
        return switch (preview.status()) {
            case AMOUNT_TOO_LOW -> BetMessages.amountTooLow(Card21Service.MIN_BET, preview.amount());
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(
                    preview.balance(), preview.amount(), Card21Service.MIN_BET);
            case OK -> "";
        };
    }

    // ===== 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String componentId = event.getComponentId();
        if (!Card21CustomId.isCard21Button(componentId)) {
            return;   // 다른 기능의 버튼
        }
        if (!event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        if (Card21CustomId.isStart(componentId)) {
            handleStart(event);
        } else {
            handleMove(event);
        }
    }

    /** [게임 시작하기]: 베팅 금액을 차감하고 카드를 나눠준 뒤 게임 화면으로 바꾼다. 게임을 연 사용자만 누를 수 있다. */
    private void handleStart(ButtonInteractionEvent event) {
        Optional<Card21CustomId.Start> parsed = Card21CustomId.parseStart(event.getComponentId());
        if (parsed.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        Card21CustomId.Start start = parsed.get();
        if (start.betAmount() <= 0) {
            // 예전에 게시된 무료 게임 버튼. 게임을 시작하지 않고 재화도 움직이지 않는다.
            event.reply(BetMessages.betRequired(CommandNames.CARD21, CommandNames.CARD21_OPTION_BET,
                    Card21Service.MIN_BET)).setEphemeral(true).queue();
            return;
        }
        if (event.getUser().getIdLong() != start.userId()) {
            event.reply("이 게임을 시작한 사용자만 진행할 수 있습니다. " + CommandMentions.mention(CommandNames.CARD21) + " 로 직접 시작해 보세요.").setEphemeral(true).queue();
            return;
        }
        if (clock.millis() > start.expiresAtMillis()) {
            event.editMessageEmbeds(Card21EmbedFactory.expired())
                    .setComponents(Collections.emptyList()).queue();
            return;
        }

        Guild guild = event.getGuild();
        Member member = event.getMember();
        RacePlayer player = new RacePlayer(
                member.getIdLong(), member.getUser().getName(), member.getEffectiveName());

        StartResult started;
        try {
            started = service.start(guild.getIdLong(), guild.getName(), player, start.betAmount());
        } catch (SQLException e) {
            log.error("21점 카드게임 시작 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 재화는 차감되지 않았습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
            return;
        }

        switch (started.status()) {
            case AMOUNT_TOO_LOW -> {
                event.reply(BetMessages.amountTooLow(Card21Service.MIN_BET, start.betAmount()))
                        .setEphemeral(true).queue();
                return;
            }
            case INSUFFICIENT_FUNDS -> {
                event.reply(BetMessages.insufficientFunds(started.balance(), start.betAmount(),
                                Card21Service.MIN_BET) + " 재화는 차감되지 않았습니다.")
                        .setEphemeral(true).queue();
                return;
            }
            case ALREADY_ACTIVE -> {
                event.reply("이미 진행 중인 21점 카드게임이 있습니다. 그 메시지의 버튼을 눌러 주세요.\n"
                                + "(" + Card21Service.TURN_TIMEOUT.toMinutes()
                                + "분 동안 응답이 없으면 자동으로 멈추기 처리됩니다.)")
                        .setEphemeral(true).queue();
                return;
            }
            case STARTED -> {
                // 아래에서 게임 화면을 보여준다.
            }
        }

        Card21Game.View game = started.game();
        String name = member.getEffectiveName();
        event.editMessageEmbeds(Card21EmbedFactory.game(name, game, started.record(), started.bet()))
                .setComponents(Card21EmbedFactory.buttons(game))
                .queue(
                        success -> {
                            if (!game.finished()) {
                                scheduleAutoStand(event.getHook(), name, game.gameId());
                            }
                        },
                        failure -> {
                            // 사용자가 카드를 볼 수 없었으므로 기록하지 않고 버리며 베팅은 전액 환불한다.
                            log.warn("21점 카드게임 화면을 표시하지 못해 게임을 버립니다: {}",
                                    failure.getMessage());
                            service.discard(game.gameId());
                        });
    }

    /** [카드 더 받기] / [여기서 멈추기] */
    private void handleMove(ButtonInteractionEvent event) {
        Optional<Card21CustomId.Parsed> parsed = Card21CustomId.parse(event.getComponentId());
        if (parsed.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        Card21CustomId.Parsed button = parsed.get();
        long userId = event.getUser().getIdLong();
        if (userId != button.userId()) {
            event.reply("이 게임을 시작한 사용자만 진행할 수 있습니다. " + CommandMentions.mention(CommandNames.CARD21) + " 로 직접 시작해 보세요.").setEphemeral(true).queue();
            return;
        }

        long guildId = event.getGuild().getIdLong();
        ActionResult result = button.move() == Card21CustomId.Move.HIT
                ? service.hit(guildId, userId, button.gameId())
                : service.stand(guildId, userId, button.gameId());

        switch (result.status()) {
            case CONTINUE, FINISHED -> event.editMessageEmbeds(Card21EmbedFactory.game(
                            event.getMember().getEffectiveName(), result.game(), result.record(),
                            result.bet()))
                    .setComponents(Card21EmbedFactory.buttons(result.game()))
                    .queue(null, failure -> log.warn("21점 카드게임 화면을 갱신하지 못했습니다: {}",
                            failure.getMessage()));
            case NOT_FOUND -> event.reply("이미 끝났거나 시간이 지난 게임입니다. " + CommandMentions.mention(CommandNames.CARD21) + " 로 새 게임을 시작해 주세요.").setEphemeral(true).queue();
            case NOT_OWNER -> event.reply("이 게임을 시작한 사용자만 진행할 수 있습니다.")
                    .setEphemeral(true).queue();
        }
    }

    /** 응답이 없는 게임을 일정 시간 뒤 자동으로 멈추기 처리하고 결과 화면으로 바꾼다. */
    private void scheduleAutoStand(InteractionHook hook, String name, long gameId) {
        scheduler.schedule(() -> {
            ActionResult result = service.timeOut(gameId);
            if (result.status() == ActionResult.Status.FINISHED) {
                hook.editOriginalEmbeds(Card21EmbedFactory.game(name, result.game(), result.record(),
                                result.bet()))
                        .setComponents(Card21EmbedFactory.buttons(result.game()))
                        .queue(null, failure -> log.warn("자동으로 끝난 21점 카드게임 화면을 표시하지 못했습니다: {}",
                                failure.getMessage()));
            }
        }, AUTO_STAND_DELAY_MILLIS, TimeUnit.MILLISECONDS);
    }
}
