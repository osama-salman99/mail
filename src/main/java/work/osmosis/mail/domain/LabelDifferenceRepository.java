package work.osmosis.mail.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface LabelDifferenceRepository extends JpaRepository<LabelDifference, String> {

    List<LabelDifference> findTop100ByOrderByFoundAtDesc();
}
