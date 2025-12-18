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
import java.util.List;

/**
 * Компонент для обновления статусов сайтов.
 *
 * Использует TransactionTemplate вместо @Transactional для:
 * - Полной изоляции транзакций в многопоточной среде
 * - Предотвращения "грязных" Hibernate-сессий
 * - Корректной работы из потоков ForkJoinPool
 */
@Component
@Slf4j
public class SiteStatusUpdater {

    private final SiteRepository siteRepository;
    private final TransactionTemplate transactionTemplate;

    public SiteStatusUpdater(SiteRepository siteRepository,
                             PlatformTransactionManager transactionManager) {
        this.siteRepository = siteRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Обновление сайта на статус INDEXED
     */
    public void updateSiteToIndexed(Site site) {
        try {
            transactionTemplate.execute(status -> {
                try {
                    Site managedSite = siteRepository.findById(site.getId()).orElse(null);
                    if (managedSite != null) {
                        managedSite.setStatus(SiteStatus.INDEXED);
                        managedSite.setLastError(null);
                        managedSite.setStatusTime(LocalDateTime.now());
                        siteRepository.saveAndFlush(managedSite);
                        log.info("Статус сайта {} обновлён на INDEXED", site.getUrl());
                    }
                    return null;
                } catch (Exception e) {
                    status.setRollbackOnly();
                    throw e;
                }
            });
        } catch (Exception e) {
            log.error("Ошибка обновления статуса на INDEXED: {}", e.getMessage());
        }
    }

    /**
     * Обновление сайта на статус FAILED
     */
    public void updateSiteStatusToFailed(Site site, String errorMessage) {
        try {
            transactionTemplate.execute(status -> {
                try {
                    Site managedSite = siteRepository.findById(site.getId()).orElse(null);
                    if (managedSite != null) {
                        managedSite.setStatus(SiteStatus.FAILED);
                        managedSite.setLastError(errorMessage != null ? errorMessage : "Неизвестная ошибка");
                        managedSite.setStatusTime(LocalDateTime.now());
                        siteRepository.saveAndFlush(managedSite);
                        log.warn("Статус сайта {} обновлён на FAILED: {}", site.getUrl(), errorMessage);
                    }
                    return null;
                } catch (Exception e) {
                    status.setRollbackOnly();
                    throw e;
                }
            });
        } catch (Exception e) {
            log.error("Ошибка обновления статуса на FAILED: {}", e.getMessage());
        }
    }

    /**
     * Обновление всех индексирующихся сайтов на INDEXED
     */
    public void updateIndexingSitesToIndexed() {
        try {
            transactionTemplate.execute(status -> {
                try {
                    List<Site> indexingSites = siteRepository.findByStatus(SiteStatus.INDEXING);
                    log.info("Найдено {} сайтов со статусом INDEXING", indexingSites.size());

                    for (Site site : indexingSites) {
                        site.setStatus(SiteStatus.INDEXED);
                        site.setStatusTime(LocalDateTime.now());
                        siteRepository.save(site);
                        log.info("Статус {} обновлён на INDEXED", site.getUrl());
                    }
                    siteRepository.flush();
                    return null;
                } catch (Exception e) {
                    status.setRollbackOnly();
                    throw e;
                }
            });
        } catch (Exception e) {
            log.error("Ошибка обновления статусов на INDEXED: {}", e.getMessage());
        }
    }

    /**
     * Обновление всех индексирующихся сайтов на FAILED (остановка пользователем)
     */
    public void updateIndexingSitesToFailed() {
        try {
            transactionTemplate.execute(status -> {
                try {
                    List<Site> indexingSites = siteRepository.findByStatus(SiteStatus.INDEXING);
                    log.info("Остановка {} сайтов со статусом INDEXING", indexingSites.size());

                    for (Site site : indexingSites) {
                        site.setStatus(SiteStatus.FAILED);
                        site.setLastError("Индексация остановлена пользователем");
                        site.setStatusTime(LocalDateTime.now());
                        siteRepository.save(site);
                        log.info("Статус {} обновлён на FAILED", site.getUrl());
                    }
                    siteRepository.flush();
                    return null;
                } catch (Exception e) {
                    status.setRollbackOnly();
                    throw e;
                }
            });
        } catch (Exception e) {
            log.error("Ошибка обновления статусов на FAILED: {}", e.getMessage());
        }
    }

    /**
     * Обновление времени статуса сайта (heartbeat)
     */
    public void updateSiteStatusTime(Site site) {
        try {
            transactionTemplate.execute(status -> {
                try {
                    Site managedSite = siteRepository.findById(site.getId()).orElse(null);
                    if (managedSite != null) {
                        managedSite.setStatusTime(LocalDateTime.now());
                        siteRepository.save(managedSite);
                    }
                    return null;
                } catch (Exception e) {
                    status.setRollbackOnly();
                    return null;
                }
            });
        } catch (Exception e) {
            // Игнорируем ошибки heartbeat
        }
    }
}
