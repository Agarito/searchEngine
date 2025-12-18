package searchengine.dao;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import searchengine.model.Lemma;
import searchengine.model.Site;

import javax.persistence.LockModeType;
import java.util.Optional;

@Repository
public interface LemmaRepository extends JpaRepository<Lemma, Integer> {

    /**
     * Поиск леммы по сайту и тексту леммы
     */
    Optional<Lemma> findBySiteAndLemma(Site site, String lemma);

    /**
     * Поиск леммы с пессимистичной блокировкой для многопоточности
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM Lemma l WHERE l.site = :site AND l.lemma = :lemma")
    Optional<Lemma> findBySiteAndLemmaWithLock(@Param("site") Site site, @Param("lemma") String lemma);

    /**
     * Подсчёт лемм для сайта
     */
    int countBySite(Site site);

    /**
     * Удаление всех лемм сайта
     */
    void deleteBySite(Site site);
}
