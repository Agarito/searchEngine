package searchengine.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.morphology.LuceneMorphology;
import org.apache.lucene.morphology.russian.RussianLuceneMorphology;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

@Slf4j
public class LemmaFinder {
    private final LuceneMorphology luceneMorphRussian;
    private static final Pattern ONLY_CYRILLIC = Pattern.compile("^[а-яА-Я\\s| -]+$");
    private static final String[] particlesNames = new String[]{"МЕЖД", "ПРЕДЛ", "СОЮЗ"};

    private static LemmaFinder instance;

    public static LemmaFinder getInstance() throws IOException {
        if (instance == null) {
            instance = new LemmaFinder();
        }
        return instance;
    }

    public LemmaFinder(LuceneMorphology luceneMorphology) {
        this.luceneMorphRussian = luceneMorphology;
    }

    private LemmaFinder() throws IOException {
        this.luceneMorphRussian = new RussianLuceneMorphology();
    }


    public Map<String, Integer> collectLemmas(String text){
        String[] words = arrayContainsRussianWords(text);

        Map<String, Integer> lemmas = new HashMap<>();

        for (String word : words) {
            if (word.isBlank()){
                continue;
            }

            List<String> wordBaseForms = luceneMorphRussian.getMorphInfo(word);

            if (anyWordBaseBelongParticle(wordBaseForms)){
                continue;
            }

            List<String> normalForms = luceneMorphRussian.getNormalForms(word);

            if (normalForms.isEmpty()){
                continue;
            }

            String normalWord = normalForms.get(0);
            lemmas.put(normalWord, lemmas.getOrDefault(normalWord, 0) + 1);
        }

        return lemmas;
    }

    private boolean anyWordBaseBelongParticle(List<String> wordBaseForms) {
        return wordBaseForms.stream().anyMatch(this::hasParticleProperty);
    }

    private boolean hasParticleProperty(String wordBase) {
        for (String property : particlesNames) {
            if (wordBase.toUpperCase().contains(property)){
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

    public String clearHtml(String html){
        return html.replaceAll("<[^>]+", " ");
    }

    public Set<String> getLemmaSet(String text) {
        log.info(">>> getLemmaSet called with text: '{}'", text);
        String[] words = arrayContainsRussianWords(text);
        log.info(">>> words array: {}", Arrays.toString(words));

        Set<String> lemmaSet = new HashSet<>();
        for (String word : words) {
            log.info(">>> processing word: '{}'", word);
            List<String> lemmas = getLemma(word);
            log.info(">>> lemmas for word '{}': {}", word, lemmas);
            lemmaSet.addAll(lemmas);
        }
        log.info(">>> final lemmaSet: {}", lemmaSet);
        return lemmaSet;
    }

    public List<String> getLemma(String word) {
        List<String> lemmaList = new ArrayList<>();
        List<String> baseRussianForm = luceneMorphRussian.getMorphInfo(word);
        log.info(">>> getMorphInfo for '{}': {}", word, baseRussianForm);

        if (baseRussianForm.isEmpty()) {
            log.info(">>> baseRussianForm is empty for '{}'", word);
            return lemmaList;
        }

        for (String basicForm : baseRussianForm) {
            log.info(">>> processing basicForm: '{}'", basicForm);
            if (basicForm.contains("|") && isWord(basicForm)) {
                String[] split = basicForm.split("\\|");
                log.info(">>> adding lemma: '{}'", split[0]);
                lemmaList.add(split[0]);
            } else {
                log.info(">>> skipping basicForm (contains '|': {}, isWord: {})",
                        basicForm.contains("|"), isWord(basicForm));
            }
        }
        log.info(">>> final lemmaList: {}", lemmaList);
        return lemmaList;
    }

    private boolean isWord(String word) {
        for (String property : particlesNames) {
            if (word.toUpperCase().contains(property)) {
                return false;
            }
        }
        return true;
    }


    private boolean isCorrectWordForm(String word) {
        return luceneMorphRussian.getMorphInfo(word).stream()
                .allMatch(info -> ONLY_CYRILLIC.matcher(info).matches());
    }

}
