package searchengine.services;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import searchengine.config.Site;
import searchengine.config.SitesList;
import searchengine.dao.LemmaRepository;
import searchengine.dao.PageRepository;
import searchengine.dao.SiteRepository;
import searchengine.dto.statistics.DetailedStatisticsItem;
import searchengine.dto.statistics.StatisticsData;
import searchengine.dto.statistics.StatisticsResponse;
import searchengine.dto.statistics.TotalStatistics;
import searchengine.model.SiteStatus;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class StatisticsServiceImpl implements StatisticsService {

    private final SitesList sites;
    private final SiteRepository siteRepository;
    private final PageRepository pageRepository;
    private final LemmaRepository lemmaRepository;

    @Override
    public StatisticsResponse getStatistics() {
        TotalStatistics total = new TotalStatistics();
        total.setSites(sites.getSites().size());

        boolean isIndexing = !siteRepository.findByStatus(SiteStatus.INDEXING).isEmpty();
        total.setIndexing(isIndexing);

        List<DetailedStatisticsItem> detailed = new ArrayList<>();
        int totalPages = 0;
        int totalLemmas = 0;

        for (Site configSite : sites.getSites()) {
            DetailedStatisticsItem item = new DetailedStatisticsItem();
            item.setName(configSite.getName());
            item.setUrl(configSite.getUrl());

            // Используем Optional
            Optional<searchengine.model.Site> siteEntityOpt = siteRepository.findByUrl(configSite.getUrl());

            if (siteEntityOpt.isPresent()) {
                searchengine.model.Site siteEntity = siteEntityOpt.get();

                int pages = pageRepository.countBySite(siteEntity);
                int lemmas = lemmaRepository.countBySite(siteEntity);

                item.setPages(pages);
                item.setLemmas(lemmas);
                item.setStatus(siteEntity.getStatus().toString());
                item.setError(siteEntity.getLastError() != null ? siteEntity.getLastError() : "");

                if (siteEntity.getStatusTime() != null) {
                    long statusTimeMillis = siteEntity.getStatusTime()
                            .atZone(ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli();
                    item.setStatusTime(statusTimeMillis);
                } else {
                    item.setStatusTime(System.currentTimeMillis());
                }

                totalPages += pages;
                totalLemmas += lemmas;
            } else {
                item.setPages(0);
                item.setLemmas(0);
                item.setStatus("NOT_INDEXED");
                item.setError("");
                item.setStatusTime(System.currentTimeMillis());
            }

            detailed.add(item);
        }

        total.setPages(totalPages);
        total.setLemmas(totalLemmas);

        StatisticsResponse response = new StatisticsResponse();
        StatisticsData data = new StatisticsData();
        data.setTotal(total);
        data.setDetailed(detailed);
        response.setStatistics(data);
        response.setResult(true);
        return response;
    }
}
