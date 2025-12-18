package searchengine.config;

import org.apache.lucene.morphology.russian.RussianLuceneMorphology;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import searchengine.util.LemmaFinder;

import java.io.IOException;

/**
 * Конфигурация для создания бина LemmaFinder.
 * Создаёт единственный экземпляр LemmaFinder с RussianLuceneMorphology.
 */
@Configuration
public class LemmaFinderConfig {

    @Bean
    public LemmaFinder lemmaFinder() throws IOException {
        return new LemmaFinder(new RussianLuceneMorphology());
    }
}
