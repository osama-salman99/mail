package work.osmosis.mailsorter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * sorter.example.test — gives new Gmail mail a label by writing the filter for it.
 *
 * <p>The mailbox already has labels and filters for most of what arrives. When a message turns up
 * that no filter caught, this service decides which of the existing labels it belongs under, learning
 * from the mail already filed there, then creates a Gmail filter for that sender and applies it to
 * every older message the filter matches — what "also apply to matching conversations" does in
 * Gmail's own filter dialog.
 *
 * <p>It reads Gmail directly through Google's API rather than receiving forwarded mail, because only
 * the API can create filters and relabel old mail. Every filter it makes is logged with the messages
 * it touched, so each one can be undone from the page.
 */
@SpringBootApplication
@EnableScheduling
public class MailSorterApplication {
    public static void main(String[] args) {
        SpringApplication.run(MailSorterApplication.class, args);
    }
}
