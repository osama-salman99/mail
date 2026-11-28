package work.osmosis.mail.domain;

import java.time.Instant;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SeenMessageRepository extends JpaRepository<SeenMessage, String> {

    List<SeenMessage> findTop100ByOutcomeOrderBySeenAtDesc(String outcome);
    List<SeenMessage> findByMadeFilterId(Long madeFilterId);
    /** Emails the rules missed that the phone has not been told about yet. */
    List<SeenMessage> findByGapReasonIsNotNullAndReportedAtIsNull();

    /** Counts mail seen before {@code before} as looked at: what was there before "To check" existed. */
    @Modifying
    @Transactional
    @Query("update SeenMessage m set m.checkedAt = m.seenAt where m.checkedAt is null and m.seenAt < :before")
    int markCheckedBefore(@Param("before") Instant before);
}
