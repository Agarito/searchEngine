package searchengine.services;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import searchengine.dao.IndexRepository;
import searchengine.dao.LemmaRepository;
import searchengine.dao.PageRepository;
import searchengine.dao.SiteRepository;
import searchengine.dto.search.SearchData;
import searchengine.dto.search.SearchResponse;
import searchengine.model.*;
import searchengine.util.LemmaFinder;

import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class SearchServiceImpl implements SearchService {

    private final IndexRepository indexRepository;
    private final LemmaRepository lemmaRepository;
    private final PageRepository pageRepository;
    private final SiteRepository siteRepository;
    private final LemmaFinder lemmaFinder;

    @Override
    @Transactional(readOnly = true)
    public SearchResponse search(String query, String siteUrl, int offset, int limit) {
        log.debug("Search method called - Query: '{}', Site: '{}'", query, siteUrl);

        SearchResponse response = new SearchResponse();

        List<Site> sites = resolveSites(siteUrl, response);
        if (!response.isResult()) {
            return response;
        }

        Set<String> queryLemmas = lemmaFinder.getLemmaSet(query);
        log.debug("Query lemmas: {}", queryLemmas);

        if (queryLemmas.isEmpty()) {
            response.setResult(false);
            response.setError("Не удалось выделить леммы из поискового запроса");
            return response;
        }

        float threshold = 0.95f;
        Set<String> filteredLemmas = filterRareLemmas(queryLemmas, sites, threshold);
        log.debug("Filtered lemmas: {}", filteredLemmas);

        if (filteredLemmas.isEmpty()) {
            response.setResult(true);
            response.setCount(0);
            response.setData(Collections.emptyList());
            return response;
        }

        List<String> sortedLemmas = filteredLemmas.stream()
                .sorted(Comparator.comparingInt(lemma -> getLemmaFrequencySum(lemma, sites)))
                .collect(Collectors.toList());

        Set<Page> resultPages = findPagesIntersection(sortedLemmas, sites);
        log.debug("Result pages found: {}", resultPages.size());

        if (resultPages.isEmpty()) {
            response.setResult(true);
            response.setCount(0);
            response.setData(Collections.emptyList());
            return response;
        }

        List<PageRelevance> relevanceList = calculateAbsoluteRelevance(resultPages, sortedLemmas);

        double maxAbsRelevance = relevanceList.stream()
                .mapToDouble(pr -> pr.absRelevance)
                .max()
                .orElse(1.0);

        log.debug("Max absolute relevance: {}", maxAbsRelevance);

        List<SearchData> dataList = buildSearchData(relevanceList, maxAbsRelevance, queryLemmas);
        dataList.sort(Comparator.comparing(SearchData::getRelevance).reversed());

        int totalCount = dataList.size();
        int toIndex = Math.min(offset + limit, totalCount);

        if (offset >= totalCount) {
            dataList = Collections.emptyList();
        } else {
            dataList = dataList.subList(offset, toIndex);
        }

        log.debug("Returning {} results (total: {})", dataList.size(), totalCount);

        response.setResult(true);
        response.setCount(totalCount);
        response.setData(dataList);
        return response;
    }

    private List<SearchData> buildSearchData(List<PageRelevance> relevanceList,
                                             double maxAbsRelevance,
                                             Set<String> queryLemmas) {
        return relevanceList.stream()
                .filter(pr -> pr.absRelevance > 0)
                .map(pr -> {
                    double rel = pr.absRelevance / maxAbsRelevance;
                    Page p = pr.page;
                    SearchData data = new SearchData();
                    data.setSite(p.getSite().getUrl());
                    data.setSiteName(p.getSite().getName());
                    data.setUri(p.getPath());
                    data.setTitle(extractTitle(p.getContent()));
                    data.setSnippet(makeSnippet(p.getContent(), queryLemmas));
                    data.setRelevance(rel);
                    return data;
                })
                .collect(Collectors.toList());
    }

    private String makeSnippet(String html, Set<String> queryLemmas) {
        String clean = html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        String[] words = clean.split("\\s+");

        List<Integer> matchingIndices = new ArrayList<>();

        for (int i = 0; i < words.length; i++) {
            try {
                Set<String> wordLemmas = lemmaFinder.getLemmaSet(words[i]);
                for (String lemma : wordLemmas) {
                    if (queryLemmas.contains(lemma)) {
                        matchingIndices.add(i);
                        break;
                    }
                }
            } catch (Exception e) {
                log.trace("Ошибка при обработке слова для сниппета: {}", words[i]);
            }
        }

        if (matchingIndices.isEmpty()) {
            int endWord = Math.min(30, words.length);
            return String.join(" ", Arrays.copyOfRange(words, 0, endWord)) + "...";
        }

        int centerIndex = matchingIndices.get(matchingIndices.size() / 2);
        int startIndex = Math.max(0, centerIndex - 15);
        int endIndex = Math.min(words.length, centerIndex + 20);

        StringBuilder snippet = new StringBuilder();

        if (startIndex > 0) {
            snippet.append("... ");
        }

        for (int i = startIndex; i < endIndex; i++) {
            if (i > startIndex) {
                snippet.append(" ");
            }

            boolean shouldHighlight = false;
            try {
                Set<String> wordLemmas = lemmaFinder.getLemmaSet(words[i]);
                for (String lemma : wordLemmas) {
                    if (queryLemmas.contains(lemma)) {
                        shouldHighlight = true;
                        break;
                    }
                }
            } catch (Exception e) {
                log.trace("Ошибка при проверке слова для подсветки: {}", words[i]);
            }

            if (shouldHighlight) {
                snippet.append("<b>").append(words[i]).append("</b>");
            } else {
                snippet.append(words[i]);
            }
        }

        if (endIndex < words.length) {
            snippet.append(" ...");
        }

        return snippet.toString();
    }

    private String extractTitle(String html) {
        if (html == null) {
            return "";
        }
        int start = html.toLowerCase().indexOf("<title>");
        int end = html.toLowerCase().indexOf("</title>", start);
        if (start == -1 || end == -1) {
            return "";
        }
        return html.substring(start + 7, end)
                .replaceAll("\\s+", " ")
                .trim();
    }

    private List<PageRelevance> calculateAbsoluteRelevance(Set<Page> pages, List<String> lemmas) {
        List<PageRelevance> list = new ArrayList<>();

        for (Page page : pages) {
            float absRelevance = 0f;

            for (String lemmaStr : lemmas) {
                Optional<Lemma> lemmaOpt = lemmaRepository.findBySiteAndLemma(page.getSite(), lemmaStr);
                if (lemmaOpt.isEmpty()) continue;

                Lemma lemma = lemmaOpt.get();
                Optional<IndexEntity> indexOpt = indexRepository.findByPageAndLemma(page, lemma);

                if (indexOpt.isPresent()) {
                    float rank = indexOpt.get().getRank();
                    absRelevance += rank;
                    log.trace("Page {}, lemma '{}': rank={}", page.getId(), lemmaStr, rank);
                }
            }

            if (absRelevance > 0) {
                list.add(new PageRelevance(page, absRelevance));
                log.debug("Page {}: absolute relevance = {}", page.getId(), absRelevance);
            }
        }

        return list;
    }

    private Set<Page> findPagesIntersection(List<String> sortedLemmas, List<Site> sites) {
        Set<Page> result = null;

        for (String lemma : sortedLemmas) {
            Set<Page> pagesWithLemma = findPagesByLemma(lemma, sites);

            if (result == null) {
                result = new HashSet<>(pagesWithLemma);
            } else {
                result.retainAll(pagesWithLemma);
            }

            if (result.isEmpty()) {
                return Collections.emptySet();
            }
        }

        return result != null ? result : Collections.emptySet();
    }

    private Set<Page> findPagesByLemma(String lemma, List<Site> sites) {
        Set<Page> pages = new HashSet<>();

        for (Site site : sites) {
            lemmaRepository.findBySiteAndLemma(site, lemma)
                    .ifPresent(lem -> {
                        indexRepository.findByLemma(lem).forEach(idx -> pages.add(idx.getPage()));
                    });
        }

        return pages;
    }

    private int getLemmaFrequencySum(String lemma, List<Site> sites) {
        return (int) sites.stream()
                .mapToLong(s -> lemmaRepository.findBySiteAndLemma(s, lemma)
                        .map(Lemma::getFrequency)
                        .orElse(0))
                .sum();
    }

    private Set<String> filterRareLemmas(Set<String> queryLemmas, List<Site> sites, float threshold) {
        Set<String> filtered = new HashSet<>();

        for (String lemma : queryLemmas) {
            long totalPages = sites.stream().mapToLong(pageRepository::countBySite).sum();

            if (totalPages == 0) {
                continue;
            }

            long lemmaFrequency = sites.stream()
                    .mapToLong(s -> lemmaRepository.findBySiteAndLemma(s, lemma)
                            .map(Lemma::getFrequency)
                            .orElse(0))
                    .sum();

            float ratio = (float) lemmaFrequency / totalPages;

            if (ratio < threshold) {
                filtered.add(lemma);
            }
        }

        return filtered;
    }

    /**
     * Получает список сайтов для поиска.
     * Использует Optional для безопасного поиска по URL.
     */
    private List<Site> resolveSites(String siteUrl, SearchResponse response) {
        if (siteUrl != null && !siteUrl.isBlank()) {
            // Используем Optional
            Optional<Site> siteOpt = siteRepository.findByUrl(siteUrl);

            if (siteOpt.isEmpty() || siteOpt.get().getStatus() != SiteStatus.INDEXED) {
                response.setResult(false);
                response.setError("Сайт не найден или не проиндексирован");
                return Collections.emptyList();
            }
            response.setResult(true);
            return Collections.singletonList(siteOpt.get());
        } else {
            List<Site> indexedSites = siteRepository.findAllByStatus(SiteStatus.INDEXED);
            if (indexedSites.isEmpty()) {
                response.setResult(false);
                response.setError("Нет доступных проиндексированных сайтов");
                return Collections.emptyList();
            }
            response.setResult(true);
            return indexedSites;
        }
    }

    private static class PageRelevance {
        private final Page page;
        private final float absRelevance;

        private PageRelevance(Page page, float absRelevance) {
            this.page = page;
            this.absRelevance = absRelevance;
        }
    }
}
