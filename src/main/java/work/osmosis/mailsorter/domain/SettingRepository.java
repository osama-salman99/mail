package work.osmosis.mailsorter.domain;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface SettingRepository extends JpaRepository<Setting, String> {

    default Optional<String> read(String key) {
        return findById(key).map(Setting::getValue).filter(v -> !v.isBlank());
    }

    @Transactional
    default void write(String key, String value) {
        Setting setting = findById(key).orElseGet(() -> new Setting(key, value));
        setting.setValue(value);
        save(setting);
    }
}
