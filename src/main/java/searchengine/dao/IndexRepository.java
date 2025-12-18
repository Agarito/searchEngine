package searchengine.dao;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import searchengine.model.IndexEntity;
import searchengine.model.Lemma;
import searchengine.model.Page;

import java.util.List;
import java.util.Optional;

@Repository
public interface IndexRepository extends JpaRepository<IndexEntity, Integer> {

    /**
     * Поиск записей индекса по странице
     */
    List<IndexEntity> findByPage(Page page);

    /**
     * Поиск записей индекса по лемме
     */
    List<IndexEntity> findByLemma(Lemma lemma);

    /**
     * Поиск записи индекса по странице и лемме
     */
    Optional<IndexEntity> findByPageAndLemma(Page page, Lemma lemma);

    /**
     * Удаление всех записей для страницы
     */
    void deleteByPage(Page page);

    /**
     * Удаление всех записей для леммы
     */
    void deleteByLemma(Lemma lemma);
}
