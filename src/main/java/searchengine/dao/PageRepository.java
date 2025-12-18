package searchengine.dao;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import searchengine.model.Page;
import searchengine.model.Site;

import java.util.Optional;

@Repository
public interface PageRepository extends JpaRepository<Page, Integer> {

    /**
     * Поиск страницы по сайту и пути
     */
    Optional<Page> findBySiteAndPath(Site site, String path);

    /**
     * Проверка существования страницы
     */
    boolean existsBySiteAndPath(Site site, String path);

    /**
     * Подсчёт страниц для сайта
     */
    int countBySite(Site site);

    /**
     * Удаление всех страниц сайта
     */
    void deleteBySite(Site site);
}
