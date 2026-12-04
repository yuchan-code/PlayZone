package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.BetMessages;
import com.playzone.command.CardDuelCustomId;
import com.playzone.command.CardDuelEmbedFactory;
import com.playzone.command.CommandNames;
import com.playzone.model.BetPreview;
import com.playzone.model.CardDuelBetResult;
import com.playzone.model.CardDuelGame;
import com.playzone.model.CardDuelRecord;
import com.playzone.model.RacePlayer;
import com.playzone.service.CardDuelService;
import com.playzone.service.CardPvpService;
import com.playzone.service.CardDuelService.RevealResult;
import com.playzone.service.CardDuelService.StartResult;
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
 * /카드대결, /카드전적 명령어와 카드 대결 버튼(게임 시작, 결과 확인)을 처리하는 리스너.
 *
 * 게임 규칙, 카드 배분, 베팅 정산, 전적은 CardDuelService가, 화면은 CardDuelEmbedFactory가 담당하고
 * 이 클래스는 Discord 이벤트를 받아 그것들을 연결하는 일만 한다. (지갑을 직접 바꾸지 않는다)
 *
 * 흐름
 * 1. /카드대결 베팅:금액(필수, 무료 게임 없음) → 안내 화면과 [게임 시작하기] 버튼. 이 시점에는 차감도 기록도 하지 않는다.
 * 2. 게임 시작하기 → 카드를 나눠주고(결과까지 저장) 베팅 금액을 차감한 뒤 진행 화면과 [결과 확인하기] 버튼으로 바꾼다.
 *    각자 첫 번째 카드만 화면에 나온다. 진행 화면을 보여주지 못하면 게임을 취소하고 전액 환불한다.
 * 3. 결과 확인하기 → 저장된 카드를 공개하고 결과 화면으로 바꾼다. 정산과 전적은 서비스가 한 번만 처리한다.
 * 4. 결과를 확인하지 않고 방치하면 일정 시간 뒤 자동으로 공개해 정산한다.
 */
public class CardDuelListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(CardDuelListener.class);

    /** 안내 화면의 [게임 시작하기] 버튼이 유효한 시간(밀리초) */
    static final long START_TIMEOUT_MILLIS = 5 * 60_000;

    /** 방치된 게임을 자동으로 공개하기까지의 시간(밀리초). 서비스의 방치 기준보다 약간 길게 잡는다. */
    static final long AUTO_REVEAL_DELAY_MILLIS = CardDuelService.REVEAL_TIMEOUT.toMillis() + 2_000;

    private final CardDuelService service;
    private final CardPvpService pvpService;
    private final ScheduledExecutorService scheduler;
    private final Clock clock;

    public CardDuelListener(CardDuelService service, ScheduledExecutorService scheduler) {
        this(service, null, scheduler, Clock.systemUTC());
    }

    /** pvpService가 있으면 /카드전적에 유저 대결 전적도 함께 보여준다. */
    public CardDuelListener(CardDuelService service, CardPvpService pvpService, ScheduledExecutorService scheduler) {
        this(service, pvpService, scheduler, Clock.systemUTC());
    }

    public CardDuelListener(CardDuelService service, CardPvpService pvpService, ScheduledExecutorService scheduler,
                            Clock clock) {
        this.service = service;
        this.pvpService = pvpService;
        this.scheduler = scheduler;
        this.clock = clock;
    }

    // ===== /카드대결, /카드전적 =====

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case CommandNames.CARD_DUEL -> showIntro(event);
            case CommandNames.CARD_RECORD -> showRecord(event);
            default -> {
                // 다른 명령어는 다른 리스너가 처리한다.
            }
        }
    }

    /**
     * /카드대결: 안내 화면과 시작 버튼을 보여준다. 이 단계에서는 카드를 나눠주지도, 차감하지도, 기록하지도 않는다.
     * 베팅 옵션이 있으면 금액과 잔액을 미리 확인해서 부족하면 안내만 한다.
     */
    private void showIntro(SlashCommandInteractionEvent event) {
        if (event.getOption(CommandNames.OPTION_OPPONENT) != null) {
            return;   // 상대가 있으면 유저 대결(UserDuelListener)이 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        long expiresAt = clock.millis() + START_TIMEOUT_MILLIS;
        long userId = event.getUser().getIdLong();
        OptionMapping betOption = event.getOption(CommandNames.CARD_OPTION_BET);

        if (betOption == null) {
            // 베팅은 필수 옵션이다. 예전 명령어 정보가 남은 클라이언트에서 옵션 없이 오면 안내만 한다.
            event.reply(BetMessages.betRequired(CommandNames.CARD_DUEL, CommandNames.CARD_OPTION_BET,
                    CardDuelService.MIN_BET)).setEphemeral(true).queue();
            return;
        }

        long amount = betOption.getAsLong();
        try {
            BetPreview preview = service.previewBet(event.getGuild().getIdLong(), userId, amount);
            if (!preview.ok()) {
                event.reply(previewErrorMessage(preview)).setEphemeral(true).queue();
                return;
            }
            event.replyEmbeds(CardDuelEmbedFactory.intro(preview))
                    .addComponents(CardDuelEmbedFactory.startRow(userId, expiresAt, amount))
                    .queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    private static String previewErrorMessage(BetPreview preview) {
        return switch (preview.status()) {
            case AMOUNT_TOO_LOW -> BetMessages.amountTooLow(CardDuelService.MIN_BET, preview.amount());
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(
                    preview.balance(), preview.amount(), CardDuelService.MIN_BET);
            case OK -> "";
        };
    }

    /** /카드전적: 이 서버에서의 본인 카드 대결 전적을 보여준다. */
    private void showRecord(SlashCommandInteractionEvent event) {
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        Member member = event.getMember();
        try {
            CardDuelRecord record = service.getRecord(event.getGuild().getIdLong(), member.getIdLong());
            CardDuelRecord pvp = pvpService == null ? CardDuelRecord.empty()
                    : pvpService.getRecord(event.getGuild().getIdLong(), member.getIdLong());
            event.replyEmbeds(CardDuelEmbedFactory.record(
                    member.getEffectiveName(), member.getEffectiveAvatarUrl(), record, pvp)).queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    // ===== 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String componentId = event.getComponentId();
        if (!CardDuelCustomId.isCardDuelButton(componentId)) {
            return;   // 다른 기능의 버튼
        }
        if (!event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        if (CardDuelCustomId.isStart(componentId)) {
            handleStart(event);
        } else {
            handleReveal(event);
        }
    }

    /** [게임 시작하기]: 카드를 나눠주고 진행 화면으로 바꾼다. 게임을 연 사용자만 누를 수 있다. */
    private void handleStart(ButtonInteractionEvent event) {
        Optional<CardDuelCustomId.Start> parsed = CardDuelCustomId.parseStart(event.getComponentId());
        if (parsed.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        if (!parsed.get().hasBet()) {
            // 예전에 게시된 무료 게임 버튼. 게임을 시작하지 않고 재화도 움직이지 않는다.
            event.reply(BetMessages.betRequired(CommandNames.CARD_DUEL, CommandNames.CARD_OPTION_BET,
                    CardDuelService.MIN_BET)).setEphemeral(true).queue();
            return;
        }
        if (event.getUser().getIdLong() != parsed.get().userId()) {
            event.reply("이 게임을 시작한 사용자만 진행할 수 있습니다. " + CommandMentions.mention(CommandNames.CARD_DUEL) + " 로 직접 시작해 보세요.").setEphemeral(true).queue();
            return;
        }
        if (clock.millis() > parsed.get().expiresAtMillis()) {
            event.editMessageEmbeds(CardDuelEmbedFactory.expired())
                    .setComponents(Collections.emptyList()).queue();
            return;
        }

        Guild guild = event.getGuild();
        Member member = event.getMember();
        RacePlayer player = new RacePlayer(
                member.getIdLong(), member.getUser().getName(), member.getEffectiveName());

        StartResult started;
        try {
            // 이 호출에서 게임 생성과 함께 베팅 금액이 차감된다. 실패하면 아무 것도 남지 않는다.
            started = service.startGame(guild.getIdLong(), guild.getName(), player,
                    parsed.get().betAmount());
        } catch (SQLException e) {
            log.error("카드 대결 시작 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 재화는 차감되지 않았습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
            return;
        }

        switch (started.status()) {
            case AMOUNT_TOO_LOW -> {
                event.reply(BetMessages.amountTooLow(CardDuelService.MIN_BET, parsed.get().betAmount()))
                        .setEphemeral(true).queue();
                return;
            }
            case INSUFFICIENT_FUNDS -> {
                event.reply(BetMessages.insufficientFunds(started.balance(), parsed.get().betAmount(),
                                CardDuelService.MIN_BET) + " 재화는 차감되지 않았습니다.")
                        .setEphemeral(true).queue();
                return;
            }
            case ALREADY_ACTIVE -> {
                // 시작 버튼 연타, 또는 이미 진행 중인 게임이 있는 경우. 새 카드를 나눠주지 않고 차감하지도 않는다.
                event.reply("이미 진행 중인 카드 대결이 있습니다. 그 메시지의 결과 확인하기 버튼을 눌러 주세요.\n"
                                + "(결과를 확인하지 않고 "
                                + CardDuelService.REVEAL_TIMEOUT.toMinutes() + "분이 지나면 자동으로 공개됩니다.)")
                        .setEphemeral(true).queue();
                return;
            }
            case STARTED -> {
                // 아래에서 진행 화면을 보여준다.
            }
        }

        // 진행 화면: 첫 번째 카드만 공개한다.
        CardDuelGame game = started.game();
        event.editMessageEmbeds(CardDuelEmbedFactory.inProgress(member.getEffectiveName(), game))
                .setComponents(CardDuelEmbedFactory.revealRow(game.id(), player.userId()))
                .queue(
                        success -> scheduleAutoReveal(event.getHook(), guild.getIdLong(),
                                player.userId(), member.getEffectiveName(), game.id()),
                        failure -> {
                            // 사용자가 카드를 볼 수 없었으므로 게임을 취소하고 베팅 금액을 전액 환불한다.
                            log.warn("카드 대결 진행 화면을 표시하지 못해 게임을 취소하고 환불합니다: {}",
                                    failure.getMessage());
                            cancelAndRefund(game.id());
                        });
    }

    /** 게임을 취소하고 베팅을 환불한다. 실패하면 봇 재시작 또는 다음 게임 시작 때 다시 처리된다. */
    private void cancelAndRefund(long gameId) {
        try {
            service.cancelAndRefund(gameId);
        } catch (SQLException e) {
            log.error("카드 대결 {} 취소와 환불에 실패했습니다. 나중에 자동으로 처리됩니다: {}",
                    gameId, e.getMessage());
        }
    }

    /**
     * [결과 확인하기]: 숨겨진 카드를 공개하고 결과 화면으로 바꾼다. 게임을 시작한 사용자만 누를 수 있다.
     * 응답 제한 시간(3초)에 걸리지 않도록 먼저 deferEdit()으로 응답한 뒤 결과를 처리한다.
     */
    private void handleReveal(ButtonInteractionEvent event) {
        Optional<CardDuelCustomId.Reveal> parsed = CardDuelCustomId.parseReveal(event.getComponentId());
        if (parsed.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        CardDuelCustomId.Reveal reveal = parsed.get();
        if (event.getUser().getIdLong() != reveal.userId()) {
            event.reply("게임을 시작한 사용자만 결과를 확인할 수 있습니다.").setEphemeral(true).queue();
            return;
        }

        long guildId = event.getGuild().getIdLong();
        String name = event.getMember().getEffectiveName();
        event.deferEdit().queue(hook -> revealAndShow(hook, guildId, reveal, name));
    }

    private void revealAndShow(InteractionHook hook, long guildId, CardDuelCustomId.Reveal reveal,
                               String name) {
        try {
            RevealResult result = service.reveal(guildId, reveal.userId(), reveal.gameId());
            switch (result.status()) {
                case REVEALED -> hook.editOriginalEmbeds(CardDuelEmbedFactory.result(
                                name, result.game(), result.bet(), result.record()))
                        .setComponents(Collections.emptyList())
                        .queue(null, failure -> log.warn("카드 대결 결과 화면을 표시하지 못했습니다: {}",
                                failure.getMessage()));
                case ALREADY_REVEALED -> {
                    // 중복 클릭(또는 이미 자동 공개됨). 아무 것도 다시 처리하지 않고, 공개된 결과만 다시 보여준다.
                    CardDuelGame game = result.game();
                    hook.editOriginalEmbeds(CardDuelEmbedFactory.result(
                                    name, game, CardDuelBetResult.fromGame(game), null))
                            .setComponents(Collections.emptyList())
                            .queue(null, failure -> log.debug("이미 공개된 게임의 화면 갱신에 실패했습니다."));
                }
                case NOT_FOUND, NOT_OWNER -> hook.sendMessage("이 게임의 결과를 확인할 수 없습니다.")
                        .setEphemeral(true).queue();
            }
        } catch (SQLException e) {
            // 트랜잭션이 취소되어 게임은 진행 중으로 남아 있다. 버튼을 다시 누르면 된다.
            log.error("카드 대결 결과 처리 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            hook.sendMessage("일시적인 오류가 발생했습니다. 결과 확인하기 버튼을 다시 눌러 주세요.")
                    .setEphemeral(true).queue();
        }
    }

    /** 결과를 확인하지 않고 방치한 게임을 일정 시간 뒤 자동으로 공개한다. */
    private void scheduleAutoReveal(InteractionHook hook, long guildId, long userId, String name,
                                    long gameId) {
        scheduler.schedule(() -> {
            try {
                RevealResult result = service.reveal(guildId, userId, gameId);
                if (result.status() == RevealResult.Status.REVEALED) {
                    hook.editOriginalEmbeds(CardDuelEmbedFactory.result(
                                    name, result.game(), result.bet(), result.record()))
                            .setComponents(Collections.emptyList())
                            .queue(null, failure -> log.warn(
                                    "자동 공개된 카드 대결 결과 화면을 표시하지 못했습니다: {}",
                                    failure.getMessage()));
                }
            } catch (SQLException e) {
                log.error("방치된 카드 대결을 자동으로 처리하지 못했습니다. 다음 게임 시작 때 처리됩니다: {}",
                        e.getMessage());
            }
        }, AUTO_REVEAL_DELAY_MILLIS, TimeUnit.MILLISECONDS);
    }
}
