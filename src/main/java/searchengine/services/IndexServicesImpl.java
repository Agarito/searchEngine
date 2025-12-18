package searchengine.services;

import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import searchengine.config.SitesList;
import searchengine.dao.IndexRepository;
import searchengine.dao.LemmaRepository;
import searchengine.dao.PageRepository;
import searchengine.dao.SiteRepository;
import searchengine.dto.statistics.GenericResponse;
import searchengine.model.*;
import searchengine.util.LemmaFinder;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Главный сервис индексации сайтов.
 *
 * АРХИТЕКТУРНЫЕ РЕШЕНИЯ:
 *
 * 1. startIndexing() НЕ помечен @Transactional
 *    - Каждый сайт инициализируется в отдельной транзакции через SiteInitializer
 *    - Это гарантирует, что данные сохранены ДО запуска асинхронных потоков
 *
 * 2. Используем ForkJoinPool для параллельного обхода
 *    - Каждый сайт получает свой пул потоков
 *    - PageCrawlerTask — рекурсивная задача для обхода страниц
 *
 * 3. Все операции с БД изолированы в отдельных компонентах
 *    - SiteInitializer — инициализация сайтов
 *    - PageIndexingHelper — сохранение страниц и индексация
 *    - SiteStatusUpdater — обновление статусов
 */
@Service
@Slf4j
public class IndexServicesImpl implements IndexingService {

    // ========================================================================
    // ЗАВИСИМОСТИ
    // ========================================================================

    private final SitesList sitesList;
    private final SiteRepository siteRepository;
    private final PageRepository pageRepository;
    private final IndexRepository indexRepository;
    private final LemmaRepository lemmaRepository;
    private final PageIndexingHelper pageIndexingHelper;
    private final SiteStatusUpdater siteStatusUpdater;
    private final SiteInitializer siteInitializer;
    private final LemmaFinder lemmaFinder;

    // ========================================================================
    // СОСТОЯНИЕ
    // ========================================================================

    private final AtomicBoolean indexingInProgress = new AtomicBoolean(false);
    private final List<ForkJoinPool> activePools = new CopyOnWriteArrayList<>();
    private final AtomicInteger totalPagesIndexed = new AtomicInteger(0);

    // ========================================================================
    // НАСТРОЙКИ
    // ========================================================================

    @Value("${indexing-settings.user-agent:HeliontSearchBot}")
    private String userAgent;

    @Value("${indexing-settings.referer:http://www.google.com}")
    private String referer;

    // ========================================================================
    // КОНСТРУКТОР
    // ========================================================================

    public IndexServicesImpl(SitesList sitesList,
                             SiteRepository siteRepository,
                             PageRepository pageRepository,
                             IndexRepository indexRepository,
                             LemmaRepository lemmaRepository,
                             PageIndexingHelper pageIndexingHelper,
                             SiteStatusUpdater siteStatusUpdater,
                             SiteInitializer siteInitializer,
                             LemmaFinder lemmaFinder) {
        this.sitesList = sitesList;
        this.siteRepository = siteRepository;
        this.pageRepository = pageRepository;
        this.indexRepository = indexRepository;
        this.lemmaRepository = lemmaRepository;
        this.pageIndexingHelper = pageIndexingHelper;
        this.siteStatusUpdater = siteStatusUpdater;
        this.siteInitializer = siteInitializer;
        this.lemmaFinder = lemmaFinder;
    }

    // ========================================================================
    // startIndexing — БЕЗ @Transactional!
    // ========================================================================

    @Override
    public GenericResponse startIndexing() {
        try {
            if (indexingInProgress.get()) {
                log.warn("Индексация уже запущена");
                return new GenericResponse(false, "Индексация уже запущена");
            }

            indexingInProgress.set(true);
            totalPagesIndexed.set(0);

            log.info("╔════════════════════════════════════════╗");
            log.info("║       ЗАПУСК ИНДЕКСАЦИИ САЙТОВ         ║");
            log.info("╚════════════════════════════════════════╝");
            log.info("Количество сайтов: {}", sitesList.getSites().size());

            List<CompletableFuture<Void>> futures = new ArrayList<>();

            for (searchengine.config.Site configSite : sitesList.getSites()) {
                log.info("────────────────────────────────────────");
                log.info("Сайт: {} ({})", configSite.getName(), configSite.getUrl());

                // Инициализация в ОТДЕЛЬНОЙ транзакции через TransactionTemplate
                Site siteEntity = siteInitializer.initializeSite(
                        configSite.getUrl(),
                        configSite.getName()
                );

                if (siteEntity == null) {
                    log.error("Не удалось инициализировать сайт: {}", configSite.getUrl());
                    continue;
                }

                log.info("Сайт создан: id={}, status={}", siteEntity.getId(), siteEntity.getStatus());

                // Создаём пул потоков для этого сайта
                int threads = Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
                ForkJoinPool pool = new ForkJoinPool(
                        threads,
                        ForkJoinPool.defaultForkJoinWorkerThreadFactory,
                        (t, e) -> log.error("Ошибка в потоке {}: {}", t.getName(), e.getMessage()),
                        false
                );
                activePools.add(pool);

                final Site finalSite = siteEntity;
                final String siteUrl = configSite.getUrl();

                // Запускаем индексацию асинхронно
                CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
                    crawlSite(finalSite, siteUrl, pool);
                });

                futures.add(future);

                // Пауза между запуском сайтов
                Thread.sleep(1000);
            }

            // Ожидание в фоновом потоке
            CompletableFuture.runAsync(() -> waitForCompletion(futures));

            return new GenericResponse(true);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            indexingInProgress.set(false);
            return new GenericResponse(false, "Индексация прервана");
        } catch (DataAccessException ex) {
            log.error("Ошибка БД", ex);
            indexingInProgress.set(false);
            return new GenericResponse(false, "Ошибка базы данных");
        } catch (Exception e) {
            log.error("Ошибка запуска индексации", e);
            indexingInProgress.set(false);
            return new GenericResponse(false, "Ошибка: " + e.getMessage());
        }
    }

    // ========================================================================
    // stopIndexing
    // ========================================================================

    @Override
    public GenericResponse stopIndexing() {
        try {
            if (!indexingInProgress.get()) {
                return new GenericResponse(false, "Индексация не запущена");
            }

            log.info("Остановка индексации...");

            for (ForkJoinPool pool : activePools) {
                pool.shutdownNow();
            }
            activePools.clear();
            indexingInProgress.set(false);

            siteStatusUpdater.updateIndexingSitesToFailed();

            return new GenericResponse(true);

        } catch (Exception e) {
            log.error("Ошибка остановки", e);
            return new GenericResponse(false, "Ошибка: " + e.getMessage());
        }
    }

    // ========================================================================
    // indexPage
    // ========================================================================

    @Override
    public GenericResponse indexPage(String url) {
        try {
            log.info("Индексация страницы: {}", url);

            // Ищем подходящий сайт из конфига
            searchengine.config.Site matchingConfig = null;
            for (searchengine.config.Site configSite : sitesList.getSites()) {
                if (url.startsWith(configSite.getUrl())) {
                    matchingConfig = configSite;
                    break;
                }
            }

            if (matchingConfig == null) {
                return new GenericResponse(false,
                        "Данная страница находится за пределами сайтов, указанных в конфигурационном файле");
            }

            Site siteEntity = siteInitializer.getOrCreateSite(
                    matchingConfig.getUrl(),
                    matchingConfig.getName()
            );

            if (siteEntity == null) {
                return new GenericResponse(false, "Не удалось получить сайт из БД");
            }

            String pagePath = getPath(url, siteEntity.getUrl());

            // Удаляем старую версию
            pageIndexingHelper.deletePageIfExists(siteEntity, pagePath);

            // Загружаем страницу
            Connection.Response response = Jsoup.connect(url)
                    .userAgent(userAgent)
                    .referrer(referer)
                    .timeout(10_000)
                    .ignoreHttpErrors(true)
                    .execute();

            int statusCode = response.statusCode();

            if (statusCode >= 400) {
                pageIndexingHelper.savePage(siteEntity, pagePath, statusCode, "");
                return new GenericResponse(false, "Страница вернула ошибку " + statusCode);
            }

            Document doc = response.parse();
            Page page = pageIndexingHelper.savePage(siteEntity, pagePath, statusCode, doc.html());

            if (page != null) {
                String text = lemmaFinder.clearHtml(doc.html());
                pageIndexingHelper.processPageIndexing(siteEntity, page, text);
            }

            return new GenericResponse(true);

        } catch (IOException ex) {
            log.error("Ошибка загрузки страницы", ex);
            return new GenericResponse(false, "Ошибка загрузки: " + ex.getMessage());
        } catch (Exception e) {
            log.error("Ошибка индексации страницы", e);
            return new GenericResponse(false, "Ошибка: " + e.getMessage());
        }
    }

    // ========================================================================
    // ПРИВАТНЫЕ МЕТОДЫ
    // ========================================================================

    private void crawlSite(Site site, String siteUrl, ForkJoinPool pool) {
        try {
            log.info(">>> Запуск краулера: {} (id={})", siteUrl, site.getId());

            Set<String> visitedUrls = ConcurrentHashMap.newKeySet();
            PageCrawlerTask rootTask = new PageCrawlerTask(site, siteUrl, visitedUrls, 0);

            pool.invoke(rootTask);

            log.info("<<< Краулер завершён: {} (посещено: {} URL)", siteUrl, visitedUrls.size());

            siteStatusUpdater.updateSiteToIndexed(site);

        } catch (Exception e) {
            log.error("Ошибка краулера {}: {}", siteUrl, e.getMessage(), e);
            siteStatusUpdater.updateSiteStatusToFailed(site, e.getMessage());
        }
    }

    private void waitForCompletion(List<CompletableFuture<Void>> futures) {
        try {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

            log.info("╔════════════════════════════════════════╗");
            log.info("║       ИНДЕКСАЦИЯ ЗАВЕРШЕНА             ║");
            log.info("╚════════════════════════════════════════╝");
            log.info("Всего страниц: {}", totalPagesIndexed.get());

        } catch (Exception e) {
            log.error("Ошибка ожидания", e);
        } finally {
            for (ForkJoinPool pool : activePools) {
                pool.shutdown();
            }
            activePools.clear();
            indexingInProgress.set(false);
        }
    }

    private String getPath(String fullUrl, String baseUrl) {
        if (fullUrl.contains("#")) {
            fullUrl = fullUrl.substring(0, fullUrl.indexOf("#"));
        }
        if (fullUrl.startsWith(baseUrl)) {
            String relative = fullUrl.substring(baseUrl.length());
            if (relative.isEmpty()) return "/";
            if (!relative.startsWith("/")) relative = "/" + relative;
            return relative;
        }
        return fullUrl;
    }

    // ========================================================================
    // PageCrawlerTask
    // ========================================================================

    private class PageCrawlerTask extends RecursiveAction {

        private final Site site;
        private final String url;
        private final Set<String> visitedUrls;
        private final int depth;
        private static final int MAX_DEPTH = 100;

        public PageCrawlerTask(Site site, String url, Set<String> visitedUrls, int depth) {
            this.site = site;
            this.url = url;
            this.visitedUrls = visitedUrls;
            this.depth = depth;
        }

        @Override
        protected void compute() {
            if (!indexingInProgress.get() || Thread.currentThread().isInterrupted()) {
                return;
            }

            if (depth > MAX_DEPTH) {
                return;
            }

            try {
                String cleanUrl = url.contains("#") ? url.substring(0, url.indexOf("#")) : url;
                String path = getPath(cleanUrl, site.getUrl());

                if (!visitedUrls.add(path)) {
                    return;
                }

                // Антибан задержка
                Thread.sleep(150 + (long) (Math.random() * 200));

                Connection.Response response = Jsoup.connect(cleanUrl)
                        .userAgent(userAgent)
                        .referrer(referer)
                        .timeout(10000)
                        .ignoreHttpErrors(true)
                        .followRedirects(true)
                        .execute();

                int statusCode = response.statusCode();
                String contentType = response.contentType();

                if (contentType != null && !contentType.contains("text/html")) {
                    return;
                }

                Document doc = response.parse();

                // Сохраняем страницу (отдельная транзакция)
                Page page = pageIndexingHelper.savePage(site, path, statusCode, doc.html());
                if (page == null) return;

                // Индексируем (каждая лемма — отдельная транзакция)
                if (statusCode >= 200 && statusCode < 400) {
                    String text = lemmaFinder.clearHtml(doc.html());
                    if (text != null && !text.isBlank()) {
                        pageIndexingHelper.processPageIndexing(site, page, text);
                    }

                    int count = totalPagesIndexed.incrementAndGet();
                    if (count % 10 == 0) {
                        log.info("[{}] Проиндексировано: {} страниц", site.getName(), count);
                    }
                }

                // Собираем ссылки
                List<PageCrawlerTask> subTasks = new ArrayList<>();
                for (Element link : doc.select("a[href]")) {
                    if (!indexingInProgress.get()) break;

                    String absUrl = link.absUrl("href");
                    if (absUrl.isEmpty() || !absUrl.startsWith(site.getUrl())) continue;
                    if (absUrl.contains("#")) absUrl = absUrl.substring(0, absUrl.indexOf("#"));
                    if (absUrl.matches(".*\\.(jpg|jpeg|png|gif|pdf|doc|docx|zip|rar|mp3|mp4)$")) continue;

                    String linkPath = getPath(absUrl, site.getUrl());
                    if (!visitedUrls.contains(linkPath)) {
                        subTasks.add(new PageCrawlerTask(site, absUrl, visitedUrls, depth + 1));
                    }
                }

                if (!subTasks.isEmpty()) {
                    invokeAll(subTasks);
                }

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                log.debug("Ошибка загрузки {}: {}", url, e.getMessage());
            } catch (Exception e) {
                log.debug("Ошибка обработки {}: {}", url, e.getMessage());
            }
        }
    }
}
