package searchengine.controllers;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import searchengine.dto.search.SearchResponse;
import searchengine.dto.statistics.GenericResponse;
import searchengine.dto.statistics.StatisticsResponse;
import searchengine.services.IndexingService;
import searchengine.services.SearchService;
import searchengine.services.SearchServiceImpl;
import searchengine.services.StatisticsService;

@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ApiController {

    private final StatisticsService statisticsService;
    private final IndexingService indexingService;
    private final SearchService searchService;


    @GetMapping("/statistics")
    public ResponseEntity<StatisticsResponse> statistics() {
        return ResponseEntity.ok(statisticsService.getStatistics());
    }

    @GetMapping("/startIndexing")
    public ResponseEntity<GenericResponse> startIndexing(){
        GenericResponse response = indexingService.startIndexing();
        if (!response.isResult()){
            HttpStatus status = HttpStatus.BAD_REQUEST;
            String error = response.getError();
            if (error != null){
                if (error.startsWith("Индексация уже запушена") || error.startsWith("Индексация не запушена")
                || error.startsWith("Данная страница находиться за пределами")){
                    status = HttpStatus.BAD_REQUEST;
                }
                if (error.startsWith("Ошибка базы данных") || error.startsWith("Ошибка при работе с базой данных")){
                    status = HttpStatus.INTERNAL_SERVER_ERROR;
                }
            }
            return ResponseEntity.status(status).body(response);
        }
        return ResponseEntity.ok(response);
    }

    @GetMapping("/stopIndexing")
    public ResponseEntity<GenericResponse> stopIndexing(){
        GenericResponse response = indexingService.stopIndexing();
        if (!response.isResult()){
            HttpStatus status = HttpStatus.BAD_REQUEST;
            String error = response.getError();

            if (error != null){
                if (error.startsWith("Индексация не запушена")){
                    status = HttpStatus.BAD_REQUEST;
                }
                if (error.startsWith("Ошибка базы данных") || error.startsWith("Ошибка при работе базой данных")){
                    status = HttpStatus.INTERNAL_SERVER_ERROR;
                }
            }
            return ResponseEntity.status(status).body(response);
        }
        return ResponseEntity.ok(response);
    }

    @PostMapping("/indexPage")
    public ResponseEntity<GenericResponse> indexPage(@RequestParam("url") String url){
        GenericResponse response = indexingService.indexPage(url);
        if (!response.isResult()){
            HttpStatus status = HttpStatus.BAD_REQUEST;
            String error = response.getError();

            if (error != null){
                if (error.startsWith("Данная страница находиться за пределами")){
                    status = HttpStatus.BAD_REQUEST;
                }
                if (error.startsWith("Ошибка базы данных") || error.startsWith("Ошибка при работе базой данных")
                || error.startsWith("Ошибка при индексации страницы")){
                    status = HttpStatus.INTERNAL_SERVER_ERROR;
                }
            }
            return ResponseEntity.status(status).body(response);
        }
        return ResponseEntity.ok(response);
    }

    @GetMapping("/search")
    public ResponseEntity<?> search(
            @RequestParam(value = "query", required = false) String query,
            @RequestParam(value = "site", required = false) String site,
            @RequestParam(value = "offset", defaultValue = "0") int offset,
            @RequestParam(value = "limit", defaultValue = "20") int limit
    ) {
        // Логируем входящий запрос
        log.info("=== SEARCH REQUEST ===");
        log.info("Query: '{}'", query);
        log.info("Site: '{}'", site);
        log.info("Offset: {}, Limit: {}", offset, limit);

        // Проверка на пустой запрос
        if (query == null || query.trim().isEmpty()) {
            log.warn("Empty search query received");
            return ResponseEntity.badRequest()
                    .body(new GenericResponse(false, "Задан пустой поисковый запрос"));
        }

        // Вызов сервиса
        SearchResponse response;
        try {
            log.info("Calling search service...");
            response = searchService.search(query.trim(), site, offset, limit);
            log.info("Search service returned: result={}, count={}, dataSize={}",
                    response.isResult(),
                    response.getCount(),
                    response.getData() != null ? response.getData().size() : 0);
        } catch (Exception e) {
            log.error("Exception during search", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new GenericResponse(false, "Ошибка при выполнении поиска: " + e.getMessage()));
        }

        // Успешный результат
        if (response.isResult()) {
            log.info("Search successful, returning {} results",
                    response.getData() != null ? response.getData().size() : 0);
            return ResponseEntity.ok(response);
        }

        // Определяем статус в зависимости от типа ошибки
        HttpStatus status = HttpStatus.BAD_REQUEST;
        String errorMessage = response.getError();

        log.warn("Search failed with error: {}", errorMessage);

        if (errorMessage != null) {
            if (errorMessage.contains("Ошибка лемматизации") ||
                    errorMessage.contains("Ошибка при работе с базой данных") ||
                    errorMessage.contains("LemmaFinder")) {
                status = HttpStatus.INTERNAL_SERVER_ERROR;
                log.error("Server error during search: {}", errorMessage);
            } else {
                log.warn("Client error during search: {}", errorMessage);
            }
        }

        return ResponseEntity.status(status)
                .body(new GenericResponse(false, errorMessage));
    }
}
