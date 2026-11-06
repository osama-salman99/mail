package work.osmosis.mail.sort;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelTest {

    @Test
    void aLabelNoFilterFilesUnderYetStillGoesByItsName() {
        // A rule can be stored under a label no filter files to yet.
        Model model = new Model();
        model.addFilters(List.of(), Map.of("Label_7", "Home/Government/Other"));

        assertEquals("Home/Government/Other", model.labelName("Label_7"));
    }

    @Test
    void aLabelGmailDoesNotKnowKeepsItsId() {
        assertEquals("Label_9", new Model().labelName("Label_9"));
    }
}
