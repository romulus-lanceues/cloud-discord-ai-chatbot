package dev.romulus_lanceues.discord;

import dev.romulus_lanceues.util.MessageSplitter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.SelfUser;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public final class BotEmbeds {

    public static final int ANSWER_COLOR = 0x38BDF8;
    public static final int WARNING_COLOR = 0xF59E0B;
    public static final int ERROR_COLOR = 0xEF4444;

    private BotEmbeds() {
    }

    public static EmbedBuilder card(int color, String title, String description) {
        return new EmbedBuilder().setColor(color).setTitle(title).setDescription(description);
    }

    public static EmbedBuilder answerCard(String title, String text, int part, int totalParts) {
        EmbedBuilder card = card(ANSWER_COLOR, title, text);
        if (totalParts > 1) {
            card.setFooter("Part %d of %d".formatted(part, totalParts));
        }
        return card;
    }

    public static List<MessageEmbed> conversationAnswers(String result, SelfUser cloud) {
        if (result == null || result.isBlank()) {
            return List.of();
        }
        List<String> chunks = MessageSplitter.splitPreferParagraphs(result.strip(), MessageEmbed.DESCRIPTION_MAX_LENGTH)
                .stream()
                .filter(chunk -> !chunk.isBlank())
                .toList();
        List<MessageEmbed> answers = new ArrayList<>(chunks.size());
        for (int index = 0; index < chunks.size(); index++) {
            EmbedBuilder answer = answerCard(index == 0 ? "Conversation" : "Continued",
                    chunks.get(index), index + 1, chunks.size());
            if (index == 0) {
                answer.setAuthor("Cloud", null, cloud.getEffectiveAvatarUrl());
            }
            answers.add(answer.build());
        }
        return answers;
    }

    public static String deliveredText(List<MessageEmbed> answers) {
        return answers.stream().map(MessageEmbed::getDescription).collect(Collectors.joining("\n"));
    }
}
