package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import searchengine.dao.IndexRepository;
import searchengine.dao.LemmaRepository;
import searchengine.dao.PageRepository;
import searchengine.model.IndexEntity;
import searchengine.model.Lemma;
import searchengine.model.Page;
import searchengine.model.Site;
import searchengine.util.LemmaFinder;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Вспомогательный класс для индексации страниц.
 *
 * ВАЖНО: Использует TransactionTemplate вместо @Transactional!
 *
 * Проблема с @Transactional в ForkJoinPool:
 * - После исключения Hibernate-сессия становится "грязной"
 * - Все последующие операции падают с "null id in entity"
 * - @Transactional(REQUIRES_NEW) создаёт новую транзакцию, но НЕ новую сессию
 *
 * Решение с TransactionTemplate:
 * - Каждый execute() создаёт полностью изолированный контекст
 * - Ошибка в одной операции не влияет на другие
 * - Идеально подходит для многопоточной обработки
 */
@Component
@Slf4j
public class PageIndexingHelper {

    private final PageRepository pageRepository;
    private final LemmaRepository lemmaRepository;
    private final IndexRepository indexRepository;
    private final SiteStatusUpdater siteStatusUpdater;
    private final LemmaFinder lemmaFinder;

    // TransactionTemplate для программного управления транзакциями
    private final TransactionTemplate requiresNewTemplate;

    public PageIndexingHelper(PageRepository pageRepository,
                              LemmaRepository lemmaRepository,
                              IndexRepository indexRepository,
                              SiteStatusUpdater siteStatusUpdater,
                              LemmaFinder lemmaFinder,
                              PlatformTransactionManager transactionManager) {
        this.pageRepository = pageRepository;
        this.lemmaRepository = lemmaRepository;
        this.indexRepository = indexRepository;
        this.siteStatusUpdater = siteStatusUpdater;
        this.lemmaFinder = lemmaFinder;

        // Создаём шаблон с REQUIRES_NEW — каждый вызов в новой транзакции
        this.requiresNewTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ========================================================================
    // СОХРАНЕНИЕ СТРАНИЦЫ
    // ========================================================================

    /**
     * Сохраняет страницу в БД.
     * Каждый вызов выполняется в изолированной транзакции.
     */
    public Page savePage(Site site, String path, int statusCode, String content) {
        try {
            return requiresNewTemplate.execute(status -> {
                try {
                    // Проверяем существование страницы
                    Optional<Page> existingPage = pageRepository.findBySiteAndPath(site, path);
                    if (existingPage.isPresent()) {
                        return existingPage.get();
                    }

                    // Создаём новую страницу
                    Page page = new Page();
                    page.setSite(site);
                    page.setPath(path);
                    page.setCode(statusCode);
                    page.setContent(content);

                    Page savedPage = pageRepository.saveAndFlush(page);
                    log.trace("Сохранена страница: {} (id={})", path, savedPage.getId());

                    return savedPage;

                } catch (Exception e) {
                    status.setRollbackOnly();
                    log.debug("Ошибка сохранения страницы {}: {}", path, e.getMessage());
                    return null;
                }
            });
        } catch (Exception e) {
            log.debug("Ошибка транзакции при сохранении страницы {}: {}", path, e.getMessage());
            return null;
        }
    }

    // ========================================================================
    // УДАЛЕНИЕ СТРАНИЦЫ
    // ========================================================================

    /**
     * Удаляет страницу и связанные данные.
     */
    public void deletePageIfExists(Site site, String path) {
        try {
            requiresNewTemplate.execute(status -> {
                try {
                    Optional<Page> existingPage = pageRepository.findBySiteAndPath(site, path);
                    if (existingPage.isEmpty()) {
                        return null;
                    }

                    Page page = existingPage.get();
                    log.debug("Удаление страницы: {}", path);

                    // Получаем индексы для этой страницы
                    List<IndexEntity> indexEntities = indexRepository.findByPage(page);

                    // Обновляем частоту лемм
                    for (IndexEntity indexEntity : indexEntities) {
                        Lemma lemma = indexEntity.getLemma();
                        int newFrequency = lemma.getFrequency() - 1;
                        if (newFrequency <= 0) {
                            lemmaRepository.delete(lemma);
                        } else {
                            lemma.setFrequency(newFrequency);
                            lemmaRepository.save(lemma);
                        }
                    }

                    // Удаляем индексы и страницу
                    indexRepository.deleteAll(indexEntities);
                    pageRepository.delete(page);

                    return null;

                } catch (Exception e) {
                    status.setRollbackOnly();
                    log.error("Ошибка удаления страницы {}: {}", path, e.getMessage());
                    return null;
                }
            });
        } catch (Exception e) {
            log.error("Критическая ошибка удаления страницы: {}", e.getMessage());
        }
    }

    // ========================================================================
    // ИНДЕКСАЦИЯ КОНТЕНТА
    // ========================================================================

    /**
     * Индексирует текст страницы.
     *
     * ВАЖНО: Каждая лемма обрабатывается в ОТДЕЛЬНОЙ транзакции!
     * Это гарантирует, что ошибка с одной леммой не повлияет на другие.
     */
    public void processPageIndexing(Site site, Page page, String text) {
        if (text == null || text.isBlank()) {
            return;
        }

        try {
            // Извлекаем леммы (без транзакции — чистые вычисления)
            Map<String, Integer> lemmas = lemmaFinder.collectLemmas(text);

            if (lemmas.isEmpty()) {
                return;
            }

            int successCount = 0;

            // Обрабатываем КАЖДУЮ лемму в ОТДЕЛЬНОЙ транзакции
            for (Map.Entry<String, Integer> entry : lemmas.entrySet()) {
                String lemmaText = entry.getKey();
                int rank = entry.getValue();

                // Отдельная транзакция для каждой леммы!
                if (processOneLemma(site, page, lemmaText, rank)) {
                    successCount++;
                }
            }

            log.trace("Проиндексировано {}/{} лемм для {}", successCount, lemmas.size(), page.getPath());

        } catch (Exception e) {
            log.error("Ошибка индексации {}: {}", page.getPath(), e.getMessage());
        }
    }

    /**
     * Обрабатывает одну лемму в изолированной транзакции.
     *
     * @return true если успешно, false при ошибке (не влияет на другие леммы)
     */
    private boolean processOneLemma(Site site, Page page, String lemmaText, int rank) {
        try {
            Boolean result = requiresNewTemplate.execute(status -> {
                try {
                    // Шаг 1: Получаем или создаём лемму
                    Lemma lemma = findOrCreateLemma(site, lemmaText);

                    if (lemma == null || lemma.getId() == 0) {
                        log.trace("Не удалось получить лемму '{}'", lemmaText);
                        return false;
                    }

                    // Шаг 2: Создаём запись в индексе
                    return createIndexRecord(page, lemma, rank);

                } catch (Exception e) {
                    // Откатываем только эту транзакцию
                    status.setRollbackOnly();
                    log.trace("Откат для леммы '{}': {}", lemmaText, e.getMessage());
                    return false;
                }
            });

            return result != null && result;

        } catch (Exception e) {
            // Ошибка на уровне TransactionTemplate — игнорируем
            log.trace("Ошибка транзакции для '{}': {}", lemmaText, e.getMessage());
            return false;
        }
    }

    /**
     * Находит существующую лемму или создаёт новую.
     * Вызывается внутри транзакции.
     */
    private Lemma findOrCreateLemma(Site site, String lemmaText) {
        try {
            // Пробуем найти с пессимистичной блокировкой
            Optional<Lemma> existing = lemmaRepository.findBySiteAndLemmaWithLock(site, lemmaText);

            if (existing.isPresent()) {
                // Лемма существует — увеличиваем счётчик
                Lemma lemma = existing.get();
                lemma.setFrequency(lemma.getFrequency() + 1);
                return lemmaRepository.saveAndFlush(lemma);
            }

            // Создаём новую лемму
            Lemma newLemma = new Lemma();
            newLemma.setSite(site);
            newLemma.setLemma(lemmaText);
            newLemma.setFrequency(1);
            return lemmaRepository.saveAndFlush(newLemma);

        } catch (Exception e) {
            // При ошибке (race condition) пробуем просто найти
            log.trace("Повтор поиска леммы '{}' после ошибки", lemmaText);
            try {
                Optional<Lemma> lemma = lemmaRepository.findBySiteAndLemma(site, lemmaText);
                if (lemma.isPresent()) {
                    Lemma l = lemma.get();
                    l.setFrequency(l.getFrequency() + 1);
                    return lemmaRepository.saveAndFlush(l);
                }
            } catch (Exception ex) {
                // Не удалось — вернём null
            }
            return null;
        }
    }

    /**
     * Создаёт запись в таблице index.
     * Вызывается внутри транзакции.
     */
    private boolean createIndexRecord(Page page, Lemma lemma, int rank) {
        try {
            // Проверяем, не существует ли уже
            Optional<IndexEntity> existing = indexRepository.findByPageAndLemma(page, lemma);
            if (existing.isPresent()) {
                return false;  // Уже есть — не дублируем
            }

            // Создаём новую запись
            IndexEntity indexEntity = new IndexEntity();
            indexEntity.setPage(page);
            indexEntity.setLemma(lemma);
            indexEntity.setRank(rank);
            indexRepository.saveAndFlush(indexEntity);

            return true;

        } catch (Exception e) {
            log.trace("Ошибка создания индекса для lemma_id={}: {}", lemma.getId(), e.getMessage());
            return false;
        }
    }
}
