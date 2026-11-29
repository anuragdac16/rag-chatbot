package com.example.ragchatbot.config;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MemoryConfig {

    /**
     * Conversation memory = a sliding window over the last N messages.
     *
     * The ChatMemoryRepository injected here is the JDBC one auto-configured by
     * spring-ai-starter-model-chat-memory-repository-jdbc, so history is stored in PostgreSQL
     * and survives restarts. Defining this bean lets us choose the window size; without it
     * Spring AI would create a ChatMemory with its default size of 20 messages.
     */
    @Bean
    ChatMemory chatMemory(ChatMemoryRepository repository,
                          @Value("${app.memory.max-messages:20}") int maxMessages) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(repository)
                .maxMessages(maxMessages)
                .build();
    }
}
