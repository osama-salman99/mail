package work.osmosis.mail.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SeenMessageRepository extends JpaRepository<SeenMessage, String> {

    List<SeenMessage> findTop100ByOutcomeOrderBySeenAtDesc(String outcome);
    List<SeenMessage> findByMadeFilterId(Long madeFilterId);
    /** Emails the rules missed that no rules-fixing session has been told about yet. */
    List<SeenMessage> findByGapReasonIsNotNullAndReportedAtIsNull();
}
