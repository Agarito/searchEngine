package searchengine.services;

import org.hibernate.mapping.Collection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import searchengine.config.SitesList;
import searchengine.dao.IndexRepository;
import searchengine.dao.LemmaRepository;
import searchengine.dao.PageRepository;
import searchengine.dao.SiteRepository;
import searchengine.dto.statistics.GenericResponse;
import searchengine.model.Site;
import searchengine.model.SiteStatus;
import searchengine.util.LemmaFinder;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("SearchServiceImpl - тесты сервиса индексации")
public class IndexingServiceImplTest {
    @Mock
    private SitesList sitesList;

    @Mock
    private SiteRepository siteRepository;

    @Mock
    private PageRepository pageRepository;

    @Mock
    private IndexRepository indexRepository;

    @Mock
    private LemmaRepository lemmaRepository;

    @Mock
    private PageIndexingHelper pageIndexingHelper;

    @Mock
    private SiteStatusUpdater siteStatusUpdater;

    @Mock
    private SiteInitializer siteInitializer;

    @Mock
    private LemmaFinder lemmaFinder;

    @InjectMocks
    private IndexServicesImpl indexingService;
    private searchengine.config.Site configSite;
    private Site dbSite;

    @BeforeEach
    void setUp(){
        indexingService = new IndexServicesImpl(
                sitesList,
                siteRepository,
                pageRepository,
                indexRepository,
                lemmaRepository,
                pageIndexingHelper,
                siteStatusUpdater,
                siteInitializer,
                lemmaFinder
        );

        ReflectionTestUtils.setField(indexingService, "userAgent", "testBot");
        ReflectionTestUtils.setField(indexingService, "referer", "http://test.com");

        configSite = new searchengine.config.Site();
        configSite.setUrl("http://example.com");
        configSite.setName("Example");

        dbSite = new Site();
        dbSite.setId(1);
        dbSite.setUrl("http://example.com");
        dbSite.setName("Example");
        dbSite.setStatus(SiteStatus.INDEXED);
        dbSite.setStatusTime(LocalDateTime.now());
    }

    @Nested
    @DisplayName("startIndexing()")
    public class StartIndexingTests{

        @Test
        @DisplayName("Должен вернуть ошибку если индексация запущена")
        void shouldReturnErrorWhenIndexingAlreadyRunning(){
            AtomicBoolean indexingInProgress = new AtomicBoolean(true);
            ReflectionTestUtils.setField(indexingService, "indexingInProgress", indexingInProgress);

            GenericResponse response = indexingService.startIndexing();

            assertThat(response.isResult()).isFalse();
            assertThat(response.getError()).isEqualTo("Индексация уже запущена");
        }

        @Test
        @DisplayName("Должен успешно запустит индексацию")
        void shouldStartIndexingSuccessfully() throws InterruptedException {
            when(sitesList.getSites()).thenReturn(Arrays.asList(configSite));
            when(siteInitializer.initializeSite(anyString(), anyString())).thenReturn(dbSite);

            GenericResponse response = indexingService.startIndexing();

            assertThat(response.isResult()).isTrue();
            assertThat(response.getError()).isNull();
            verify(siteInitializer).initializeSite("http://example.com", "Example");
        }

        @Test
        @DisplayName("Должен пропустит сайт если индексация не удалась")
        void shouldSkipSiteIfInitializationFails(){
            when(sitesList.getSites()).thenReturn(Arrays.asList(configSite));
            when(siteInitializer.initializeSite(anyString(), anyString())).thenReturn(null);

            GenericResponse response = indexingService.startIndexing();

            assertThat(response.isResult()).isTrue();
            verify(siteInitializer).initializeSite("http://example.com", "Example");
        }

        @Test
        @DisplayName("Должен обработать несколько сайтов")
        void shouldHandleMultipleSites(){
            searchengine.config.Site site2 = new searchengine.config.Site();
            site2.setUrl("http://example2.com");
            site2.setName("Example2");

            Site dbSite2 = new Site();
            dbSite2.setId(2);
            dbSite2.setUrl("http://example2.com");
            dbSite2.setName("Example2");

            when(sitesList.getSites()).thenReturn(Arrays.asList(configSite, site2));
            when(siteInitializer.initializeSite("http://example.com", "Example")).thenReturn(dbSite);
            when(siteInitializer.initializeSite("http://example2.com", "Example2")).thenReturn(dbSite2);

            GenericResponse response = indexingService.startIndexing();

            assertThat(response.isResult()).isTrue();
            verify(siteInitializer, times(2)).initializeSite(anyString(), anyString());
        }

        @Test
        @DisplayName("Должен вернуть ошибку при исключении")
        void shouldReturnErrorOnException(){
            when(sitesList.getSites()).thenThrow(new RuntimeException("Test exception"));

            GenericResponse response = indexingService.startIndexing();

            assertThat(response.isResult()).isFalse();
            assertThat(response.getError()).contains("Ошибка");
        }

        @Test
        @DisplayName("Должен корректно обработать пустой список сайтов")
        void shouldHandleEmptySitesList(){
            when(sitesList.getSites()).thenReturn(Collections.emptyList());

            GenericResponse response = indexingService.startIndexing();

            assertThat(response.isResult()).isTrue();
            verify(siteInitializer, never()).initializeSite(anyString(), anyString());
        }

//        @Test
//        @DisplayName("Должен удалить существующий сайт перед индексации")
//        void shouldDeleteExistingSiteBeforeIndexing(){
//            when(sitesList.getSites()).thenReturn(Arrays.asList(configSite));
//            when(siteRepository.findByUrl("http://example.com")).thenReturn(Optional.of(dbSite));
//            when(siteRepository.saveAndFlush(any(Site.class))).thenReturn(dbSite);
//
//            GenericResponse response = indexingService.startIndexing();
//
//            assertThat(response.isResult()).isTrue();
//            verify(siteRepository).delete(dbSite);
//            verify(siteRepository).flush();
//        }

        @Test
        @DisplayName("Пустой список сайтов успешный ответ")
        void shouldHandleEmptySiteList(){
            when(sitesList.getSites()).thenReturn(Collections.emptyList());

            GenericResponse response = indexingService.startIndexing();

            assertTrue(response.isResult(), "result должен быть true");
        }

    }
}
