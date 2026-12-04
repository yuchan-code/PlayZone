package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.BetMessages;
import com.playzone.command.CommandNames;
import com.playzone.command.HorseRaceCustomId;
import com.playzone.command.HorseRaceEmbedFactory;
import com.playzone.model.BetPlacement;
import com.playzone.model.BetPreview;
import com.playzone.model.BetSettlement;
import com.playzone.model.HorseRaceRecord;
import com.playzone.model.RaceFrame;
import com.playzone.model.RaceMatch;
import com.playzone.model.RacePlayer;
import com.playzone.model.RaceType;
import com.playzone.service.ActiveRaceRegistry;
import com.playzone.service.HorseBettingService;
import com.playzone.service.HorseRaceService;
import com.playzone.service.RacePlayback;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * /경마, /경마전적, /경마랭킹 명령어와 말 선택 버튼을 처리하는 리스너.
 *
 * 경주가 시작되면 계산된 프레임을 1초 간격으로 보여주며 같은 메시지를 수정한다.
 * 경주 규칙은 HorseRaceService, 베팅은 HorseBettingService, 화면은 HorseRaceEmbedFactory가 담당하고
 * 이 클래스는 Discord 이벤트를 받아 그것들을 연결하는 일만 한다. (지갑을 직접 바꾸지 않는다)
 *
 * 베팅 경주의 재화 처리 순서
 * 1. /경마 베팅:금액(필수, 무료 경주 없음) → 금액과 잔액을 미리 확인하고 선택 화면을 보여준다. (아직 차감하지 않는다)
 * 2. 말 선택 버튼 → 베팅 금액을 먼저 차감하고 경주를 시작한다.
 * 3. 경주를 시작하지 못하면(화면 표시 실패 등) 차감한 금액을 전액 환불한다.
 * 4. 경주가 시작된 뒤에는 이미 정해진 결과대로 정산한다. (이기면 2배 지급, 지면 없음)
 *    메시지를 지우거나 화면 수정이 실패해도 결과는 바뀌지 않는다. (결과를 보고 취소하는 것을 막기 위해)
 * 5. 정산은 경주당 한 번만 실행된다.
 */
public class HorseRaceListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(HorseRaceListener.class);

    /**
     * 메시지를 수정하는 간격(밀리초).
     * Discord는 짧은 시간에 너무 많은 요청을 보내면 제한(rate limit)을 걸기 때문에,
     * 한 경주당 1초에 한 번만 수정한다. 경주 하나는 5~9번 수정되므로 5~9초 동안 진행되고,
     * 결과 화면까지 포함해도 10초 안에 끝난다.
     */
    static final long FRAME_INTERVAL_MILLIS = 1_000;

    /** 결승선 도착 화면을 보여준 뒤 결과 화면으로 바꾸기까지의 시간(밀리초) */
    static final long RESULT_DELAY_MILLIS = 1_000;

    /** 말 선택 버튼이 유효한 시간(밀리초) */
    static final long SELECTION_TIMEOUT_MILLIS = 3 * 60_000;

    /** 랭킹에 보여줄 최대 인원 */
    private static final int RANKING_SIZE = 10;

    private final HorseRaceService raceService;
    private final HorseBettingService bettingService;
    private final ScheduledExecutorService scheduler;
    private final ActiveRaceRegistry registry;
    private final Clock clock;

    public HorseRaceListener(HorseRaceService raceService, HorseBettingService bettingService,
                             ScheduledExecutorService scheduler, ActiveRaceRegistry registry) {
        this(raceService, bettingService, scheduler, registry, Clock.systemUTC());
    }

    public HorseRaceListener(HorseRaceService raceService, HorseBettingService bettingService,
                             ScheduledExecutorService scheduler, ActiveRaceRegistry registry,
                             Clock clock) {
        this.raceService = raceService;
        this.bettingService = bettingService;
        this.scheduler = scheduler;
        this.registry = registry;
        this.clock = clock;
    }

    // ===== /경마, /경마전적, /경마랭킹 =====

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case CommandNames.HORSE_RACE -> openSelection(event);
            case CommandNames.HORSE_RECORD -> showRecord(event);
            case CommandNames.HORSE_RANKING -> showRanking(event);
            default -> {
                // 다른 명령어는 다른 리스너가 처리한다.
            }
        }
    }

    /** /경마: 말 선택 화면을 보여준다. 베팅 옵션이 있으면 금액과 잔액을 먼저 확인한다. */
    private void openSelection(SlashCommandInteractionEvent event) {
        if (event.getOption(CommandNames.OPTION_OPPONENT) != null) {
            return;   // 상대가 있으면 유저 대결(UserDuelListener)이 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        long expiresAt = clock.millis() + SELECTION_TIMEOUT_MILLIS;
        String name = event.getMember().getEffectiveName();
        OptionMapping betOption = event.getOption(CommandNames.HORSE_OPTION_BET);

        if (betOption == null) {
            // 베팅은 필수 옵션이다. 예전 명령어 정보가 남은 클라이언트에서 옵션 없이 오면 안내만 한다.
            event.reply(BetMessages.betRequired(CommandNames.HORSE_RACE, CommandNames.HORSE_OPTION_BET,
                    HorseBettingService.MIN_BET)).setEphemeral(true).queue();
            return;
        }

        long amount = betOption.getAsLong();
        try {
            // 이 단계에서는 재화를 차감하지 않고 금액과 잔액만 확인한다.
            BetPreview preview = bettingService.previewBet(
                    event.getGuild().getIdLong(), event.getUser().getIdLong(), amount);
            if (!preview.ok()) {
                event.reply(previewErrorMessage(preview)).setEphemeral(true).queue();
                return;
            }
            event.replyEmbeds(HorseRaceEmbedFactory.selection(name, preview))
                    .addComponents(HorseRaceEmbedFactory.selectionRow(
                            event.getUser().getIdLong(), expiresAt, amount))
                    .queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}",
                    event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
        }
    }

    private static String previewErrorMessage(BetPreview preview) {
        return switch (preview.status()) {
            case AMOUNT_TOO_LOW -> BetMessages.amountTooLow(HorseBettingService.MIN_BET, preview.amount());
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(
                    preview.balance(), preview.amount(), HorseBettingService.MIN_BET);
            case OK -> "";
        };
    }

    /** /경마전적: 이 서버에서의 본인 전적을 보여준다. */
    private void showRecord(SlashCommandInteractionEvent event) {
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        Member member = event.getMember();
        try {
            event.replyEmbeds(HorseRaceEmbedFactory.record(
                    member.getEffectiveName(), member.getEffectiveAvatarUrl(),
                    raceService.getRecordsByType(
                            event.getGuild().getIdLong(), member.getIdLong()))).queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}",
                    event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
        }
    }

    /** /경마랭킹: 이 서버의 경마 랭킹을 보여준다. 유형 옵션이 없으면 모든 유형을 합산한다. */
    private void showRanking(SlashCommandInteractionEvent event) {
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        RaceType type = parseRaceType(event.getOption(CommandNames.HORSE_OPTION_TYPE));
        Guild guild = event.getGuild();
        try {
            event.replyEmbeds(HorseRaceEmbedFactory.ranking(guild.getName(), type,
                    raceService.getRanking(guild.getIdLong(), type, RANKING_SIZE))).queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}",
                    event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
        }
    }

    /** 유형 옵션 값을 경주 유형으로 바꾼다. 옵션이 없거나 "전체"이면 null(모든 유형 합산) */
    private static RaceType parseRaceType(OptionMapping option) {
        if (option == null) {
            return null;
        }
        return switch (option.getAsString()) {
            case CommandNames.HORSE_TYPE_PLAYZONE -> RaceType.VS_PLAYZONE;
            case CommandNames.HORSE_TYPE_USER -> RaceType.VS_USER;
            default -> null;
        };
    }

    // ===== 말 선택 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        if (!HorseRaceCustomId.isHorsePick(event.getComponentId())) {
            return;   // 다른 기능의 버튼
        }
        Optional<HorseRaceCustomId> parsed = HorseRaceCustomId.parse(event.getComponentId());
        if (parsed.isEmpty() || !event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        HorseRaceCustomId button = parsed.get();

        if (!button.hasBet()) {
            // 예전에 게시된 무료 경주 버튼. 경주를 시작하지 않고 재화도 움직이지 않는다.
            event.reply(BetMessages.betRequired(CommandNames.HORSE_RACE, CommandNames.HORSE_OPTION_BET,
                    HorseBettingService.MIN_BET)).setEphemeral(true).queue();
            return;
        }
        if (event.getUser().getIdLong() != button.userId()) {
            event.reply("이 경주를 시작한 사용자만 말을 선택할 수 있습니다. "
                            + CommandMentions.mention(CommandNames.HORSE_RACE) + " 로 직접 시작해 보세요.")
                    .setEphemeral(true).queue();
            return;
        }
        if (clock.millis() > button.expiresAtMillis()) {
            event.editMessageEmbeds(HorseRaceEmbedFactory.expired())
                    .setComponents(Collections.emptyList()).queue();
            return;
        }

        long guildId = event.getGuild().getIdLong();
        long userId = button.userId();
        long messageId = event.getMessageIdLong();

        // 같은 메시지 연타, 한 사용자의 중복 경주, 과도한 동시 경주를 여기서 먼저 막는다.
        ActiveRaceRegistry.AcquireResult acquired = registry.tryAcquire(guildId, userId, messageId);
        switch (acquired) {
            case MESSAGE_ALREADY_STARTED -> event.reply("이미 시작된 경주입니다.")
                    .setEphemeral(true).queue();
            case USER_BUSY -> event.reply("이미 진행 중인 경주가 있습니다. 끝난 뒤에 다시 시작해 주세요.")
                    .setEphemeral(true).queue();
            case TOO_MANY_RACES -> event.reply("지금은 경주가 너무 많이 진행 중입니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
            case ACQUIRED -> startRace(event, button);
        }
    }

    /** 말을 선택했으니 베팅 금액을 먼저 차감하고 PlayZone의 말을 정해 경주를 시작한다. */
    private void startRace(ButtonInteractionEvent event, HorseRaceCustomId button) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        long guildId = guild.getIdLong();
        long messageId = event.getMessageIdLong();
        RacePlayer player = new RacePlayer(
                member.getIdLong(), member.getUser().getName(), member.getEffectiveName());

        // 1. 경주를 만들기 전에 베팅 금액을 차감한다. 실패하면 아무 것도 바뀌지 않는다.
        //    최소 금액 검사는 서비스(placeBet)가 다시 한다.
        BetPlacement placement;
        try {
            placement = bettingService.placeBet(guildId, guild.getName(), player,
                    RaceType.VS_PLAYZONE, button.betAmount());
        } catch (SQLException e) {
            log.error("베팅 처리 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            registry.release(guildId, player.userId(), messageId);
            event.reply("일시적인 오류가 발생했습니다. 재화는 차감되지 않았습니다. 잠시 후 다시 시도해 주세요.")
                    .setEphemeral(true).queue();
            return;
        }
        if (!placement.placed()) {
            registry.release(guildId, player.userId(), messageId);
            event.reply(placementErrorMessage(placement, button.betAmount()))
                    .setEphemeral(true).queue();
            return;
        }

        RaceContext context = new RaceContext(guildId, guild.getName(), player, messageId,
                button.betAmount(), placement.betId());

        // 2. 경주를 만든다. 실패하면 차감한 금액을 환불한다.
        RaceMatch match;
        try {
            match = raceService.createMatch(button.horse());
        } catch (RuntimeException e) {
            log.error("경주를 만들지 못했습니다: {}", e.getClass().getSimpleName());
            refundBet(context);
            release(context);
            event.reply("경주를 시작하지 못했습니다. 베팅 금액은 환불되었습니다.")
                    .setEphemeral(true).queue();
            return;
        }

        // 3. 선택 화면을 출발 화면으로 바꾸고 버튼을 없앤다. (이 응답이 첫 번째 메시지 수정이다)
        //    이 화면을 표시하지 못하면 경주가 시작되지 않은 것이므로 환불한다.
        RaceFrame firstFrame = match.frames().get(0);
        event.editMessageEmbeds(HorseRaceEmbedFactory.raceFrame(
                        context.player.displayName(), match, firstFrame, context.betAmount))
                .setComponents(Collections.emptyList())
                .queue(
                        success -> playRace(event.getHook(), context, match),
                        failure -> {
                            log.warn("경마 시작 화면을 표시하지 못했습니다: {}", failure.getMessage());
                            refundBet(context);
                            release(context);
                        });
    }

    private static String placementErrorMessage(BetPlacement placement, long amount) {
        return switch (placement.status()) {
            case AMOUNT_TOO_LOW -> BetMessages.amountTooLow(HorseBettingService.MIN_BET, amount);
            case INSUFFICIENT_FUNDS -> BetMessages.insufficientFunds(
                    placement.balance(), amount, HorseBettingService.MIN_BET) + " 재화는 차감되지 않았습니다.";
            case ALREADY_BETTING -> "이미 진행 중인 베팅이 있습니다. 끝난 뒤에 다시 시도해 주세요.";
            case PLACED -> "";
        };
    }

    /** 두 번째 프레임부터 일정한 간격으로 메시지를 수정한다. */
    private void playRace(InteractionHook hook, RaceContext context, RaceMatch match) {
        AtomicReference<RacePlayback> playbackRef = new AtomicReference<>();

        RacePlayback playback = new RacePlayback(scheduler, match.frames(), FRAME_INTERVAL_MILLIS,
                frame -> showFrame(hook, context, match, frame, playbackRef),
                error -> {
                    // 화면 진행에 문제가 생겨도 경주 결과는 이미 정해져 있으므로 그대로 정산한다.
                    log.error("경주 진행 중 오류가 발생해 중단합니다: {}",
                            error.getClass().getSimpleName());
                    completeRace(context, match);
                    release(context);
                });
        playbackRef.set(playback);
        playback.start();
    }

    private void showFrame(InteractionHook hook, RaceContext context, RaceMatch match,
                           RaceFrame frame, AtomicReference<RacePlayback> playbackRef) {
        hook.editOriginalEmbeds(HorseRaceEmbedFactory.raceFrame(
                        context.player.displayName(), match, frame, context.betAmount))
                .queue(null, failure -> {
                    // 메시지가 삭제되었거나 수정할 수 없는 상태이면 화면 진행은 중단한다.
                    // 결과는 이미 정해져 있으므로 환불하지 않고 그 결과대로 정산한다.
                    // (결과를 보고 메시지를 지워서 지는 베팅을 취소하는 것을 막기 위해서이다.)
                    log.warn("경마 메시지를 수정하지 못해 중단합니다: {}", failure.getMessage());
                    RacePlayback playback = playbackRef.get();
                    if (playback != null) {
                        playback.cancel();
                    }
                    completeRace(context, match);
                    release(context);
                });

        if (frame.finished()) {
            // 결승선 도착 장면을 잠깐 보여준 뒤 결과 화면으로 바꾼다.
            scheduler.schedule(() -> finishRace(hook, context, match),
                    RESULT_DELAY_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    /** 전적을 기록하고 베팅을 정산한 뒤 결과 화면을 보여준다. */
    private void finishRace(InteractionHook hook, RaceContext context, RaceMatch match) {
        RaceCompletion completion = completeRace(context, match);
        if (completion == null) {
            release(context);   // 이미 다른 경로에서 정산이 끝났다.
            return;
        }
        hook.editOriginalEmbeds(HorseRaceEmbedFactory.raceResult(
                        context.player.displayName(), match, completion.record,
                        context.betAmount, completion.settlement))
                .queue(
                        success -> release(context),
                        failure -> {
                            log.warn("경마 결과 화면을 표시하지 못했습니다: {}", failure.getMessage());
                            release(context);
                        });
    }

    /**
     * 베팅 정산과 전적 기록을 한 번만 실행한다. 이미 실행되었으면 null을 반환한다.
     * 여러 경로(정상 종료, 화면 수정 실패, 진행 오류)가 동시에 호출해도 한 번만 처리된다.
     */
    private RaceCompletion completeRace(RaceContext context, RaceMatch match) {
        if (!context.completed.compareAndSet(false, true)) {
            return null;
        }

        BetSettlement settlement = null;
        if (context.betId > 0) {
            try {
                // 이미 정산된 베팅이면 비어 있어서 두 번 지급되지 않는다.
                settlement = bettingService.settleRace(context.betId, match.userWon()).orElse(null);
            } catch (SQLException e) {
                // 정산 트랜잭션이 취소되어 베팅은 진행 중(HELD)으로 남는다. 다음 봇 시작 때 자동 환불된다.
                log.error("베팅 정산에 실패했습니다. 다음 봇 시작 때 환불됩니다: {}", e.getMessage());
            }
        }

        HorseRaceRecord record = null;
        try {
            record = raceService.recordResult(context.guildId, context.guildName,
                    context.player.userId(), context.player.username(),
                    context.player.displayName(), match);
        } catch (SQLException e) {
            // 전적 저장에 실패해도 결과 화면은 보여준다.
            log.error("경마 전적을 저장하지 못했습니다: {}", e.getMessage());
        }
        return new RaceCompletion(record, settlement);
    }

    /** 경주를 시작하지 못했을 때 차감한 베팅 금액을 환불한다. 이미 환불되었다면 아무 일도 없다. */
    private void refundBet(RaceContext context) {
        if (context.betId <= 0) {
            return;
        }
        try {
            bettingService.refund(context.betId);
        } catch (SQLException e) {
            log.error("베팅 환불에 실패했습니다. 다음 봇 시작 때 환불됩니다: {}", e.getMessage());
        }
    }

    private void release(RaceContext context) {
        registry.release(context.guildId, context.player.userId(), context.messageId);
    }

    /** 한 경주를 진행하는 동안 계속 필요한 정보 */
    private static final class RaceContext {
        private final long guildId;
        private final String guildName;
        private final RacePlayer player;
        private final long messageId;
        private final long betAmount;
        private final long betId;
        private final AtomicBoolean completed = new AtomicBoolean(false);

        private RaceContext(long guildId, String guildName, RacePlayer player, long messageId,
                            long betAmount, long betId) {
            this.guildId = guildId;
            this.guildName = guildName;
            this.player = player;
            this.messageId = messageId;
            this.betAmount = betAmount;
            this.betId = betId;
        }
    }

    /** 경주 완료 처리 결과 */
    private record RaceCompletion(HorseRaceRecord record, BetSettlement settlement) {
    }
}
