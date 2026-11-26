package dev.romulus_lanceues.discord.commands;

import dev.romulus_lanceues.ai.ChatService;
import dev.romulus_lanceues.discord.BotEmbeds;
import dev.romulus_lanceues.discord.SlashCommandHandler;
import dev.romulus_lanceues.discord.TypingIndicator;
import dev.romulus_lanceues.memory.ConversationManager;
import dev.romulus_lanceues.memory.ConversationSession;
import dev.romulus_lanceues.memory.ConversationTurn;
import dev.romulus_lanceues.util.RateLimiter;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.SelfUser;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.RestAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;

import static dev.romulus_lanceues.discord.BotEmbeds.ANSWER_COLOR;
import static dev.romulus_lanceues.discord.BotEmbeds.ERROR_COLOR;
import static dev.romulus_lanceues.discord.BotEmbeds.WARNING_COLOR;
import static dev.romulus_lanceues.discord.BotEmbeds.card;

public class ConversationCommand implements SlashCommandHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ConversationCommand.class);

    private static final String NAME = "conversation";
    private static final String DESCRIPTION = "Have a conversation with Cloud.";
    private static final String OPTION_INITIAL_PROMPT = "instructions";
    private static final String OPTION_THREAD_NAME = "thread_name";

    static final int MAX_THREAD_NAME_LENGTH = 90;

    private final RateLimiter rateLimiter;
    private final ConversationManager conversationManager;
    private final ChatService chatService;
    private final ScheduledExecutorService scheduler;

    public ConversationCommand(RateLimiter rateLimiter, ConversationManager conversationManager,
                               ChatService chatService, ScheduledExecutorService scheduler) {
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "Rate Limiter should not be null");
        this.conversationManager = Objects.requireNonNull(conversationManager, "Conversation Manager should not be null");
        this.chatService = Objects.requireNonNull(chatService, "Chat Service should not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "Scheduler should not be null");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public SlashCommandData commandData() {
        return Commands.slash(NAME, DESCRIPTION)
                .addOption(OptionType.STRING, OPTION_INITIAL_PROMPT, "The instruction you want Cloud to know throughout the whole conversation", true)
                .addOption(OptionType.STRING, OPTION_THREAD_NAME, "What should be this conversation's name?", false);
    }

    @Override
    public void handle(SlashCommandInteractionEvent event) {
        if(event.getChannelType() != ChannelType.TEXT) {
            event.replyEmbeds(card(WARNING_COLOR, "Server text channel required",
                            "Please start a conversation in a server text channel!").build())
                    .setEphemeral(true)
                    .queue();
            return;
        }

        OptionMapping promptOption = event.getOption(OPTION_INITIAL_PROMPT);
        OptionMapping threadOption = event.getOption(OPTION_THREAD_NAME);

        //Configure initial prompt
        if (promptOption == null || promptOption.getAsString().strip().isEmpty()) {
            event.replyEmbeds(card(WARNING_COLOR, "Prompt required", "Please provide a non-empty prompt.").build())
                    .setEphemeral(true)
                    .queue();
            return;
        }

        //Configure thread name
        String suppliedName = threadOption == null ? "" : threadOption.getAsString().strip();
        String threadName = suppliedName.isBlank() ? "Cloud Conversation Thread" : suppliedName ;

        if(threadName.length() > MAX_THREAD_NAME_LENGTH) {
            event.replyEmbeds(card(WARNING_COLOR, "Thread name too long",
                            "Please provide a thread name within " + MAX_THREAD_NAME_LENGTH + " characters.").build())
                    .setEphemeral(true)
                    .queue();
            return;
        }

        //Check the user's rate limit
        long userId = event.getUser().getIdLong();
        Optional<Duration> cooldown = rateLimiter.checkCooldown(userId);

        if(cooldown.isPresent()){
            long remainingSeconds = Math.max(1, (long) Math.ceil(cooldown.get().toMillis() / 1000.0));
            event.replyEmbeds(card(WARNING_COLOR, "Try again shortly",
                            "Please wait %d seconds before asking another question.".formatted(remainingSeconds)).build())
                    .setEphemeral(true)
                    .queue();
            return;
        }

        String prompt = promptOption.getAsString();
        event.deferReply().queue(hook -> createThread(event, hook, threadName, prompt));
    }

    private void createThread(SlashCommandInteractionEvent event, InteractionHook hook, String threadName, String prompt) {
        RestAction<ThreadChannel> creation;
        try {
            // JDA can reject the action before it is queued, including when thread permissions are missing.
            creation = event.getChannel().asTextChannel().createThreadChannel(threadName);
        } catch (RuntimeException failure) {
            reportThreadCreationFailure(hook, failure);
            return;
        }
        creation.queue(thread -> addThreadMember(event, hook, thread, prompt),
                failure -> reportThreadCreationFailure(hook, failure));
    }

    private void addThreadMember(SlashCommandInteractionEvent event, InteractionHook hook, ThreadChannel thread, String prompt) {
        RestAction<Void> addition;
        try {
            addition = thread.addThreadMember(event.getUser());
        } catch (RuntimeException failure) {
            reportThreadMemberFailure(hook, thread, failure);
            return;
        }
        addition.queue(ignored -> startConversation(event, hook, thread, prompt),
                failure -> reportThreadMemberFailure(hook, thread, failure));
    }

    private void startConversation(SlashCommandInteractionEvent event, InteractionHook hook, ThreadChannel thread, String prompt) {
        editThreadReply(hook, thread, ANSWER_COLOR, "Your conversation has been created!");

        ConversationSession createdSession = registerConversation(thread.getIdLong(), prompt, event.getUser().getName());
        LOG.info("Conversation {} has been created!", createdSession);

        TypingIndicator typing = new TypingIndicator(thread, conversationManager, createdSession, scheduler);
        try {
            typing.start();
            CompletableFuture<Void> workflow = chatService.reply(createdSession.getActiveTurns())
                    .thenCompose(result -> handleDeliveryAndRecord(result, thread, createdSession, event.getJDA().getSelfUser()));

            workflow.whenComplete((ignored, failure) -> {
                try {
                    if (failure != null) {
                        LOG.error("An error occurred while sending the response to the user", failure);
                        reportAnswerFailure(hook, thread);
                    }
                } finally {
                    try {
                        typing.close();
                    } finally {
                        createdSession.releaseLock();
                    }
                }
            });
        } catch (Exception failure) {
            try {
                LOG.error("Failed to process the user after the conversation has been created!", failure);
                reportAnswerFailure(hook, thread);
            } finally {
                try {
                    typing.close();
                } finally {
                    createdSession.releaseLock();
                }
            }
        }
    }

    private void reportThreadCreationFailure(InteractionHook hook, Throwable failure) {
        LOG.error("Could not create the conversation thread", failure);
        hook.editOriginalEmbeds(card(ERROR_COLOR, "Couldn't create the conversation",
                        "Please try again.").build())
                .setAllowedMentions(Collections.emptyList())
                .queue();
    }

    private void reportThreadMemberFailure(InteractionHook hook, ThreadChannel thread, Throwable failure) {
        LOG.error("Could not add the user to the conversation thread", failure);
        editThreadReply(hook, thread, ERROR_COLOR, "The thread was created, but I couldn't add you.");
    }

    private void reportAnswerFailure(InteractionHook hook, ThreadChannel thread) {
        editThreadReply(hook, thread, ERROR_COLOR, "An error occurred while sending the response to the user");
    }

    private void editThreadReply(InteractionHook hook, ThreadChannel thread, int color, String description) {
        MessageEmbed confirmation = new EmbedBuilder()
                .setColor(color)
                .setTitle("Open conversation", thread.getJumpUrl())
                .setDescription(description)
                .build();
        hook.editOriginalEmbeds(confirmation)
                .setAllowedMentions(Collections.emptyList())
                .queue();
    }

    private ConversationSession registerConversation (long threadId, String initialPrompt, String initialAuthor){
       return  conversationManager.createSession(
               threadId, initialPrompt, initialAuthor
       );
    }

    private boolean canRespond(ConversationSession session) {
        synchronized (session) {
            return conversationManager.getSession(session.getThreadId()).orElse(null) == session
                    && session.verifyStateEligibility(ConversationManager.TIME_TO_LIVE_DURATION);
        }
    }

    private CompletableFuture<Void> handleDeliveryAndRecord(String result, ThreadChannel thread,
                                                            ConversationSession session, SelfUser cloud) {
        if (!canRespond(session)) return CompletableFuture.completedFuture(null);

        List<MessageEmbed> answers = BotEmbeds.conversationAnswers(result, cloud);

        if (answers.isEmpty()) {
            IllegalArgumentException failure = new IllegalArgumentException("The result is empty");
            LOG.error(failure.getMessage());
            return CompletableFuture.failedFuture(failure);
        }

        CompletableFuture<?> delivery = CompletableFuture.completedFuture(null);
        for (MessageEmbed answer : answers) {
            delivery = delivery.thenCompose(ignored -> {
                synchronized (session) {
                    if (!canRespond(session)) return CompletableFuture.completedFuture(null);
                    return thread.sendMessageEmbeds(answer)
                            .setAllowedMentions(Collections.emptyList())
                            .setCheck(() -> canRespond(session))
                            .submit();
                }
            });
        }

        return delivery.thenRun(() -> {
            synchronized (session) {
                if (!canRespond(session)) return;
                conversationManager.insertSessionTurn(thread.getIdLong(), ConversationTurn.bot(BotEmbeds.deliveredText(answers)));
            }
        });
    }
}
