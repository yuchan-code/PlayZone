package com.playzone.command;

import com.playzone.util.MoneyFormatter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;

import java.awt.Color;

/** 경제 시스템(잔액 등) 관련 명령어의 응답 Embed를 만드는 클래스. */
public final class EconomyEmbedFactory {

    private static final Color ECONOMY_COLOR = new Color(0xF1C40F);
    private static final Color COOLDOWN_COLOR = new Color(0xFEE75C);

    private EconomyEmbedFactory() {
    }

    /**
     * 잔액 Embed를 만든다.
     *
     * @param nickname  서버 표시 이름(닉네임)
     * @param avatarUrl 프로필 사진 주소
     * @param balance   보유 금액(원)
     */
    public static MessageEmbed balance(String nickname, String avatarUrl, long balance) {
        return new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle("잔액")
                .setThumbnail(avatarUrl)
                .setDescription("보유 금액: " + MoneyFormatter.format(balance))
                .setColor(ECONOMY_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /**
     * /돈줘 성공 Embed를 만든다.
     *
     * @param rewardAmount  지급된 금액(원)
     * @param balance       지급 직후의 잔액(원)
     * @param cooldownText  다음에 받을 수 있을 때까지의 쿨타임 표시 (예: "10분")
     */
    public static MessageEmbed moneyClaimed(String nickname, String avatarUrl,
                                            long rewardAmount, long balance, String cooldownText) {
        return new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle("돈줘 성공!")
                .setThumbnail(avatarUrl)
                .setDescription("지급 금액: " + MoneyFormatter.format(rewardAmount) + "\n"
                        + "현재 잔액: " + MoneyFormatter.format(balance) + "\n\n"
                        + cooldownText + " 뒤에 다시 받을 수 있습니다.")
                .setColor(ECONOMY_COLOR)
                .setFooter("PlayZone")
                .build();
    }

    /**
     * /돈줘 쿨타임 안내 Embed를 만든다.
     *
     * @param remainingText 남은 시간 표시 (예: "9분 30초")
     */
    public static MessageEmbed moneyCooldown(String nickname, String avatarUrl,
                                             String remainingText) {
        return new EmbedBuilder()
                .setAuthor(nickname, null, avatarUrl)
                .setTitle("아직 받을 수 없습니다")
                .setDescription("다음 수령까지 **" + remainingText + "** 남았습니다.")
                .setColor(COOLDOWN_COLOR)
                .setFooter("PlayZone")
                .build();
    }
}
