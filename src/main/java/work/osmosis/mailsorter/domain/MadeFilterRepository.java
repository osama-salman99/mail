package work.osmosis.mailsorter.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface MadeFilterRepository extends JpaRepository<MadeFilter, Long> {

    List<MadeFilter> findTop200ByOrderByCreatedAtDesc();

    long countByCreatedAtAfter(Instant since);

    List<MadeFilter> findByUndoneAtIsNull();

    List<MadeFilter> findByUndoneAtIsNotNull();
}
