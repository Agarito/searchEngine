package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import searchengine.dao.SiteRepository;
import searchengine.model.Site;
import searchengine.model.SiteStatus;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Компонент для инициализации сайтов перед индексацией.
 *
 * Использует TransactionTemplate для полной изоляции транзакций.
 * Каждый вызов initializeSite() гарантированно сохраняет данные в БД
 * ДО начала асинхронной индексации.
 */
@Component
@Slf4j
public class SiteInitializer {

    private final SiteRepository siteRepository;
    private final TransactionTemplate requiresNewTemplate;

    public SiteInitializer(SiteRepository siteRepository,
                           PlatformTransactionManager transactionManager) {
        this.siteRepository = siteRepository;

        // Создаём шаблон с REQUIRES_NEW
        this.requiresNewTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Инициализация сайта для полной переиндексации.
     *
     * Удаляет существующий сайт (каскадно удаляются страницы, леммы, индексы)
     * и создаёт новый со статусом INDEXING.
     *
     * @param url  URL сайта
     * @param name Название сайта
     * @return Созданная сущность сайта с ID, или null при ошибке
     */
    public Site initializeSite(String url, String name) {
        try {
            return requiresNewTemplate.execute(status -> {
                try {
                    log.debug("Инициализация сайта: {} ({})", name, url);

                    // ШАГ 1: Удаляем существующий сайт
                    Optional<Site> existingSite = siteRepository.findByUrl(url);
                    if (existingSite.isPresent()) {
                        Site old = existingSite.get();
                        log.info("Удаление существующего сайта: {} (id={})", url, old.getId());
                        siteRepository.delete(old);
                        siteRepository.flush();
                    }

                    // ШАГ 2: Создаём новый сайт
                    Site newSite = new Site();
                    newSite.setUrl(url);
                    newSite.setName(name);
                    newSite.setStatus(SiteStatus.INDEXING);
                    newSite.setStatusTime(LocalDateTime.now());
                    newSite.setLastError(null);

                    Site savedSite = siteRepository.saveAndFlush(newSite);
                    log.info("Сайт создан: {} (id={})", savedSite.getUrl(), savedSite.getId());

                    return savedSite;

                } catch (Exception e) {
                    status.setRollbackOnly();
                    log.error("Ошибка инициализации сайта {}: {}", url, e.getMessage(), e);
                    return null;
                }
            });
        } catch (Exception e) {
            log.error("Критическая ошибка при инициализации сайта {}: {}", url, e.getMessage());
            return null;
        }
    }

    /**
     * Получение существующего сайта или создание нового.
     * Используется для индексации отдельной страницы.
     */
    public Site getOrCreateSite(String url, String name) {
        try {
            return requiresNewTemplate.execute(status -> {
                try {
                    Optional<Site> existingSite = siteRepository.findByUrl(url);

                    if (existingSite.isPresent()) {
                        return existingSite.get();
                    }

                    // Создаём новый сайт со статусом INDEXED
                    Site newSite = new Site();
                    newSite.setUrl(url);
                    newSite.setName(name);
                    newSite.setStatus(SiteStatus.INDEXED);
                    newSite.setStatusTime(LocalDateTime.now());
                    newSite.setLastError(null);

                    return siteRepository.saveAndFlush(newSite);

                } catch (Exception e) {
                    status.setRollbackOnly();
                    log.error("Ошибка получения/создания сайта {}: {}", url, e.getMessage());
                    return null;
                }
            });
        } catch (Exception e) {
            log.error("Критическая ошибка: {}", e.getMessage());
            return null;
        }
    }
}
