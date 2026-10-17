package work.osmosis.mail.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface KnownHeaderRepository extends JpaRepository<KnownHeader, String> {
}
