package dev.romulus_lanceues.discord;

import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class BotEmbedsTest {

    @ParameterizedTest
    @CsvSource({
            "https://images.unsplash.com/photo-1502602898657-3e91760cbb34, https://images.unsplash.com/photo-1502602898657-3e91760cbb34",
            "[Paris photo](https://example.com/paris.JPG?size=large), https://example.com/paris.JPG?size=large",
            "![Paris](https://example.com/paris.webp), https://example.com/paris.webp"
    })
    void showsDirectImageLinksInsideTheAnswerEmbed(String link, String imageUrl) {
        String answer = "Here is a photo of Paris!\n\n" + link + "\n\nThe Eiffel Tower.";
        MessageEmbed embed = BotEmbeds.answerCard("Paris", answer, 1, 1).build();

        assertNotNull(embed.getImage());
        assertEquals(imageUrl, embed.getImage().getUrl());
        assertEquals(answer, embed.getDescription());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://unsplash.com/photos/paris",
            "https://images.unsplash.com.example.com/photo-1502602898657-3e91760cbb34",
            "https://example.com/paris.png?size=%broken"
    })
    void keepsPageLinksAndMalformedUrlsAsText(String link) {
        MessageEmbed embed = BotEmbeds.answerCard("Paris", link, 1, 1).build();

        assertNull(embed.getImage());
        assertEquals(link, embed.getDescription());
    }
}
