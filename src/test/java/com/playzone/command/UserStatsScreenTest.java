package com.playzone.command;

import com.playzone.model.BalanceRankEntry;
import com.playzone.model.GameRecord;
import com.playzone.model.GameType;
import com.playzone.model.UserGameProfile;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /내정보, /랭킹 화면 구성을 검증한다. */
class UserStatsScreenTest {

    private static final String AVATAR = "https://cdn.example/avatar.png";

    private static String allText(MessageEmbed embed) {
        StringBuilder text = new StringBuilder(embed.getTitle())
                .append(embed.getDescription() == null ? "" : embed.getDescription());
        embed.getFields().forEach(f -> text.append(f.getName()).append(f.getValue()));
        if (embed.getFooter() != null) {
            text.append(embed.getFooter().getText());
        }
        return text.toString();
    }

    @Test
    void 기록이_없으면_시작_방법을_안내한다() {
        MessageEmbed embed = UserStatsEmbedFactory.profile("플레이어", AVATAR,
                new UserGameProfile(Map.of(), 0));
        String text = allText(embed);

        assertTrue(text.contains("기록이 없습니다"));
        assertTrue(text.contains("/경마") && text.contains("/카드대결") && text.contains("/카드21"));
        assertEquals(AVATAR, embed.getThumbnail().getUrl());
    }

    @Test
    void 내정보는_전체_전적과_게임별_전적과_최고_연승을_보여주고_금액은_없다() {
        UserGameProfile profile = new UserGameProfile(Map.of(
                GameType.HORSE_RACE, new GameRecord(5, 3, 2, 0),
                GameType.CARD_DUEL, new GameRecord(4, 2, 1, 1)), 2);
        MessageEmbed embed = UserStatsEmbedFactory.profile("플레이어", AVATAR, profile);
        String text = allText(embed);

        assertEquals("플레이어", embed.getAuthor().getName());
        assertTrue(text.contains("9회"));
        assertTrue(text.contains("5승 3패 1무"));
        assertTrue(text.contains("55.6%"));
        assertTrue(text.contains("경마 · 5전 3승 2패 (60.0%)"));
        assertTrue(text.contains("카드 대결 · 4전 2승 1패 1무 (50.0%)"));
        assertTrue(text.contains("카드21 · 기록 없음"));
        assertTrue(text.contains("2연승"));
        assertFalse(text.contains("원"), "금액이 보이면 안 된다");
    }

    @Test
    void 랭킹은_메달과_순위_숫자와_보유_금액을_보여준다() {
        List<BalanceRankEntry> entries = List.of(
                new BalanceRankEntry(1, 1L, "가", 50_000),
                new BalanceRankEntry(2, 2L, "나", 30_000),
                new BalanceRankEntry(3, 3L, "다", 12_500),
                new BalanceRankEntry(4, 4L, "라", 1_000));
        String text = allText(UserStatsEmbedFactory.ranking("서버", entries, Optional.of(entries.get(3))));

        assertTrue(text.contains("서버 부자 랭킹"));
        assertTrue(text.contains("`1위` **가** — 50,000원"));
        assertTrue(text.contains("`2위` **나** — 30,000원"));
        assertTrue(text.contains("`3위` **다** — 12,500원"));
        assertTrue(text.contains("`4위` **라** — 1,000원"));
        assertTrue(text.contains("내 순위"));
    }

    @Test
    void 랭킹이_비었으면_돈_버는_방법을_안내한다() {
        String text = allText(UserStatsEmbedFactory.ranking("서버", List.of(), Optional.empty()));

        assertTrue(text.contains("돈을 가진 사람이 없습니다"));
        assertTrue(text.contains("/출석"));
    }

    @Test
    void 내_잔액이_없으면_내_순위에_안내를_보여준다() {
        List<BalanceRankEntry> entries = List.of(new BalanceRankEntry(1, 1L, "가", 1_000));
        String text = allText(UserStatsEmbedFactory.ranking("서버", entries, Optional.empty()));

        assertTrue(text.contains("내 순위아직 보유 금액이 없습니다"));
    }
}
