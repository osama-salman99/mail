# Mail

Files new Gmail mail that has no label by making the filter you would have made yourself.

Every five minutes it looks at all mail that has none of your labels, however old. For each
message it decides which of your labels fits (or makes one), creates a Gmail filter for that sender, and
applies the filter to the older mail it matches — like ticking "also apply to matching
conversations". Mail from amazon.de goes under Orders because your amazon.nl filter already does.

Page: `https://mail.<your domain>`, behind the site's sign-in.

## What it does

- Gives every unlabelled email a label, old mail included, and makes the Gmail filter that keeps doing it.
- Learns from your own filters and labels; asks Claude only about senders it has never seen.
- Lists every filter and label it made on a page, with Undo, Move and Decide again.
- Sends a phone notice when the rules missed an email, or when Claude cannot be reached.

## How it works

A Spring Boot service (Java 25) with a plain web page that installs as a home-screen app. It reads and
relabels mail and makes filters through the Gmail API on your own Google OAuth client, keeps what it learned
and did in PostgreSQL, and asks a Claude Code signed in inside a Docker container on the same host about new
senders. Every login is checked with the site's sign-in service (osmosis-auth).

## How it decides

Nothing is left without a label, and the same email always gets the same label: the rules are your
Gmail filters, plus a written-down label for each email that was decided on its own. Applying them to the
whole mailbox gives exactly the labels the mail carries (see Checking the rules against the mailbox below).

1. **By sender.** The exact address, then the site (amazon.de), then the brand (any amazon site).
   Evidence comes only from your filters that decide on the sender alone. Mail that merely sits under a
   label decides nothing: it changes from day to day, and the same email must get the same answer every
   time. The most specific level with evidence decides; equal evidence goes to the label whose name sorts first.
   If one label holds at least 80% of it, the filter covers the site; if mail from there is split
   between labels, the most common label gets just this one address. When a label group holds job mail
   (see Your own sorting below), job mail from a company that already has a label there goes there,
   whatever else that company sends, and job mail and other mail never vouch for each other.
2. **By asking Claude**, when the sender is new. Words in past mail cannot tell that Shop is a
   shopping app or that a company is a letting agent; Claude knows the companies. Once per check, it is
   shown every label with example sites already filed there, and each new sender with its latest
   10 subjects, and answers with an existing label, or a new one named after the company and
   nested where it belongs (Banking/Northbank beside Banking/Southbank). A person's own mailbox
   (gmail.com, ziggo.nl) gets no rule, since one email says nothing
   about the next: each of their emails is labelled on its own, with the label that fits it, else
   Other, and no label of their own. A new label named like one you already have is that label. Undoing such a
   filter deletes the label it created, unless another filter files to it or mail still carries it. A new company label gets the main colour of the
   company's icon.

   It is a Claude Code signed in to your subscription inside a Docker container on the same
   host, reached with `docker exec` — no API key, no tools, no saved session, none of that
   container's instruction files. If it cannot be reached the new senders wait for the next check rather than
   get a wrong label; the page says so.

   Whoever may run `docker exec` owns the machine, and Mail reads strangers' email, so Mail need not be that
   one: `ops/` holds a helper (`ask-claude.sh` with two systemd units) that listens on a Unix socket only Mail's
   account may open, runs that same command and takes nothing from its caller but the prompt. With
   `MAIL_CLAUDE_SOCKET` set, Mail sends the prompt there and can run as an account with no rights of its own.
3. **When no rule fits** (a hiring site's mail that names no company, a sender with no readable
   address, or a sender Claude gave no answer for), nothing stays unlabelled: Claude labels that one
   email, with no filter made from it, and that label is written down as the email's own, so Claude is
   never the one to decide it a second time. The page's Activity list shows it marked **missed** in red, with
   why and the label it got (Move puts it right), so the rules can be fixed by hand, and the phone gets a notice ("Mail rules
   check") that holds only how many: straight to the Mail home-screen app once a phone has signed up
   there (see Notifications below), and to an ntfy topic until then if one is set, a topic anyone who knows its name can read. At most 6
   notices a day; emails missed past that wait for the next one. No email goes to Claude twice: one
   Claude has seen is never asked about again. Nothing is ever started to change the code: the sender
   and subject were written by strangers. Mail you undid stays left alone.

Samples, relearned every 12 hours, only as examples for Claude (they are never evidence): under each label that a filter files to, the latest 100
messages from 100 different senders (looking back up to 500 messages), topped up with repeat senders
when there are fewer. Senders and subjects once read are kept, so a relearn only asks Gmail about
mail it has not seen; the first one reads a few thousand message headers and takes about 15 minutes.

### Checking the rules against the mailbox

Once a night every filter is run again as a search over the whole mailbox, and each email's labels are
compared with what the rules give it: its written-down label if it has one (set when Claude labelled that
one email, when you moved it on the page, or when you kept it here), else the labels of every filter that
matches it. An email that differs shows under **To check** as **off rules**, with what the rules give.
**Keep** writes down the labels it has as its own; **Use rules** relabels it. A new filter never relabels
an email that has a written-down label. When the list is empty, the rules reproduce the mailbox exactly.

The new filter copies the actions of the filter it learned from (skip the inbox, mark read,
forward), or else the most common actions for that label. It covers the whole site unless the
sender is on a shared domain, or the site's other mail is filed elsewhere — then just the address.

Applying a filter to older mail only changes labels; it never forwards old mail.

## Notifications

The missed-mail notice goes straight to the Mail home-screen app (standard Web Push, through Apple's push
service, encrypted so only the phone can read it), with no sound or vibration. Each time the home-screen app
opens it checks: if notifications are on, it makes sure the phone is still signed up; if not, it shows a
"Turn on" banner (iOS only shows its permission prompt after a tap). A new sign-up gets a first notification
at once. Until a phone has signed up, the notice goes to the ntfy topic instead, if one is set; with none, it is
only logged. A notice that would name the signed-in Gmail account's owner is never sent. A browser tab never
asks: on iOS only the home-screen app can get notifications. Whether the text shows on the lock screen is the
phone's setting (Settings › Notifications › Mail › Show Previews › When Unlocked).

When Mail has had no answer from Claude for over an hour (an expired Claude sign-in, say), the same way
brings one "Mail can't reach Claude" notice, and no other until Claude has answered again. Mail from new
senders waits unlabelled meanwhile and is sorted on the first pass after Claude answers.

## Limits and undo

- At most 25 new filters a day (`mail.max-filters-per-day`); the rest waits.
- **Undo** on the page deletes the filter, takes the label off only the messages it labelled, and
  puts back in the inbox / back to unread only what it archived or marked read. An undone filter is
  never made again.
- **Move** files a filter's senders under the label you pick instead: the filter is undone as above and made
  again for the same senders under that label (with that label's usual actions), older mail included; the sender is
  not held back. An email labelled on its own (or left without a label) moves alone, with no filter made.
- **Decide again** undoes the same way but does not hold the sender back: the next check relearns
  the labels and asks Claude about the sender afresh, so its mail is filed anew.

## Your own sorting

What is particular to one mailbox lives in the database, in the `setting` table, never in the code. Each
row is optional; without it the general default holds.

| Key | What it holds | Default |
|---|---|---|
| `labels.jobs` | The label group that holds job mail (applications, interviews, recruiters), e.g. `Jobs`. Set, it keeps job mail and other mail from the same company apart and files hiring platforms' mail by the company named in it. | none: job mail is not kept apart |
| `labels.personal` | Where a person's mail goes when no label fits it | `Other` |
| `prompt.senders` | What Claude is told when it sorts new senders. `{labels}`, `{senders}`, `{personal}` and `{jobs}` are filled in. | general instructions, in `Guidance.java` |
| `prompt.emails` | What Claude is told when it labels single emails the rules could not place. `{labels}`, `{emails}`, `{personal}` and `{jobs}` are filled in. | general instructions, in `Guidance.java` |

Example:

```
INSERT INTO setting (setting_key, setting_value) VALUES ('labels.jobs', 'Jobs');
```

## Setup

Needs a Google Cloud OAuth client (Web application, redirect
`https://mail.<your domain>/oauth/callback`) with the Gmail API enabled and the app **published**
(in "Testing" the sign-in dies after seven days). Settings, as environment variables (an env file the
service loads):

| Setting | What it is |
|---|---|
| `BASE_DOMAIN` | The site's domain; the sign-in service there vouches for every login, so Mail holds no sign-in key |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | The OAuth client |
| `MAIL_DB_PASSWORD` | The `mail` database login's password |
| `MAIL_PUBLIC_URL` | The app's own address; default `https://mail.<BASE_DOMAIN>` (`GOOGLE_REDIRECT_URI` follows it) |
| `MAIL_CLAUDE_CONTAINER` | The Docker container Claude Code is signed in in; none set, new senders wait |
| `MAIL_CLAUDE_SOCKET` | Optional: the Unix socket of the helper in `ops/`; set, Mail asks Claude through it and runs no Docker itself (the helper then reads the other `MAIL_CLAUDE_*` settings, all but the timeout) |
| `MAIL_CLAUDE_BINARY`, `MAIL_CLAUDE_USER`, `MAIL_CLAUDE_HOME` | Claude Code's path there (default `claude`), the user it runs as and that user's home folder (default: the container's own) |
| `MAIL_MISSED_NTFY_URL` | An ntfy topic's address for notices before a phone has signed up; none set, no ntfy |
| `MAIL_CLAUDE_MODEL`, `MAIL_CLAUDE_TIMEOUT` | The model Claude Code is asked to use (default `opus`) and how long one answer may take (default `PT3M`) |
| `MAIL_CHECK_EVERY`, `MAIL_WATCH_EVERY`, `MAIL_RELEARN_EVERY` | How often unlabelled mail is sorted (default `PT5M`), Gmail is asked about new mail (default `PT20S`, new mail starts a check at once) and the labels are relearned (default `PT12H`) |
| `MAIL_MAX_FILTERS_PER_DAY`, `MAIL_MISSED_PER_DAY` | The most filters made (default 25) and missed-mail notices sent (default 6) in a day |
| `GOOGLE_REDIRECT_URI` | Optional: the OAuth redirect, when it is not `<MAIL_PUBLIC_URL>/oauth/callback` |
| `OSMOSIS_AUTH_URL` | Optional: where the sign-in page is, when not at `https://auth.<domain>/` |

The database is expected at `localhost:5432/mail` with the user `mail`; `SPRING_DATASOURCE_URL` and
`SPRING_DATASOURCE_USERNAME` point it elsewhere.

Then press **Connect Gmail** on the page once. Scopes: `gmail.modify` (read and relabel mail) and
`gmail.settings.basic` (create and delete filters). It cannot send or delete mail.

## Running

Java 25, Spring Boot, with auth-core and version-core as submodules (`git clone --recurse-submodules`).
Ports 8260 (app) and 8261 (health), both on localhost; put a web server with TLS in front. Data in PostgreSQL on
the same host (database `mail`). Build with `./gradlew clean build --parallel`, then start it with the settings
above: `java -jar build/libs/mail-1.0.0.jar`. Signing in needs osmosis-auth running too; its README shows how to
run the sign-in and the apps on one machine. Pushes to `master` are released and deployed.

## Licence

MIT, see LICENSE.
