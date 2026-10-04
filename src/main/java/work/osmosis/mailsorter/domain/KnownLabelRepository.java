package work.osmosis.mailsorter.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface KnownLabelRepository extends JpaRepository<KnownLabel, String> {
}
