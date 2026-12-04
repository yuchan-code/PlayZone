package com.playzone.listener;

import com.playzone.util.CommandMentions;
import com.playzone.command.CommandNames;
import com.playzone.command.ShopEmbedFactory;
import com.playzone.model.LottoTicket;
import com.playzone.service.LottoConfig;
import com.playzone.service.PendingShopPurchases;
import com.playzone.service.ShopCatalog;
import com.playzone.service.ShopService;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * /상점 명령어와 상점 구매 흐름(버튼, Select Menu, Modal)을 처리하는 리스너.
 *
 * 로또 보너스 번호: [구매] → 내 티켓 선택(최대 10장) → 직접 입력(Modal) 또는 자동 → 확인 화면 → [구매 확인] [취소]
 * 구매 흐름 화면은 본인에게만 보이는 메시지로 띄운다. 그래도 모든 단계에서 ID의 사용자를 다시 확인한다.
 * 규칙과 재화 처리는 ShopService가 한다. 이 클래스는 지갑을 직접 바꾸지 않는다.
 */
public class ShopListener extends ListenerAdapter {

    private static final Logger log = LoggerFactory.getLogger(ShopListener.class);

    private final ShopService service;
    private final PendingShopPurchases pending;
    private final ScheduledExecutorService scheduler;

    public ShopListener(ShopService service, PendingShopPurchases pending, ScheduledExecutorService scheduler) {
        this.service = service;
        this.pending = pending;
        this.scheduler = scheduler;
    }

    // ===== /상점 =====

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        if (!CommandNames.SHOP.equals(event.getName())) {
            return;   // 다른 명령어는 다른 리스너가 처리한다.
        }
        if (!event.isFromGuild()) {
            event.reply("이 명령어는 서버 안에서만 사용할 수 있습니다.").setEphemeral(true).queue();
            return;
        }
        long userId = event.getUser().getIdLong();
        try {
            List<ShopCatalog.ShopItem> items = service.items();
            event.replyEmbeds(ShopEmbedFactory.shop(items, service.getBalance(event.getGuild().getIdLong(), userId)))
                    .setComponents(ShopEmbedFactory.buyButtons(items, userId))
                    .queue();
        } catch (SQLException e) {
            log.error("/{} 처리 중 데이터베이스 오류가 발생했습니다: {}", event.getName(), e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    // ===== 버튼 =====

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!ShopEmbedFactory.isShopComponent(id)) {
            return;   // 다른 기능의 버튼
        }
        if (!event.isFromGuild()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        long userId = event.getUser().getIdLong();
        long guildId = event.getGuild().getIdLong();
        try {
            Optional<String[]> buy = ShopEmbedFactory.parts(id, ShopEmbedFactory.BUY);
            Optional<String[]> manual = ShopEmbedFactory.parts(id, ShopEmbedFactory.BONUS_MANUAL);
            Optional<String[]> auto = ShopEmbedFactory.parts(id, ShopEmbedFactory.BONUS_AUTO);
            if (buy.isPresent()) {
                if (notOwner(event, buy.get(), 1, userId)) {
                    return;
                }
                showTicketChoice(event, guildId, userId, buy.get()[0]);
            } else if (manual.isPresent()) {
                if (notOwner(event, manual.get(), 1, userId)) {
                    return;
                }
                LottoConfig config = LottoConfig.DEFAULT;
                event.replyModal(ShopEmbedFactory.bonusModal(Long.parseLong(manual.get()[0]), userId,
                        config.minNumber(), config.maxNumber())).queue();
            } else if (auto.isPresent()) {
                if (notOwner(event, auto.get(), 1, userId)) {
                    return;
                }
                showConfirm(event, guildId, userId, Long.parseLong(auto.get()[0]), null);
            } else {
                handleConfirmOrCancel(event, id, userId);
            }
        } catch (NumberFormatException e) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
        } catch (SQLException e) {
            log.error("상점 처리 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    /** ID에 담긴 사용자가 아니면 안내하고 true */
    private static boolean notOwner(IReplyCallback event, String[] parts, int userIndex, long userId) {
        if (parts.length <= userIndex || !String.valueOf(userId).equals(parts[userIndex])) {
            event.reply("상점을 연 사용자만 누를 수 있습니다. " + CommandMentions.mention(CommandNames.SHOP) + " 로 직접 열어 주세요.")
                    .setEphemeral(true).queue();
            return true;
        }
        return false;
    }

    /** [구매]: 상품에 맞는 다음 단계. 로또 보너스 번호는 보너스 없는 내 티켓 목록을 본인에게만 보여준다. */
    private void showTicketChoice(ButtonInteractionEvent event, long guildId, long userId, String itemCode)
            throws SQLException {
        if (!ShopCatalog.LOTTO_BONUS.equals(itemCode)) {
            event.reply("판매하지 않는 상품입니다.").setEphemeral(true).queue();
            return;
        }
        List<LottoTicket> tickets = service.bonusEligibleTickets(guildId, userId);
        if (tickets.isEmpty()) {
            event.reply(ShopEmbedFactory.noEligibleTicket()).setEphemeral(true).queue();
            return;
        }
        event.replyEmbeds(ShopEmbedFactory.chooseTicket())
                .setComponents(ShopEmbedFactory.ticketSelect(tickets, userId))
                .setEphemeral(true).queue();
    }

    // ===== 티켓 선택 =====

    @Override
    public void onStringSelectInteraction(@NotNull StringSelectInteractionEvent event) {
        Optional<String[]> parts = ShopEmbedFactory.parts(event.getComponentId(), ShopEmbedFactory.BONUS_TICKET);
        if (parts.isEmpty()) {
            return;   // 다른 기능의 Select Menu
        }
        long userId = event.getUser().getIdLong();
        if (!event.isFromGuild() || notOwner(event, parts.get(), 0, userId) || event.getValues().isEmpty()) {
            return;
        }
        try {
            long ticketId = Long.parseLong(event.getValues().get(0));
            Optional<LottoTicket> ticket = service.bonusEligibleTickets(event.getGuild().getIdLong(), userId).stream()
                    .filter(t -> t.id() == ticketId).findFirst();
            if (ticket.isEmpty()) {
                event.editMessageEmbeds(ShopEmbedFactory.closed("이 티켓에는 지금 보너스 번호를 살 수 없습니다."))
                        .setComponents(Collections.emptyList()).queue();
                return;
            }
            event.editMessageEmbeds(ShopEmbedFactory.chooseNumberMethod(ticket.get()))
                    .setComponents(ShopEmbedFactory.numberMethodRow(ticketId, userId)).queue();
        } catch (NumberFormatException e) {
            event.reply("올바르지 않은 선택입니다.").setEphemeral(true).queue();
        } catch (SQLException e) {
            log.error("상점 티켓 선택 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    // ===== 직접 입력 Modal =====

    @Override
    public void onModalInteraction(@NotNull ModalInteractionEvent event) {
        Optional<String[]> parts = ShopEmbedFactory.parts(event.getModalId(), ShopEmbedFactory.BONUS_MODAL);
        if (parts.isEmpty()) {
            return;   // 다른 기능의 Modal
        }
        long userId = event.getUser().getIdLong();
        if (!event.isFromGuild() || notOwner(event, parts.get(), 1, userId)) {
            return;
        }
        ModalMapping input = event.getValue(ShopEmbedFactory.BONUS_INPUT);
        int bonus;
        try {
            bonus = ShopService.parseBonus(input == null ? null : input.getAsString());
        } catch (IllegalArgumentException e) {
            event.reply(e.getMessage()).setEphemeral(true).queue();
            return;
        }
        try {
            showConfirm(event, event.getGuild().getIdLong(), userId, Long.parseLong(parts.get()[0]), bonus);
        } catch (NumberFormatException e) {
            event.reply("올바르지 않은 입력입니다.").setEphemeral(true).queue();
        } catch (SQLException e) {
            log.error("상점 번호 입력 처리 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
            event.reply("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.").setEphemeral(true).queue();
        }
    }

    // ===== 확인 화면 =====

    /** 미리 보기(재화 차감 없음)를 하고 확인 화면으로 바꾼다. bonus가 null이면 자동으로 고른다. */
    private <T extends IReplyCallback & IMessageEditCallback> void showConfirm(T event, long guildId, long userId,
                                                                               long ticketId, Integer bonus)
            throws SQLException {
        ShopService.BonusPurchase preview = service.previewBonus(guildId, userId, ticketId, bonus);
        if (!preview.ok()) {
            event.reply(ShopEmbedFactory.reason(preview)).setEphemeral(true).queue();
            return;
        }
        PendingShopPurchases.Pending created = pending.create(guildId, userId, ticketId, preview.bonus());
        ShopCatalog.ShopItem item = service.items().get(0);
        event.editMessageEmbeds(ShopEmbedFactory.confirm(preview, item))
                .setComponents(ShopEmbedFactory.confirmRow(created.id()))
                .queue(hook -> scheduler.schedule(() -> expire(hook, created.id()),
                                PendingShopPurchases.CONFIRM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
                        failure -> pending.expire(created.id()));
    }

    private void expire(InteractionHook hook, long pendingId) {
        if (pending.expire(pendingId).isPresent()) {
            hook.editOriginalEmbeds(ShopEmbedFactory.closed("확인 시간이 지나 구매가 취소되었습니다. 재화는 차감되지 않았습니다."))
                    .setComponents(Collections.emptyList())
                    .queue(null, failure -> log.debug("만료된 상점 화면을 갱신하지 못했습니다."));
        }
    }

    /** [구매 확인] [취소]: 대기 중인 구매를 원자적으로 한 번만 꺼낸다. */
    private void handleConfirmOrCancel(ButtonInteractionEvent event, String id, long userId) {
        Optional<String[]> confirm = ShopEmbedFactory.parts(id, ShopEmbedFactory.CONFIRM);
        Optional<String[]> cancel = ShopEmbedFactory.parts(id, ShopEmbedFactory.CANCEL);
        Optional<String[]> parts = confirm.isPresent() ? confirm : cancel;
        if (parts.isEmpty()) {
            event.reply("올바르지 않은 버튼입니다.").setEphemeral(true).queue();
            return;
        }
        PendingShopPurchases.TakeResult taken = pending.take(Long.parseLong(parts.get()[0]), userId);
        switch (taken.status()) {
            case NOT_OWNER -> {
                event.reply("구매를 요청한 사용자만 누를 수 있습니다.").setEphemeral(true).queue();
                return;
            }
            case NOT_FOUND -> {
                event.reply("이미 처리되었거나 취소된 구매입니다.").setEphemeral(true).queue();
                return;
            }
            case EXPIRED -> {
                event.editMessageEmbeds(ShopEmbedFactory.closed("확인 시간이 지나 구매가 취소되었습니다."))
                        .setComponents(Collections.emptyList()).queue();
                return;
            }
            case TAKEN -> {
                // 아래에서 처리한다.
            }
        }
        PendingShopPurchases.Pending request = taken.pending();
        if (confirm.isEmpty()) {
            event.editMessageEmbeds(ShopEmbedFactory.closed("구매를 취소했습니다. 재화는 차감되지 않았습니다."))
                    .setComponents(Collections.emptyList()).queue();
            return;
        }
        event.deferEdit().queue(hook -> {
            ShopService.BonusPurchase done;
            try {
                // 확인 시점에 모든 조건을 다시 검사한다.
                done = service.buyBonus(request.guildId(), request.userId(), request.ticketId(), request.bonus());
            } catch (SQLException e) {
                log.error("보너스 번호 구매 중 데이터베이스 오류가 발생했습니다: {}", e.getMessage());
                hook.editOriginalEmbeds(ShopEmbedFactory.closed("일시적인 오류가 발생했습니다. 재화는 차감되지 않았습니다."))
                        .setComponents(Collections.emptyList()).queue();
                return;
            }
            hook.editOriginalEmbeds(done.ok() ? ShopEmbedFactory.purchased(done)
                            : ShopEmbedFactory.closed("구매하지 못했습니다.\n" + ShopEmbedFactory.reason(done)
                            + "\n재화는 차감되지 않았습니다."))
                    .setComponents(Collections.emptyList())
                    .queue(null, failure -> log.warn("상점 결과 화면을 표시하지 못했습니다: {}", failure.getMessage()));
        });
    }
}
