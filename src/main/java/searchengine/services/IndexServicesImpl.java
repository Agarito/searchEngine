package searchengine.services;

import ch.qos.logback.classic.joran.action.ReceiverAction;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import searchengine.config.SitesList;
import searchengine.dao.IndexRepository;
import searchengine.dao.LemmaRepository;
import searchengine.dao.PageRepository;
import searchengine.dao.SiteRepository;
import searchengine.dto.statistics.GenericResponse;
import searchengine.model.*;
import searchengine.util.LemmaFinder;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@Slf4j
public class IndexServicesImpl implements IndexingService{

    private final SitesList sitesList;
    private final SiteRepository siteRepository;
    private final PageRepository pageRepository;
    private final IndexRepository indexRepository;
    private final AtomicBoolean indexingInProgress = new AtomicBoolean(false);
    private final List<ForkJoinPool> activePools = new CopyOnWriteArrayList<>();
    private final LemmaRepository lemmaRepository;

    @Value("${indexing-settings.user-agent:HeliontSearchBot")
    private String userAgent;

    @Value("${indexing-settings.referer:http://www.google.com")
    private String referer;

    private LemmaFinder lemmaFinder;

    public IndexServicesImpl(SitesList sitesList, SiteRepository siteRepository, PageRepository pageRepository, IndexRepository indexRepository, LemmaRepository lemmaRepository) {
        this.sitesList = sitesList;
        this.siteRepository = siteRepository;
        this.pageRepository = pageRepository;
        this.indexRepository = indexRepository;
        this.lemmaRepository = lemmaRepository;
    }

    @PostConstruct
    public void init(){
        try {
            this.lemmaFinder = LemmaFinder.getInstance();
            log.info("LemmaFinder успешно инициализирован");
        } catch (IOException e) {
            log.error("Не удалось инициализировать LemmaFinder", e);
            throw new RuntimeException("Ошибка инициализации LemmaFinder", e);
        }
    }

    @Override
    @Transactional
    public GenericResponse startIndexing() {
        try {
            if (indexingInProgress.get()){
                return new GenericResponse(false, "Индексация уже запушена");
            }

            indexingInProgress.set(true);

            for (searchengine.config.Site configSite : sitesList.getSites()){
                searchengine.model.Site existingSite = siteRepository.findByUrl(configSite.getUrl());

                if (existingSite != null){
                    siteRepository.delete(existingSite);
                    siteRepository.flush();
                }

                searchengine.model.Site siteEntity = new searchengine.model.Site();
                siteEntity.setName(configSite.getName());
                siteEntity.setUrl(configSite.getUrl());
                siteEntity.setStatus(SiteStatus.INDEXING);
                siteEntity.setStatusTime(LocalDateTime.now());
                siteEntity.setLastError(null);
                siteEntity = siteRepository.save(siteEntity);

                ForkJoinPool pool = new ForkJoinPool();
                activePools.add(pool);

                final searchengine.model.Site finalSite = siteEntity;
                pool.submit(() -> {
                    try {
                        new PageCrawlerTask(finalSite, configSite.getUrl(), new HashSet<>()).compute();
                    } catch (Exception e){
                        log.error("Ошибка при обходе сайта {}", configSite.getUrl(), e);
                        finalSite.setStatus(SiteStatus.FAILED);
                        finalSite.setLastError(e.getMessage());
                        finalSite.setStatusTime(LocalDateTime.now());
                        siteRepository.save(finalSite);
                    }
                });
            }

            CompletableFuture.runAsync(() -> {
                        for (ForkJoinPool pool : activePools) {
                            pool.shutdown();
                            try {
                                pool.awaitTermination(Long.MAX_VALUE, TimeUnit.MILLISECONDS);
                            } catch (InterruptedException e) {
                                log.error("Ожидание завершения пула прервано ", e);
                                Thread.currentThread().interrupt();
                            }
                        }
                        activePools.clear();

                        List<searchengine.model.Site> indexSites = siteRepository.findByStatus(SiteStatus.INDEXING);

                        for (searchengine.model.Site site : indexSites) {
                            site.setStatus(SiteStatus.INDEXED);
                            site.setStatusTime(LocalDateTime.now());
                            siteRepository.save(site);
                        }

                        indexingInProgress.set(false);
            });

            return new GenericResponse(true);
        }catch (DataAccessException ex){
            log.error("Ошибка при работе с БД во время индексации ", ex);
            return new GenericResponse(false, "Ошибка базы данных");
        }
    }

    @Override
    public GenericResponse stopIndexing() {
        try {
            if (!indexingInProgress.get()){
                return new GenericResponse(false, "Индексация не запушена");
            }

            for (ForkJoinPool pool : activePools) {
                pool.shutdown();
            }
            activePools.clear();
            indexingInProgress.set(false);

            List<searchengine.model.Site> indexingSites = siteRepository.findByStatus(SiteStatus.INDEXING);

            for (searchengine.model.Site site : indexingSites) {
                site.setStatus(SiteStatus.FAILED);
                site.setLastError("Индексация остановлено пользователем");
                site.setStatusTime(LocalDateTime.now());
                siteRepository.save(site);
            }
            return new GenericResponse(true);
        } catch (DataAccessException e) {
            log.error("Ошибка при работе с БД в методе работы stopIndexing()", e);
            return new GenericResponse(false, "Ошибка при работе с базой данных");
        }
    }

    /**
     * Метод для извлечения лемм из текста и создания записей в БД
     * @param site - сайт, которому принадлежит индексируемая страница. Используется для связывания лемм с конкретным сайтом в БД
     * @param page - страница, содержимого которой индексируется. Должна быть предварительно сохранена в БД с заполненным ID
     * @param text - очищенный текстовый контент страницы без HTML тегов. Рекомендуется предварительно обработать методом {@link LemmaFinder#clearHtml(String)}
     */
    private void processPageIndexing(searchengine.model.Site site, Page page, String text) {
        Map<String, Integer> lemmas = lemmaFinder.collectLemmas(text);

        if (lemmas.isEmpty()){
            log.warn("Для страницы {} не найдено лемм", page.getPath());
            return;
        }

        for (Map.Entry<String, Integer> entry : lemmas.entrySet()) {
            String lemmaStr = entry.getKey();
            int rank = entry.getValue();

            Lemma lemma = lemmaRepository.findBySiteAndLemma(site, lemmaStr)
                    .orElseGet(() -> {
                        Lemma newLemma = new Lemma();
                        newLemma.setSite(site);
                        newLemma.setLemma(lemmaStr);
                        newLemma.setFrequency(0);
                        return newLemma;
                    });

            lemma.setFrequency(lemma.getFrequency() + 1);
            lemma = lemmaRepository.save(lemma);

            IndexEntity indexEntity = new IndexEntity();
            indexEntity.setPage(page);
            indexEntity.setLemma(lemma);
            indexEntity.setRank(rank);
            indexRepository.save(indexEntity);
        }
    }



    @Override
    @Transactional
    public GenericResponse indexPage(String url) {
        try {
            if (lemmaFinder == null){
                lemmaFinder = LemmaFinder.getInstance();
            }

            searchengine.config.Site matchingConfig = null;

            for (searchengine.config.Site configSite : sitesList.getSites()) {
                if (url.startsWith(configSite.getUrl())){
                    matchingConfig = configSite;
                    break;
                }
            }

            if (matchingConfig == null){
                return new GenericResponse(false, "Данная страница находиться за пределами");
            }

            searchengine.model.Site siteEntity = siteRepository.findByUrl(matchingConfig.getUrl());
            if (siteEntity == null){
                siteEntity = new searchengine.model.Site();
                siteEntity.setName(matchingConfig.getName());
                siteEntity.setUrl(matchingConfig.getUrl());
                siteEntity.setStatus(SiteStatus.INDEXED);
                siteEntity.setStatusTime(LocalDateTime.now());
                siteEntity.setLastError(null);
                siteEntity = siteRepository.save(siteEntity);
            }

            String pagePath = getPath(url, siteEntity.getUrl());

            pageRepository.findBySiteAndPath(siteEntity, pagePath).ifPresent(existingPage -> {
                List<IndexEntity> indexEntities = indexRepository.findByPage(existingPage);
                for (IndexEntity idx : indexEntities) {
                    Lemma lemma = idx.getLemma();
                    int newFreq = lemma.getFrequency() - 1;
                    if (newFreq <= 0){
                        lemmaRepository.delete(lemma);
                    } else {
                        lemma.setFrequency(newFreq);
                        lemmaRepository.save(lemma);
                    }
                }

                indexRepository.deleteAll(indexEntities);
                pageRepository.delete(existingPage);
            });

            Connection connection = Jsoup.connect(url)
                    .userAgent(userAgent)
                    .referrer(referer)
                    .timeout(10_000)
                    .ignoreHttpErrors(true);

            Connection.Response response = connection.execute();
            int statusCode = response.statusCode();

            if (statusCode >= 400){
                Page errorPage = new Page();
                errorPage.setSite(siteEntity);
                errorPage.setPath(pagePath);
                errorPage.setCode(statusCode);
                errorPage.setContent("");
                pageRepository.save(errorPage);
                return new GenericResponse(false, "Страница вернула ошибку " + statusCode);
            }

            Document doc = response.parse();

            Page page = new Page();
            page.setSite(siteEntity);
            page.setPath(pagePath);
            page.setCode(statusCode);
            page.setContent(doc.html());
            page = pageRepository.save(page);

            String text = lemmaFinder.clearHtml(doc.html());
            processPageIndexing(siteEntity, page, text);

            return new GenericResponse(true);
        } catch (DataAccessException e) {
            log.error("Ошибка при работе с БД в методе indexPage()", e);
            return new GenericResponse(false, "Ошибка при работе с базой данных");
        } catch (IOException ex){
            log.error("Ошибка при загрузке страницы", ex);
            return  new GenericResponse(false, "Ошибка при загрузке страницы: " + ex.getMessage());
        } catch (Exception er) {
             log.error("Общая ошибка в indexPage()", er);
             return new GenericResponse(false, "Ошибка при индексации страницы");
        }
    }

    private String getPath(String fullUrl, String baseUrl) {
        if (fullUrl.contains("#")){
            fullUrl = fullUrl.substring(0, fullUrl.indexOf("#"));
        }

        if (fullUrl.startsWith(baseUrl)){
            String relative = fullUrl.substring(baseUrl.length());
            if (relative.isEmpty()){
                return "/";
            }
            if (!relative.startsWith("/")){
                relative = "/" + relative;
            }
            return relative;
        }
        return fullUrl;
    }

    private class PageCrawlerTask extends RecursiveAction {
        private final searchengine.model.Site site;
        private final String url;
        private final Set<String> visitUrls;

        public PageCrawlerTask(Site site, String url, Set<String> visitUrls) {
            this.site = site;
            this.url = url;
            this.visitUrls = visitUrls;
        }

        @Override
        protected void compute() {
            if (!indexingInProgress.get() || Thread.currentThread().isInterrupted()){
                return;
            }

            try {
                String cleanUrl = url.contains("#") ? url.substring(0, url.indexOf("#")) : url;
                String path = getPath(cleanUrl, site.getUrl());

                synchronized (visitUrls){
                    if (visitUrls.contains(path) || pageRepository.existsBySiteAndPath(site, path)){
                        return;
                    }
                    visitUrls.add(path);
                }

                long delay = 150 + (long) (Math.random() * 350);
                Thread.sleep(delay);

                Connection connection = Jsoup.connect(cleanUrl)
                        .userAgent(userAgent)
                        .referrer(referer)
                        .timeout(10000)
                        .ignoreHttpErrors(true);

                Connection.Response response = connection.execute();

                int statusCode = response.statusCode();

                Document doc = response.parse();

                Page page = new Page();
                page.setSite(site);
                page.setPath(path);
                page.setCode(statusCode);
                page.setContent(doc.html());
                page = pageRepository.save(page);

                site.setStatusTime(LocalDateTime.now());
                siteRepository.save(site);

                if (statusCode >= 200 && statusCode < 400){
                    String text = lemmaFinder.clearHtml(doc.html());
                    processPageIndexing(site, page, text);
                }

                Elements links = doc.select("a[href]");
                List<PageCrawlerTask> tasks = new ArrayList<>();

                for (Element link : links) {
                    String absUrl = link.absUrl("href");
                    if (absUrl.isEmpty() || !absUrl.startsWith(site.getUrl())){
                        continue;
                    }

                    if (absUrl.contains("#")){
                        absUrl = absUrl.substring(0, absUrl.indexOf("#"));

                    }

                    if (absUrl.matches(".*\\\\.(jpg|jpeg|png|gif|pdf|doc|docx|xls|xlsx|zip|rar)$")){
                        continue;
                    }

                    String linkPath = getPath(absUrl, site.getUrl());
                    synchronized (visitUrls){
                        if (!visitUrls.contains(linkPath)){
                            tasks.add(new PageCrawlerTask(site, absUrl, visitUrls));
                        }
                    }
                }

                invokeAll(tasks);
            } catch (InterruptedException e) {
               Thread.currentThread().interrupt();
               log.debug("Задача прервана");
            } catch (Exception e) {
                log.error("Ошибка при обходе url: {}", url, e);
            }
        }
    }
}
