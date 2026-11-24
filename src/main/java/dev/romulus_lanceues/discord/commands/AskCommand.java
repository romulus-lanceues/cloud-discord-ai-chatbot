package dev.romulus_lanceues.discord.commands;

import dev.romulus_lanceues.ai.ChatService;
import dev.romulus_lanceues.ai.ChatServiceException;
import dev.romulus_lanceues.discord.SlashCommandHandler;
import dev.romulus_lanceues.util.MessageSplitter;
import dev.romulus_lanceues.util.RateLimiter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public class AskCommand implements SlashCommandHandler {

    private static final Logger LOG = LoggerFactory.getLogger(AskCommand.class);

    private static final String NAME = "ask";
    private static final String DESCRIPTION = "Ask Cloud a question or prompt.";
    private static final String OPTION_PROMPT = "prompt";
    private static final int ANSWER_COLOR = 0x38BDF8;
    private static final int WARNING_COLOR = 0xF59E0B;
    private static final int ERROR_COLOR = 0xEF4444;
    private static final int PROVIDER_ERROR_COLOR = 0xA855F7;
    private static final int MAX_QUESTION_TITLE_LENGTH = 100;
    static final String GENERATION_FAILED = "I encountered an unexpected issue while generating a response. Please try again later.";

    private final ChatService chatService;
    private final RateLimiter rateLimiter;

    public AskCommand(ChatService chatService, RateLimiter rateLimiter) {
        this.chatService = Objects.requireNonNull(chatService, "chatService must not be null");
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter must not be null");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public SlashCommandData commandData() {
        return Commands.slash(NAME, DESCRIPTION)
                .addOption(OptionType.STRING, OPTION_PROMPT, "The question or prompt to send to Cloud.", true);
    }

    @Override
    public void handle(SlashCommandInteractionEvent event) {
        OptionMapping promptOption = event.getOption(OPTION_PROMPT);
        if (promptOption == null || promptOption.getAsString().strip().isEmpty()) {
            event.replyEmbeds(embed(WARNING_COLOR, "Prompt required", "Please provide a non-empty prompt."))
                    .setEphemeral(true)
                    .queue();
            return;
        }

        long userId = event.getUser().getIdLong();
        Optional<Duration> cooldown = rateLimiter.checkCooldown(userId);
        if (cooldown.isPresent()) {
            long remainingSeconds = Math.max(1, (long) Math.ceil(cooldown.get().toMillis() / 1000.0));
            event.replyEmbeds(embed(WARNING_COLOR, "Try again shortly",
                            "Please wait %d seconds before asking another question.".formatted(remainingSeconds)))
                    .setEphemeral(true)
                    .queue();
            return;
        }

        event.deferReply().queue();

        String prompt = promptOption.getAsString().strip();
        try {
            chatService.ask(prompt).whenComplete((result, throwable) -> {
                if (throwable != null) {
                    reportGenerationFailure(event, userId, throwable);
                    return;
                }
                if (result == null || result.isBlank()) {
                    reportGenerationFailure(event, userId, new IllegalStateException("Generated response was empty"));
                    return;
                }

                List<String> chunks = MessageSplitter.splitPreferParagraphs(result.strip(), MessageEmbed.DESCRIPTION_MAX_LENGTH);
                deliverResponse(event, prompt, chunks)
                        .whenComplete((ignored, failure) -> {
                            if (failure != null) {
                                LOG.error("Failed to deliver /ask response for user {}; delivery may be partial", userId, failure);
                            }
                        });
            });
        } catch (RuntimeException failure) {
            // The service can throw before it returns a future.
            reportGenerationFailure(event, userId, failure);
        }
    }

    private CompletableFuture<Void> deliverResponse(SlashCommandInteractionEvent event, String prompt, List<String> chunks) {
        // Starting inside thenCompose also captures synchronous action creation/submission failures.
        CompletableFuture<?> delivery = CompletableFuture.completedFuture(null)
                .thenCompose(ignored -> event.getHook().editOriginalEmbeds(answerCard(
                                questionTitle(prompt), chunks.getFirst(), 1, chunks.size())
                                .setAuthor("Cloud", null, event.getJDA().getSelfUser().getEffectiveAvatarUrl())
                                .build())
                        .setAllowedMentions(Collections.emptyList())
                        .submit());
        for (int i = 1; i < chunks.size(); i++) {
            String chunk = chunks.get(i);
            int part = i + 1;
            delivery = delivery.thenCompose(ignored -> event.getHook().sendMessageEmbeds(
                            answerCard("Continued", chunk, part, chunks.size()).build())
                    .setAllowedMentions(Collections.emptyList())
                    .submit());
        }
        return delivery.thenRun(() -> {});
    }

    private static String questionTitle(String prompt) {
        String title = prompt.replaceAll("[\\p{javaWhitespace}\\p{Zs}]+", " ").strip();
        if (title.isEmpty()) {
            return "Your question";
        }
        if (title.codePointCount(0, title.length()) <= MAX_QUESTION_TITLE_LENGTH) {
            return title;
        }
        int end = title.offsetByCodePoints(0, MAX_QUESTION_TITLE_LENGTH - 1);
        return title.substring(0, end).stripTrailing() + "…";
    }

    private static EmbedBuilder answerCard(String title, String text, int part, int totalParts) {
        EmbedBuilder card = new EmbedBuilder().setColor(ANSWER_COLOR).setTitle(title).setDescription(text);
        if (totalParts > 1) {
            card.setFooter("Part %d of %d".formatted(part, totalParts));
        }
        return card;
    }

    private void reportGenerationFailure(SlashCommandInteractionEvent event, long userId, Throwable failure) {
        LOG.error("Failed to process /ask request for user {}", userId, failure);
        try {
            Throwable cause = failure;
            if (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            event.getHook().editOriginalEmbeds(generationFailureEmbed(cause))
                    .setAllowedMentions(Collections.emptyList())
                    .queue(ignored -> {}, notificationFailure ->
                            LOG.warn("Could not send /ask failure notification for user {}", userId, notificationFailure));
        } catch (RuntimeException notificationFailure) {
            LOG.warn("Could not submit /ask failure notification for user {}", userId, notificationFailure);
        }
    }

    private static MessageEmbed generationFailureEmbed(Throwable cause) {
        if (cause instanceof ChatServiceException chatFailure) {
            return switch (chatFailure.getKind()) {
                case TIMEOUT -> embed(PROVIDER_ERROR_COLOR, "The generation request timed out", "Please try again.");
                case RATE_LIMITED -> embed(PROVIDER_ERROR_COLOR, "Try again shortly",
                        "I'm receiving too many requests right now. Please wait a moment and try again.");
                case PROVIDER_FAILURE -> embed(PROVIDER_ERROR_COLOR, "Couldn’t complete the request", "Please try again later.");
            };
        }
        return embed(ERROR_COLOR, "Couldn’t generate a reply", GENERATION_FAILED);
    }

    private static MessageEmbed embed(int color, String title, String description) {
        return new EmbedBuilder()
                .setColor(color)
                .setTitle(title)
                .setDescription(description)
                .build();
    }
}
