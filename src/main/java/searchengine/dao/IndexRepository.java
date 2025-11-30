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

    List<IndexEntity> findByPage(Page page);

    Optional<IndexEntity> findByPageAndLemma(Page page, Lemma lemma);

    List<IndexEntity> findByLemma(Lemma lemma);
}
