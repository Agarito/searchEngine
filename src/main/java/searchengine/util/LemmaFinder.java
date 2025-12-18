package searchengine.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.morphology.LuceneMorphology;
import org.apache.lucene.morphology.russian.RussianLuceneMorphology;

import java.io.IOException;
import java.util.*;

/**
 * Класс для лемматизации текста.
 * НЕ является Spring-компонентом напрямую — бин создаётся через LemmaFinderConfig.
 */
@Slf4j
public class LemmaFinder {

    private final LuceneMorphology luceneMorphRussian;
    private static final String[] PARTICLES_NAMES = new String[]{"МЕЖД", "ПРЕДЛ", "СОЮЗ", "ЧАСТ"};

    /**
     * Основной конструктор - используется LemmaFinderConfig
     */
    public LemmaFinder(LuceneMorphology luceneMorphology) {
        this.luceneMorphRussian = luceneMorphology;
        log.info("LemmaFinder инициализирован");
    }

    /**
     * Конструктор по умолчанию с созданием RussianLuceneMorphology
     */
    public LemmaFinder() throws IOException {
        this.luceneMorphRussian = new RussianLuceneMorphology();
        log.info("LemmaFinder инициализирован с RussianLuceneMorphology");
    }

    /**
     * Статический фабричный метод для обратной совместимости
     * @deprecated Используйте внедрение зависимости через Spring
     */
    @Deprecated
    public static LemmaFinder getInstance() throws IOException {
        return new LemmaFinder();
    }

    /**
     * Собирает леммы из текста и подсчитывает их количество
     * @param text исходный текст
     * @return Map с леммами и их количеством
     */
    public Map<String, Integer> collectLemmas(String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyMap();
        }

        String[] words = arrayContainsRussianWords(text);
        Map<String, Integer> lemmas = new HashMap<>();

        for (String word : words) {
            if (word.isBlank()) {
                continue;
            }

            try {
                List<String> wordBaseForms = luceneMorphRussian.getMorphInfo(word);
                if (anyWordBaseBelongParticle(wordBaseForms)) {
                    continue;
                }

                List<String> normalForms = luceneMorphRussian.getNormalForms(word);
                if (normalForms.isEmpty()) {
                    continue;
                }

                String normalWord = normalForms.get(0);
                lemmas.put(normalWord, lemmas.getOrDefault(normalWord, 0) + 1);
            } catch (Exception e) {
                log.trace("Не удалось обработать слово: {}", word);
            }
        }

        return lemmas;
    }

    private boolean anyWordBaseBelongParticle(List<String> wordBaseForms) {
        return wordBaseForms.stream().anyMatch(this::hasParticleProperty);
    }

    private boolean hasParticleProperty(String wordBase) {
        for (String property : PARTICLES_NAMES) {
            if (wordBase.toUpperCase().contains(property)) {
                return true;
            }
        }
        return false;
    }

    private String[] arrayContainsRussianWords(String text) {
        return text
                .toLowerCase(Locale.ROOT)
                .replaceAll("([^а-я\\s])", " ")
                .trim()
                .split("\\s+");
    }

    /**
     * Очищает HTML от тегов
     * @param html исходный HTML
     * @return очищенный текст
     */
    public String clearHtml(String html) {
        if (html == null) {
            return "";
        }
        return html.replaceAll("<[^>]+>", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /**
     * Получает набор лемм из текста
     * @param text исходный текст
     * @return Set уникальных лемм
     */
    public Set<String> getLemmaSet(String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptySet();
        }

        log.debug("getLemmaSet called with text: '{}'", text);

        String[] words = arrayContainsRussianWords(text);
        Set<String> lemmaSet = new HashSet<>();

        for (String word : words) {
            if (word.isBlank()) {
                continue;
            }
            List<String> lemmas = getLemma(word);
            lemmaSet.addAll(lemmas);
        }

        log.debug("final lemmaSet: {}", lemmaSet);
        return lemmaSet;
    }

    /**
     * Получает леммы для одного слова
     * @param word слово для лемматизации
     * @return список лемм
     */
    public List<String> getLemma(String word) {
        List<String> lemmaList = new ArrayList<>();

        if (word == null || word.isBlank()) {
            return lemmaList;
        }

        try {
            List<String> baseRussianForm = luceneMorphRussian.getMorphInfo(word);

            if (baseRussianForm.isEmpty()) {
                return lemmaList;
            }

            for (String basicForm : baseRussianForm) {
                if (basicForm.contains("|") && isWord(basicForm)) {
                    String[] split = basicForm.split("\\|");
                    lemmaList.add(split[0]);
                }
            }
        } catch (Exception e) {
            log.trace("Ошибка при получении леммы для слова '{}': {}", word, e.getMessage());
        }

        return lemmaList;
    }

    private boolean isWord(String word) {
        for (String property : PARTICLES_NAMES) {
            if (word.toUpperCase().contains(property)) {
                return false;
            }
        }
        return true;
    }
}
