package searchengine.dao;


import org.springframework.data.jpa.repository.JpaRepository;
import searchengine.model.Lemma;
import searchengine.model.Site;

import java.util.Optional;

public interface LemmaRepository extends JpaRepository<Lemma, Integer> {
    Optional<Lemma>  findBySiteAndLemma(Site site, String lemma);
    int countBySite(Site site);
}
