package searchengine.dao;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import searchengine.model.Site;
import searchengine.model.SiteStatus;

import java.util.List;
import java.util.Optional;

@Repository
public interface SiteRepository extends JpaRepository<Site, Integer> {

    /**
     * Поиск сайта по URL.
     * Возвращает Optional для безопасной обработки отсутствия результата.
     */
    Optional<Site> findByUrl(String url);

    /**
     * Альтернативный метод - возвращает первый найденный сайт.
     * Используйте если не уверены в уникальности данных.
     */
    Site findFirstByUrl(String url);

    /**
     * Поиск сайтов по статусу
     */
    List<Site> findByStatus(SiteStatus status);

    /**
     * Поиск всех сайтов по статусу
     */
    List<Site> findAllByStatus(SiteStatus siteStatus);

    /**
     * Проверка существования сайта по URL
     */
    boolean existsByUrl(String url);
}
