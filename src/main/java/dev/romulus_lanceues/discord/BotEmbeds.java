package dev.romulus_lanceues.discord;

import dev.romulus_lanceues.util.MessageSplitter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.SelfUser;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class BotEmbeds {

    public static final int ANSWER_COLOR = 0x38BDF8;
    public static final int WARNING_COLOR = 0xF59E0B;
    public static final int ERROR_COLOR = 0xEF4444;

    private static final Pattern LINK_LINE = Pattern.compile(
            "!?\\[[^\\]]*]\\((https?://[^\\s<>()]+)\\)|(https?://[^\\s<>]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_EXTENSION = Pattern.compile("\\.(?:jpe?g|png|webp|gif)$", Pattern.CASE_INSENSITIVE);

    private BotEmbeds() {
    }

    public static EmbedBuilder card(int color, String title, String description) {
        return new EmbedBuilder().setColor(color).setTitle(title).setDescription(description);
    }

    public static EmbedBuilder answerCard(String title, String text, int part, int totalParts) {
        EmbedBuilder card = card(ANSWER_COLOR, title, text);
        text.lines().map(String::strip).map(BotEmbeds::directImageUrl)
                .filter(Objects::nonNull).findFirst().ifPresent(card::setImage);
        if (totalParts > 1) {
            card.setFooter("Part %d of %d".formatted(part, totalParts));
        }
        return card;
    }

    private static String directImageUrl(String line) {
        var match = LINK_LINE.matcher(line);
        if (!match.matches()) {
            return null;
        }
        String url = match.group(1) != null ? match.group(1) : match.group(2);
        if (url.length() > MessageEmbed.URL_MAX_LENGTH) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException invalidUrl) {
            return null;
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null) {
            return null;
        }
        String path = uri.getRawPath();
        boolean unsplashPhoto = "images.unsplash.com".equalsIgnoreCase(uri.getHost()) && path.startsWith("/photo-");
        return unsplashPhoto || IMAGE_EXTENSION.matcher(path).find() ? url : null;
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
